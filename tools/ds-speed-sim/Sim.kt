package com.retra.emulator

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt

/*
 * DS Speed Mode pacing benchmark.
 *
 * Runs Retra's real pacing classes (VsyncFramePacer, DsFrameSchedule,
 * DsSpeedController, TurboSlicePlanner, TurboThroughputGovernor,
 * EmulationFramePacer, EmulationSpeedMeter) on a virtual clock against a
 * simulated panel, with the emulation loop's decisions copied from
 * EmulationSessionManager: the old ones (HEAD) and the new ones. Frame costs
 * come from a phone model, with noise and spikes. For every speed it reports
 * the speed reached, how evenly new pictures reach the screen and how many
 * drawn frames are never seen.
 *
 * Deterministic: the same seed gives the same table.
 */

private const val FT = DS_FRAME_TIME_NS
private const val DS_FPS = 1e9 / FT

data class Phone(val name: String, val drawnMs: Double, val hiddenMs: Double)

class FakeVsync(hz: Double, private val seed: Long) : VsyncSource {
    val p = 1e9 / hz
    private val t0 = SimClock.now.toDouble()

    private fun rnd(k: Long, salt: Long) = java.util.Random(seed * 1_000_003L + k * 7919L + salt).nextDouble()

    /** Vsync-thread callback delay for VSync [k]; a few are missed and arrive with the next. */
    private fun cbTime(k: Long): Double {
        var j = k
        while (rnd(j, 1) < 0.003) j++
        return t0 + j * p + 150_000.0 - 250_000.0 * ln(1.0 - rnd(j, 2)).coerceAtMost(p * 0.4)
    }

    /** UI-thread Choreographer callback (the presenter): later, sometimes much later. */
    fun uiTime(k: Long): Double {
        var lat = 400_000.0 - 600_000.0 * ln(1.0 - rnd(k, 3))
        if (rnd(k, 4) < 0.01) lat += 3_000_000.0 + rnd(k, 5) * 6_000_000.0
        return t0 + k * p + lat
    }

    fun vsyncTime(k: Long) = t0 + k * p
    fun indexAtOrAfter(t: Double) = ceil((t - t0) / p).toLong()

    private fun countAt(t: Long): Long {
        var k = floor((t - t0) / p).toLong() + 2
        while (k > 0 && cbTime(k) > t) k--
        return k
    }

    override val vsyncCount: Long get() = countAt(SimClock.now)
    override val lastVsyncNs: Long get() = vsyncTime(vsyncCount).toLong()
    override val periodNs: Double get() = p
    override val samples: Int get() = 1000

    override fun awaitVsync(target: Long, timeoutNs: Long): Boolean {
        if (vsyncCount >= target) return true
        var k = target
        // The callback that delivers [target] (a missed one arrives with a later one).
        val wake = cbTime(k)
        val deadline = SimClock.now + timeoutNs
        return if (wake <= deadline) {
            SimClock.now = maxOf(SimClock.now, wake.toLong() + 40_000L)
            true
        } else {
            SimClock.now = deadline
            vsyncCount >= target
        }
    }
}

data class Result(
    val achieved: Double,
    val shownPerSec: Double,
    val dropsPerSec: Double,
    val irregularPct: Double,
    val jitterMs: Double,
    val worstGap: Int,
    val switchMs: Double,
    val lockedPct: Double
)

var trace = false

