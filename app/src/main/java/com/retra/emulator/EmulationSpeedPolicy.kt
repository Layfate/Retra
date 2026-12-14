package com.retra.emulator

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Emulated frames per real frame time, as whole numbers: [multiplier] frames
 * every [divisor] frame times (1.5x = 3/2, 0.25x = 1/4). Scheduling by these
 * integers never drifts the way adding up a fractional speed does.
 */
internal data class SpeedRatio(val multiplier: Int, val divisor: Int)

/** Shared supported-speed policy for normal, slow-motion and turbo modes. */
object EmulationSpeedPolicy {
    private val choices = doubleArrayOf(0.25, 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 8.0, 16.0)

    /** Finest step of [ratio]: DS Speed Mode adjusts its running speed in 0.05x steps. */
    private const val RATIO_STEPS = 20

    fun sanitize(value: Double): Double = choices.minByOrNull { abs(it - value) } ?: 1.0
    fun isNormal(value: Double): Boolean = abs(value - 1.0) < 0.0001

    /** [speed] (a choice, or any multiple of 0.05x) as a reduced [SpeedRatio]. */
    internal fun ratio(speed: Double): SpeedRatio {
        val steps = (speed * RATIO_STEPS).roundToInt().coerceAtLeast(1)
        val common = gcd(steps, RATIO_STEPS)
        return SpeedRatio(steps / common, RATIO_STEPS / common)
    }

    private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    fun format(value: Double): String {
        val normalized = sanitize(value)
        val text = when {
            abs(normalized - normalized.roundToInt()) < 0.0001 -> normalized.roundToInt().toString()
            abs(normalized * 10 - (normalized * 10).roundToInt()) < 0.0001 -> String.format(Locale.US, "%.1f", normalized)
            else -> String.format(Locale.US, "%.2f", normalized)
        }
        return "$text×"
    }

    fun token(value: Double): String = format(value).replace("×", "x")

    fun loadAndMigrate(
        prefs: RetraPreferences,
        currentKey: String,
        legacyIntKey: String,
        defaultLegacy: Int = 4
    ): Double {
        prefs.getString(currentKey, null)?.toDoubleOrNull()?.let { return sanitize(it) }
        val migrated = sanitize(prefs.getInt(legacyIntKey, defaultLegacy).coerceIn(2, 16).toDouble())
        prefs.edit().putString(currentKey, migrated.toString()).apply()
        return migrated
    }
}
