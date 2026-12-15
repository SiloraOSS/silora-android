package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.assertEquals
import org.junit.Test

class AdaptiveLiveBufferTest {
    private val buffer = AdaptiveLiveBuffer(50_000)

    @Test fun ignoresTransientLowsAndUsesSeparateStartAndStopThresholds() {
        buffer.sample(0, 12_000, true)
        buffer.sample(9_000, 25_000, true)
        buffer.sample(10_000, 14_000, true)
        buffer.sample(19_999, 23_000, true)
        assertEquals(1f, buffer.speed)
        buffer.sample(20_000, 23_000, true)
        assertEquals(0.97f, buffer.speed)
        buffer.sample(21_000, 29_999, true)
        assertEquals(0.97f, buffer.speed)
        buffer.sample(22_000, 30_000, true)
        buffer.sample(23_000, 25_000, true)
        assertEquals(1f, buffer.speed)
        assertEquals(60L, buffer.takeDelayMs(23_000))
    }

    @Test fun onlyCountsActiveSlowdownAndRequiresFreshLowReadingsAfterInterruptions() {
        buffer.sample(0, 14_000, true)
        buffer.sample(10_000, 14_000, true)
        assertEquals(30L, buffer.takeDelayMs(11_000))
        buffer.stop(11_500)
        assertEquals(15L, buffer.takeDelayMs(60_000))
        buffer.sample(60_000, 10_000, true)
        assertEquals(1f, buffer.speed)
        buffer.sample(70_000, 10_000, true)
        assertEquals(0.97f, buffer.speed)
        buffer.sample(71_000, 10_000, false)
        assertEquals(1f, buffer.speed)
        assertEquals(30L, buffer.takeDelayMs(72_000))
    }

    @Test fun smallBufferLeavesHeadroomAndAStarvedFeedCannotDriftIndefinitely() {
        val small = AdaptiveLiveBuffer(30_000)
        small.sample(0, 18_000, true)
        small.sample(10_000, 18_000, true)
        assertEquals(0.97f, small.speed)
        small.sample(11_000, 27_000, true)
        assertEquals(1f, small.speed)
        for (second in 0..800) buffer.sample(second * 1_000L, 8_000, true)
        assertEquals(1f, buffer.speed)
        assertEquals(20_010L, buffer.takeDelayMs(800_000))
    }
}