fun simulate(hz: Double, speed: Double, phone: Phone, newLogic: Boolean, seconds: Double = 30.0, seed: Long = 7): Result {
    SimClock.now = 1_000_000_000L
    SimClock.rng = java.util.Random(seed)
    val rng = java.util.Random(seed * 31 + 5)
    val vs = FakeVsync(hz, seed)
    val clock: () -> Long = SimClock::nanoTime
    val framePacer = EmulationFramePacer(clock).apply { catchUpFrames = DS_CATCH_UP_FRAMES }
    val governor = TurboThroughputGovernor(FT, clock)
    val planner = TurboSlicePlanner()
    val dsSpeed = DsSpeedController(FT, clock)
    val pacer = VsyncFramePacer(FT, vs)
    val schedule = DsFrameSchedule()
    val meter = EmulationSpeedMeter(FT, clock)
    val slotFit = DsSlotFit()
    val turboPresentationHz = if (hz >= 100.0) 120.0 else 60.0

    fun cost(ms: Double): Long {
        var c = ms * exp(rng.nextGaussian() * 0.08)
        if (rng.nextDouble() < 0.01) c *= 2.5
        return (c * 1_000_000).toLong()
    }

    val switchAt = SimClock.now + 2_000_000_000L
    val measureFrom = switchAt + 3_000_000_000L
    val endAt = switchAt + (seconds * 1e9).toLong()
    var selected = 1.0
    var lastSpeed = -1.0
    var pacedSpeed = 1.0
    var vsyncLocked = false
    var frameNotBeforeNs = 0L
    var behind = false
    var hiddenInARow = 0
    var emuFrames = 0L
    var switchedFrames = -1L
    var switchShownNs = -1.0
    var slots = 0L
    var lockedSlots = 0L
    var framesAtMeasure = -1L
    // (emulated frame count after the shown frame, VSync it reaches the screen on)
    val shown = ArrayList<LongArray>()

    fun sliceHz(sel: Double) = when {
        dsSpeed.phoneLimited && pacedSpeed < sel - 0.001 -> DS_TURBO_LIMITED_SLICE_HZ
        else -> minOf(turboPresentationHz, DS_TURBO_SLICE_HZ)
    }

    while (SimClock.now < endAt) {
        if (SimClock.now >= switchAt && selected != speed) {
            selected = speed
        }
        if (framesAtMeasure < 0 && SimClock.now >= measureFrom) framesAtMeasure = emuFrames
        val sp = EmulationSpeedPolicy.sanitize(selected)
        val turbo = sp > 1.0
        if (kotlin.math.abs(sp - lastSpeed) > 0.0001) {
            pacedSpeed = if (turbo) dsSpeed.begin(sp) else sp
            if (newLogic) { meter.reset(); schedule.reset(pacedSpeed); slotFit.reset() }
            framePacer.reset()
            pacer.reset()
            vsyncLocked = false
            if (newLogic) { behind = false; hiddenInARow = 0 }
            frameNotBeforeNs = 0L
            governor.reset()
            planner.reset(pacedSpeed, FT, sliceHz(sp))
            if (lastSpeed > 0) switchedFrames = emuFrames
            lastSpeed = sp
        }

        val frames = when {
            newLogic && vsyncLocked -> schedule.nextFrames()
            turbo -> planner.nextFrames()
            else -> 1
        }
        val idle = frames == 0
        val cadence = TurboFramePolicy.sliceCadenceNs(pacedSpeed, FT, frames)
        val hidden = !turbo && !idle && behind && hiddenInARow < DS_MAX_HIDDEN_IN_A_ROW
        hiddenInARow = if (hidden) hiddenInARow + 1 else 0
        behind = false

        val workStart = SimClock.now
        when {
            idle -> {}
            turbo -> { repeat(frames - 1) { SimClock.advance(cost(phone.hiddenMs)) }; SimClock.advance(cost(phone.drawnMs)) }
            hidden -> SimClock.advance(cost(phone.hiddenMs))
            else -> SimClock.advance(cost(phone.drawnMs))
        }
        var presentWait = 0L
        emuFrames += frames
        if (!hidden && !idle) {
            val direct = frameNotBeforeNs != 0L
            var shownAt = -1L
            if (direct) {
                val ws = SimClock.now
                val ready = pacer.awaitPresentSlot()
                presentWait = SimClock.now - ws
                if (ready) shownAt = vs.indexAtOrAfter(SimClock.now + 1_500_000.0 + rng.nextDouble() * 1_000_000.0)
            }
            if (shownAt < 0) {
                // GameplayFramePresenter: the first UI VSync callback after the
                // request whose timestamp is not before notBefore draws it.
                var k = vs.indexAtOrAfter(SimClock.now.toDouble())
                while (vs.uiTime(k) < SimClock.now || vs.vsyncTime(k) < frameNotBeforeNs) k++
                shownAt = vs.indexAtOrAfter(vs.uiTime(k) + 1_500_000.0 + rng.nextDouble() * 1_000_000.0)
            }
            shown.add(longArrayOf(emuFrames, shownAt))
            if (switchedFrames >= 0 && switchShownNs < 0 && emuFrames > switchedFrames) {
                switchShownNs = vs.vsyncTime(shownAt) - switchAt
            }
        }
        if (trace && SimClock.now >= switchAt) {
            println(String.format("t=%7.1fms locked=%-5b frames=%d work=%5.2fms nb=%b paced=%.2f fit=%b lim=%b",
                (SimClock.now - switchAt) / 1e6, vsyncLocked, frames, (SimClock.now - workStart - presentWait) / 1e6,
                frameNotBeforeNs != 0L, pacedSpeed, slotFit.fits, dsSpeed.phoneLimited) + " shown=" + (shown.lastOrNull()?.get(1) ?: -1) + " v=" + vs.vsyncCount)
        }
        SimClock.advance(200_000L) // audio pump
        val totalWork = maxOf(SimClock.now - workStart - presentWait, 1L)
        if (SimClock.now >= measureFrom) { slots++; if (vsyncLocked) lockedSlots++ }

        if (newLogic) {
            if (!turbo && !hidden && !idle) dsSpeed.onNormalFrame(totalWork)
            meter.onFrames(frames)
            if (turbo && vsyncLocked) slotFit.onSlot(totalWork, 1e9 / pacer.lockedHz)
            val lockNow = !(turbo && (dsSpeed.phoneLimited || !slotFit.fits)) && pacer.refreshLock()
            val res = if (lockNow) pacer.waitForNext(DS_CATCH_UP_FRAMES) else VsyncFramePacer.STALLED
            vsyncLocked = lockNow && res != VsyncFramePacer.STALLED
            if (vsyncLocked) {
                behind = res == VsyncFramePacer.BEHIND
                frameNotBeforeNs = pacer.presentNotBeforeNs()
                framePacer.reset()
                governor.reset()
            } else if (turbo) { // (the app also waits on the frame pacer after a failed slice)
                frameNotBeforeNs = 0L
                governor.onBatchComplete(pacedSpeed, frames)
            } else {
                frameNotBeforeNs = 0L
                behind = framePacer.waitForNext(cadence, TurboFramePolicy.precisionWindowNs(sp, 120_000L))
            }
            if (turbo && dsSpeed.onSlice(sp, frames, totalWork)) {
                pacedSpeed = dsSpeed.effectiveSpeed
                planner.reset(pacedSpeed, FT, sliceHz(sp))
                schedule.reset(pacedSpeed)
                governor.reset()
            }
        } else if (turbo) {
            // HEAD: Speed Mode never display-locked.
            governor.onBatchComplete(pacedSpeed, frames)
            if (dsSpeed.onSlice(sp, frames, totalWork)) {
                pacedSpeed = dsSpeed.effectiveSpeed
                planner.reset(pacedSpeed, FT, sliceHz(sp))
                governor.reset()
            }
        } else {
            if (!hidden) dsSpeed.onNormalFrame(totalWork)
            val lockNow = EmulationSpeedPolicy.isNormal(sp) && pacer.refreshLock()
            val res = if (lockNow) pacer.waitForNext(DS_CATCH_UP_FRAMES) else VsyncFramePacer.STALLED
            vsyncLocked = lockNow && res != VsyncFramePacer.STALLED
            if (vsyncLocked) {
                behind = res == VsyncFramePacer.BEHIND
                frameNotBeforeNs = pacer.presentNotBeforeNs()
                framePacer.reset()
            } else {
                frameNotBeforeNs = 0L
                behind = framePacer.waitForNext(cadence, TurboFramePolicy.precisionWindowNs(sp, 120_000L))
            }
        }
    }

    val windowNs = (endAt - measureFrom).toDouble()
    val achieved = (emuFrames - framesAtMeasure) * FT.toDouble() / windowNs
    val fromV = vs.indexAtOrAfter(measureFrom.toDouble())
    val toV = vs.indexAtOrAfter(endAt.toDouble()) - 3
    val inWindow = shown.filter { it[1] in fromV..toV }
    // The screen shows the newest frame latched on each VSync; earlier ones are lost.
    val byVsync = java.util.TreeMap<Long, Long>()
    for (s in inWindow) byVsync[s[1]] = maxOf(byVsync[s[1]] ?: 0L, s[0])
    val drops = inWindow.size - byVsync.size
    val vsList = byVsync.keys.toLongArray()
    val frList = byVsync.values.toLongArray()
    val gaps = (1 until vsList.size).map { (vsList[it] - vsList[it - 1]).toInt() }
    val mode = gaps.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: 0
    val irregular = if (gaps.isEmpty()) 0.0 else gaps.count { it != mode } * 100.0 / gaps.size
    // Motion error: when each picture is shown vs when its game moment is due
    // at the speed reached (least squares line through both), RMS in ms.
    val n = vsList.size
    val xs = DoubleArray(n) { vs.vsyncTime(vsList[it]) }
    val ys = DoubleArray(n) { frList[it].toDouble() }
    val mx = xs.average(); val my = ys.average()
    var sxy = 0.0; var syy = 0.0
    for (i in 0 until n) { sxy += (xs[i] - mx) * (ys[i] - my); syy += (ys[i] - my) * (ys[i] - my) }
    val b = if (syy > 0) sxy / syy else 0.0
    var ss = 0.0
    for (i in 0 until n) { val r = xs[i] - (mx + b * (ys[i] - my)); ss += r * r }
    val jitter = if (n > 0) sqrt(ss / n) / 1e6 else 0.0
    return Result(
        achieved = achieved,
        shownPerSec = byVsync.size / (windowNs / 1e9),
        dropsPerSec = drops / (windowNs / 1e9),
        irregularPct = irregular,
        jitterMs = jitter,
        worstGap = gaps.maxOrNull() ?: 0,
        switchMs = switchShownNs / 1e6,
        lockedPct = if (slots > 0) lockedSlots * 100.0 / slots else 0.0
    )
}

