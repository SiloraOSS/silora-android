package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReplayReconnectTest {
    private val show = GuideProgram(100, 3700, "Test", "", "2026-12-17:21-35")
    private val decoder = ReplayMediaFailure.DECODER

    @Test fun backwardJumpBeforeDecoderFailureDoesNotOverwriteTheLastPlayingPosition() {
        val clock = ReplayCheckpoint(602_880, 0)
        clock.observe(604_880, 2_000)
        clock.observe(388_159, 4_000)
        clock.observe(392_605, 4_500)
        assertEquals(604_880L, clock.positionMs)
        clock.reset(90_000, 5_000) // Remote rewind
        clock.observe(90_500, 5_500)
        assertEquals(90_500L, clock.positionMs)
    }

    @Test fun aForwardDiscontinuityMustSettleBeforeItCanMoveTheCheckpoint() {
        val clock = ReplayCheckpoint(30_000, 0)
        clock.observe(3_100_000, 500)
        clock.observe(3_100_000, 20_000)
        repeat(9) { clock.observe(3_100_500 + 500L * it, 20_500 + 500L * it) }
        assertEquals(30_000L, clock.positionMs)
        clock.observe(3_105_000, 25_000)
        assertEquals(3_105_000L, clock.positionMs)
    }

    @Test fun aLongPauseCannotJustifyAClockJumpOnResume() {
        val clock = ReplayCheckpoint(271_000, 0)
        clock.observe(420_000, 180_000)
        assertEquals(271_000L, clock.positionMs)
    }

    @Test fun repeatedMediaFailureCanAdvanceTwiceFromTheOriginalPoint() {
        val retry = ReplayReconnect(decoder, 605_000)
        val now = show.end * 1000L
        assertEquals(635_000L, retry.next(decoder, show, now))
        assertFalse(retry.progressed(635_500))
        assertEquals(665_000L, retry.next(decoder, show, now))
        assertNull(retry.next(decoder, show, now))
        assertTrue(retry.progressed(670_000))
    }

    @Test fun recoveryCannotSkipIntoLiveOrAnotherProgramOrOnAnUnrelatedFailure() {
        val retry = ReplayReconnect(decoder, 605_000)
        assertNull(retry.next(ReplayMediaFailure.PARSER, show, show.end * 1000))
        assertNull(retry.next(decoder, show, show.start * 1000 + 695_000))
        assertNull(ReplayReconnect(decoder, 3_570_000).next(decoder, show, 5_000_000))
        assertEquals(635_000L, retry.next(decoder, show, show.start * 1000 + 696_000))
        assertNull(retry.next(decoder, show, show.start * 1000 + 696_000))
    }
}
