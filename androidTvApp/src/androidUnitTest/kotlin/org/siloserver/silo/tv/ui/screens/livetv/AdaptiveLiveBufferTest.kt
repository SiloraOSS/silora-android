package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class AdaptiveLiveBufferTest {
    private val buffer = AdaptiveLiveBuffer(50_000)

    @Test fun onlyManualDelayIsRecoverableAndReturningLiveKeepsTheReserve() {
        val live = LivePlaybackDelay(adaptiveMs = 12_000)
        assertEquals(0L, live.manualAt(100_000))
        val paused = live.withPlaying(false, 100_000)
        assertEquals(6_000L, paused.manualAt(106_000))
        assertEquals(18_000L, paused.totalAt(106_000))
        val rewound = paused.afterSeek(21_000, 106_000)
        val resumed = rewound.withPlaying(true, 108_000)
        assertEquals(23_000L, resumed.manualAt(130_000))
        val growing = resumed.copy(adaptiveMs = 16_000)
        assertEquals(23_000L, growing.manualAt(140_000))
        assertEquals(39_000L, growing.totalAt(140_000))
        val returned = growing.afterSeek(0, 140_000)
        assertEquals(0L, returned.manualAt(150_000))
        assertEquals(16_000L, returned.totalAt(150_000))
        assertEquals(live, paused.afterSeek(0, 106_000).withPlaying(true, 107_000))
    }

    @Test fun settlesInTargetRangeOnBurstyRealtimeFeeds() {
        for (period in listOf(4, 6, 10, 12)) {
            val target = AdaptiveLiveBuffer(50_000)
            var position = 0L
            var finalMinuteMs = 0L
            for (second in 0 until 600) {
                // Batch arrivals average 15s ahead at 1x. The player can only
                // gain more by consuming the same stream slightly slower.
                val now = second * 1_000L
                val available = 15_000L + (period - 1) * 500L + (second / period) * period * 1_000L
                val ahead = available - position
                target.sample(now, ahead, true, position)
                if (second >= 540) finalMinuteMs += ahead
                position += if (target.speed == 0.97f) 970L else 1_000L
            }
            assertEquals(1f, target.speed)
            assertTrue(finalMinuteMs / 60 in 20_000L..25_000L)
            assertEquals(600_000L - position, target.takeDelayMs())
        }
    }

    @Test fun waitsForFullWindowAndIgnoresIsolatedBurstsInBothDirections() {
        for (second in 1L..29) buffer.sample(second * 1_000, 20_000, true, second * 1_000)
        assertNull(buffer.averageAheadMs)
        assertEquals(1f, buffer.speed)
        buffer.sample(30_000, 20_000, true, 30_000)
        assertEquals(20_000L, buffer.averageAheadMs)
        assertEquals(1f, buffer.speed)

        buffer.sample(31_000, 17_000, true, 31_000)
        assertEquals(0.97f, buffer.speed)
        buffer.sample(32_000, 38_000, true, 31_970)
        assertEquals(20_500L, buffer.averageAheadMs)
        assertEquals(0.97f, buffer.speed)
        for (second in 1L..10) {
            buffer.sample(32_000 + second * 1_000, 26_000, true, 31_970 + second * 970)
        }
        assertEquals(22_500L, buffer.averageAheadMs)
        assertEquals(1f, buffer.speed)
        assertEquals(330L, buffer.takeDelayMs())
        assertEquals(0L, buffer.takeDelayMs())
        buffer.sample(43_000, 10_000, true, 42_670)
        assertEquals(1f, buffer.speed)
    }

    @Test fun ignoresClockJitterAndStopsRequestingIneffectiveSlowdown() {
        startSlowdown()
        for (second in 1L..90) {
            val now = 30_000L + second * 1_000
            buffer.sample(now, 14_000, true, now - (second % 3) * 20)
        }
        assertEquals(1f, buffer.speed)
        assertEquals(0L, buffer.takeDelayMs())
    }

    @Test fun countsMeasuredProgressOnceAndRequiresFreshReadingsAfterPause() {
        startSlowdown()
        for (second in 1L..10) {
            buffer.sample(30_000 + second * 1_000, 16_000, true, 30_000 + second * 975)
        }
        assertEquals(250L, buffer.takeDelayMs())
        buffer.stop()
        assertEquals(1f, buffer.speed)
        assertNull(buffer.averageAheadMs)
        buffer.sample(60_000, 10_000, true, 40_000)
        assertEquals(0L, buffer.takeDelayMs())
        assertEquals(1f, buffer.speed)
    }

    @Test fun resetsOnDiscontinuityLoadingStopOrSamplingGap() {
        startSlowdown()
        buffer.sample(31_000, 10_000, true, 16_000)
        assertEquals(1f, buffer.speed)
        assertNull(buffer.averageAheadMs)
        startSlowdown()
        buffer.sample(31_000, 10_000, false, 30_970)
        assertEquals(1f, buffer.speed)
        assertNull(buffer.averageAheadMs)
        startSlowdown()
        buffer.sample(50_000, 10_000, true, 49_400)
        assertEquals(1f, buffer.speed)
        assertNull(buffer.averageAheadMs)
        assertEquals(0L, buffer.takeDelayMs())
    }

    @Test fun keepsHeadroomAndBoundsAddedDelayOnAStarvedFeed() {
        val small = AdaptiveLiveBuffer(30_000)
        startSlowdown(small)
        small.sample(31_000, 27_000, true, 30_970)
        assertEquals(1f, small.speed)

        startSlowdown()
        // At 0.97× it takes 3,000 seconds to add 90 seconds of delay.
        var position = 30_000L
        for (second in 1L..3_030) {
            position += if (buffer.speed == 0.97f) 970L else 1_000L
            buffer.sample(30_000 + second * 1_000, 8_000, true, position)
            assertEquals(if (second < 3_000) 0.97f else 1f, buffer.speed)
        }
        assertEquals(90_000L, buffer.takeDelayMs())
    }

    private fun startSlowdown(target: AdaptiveLiveBuffer = buffer) {
        for (second in 1L..30) target.sample(second * 1_000, 14_000, true, second * 1_000)
        assertEquals(0.97f, target.speed)
    }
}
