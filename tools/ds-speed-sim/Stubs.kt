package com.retra.emulator

// Just enough of the app for the pacing classes to compile on a desktop JVM.

internal const val DS_FRAME_TIME_NS = 16_715_141L
internal const val DS_CATCH_UP_FRAMES = 6L
internal const val DS_MAX_HIDDEN_IN_A_ROW = 2
internal const val DS_TURBO_SLICE_HZ = 60.0
internal const val DS_TURBO_LIMITED_SLICE_HZ = 30.0

class RetraPreferences {
    private val strings = HashMap<String, String?>()
    fun getString(key: String, defaultValue: String?): String? = strings[key] ?: defaultValue
    fun getInt(key: String, defaultValue: Int): Int = defaultValue
    fun edit(): Editor = Editor()
    inner class Editor {
        fun putString(key: String, value: String?): Editor = apply { strings[key] = value }
        fun apply() {}
    }
}

/** Virtual monotonic clock. Every read costs a little time, like a real spin loop. */
object SimClock {
    var now = 1_000_000_000L
    var rng = java.util.Random(1)
    fun nanoTime(): Long { now += 150; return now }
    fun advance(ns: Long) { if (ns > 0) now += ns }
}

/** Stand-in for LockSupport.parkNanos on the virtual clock: sleeps oversleep a little, like Android. */
object SimPark {
    fun parkNanos(ns: Long) {
        if (ns <= 0) return
        SimClock.advance(ns + 30_000L + (SimClock.rng.nextDouble() * 120_000.0).toLong())
    }
}
