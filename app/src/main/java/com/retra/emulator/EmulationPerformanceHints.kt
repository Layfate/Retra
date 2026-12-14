package com.retra.emulator

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process

/** Android 12+ scheduling hint for the long-lived mGBA worker; no-op elsewhere. */
internal class EmulationPerformanceHints(private val context: Context) {
    private var session: PerformanceHintManager.Session? = null
    private var targetNs = 0L

    /**
     * [workerTids]: threads the calling (emulation) thread waits on every frame,
     * such as the DS core's 3D renderer, so the hint lifts their cores too. A
     * session that refuses them (a thread gone) starts with the caller alone.
     */
    fun start(initialTargetNs: Long, workerTids: IntArray = IntArray(0)) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || session != null) return
        val safeTarget = initialTargetNs.coerceAtLeast(MIN_TARGET_NS)
        val manager = runCatching { context.getSystemService(PerformanceHintManager::class.java) }.getOrNull() ?: return
        val self = intArrayOf(Process.myTid())
        val all = self + workerTids.filter { it > 0 && it != self[0] }
        session = runCatching { manager.createHintSession(all, safeTarget) }.getOrNull()
            ?: if (all.size > 1) runCatching { manager.createHintSession(self, safeTarget) }.getOrNull() else null
        if (session != null) targetNs = safeTarget
    }

    fun report(actualWorkNs: Long, desiredTargetNs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val active = session ?: return
        val safeTarget = desiredTargetNs.coerceAtLeast(MIN_TARGET_NS)
        runCatching {
            if (safeTarget != targetNs) {
                active.updateTargetWorkDuration(safeTarget)
                targetNs = safeTarget
            }
            active.reportActualWorkDuration(actualWorkNs.coerceAtLeast(1L))
        }
    }

    fun close() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { session?.close() }
        }
        session = null
        targetNs = 0L
    }

    companion object {
        private const val MIN_TARGET_NS = 250_000L
    }
}
