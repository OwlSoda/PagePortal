package com.owlsoda.pageportal.player

/**
 * Computes context-aware auto-rewind duration based on how long playback was paused.
 *
 * Short taps (< 15s) resume immediately without jarring repetition, while longer
 * breaks gently rewind up to 30 seconds so listeners regain narrative context.
 */
object DynamicAutoRewind {

    const val DEFAULT_MAX_REWIND_MS = 30_000L

    /**
     * Returns the rewind delta in milliseconds for a pause of [pausedDurationMs].
     */
    fun calculateRewindMs(
        pausedDurationMs: Long,
        enabled: Boolean = true,
        maxRewindMs: Long = DEFAULT_MAX_REWIND_MS
    ): Long {
        if (!enabled || pausedDurationMs <= 0L || maxRewindMs <= 0L) return 0L

        val seconds = pausedDurationMs / 1_000L
        val rawRewindMs = when {
            seconds < 15L -> 0L
            seconds < 120L -> 3_000L          // 15s .. 2m -> 3s
            seconds < 900L -> 7_000L          // 2m .. 15m -> 7s
            seconds < 3_600L -> 15_000L       // 15m .. 1h -> 15s
            seconds < 86_400L -> 20_000L      // 1h .. 24h -> 20s
            else -> 30_000L                   // > 24h -> 30s
        }

        return rawRewindMs.coerceAtMost(maxRewindMs)
    }

    /**
     * Computes the target seek position in milliseconds after applying dynamic rewind,
     * clamped safely to [minPositionMs] (e.g., 0 or current track start).
     */
    fun computeResumePositionMs(
        currentPositionMs: Long,
        pausedDurationMs: Long,
        enabled: Boolean = true,
        minPositionMs: Long = 0L,
        maxRewindMs: Long = DEFAULT_MAX_REWIND_MS
    ): Long {
        val rewind = calculateRewindMs(pausedDurationMs, enabled, maxRewindMs)
        return (currentPositionMs - rewind).coerceAtLeast(minPositionMs)
    }
}