fun main(args: Array<String>) {
    val speeds = doubleArrayOf(0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 8.0, 16.0)
    val phones = listOf(
        Phone("fast", drawnMs = 3.5, hiddenMs = 1.8),
        Phone("mid", drawnMs = 6.0, hiddenMs = 3.0),
        Phone("slow", drawnMs = 10.0, hiddenMs = 6.0)
    )
    val rates = doubleArrayOf(60.0, 120.0, 90.0)
    val seconds = args.firstOrNull()?.toDoubleOrNull() ?: 30.0
    if (args.size >= 4) {
        // run.sh <seconds> <hz> <speed> <drawnMs> <hiddenMs> [old]: one traced run
        trace = true
        val r = simulate(args[1].toDouble(), args[2].toDouble(), Phone("custom", args[3].toDouble(), args[4].toDouble()), args.getOrNull(5) != "old", seconds)
        trace = false
        println(r)
        return
    }
    println("DS Speed Mode pacing: Retra's pacing classes on a virtual clock, ${seconds.toInt()} s per run, 3 seeds averaged (first 3 s after the switch not measured).")
    println("reached = emulated frames per real second / 59.83; err = reached vs chosen; shown/s = new pictures on screen per second;")
    println("lost/s = drawn frames never shown; uneven = gaps between new pictures that differ from the usual gap;")
    println("motion = RMS ms between when a picture is shown and when its game moment is due; switch = speed change to first new frame on screen.")
    for (hz in rates) for (phone in phones) {
        println()
        println("== ${hz.toInt()} Hz panel, ${phone.name} phone (drawn frame ${phone.drawnMs} ms, hidden ${phone.hiddenMs} ms)")
        println(String.format("%-6s %-4s %8s %7s %7s %6s %7s %7s %5s %7s %6s", "speed", "", "reached", "err", "shown/s", "lost/s", "uneven", "motion", "worst", "switch", "locked"))
        for (s in speeds) for (newLogic in booleanArrayOf(false, true)) {
            val runs = (1L..3L).map { simulate(hz, s, phone, newLogic, seconds, seed = it) }
            val r = Result(
                achieved = runs.map { it.achieved }.average(),
                shownPerSec = runs.map { it.shownPerSec }.average(),
                dropsPerSec = runs.map { it.dropsPerSec }.average(),
                irregularPct = runs.map { it.irregularPct }.average(),
                jitterMs = runs.map { it.jitterMs }.average(),
                worstGap = runs.maxOf { it.worstGap },
                switchMs = runs.map { it.switchMs }.average(),
                lockedPct = runs.map { it.lockedPct }.average()
            )
            val err = (r.achieved / s - 1.0) * 100.0
            println(String.format(
                "%-6s %-4s %7.3fx %+6.2f%% %7.1f %6.1f %6.1f%% %5.2fms %5d %5.0fms %5.0f%%",
                EmulationSpeedPolicy.token(s), if (newLogic) "new" else "old", r.achieved, err, r.shownPerSec,
                r.dropsPerSec, r.irregularPct, r.jitterMs, r.worstGap, r.switchMs, r.lockedPct
            ))
        }
    }
}
