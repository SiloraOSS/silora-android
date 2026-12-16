package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveLoadControlTest {
    private val budget = 96 * 1024 * 1024
    private val timeline = SinglePeriodTimeline(
        C.TIME_UNSET, false, true, false, null, MediaItem.fromUri("https://live.invalid/channel.ts"),
    )

    private fun params(aheadMs: Int, stallMs: Long? = null) = LoadControl.Parameters(
        PlayerId.UNSET, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
        0L, aheadMs * 1000L, 1f, true, stallMs != null, C.TIME_UNSET, stallMs ?: C.TIME_UNSET,
    )

    @Test fun selectedDelayStartsAtTuneAndCountsTimeAlreadySpentPreparing() = runTest {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 10, 15, 20), LivePlaybackBuffer.entries.filterNot { it == LivePlaybackBuffer.Smart }.map { it.seconds })
        for (option in LivePlaybackBuffer.entries) {
            val before = testScheduler.currentTime
            option.awaitStart(SystemClock.elapsedRealtime() - 400)
            assertEquals((option.seconds * 1000L - 400).coerceAtLeast(0), testScheduler.currentTime - before)
        }
        val before = testScheduler.currentTime
        LivePlaybackBuffer.Default.awaitStart(SystemClock.elapsedRealtime() - 4_000)
        assertEquals(before, testScheduler.currentTime)
    }

    @Test fun smartStartsAtSixteenSecondsOrTheOriginalFourSecondDeadline() = runTest {
        val smart = LivePlaybackBuffer.Smart
        assertTrue(smart.awaitStart(SystemClock.elapsedRealtime()) {
            if (testScheduler.currentTime < 1_800L) 15_999L else 16_000L
        })
        assertEquals(1_800L, testScheduler.currentTime)
        assertFalse(smart.awaitStart(SystemClock.elapsedRealtime() - 3_500L) { 12_000L })
        assertEquals(2_300L, testScheduler.currentTime)
        assertFalse(LivePlaybackBuffer.Four.awaitStart(SystemClock.elapsedRealtime()) { 18_000L })
        assertEquals(6_300L, testScheduler.currentTime)
    }

    @Test fun leavingATuneCancelsItsWaitAndTheNextTuneGetsItsOwnClock() = runTest {
        val starts = mutableListOf<Long>()
        fun tune(buffer: LivePlaybackBuffer) = launch {
            buffer.awaitStart(SystemClock.elapsedRealtime())
            starts.add(testScheduler.currentTime)
        }
        val first = tune(LivePlaybackBuffer.Smart)
        delay(2_000)
        assertTrue(starts.isEmpty())
        first.cancel()
        tune(LivePlaybackBuffer.Default)
        delay(2_999)
        assertTrue(starts.isEmpty())
        delay(6_000)
        assertEquals(listOf(5_000L), starts)
    }

    @Test fun localSeekAndRebufferKeepTheirOwnThresholdsAfterStartup() {
        val control = LiveLoadControl(LiveBufferSize.Default, budget)
        control.onPrepared(PlayerId.UNSET)
        assertTrue(control.shouldStartPlayback(params(0)))
        assertFalse(control.shouldStartPlayback(params(999)))
        assertTrue(control.shouldStartPlayback(params(1000)))
        assertFalse(control.shouldStartPlayback(params(1999, 1)))
        assertTrue(control.shouldStartPlayback(params(2000, 1)))
        control.onReleased(PlayerId.UNSET)
    }

    @Test fun memoryLimitStopsLoadingEvenWhileTheStartupTimerRuns() {
        val control = LiveLoadControl(LiveBufferSize.Small, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        control.onPrepared(PlayerId.UNSET)
        val allocator = control.getAllocator(PlayerId.UNSET)
        assertTrue(control.shouldContinueLoading(params(3_000)))
        val allocation = allocator.allocate()
        assertFalse(control.shouldContinueLoading(params(3_000)))
        allocator.release(allocation)
        control.onReleased(PlayerId.UNSET)
    }

    @Test fun allFourMaximumsWorkIndependentlyOfLiveAndCatchUpStartup() {
        assertEquals(listOf(30, 50, 70, 90), LiveBufferSize.entries.map { it.seconds })
        for (size in LiveBufferSize.entries) {
            val live = LiveLoadControl(size, budget)
            val replay = replayLoadControl(budget, size)
            for (control in listOf(live, replay)) {
                control.onPrepared(PlayerId.UNSET)
                if (control === live) {
                    assertTrue(control.shouldStartPlayback(params(0)))
                } else {
                    assertFalse(control.shouldStartPlayback(params(999)))
                    assertTrue(control.shouldStartPlayback(params(1000)))
                }
                assertTrue(control.shouldContinueLoading(params(size.durationMs - 1)))
                assertFalse(control.shouldContinueLoading(params(size.durationMs)))
                control.onReleased(PlayerId.UNSET)
            }
        }
    }
}
