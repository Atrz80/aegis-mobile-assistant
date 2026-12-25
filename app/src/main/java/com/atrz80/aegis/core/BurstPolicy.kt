package com.atrz80.aegis.core

/**
 * Battery guards for burst-loop listening (pure logic, unit-tested).
 *
 * - Adaptive pause: consecutive empty/error bursts back off exponentially
 *   (1.5 s -> 30 s cap); any addressed utterance resets to the base pause.
 * - Low-battery stop: below [LOW_BATTERY_PERCENT] and not charging, the
 *   loop stops instead of draining the phone.
 * - Session cap: burst-loop auto-stops after [MAX_SESSION_MS] so a forgotten
 *   loop never listens all day; the user restarts it explicitly.
 */
object BurstPolicy {
    const val BASE_PAUSE_MS = 1_500L
    const val MAX_PAUSE_MS = 30_000L
    const val LOW_BATTERY_PERCENT = 15
    const val MAX_SESSION_MS = 4L * 60 * 60 * 1000 // 4 hours

    fun pauseAfterMisses(consecutiveMisses: Int): Long {
        val misses = consecutiveMisses.coerceIn(0, 10)
        return minOf(MAX_PAUSE_MS, BASE_PAUSE_MS shl minOf(misses, 5))
    }

    fun shouldStopForBattery(levelPercent: Int, charging: Boolean, guardEnabled: Boolean): Boolean =
        guardEnabled && !charging && levelPercent in 0 until LOW_BATTERY_PERCENT

    fun sessionExpired(startedAtMillis: Long, nowMillis: Long): Boolean =
        nowMillis - startedAtMillis >= MAX_SESSION_MS
}
