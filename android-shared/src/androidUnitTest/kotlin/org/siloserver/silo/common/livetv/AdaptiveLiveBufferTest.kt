package org.siloserver.silo.common.livetv

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class AdaptiveLiveBufferTest {
    private val buffer = AdaptiveLiveBuffer(50_000, AdaptiveBufferTarget.Standard, AdaptiveBufferSpeed.Speed0970)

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
        for (target in AdaptiveBufferTarget.entries) {
            for (speed in AdaptiveBufferSpeed.entries) checkBursts(target, speed)
        }
    }

    private fun checkBursts(target: AdaptiveBufferTarget, speed: AdaptiveBufferSpeed) {
        for (period in listOf(4, 6, 10, 12)) {
            val controller = AdaptiveLiveBuffer(50_000, target, speed)
            var position = 0L
            var finalMinuteMs = 0L
            for (second in 0 until 600) {
                // Batch arrivals average 15s ahead at 1x. The player can only
                // gain more by consuming the same stream slightly slower.
                val now = second * 1_000L
                val available = 15_000L + (period - 1) * 500L + (second / period) * period * 1_000L
                val ahead = available - position
                controller.sample(now, ahead, true, position)
                if (second >= 540) finalMinuteMs += ahead
                position += (controller.speed * 1_000).toLong()
            }
            assertEquals(1f, controller.speed)
            assertTrue(finalMinuteMs / 60 in (target.milliseconds - 2_500L)..(target.milliseconds + 2_500L))
            assertEquals(600_000L - position, controller.takeDelayMs())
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

    @Test fun defaultSlowsBelowTwentyTwoAndAHalfAndResumesAtTwentyFive() {
        val higher = AdaptiveLiveBuffer(50_000)
        for (second in 1L..30) higher.sample(second * 1_000, 22_500, true, second * 1_000)
        assertEquals(1f, higher.speed)
        higher.sample(31_000, 22_470, true, 31_000)
        assertEquals(22_499L, higher.averageAheadMs)
        for (second in 1L..30) {
            assertEquals(0.95f, higher.speed)
            higher.sample(31_000 + second * 1_000, 25_000, true, 31_000 + second * 950)
        }
        assertEquals(25_000L, higher.averageAheadMs)
        assertEquals(1f, higher.speed)
        assertEquals(1_500L, higher.takeDelayMs())
        for (second in 1L..30) higher.sample(61_000 + second * 1_000, 22_500, true, 59_500 + second * 1_000)
        assertEquals(1f, higher.speed)
        higher.sample(92_000, 22_470, true, 90_500)
        assertEquals(0.95f, higher.speed)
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
        startSlowdown(small, 0.95f)
        small.sample(31_000, 27_000, true, 30_950)
        assertEquals(1f, small.speed)

        for ((speed, limit) in listOf(AdaptiveBufferSpeed.Speed0950 to 1_800L, AdaptiveBufferSpeed.Speed0970 to 3_000L)) {
            val controller = AdaptiveLiveBuffer(50_000, slowdown = speed)
            startSlowdown(controller, speed.multiplier)
            var position = 30_000L
            for (second in 1L..limit + 30) {
                position += (controller.speed * 1_000).toLong()
                controller.sample(30_000 + second * 1_000, 8_000, true, position)
                assertEquals(if (second < limit) speed.multiplier else 1f, controller.speed)
            }
            assertEquals(90_000L, controller.takeDelayMs())
        }
    }

    private fun startSlowdown(target: AdaptiveLiveBuffer = buffer, speed: Float = 0.97f) {
        for (second in 1L..30) target.sample(second * 1_000, 14_000, true, second * 1_000)
        assertEquals(speed, target.speed)
    }
}
