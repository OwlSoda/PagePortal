package com.owlsoda.pageportal.player

import org.junit.Assert.assertEquals
import org.junit.Test

class DynamicAutoRewindTest {

    @Test
    fun `scales rewind duration smoothly across all pause duration tiers`() {
        assertEquals(0L, DynamicAutoRewind.calculateRewindMs(5_000L))          // 5s pause -> 0s
        assertEquals(3_000L, DynamicAutoRewind.calculateRewindMs(30_000L))     // 30s pause -> 3s
        assertEquals(7_000L, DynamicAutoRewind.calculateRewindMs(5 * 60_000L)) // 5m pause -> 7s
        assertEquals(15_000L, DynamicAutoRewind.calculateRewindMs(30 * 60_000L)) // 30m -> 15s
        assertEquals(20_000L, DynamicAutoRewind.calculateRewindMs(3 * 3_600_000L)) // 3h -> 20s
        assertEquals(30_000L, DynamicAutoRewind.calculateRewindMs(48 * 3_600_000L)) // 2d -> 30s
    }

    @Test
    fun `clamps resume position at minPositionMs and respects disabled flag and cap`() {
        // Near start of track -> never goes negative
        assertEquals(
            0L,
            DynamicAutoRewind.computeResumePositionMs(
                currentPositionMs = 5_000L,
                pausedDurationMs = 3_600_000L
            )
        )
        // Disabled -> returns exact currentPositionMs
        assertEquals(
            45_000L,
            DynamicAutoRewind.computeResumePositionMs(
                currentPositionMs = 45_000L,
                pausedDurationMs = 86_400_000L,
                enabled = false
            )
        )
        // Custom max cap -> respects cap
        assertEquals(
            90_000L,
            DynamicAutoRewind.computeResumePositionMs(
                currentPositionMs = 100_000L,
                pausedDurationMs = 100_000_000L,
                maxRewindMs = 10_000L
            )
        )
    }

    @Test
    fun `cycles Android Auto speed presets deterministically`() {
        assertEquals(1.25f, PlaybackService.nextSpeedPreset(1.0f), 0.001f)
        assertEquals(1.5f, PlaybackService.nextSpeedPreset(1.25f), 0.001f)
        assertEquals(2.0f, PlaybackService.nextSpeedPreset(1.75f), 0.001f)
        assertEquals(0.8f, PlaybackService.nextSpeedPreset(2.0f), 0.001f)
    }
}
