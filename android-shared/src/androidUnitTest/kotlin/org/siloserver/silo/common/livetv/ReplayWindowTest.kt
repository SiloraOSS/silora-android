package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient

class ReplayWindowTest {
    private val provider = XtreamProvider("https://test.invalid", "user", "test", OkHttpClient())

    @Test fun distantSeekUsesPanelTimeAcrossMidnightAndEndsAtTheOriginalStop() {
        val channel = LiveChannel(42, "News")
        val program = GuideProgram(100, 3700, "News", "", "2026-12-31:23-30")
        val target = 3_523_000L // 58:43
        val window = ReplayWindow.forTarget(program, target, program.end)
        val clip = window.recording(program, program.end)
        assertEquals(listOf("2", "2027-01-01:00-28", "42.ts"), provider.replayUrl(channel, clip).pathSegments.takeLast(3))
        assertEquals(43_000L, window.local(target))
        assertEquals(target, window.position(43_000L))
        assertEquals(3_600_000L, window.duration(120_000L))
        assertEquals(-1L, window.duration(-1L))
        assertEquals(program.end, clip.end)
        assertEquals(program, ReplayWindow.forTarget(program, 0, program.end).recording(program, program.end))
    }

    @Test fun growingRequestsAddFiveMinutesWithoutMovingTheProgramBoundary() {
        val channel = LiveChannel(42, "News")
        val program = GuideProgram(100, 3700, "News", "", "2026-12-31:23-30")
        val now = program.start + 30 * 60
        val window = ReplayWindow.forTarget(program, 1_725_000, now)
        val clip = window.recording(program, now)
        assertEquals(listOf("7", "2026-12-31:23-58", "42.ts"), provider.replayUrl(channel, clip).pathSegments.takeLast(3))
        assertEquals(45_000, window.local(1_725_000))
        assertEquals(program.end, window.recording(program, program.end - 30).end)
        assertEquals(now + 300, ReplayWindow().recording(program, now).end)
        assertEquals(program.end, ReplayWindow().recording(program, program.end + 1).end)
    }

    @Test fun preloadRequiresAnEligibleUnchangedArchiveAtTheNaturalBoundary() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-14:06-00", hasArchive = true)
        val next = ReplayRequest(show)
        fun matches(request: ReplayRequest, now: Long = 200, days: Int = 3) =
            show.matchesPreload(request, openedAt = 190, now = now, days = days)
        assertTrue(matches(next))
        assertTrue(matches(next.copy(program = show.copy(title = "New listing"))))
        assertFalse(matches(next.copy(paused = true)))
        assertFalse(matches(next.step(1)))
        assertFalse(matches(next, days = 0))
        assertFalse(matches(next, now = 159))
        assertFalse(matches(next, now = show.end))
        assertFalse(matches(next.copy(program = show.copy(start = 99))))
        assertFalse(matches(next.copy(program = show.copy(end = 3701))))
        assertFalse(matches(next.copy(program = show.copy(archiveStart = "2026-12-14:07-00"))))
        assertTrue(show.matchesPreload(next, 3800, 3810, 3))
        assertFalse(show.matchesPreload(next.copy(program = show.copy(hasArchive = false)), 3800, 3810, 3))
    }

    @Test fun forwardSkipUsesTheOriginalProgramClockAfterAMinuteSeek() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-14:10-00")
        val window = ReplayWindow.forTarget(hour, 3_533_561, hour.end)
        val target = ReplayRequest(hour, window.position(64_330)).step(15_000L)
        assertEquals(3_559_330L, target.positionMs)
        assertNull(target.nextProgramOffsetMs(5_000_000))
        assertEquals(10_000L, target.copy(positionMs = 3_595_000).step(15_000L).nextProgramOffsetMs(5_000_000))
    }

    @Test fun growingReplayKeepsAPreviousMinuteAndMapsBufferedSeeksToTheProgram() {
        val program = GuideProgram(100, 3700, "News", "", "2026-12-13:05-30")
        val window = ReplayWindow.forTarget(program, 915_000, program.start + 930)
        assertEquals(840_000L, window.startMs)
        assertEquals(75_000L, window.local(915_000L))
        assertEquals(930_000L, window.duration(90_000L))
        assertTrue(window.contains(900_000, 915_000, 930_000, 120_000))
        assertFalse(window.contains(839_000, 915_000, 930_000, 120_000))
        assertFalse(window.contains(931_000, 915_000, 930_000, 120_000))
        assertFalse(window.contains(850_000, 915_000, 930_000, 30_000))
        assertEquals(0L, ReplayWindow.forTarget(program, 32_000, program.start + 47).startMs)
    }

    @Test fun retryBackoffStopsOnAStaleRecordingAndResetsAfterProgress() {
        val recovery = ReplayRecovery()
        val waits = List(5) { recovery.retryDelayMs(839_000) }
        assertEquals(listOf(250L, 500L, 1000L, 2000L, 4000L), waits)
        assertNull(recovery.retryDelayMs(839_100))
        assertEquals(250L, recovery.retryDelayMs(855_000))
    }

    @Test fun growingArchiveSeekDetectsAnUnexpectedJumpAfterBuffering() {
        val recovery = ReplayRecovery()
        val target = 3_085_000L // 51:25
        assertTrue(recovery.missedTarget(target, 3_138_000L, 1_000L))
        assertTrue(recovery.missedTarget(target, 0L, 1_000L))
        assertFalse(recovery.missedTarget(target, target + 1_100L, 1_000L))
        assertFalse(recovery.missedTarget(target, target, 1_000L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun naturalContinuationWaitsForAPausedViewerAndCarriesTheSkipRemainder() = runTest {
        val next = GuideProgram(100, 300, "News", "", "2026-12-14:06-00")
        val clock = { 145_000L + testScheduler.currentTime }
        assertNull(next.awaitContinuation(0, clock) { true })
        assertEquals(0L, testScheduler.currentTime)
        assertEquals(ReplayRequest(next, 15_000, paused = true), next.awaitContinuation(15_000, clock) { false })
        assertEquals(15_000L, testScheduler.currentTime)
        assertEquals(ReplayRequest(next), next.awaitContinuation(0, clock) { true })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun cancellingAPausedTransitionNeverOpensTheNextRecording() = runTest {
        val next = GuideProgram(100, 300, "News", "", "2026-12-14:06-00")
        var opened = false
        val pending = launch {
            next.awaitContinuation(0, { 145_000L + testScheduler.currentTime }) { false }
            opened = true
        }
        delay(1_000)
        pending.cancelAndJoin()
        delay(14_001)
        assertFalse(opened)
    }
}
