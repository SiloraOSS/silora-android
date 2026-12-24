package org.siloserver.silo.common.livetv

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class GuideProgramTest {
    @Test fun onlyAFocusedJustEndedRecordingCanExpireAnOtherwiseFreshSchedule() {
        val show = GuideProgram(100, 3700, "News", "", archiveStart = "panel")
        val cached = ScheduleEntry(listOf(show), refreshed = 3690)
        assertTrue(cached.fresh(3699, show.start))
        assertEquals(show.end, cached.refreshAt(3699, show.start))
        assertTrue(cached.fresh(3700))
        assertTrue(cached.fresh(3700, show.end))
        assertFalse(cached.fresh(3700, show.start))
        val checked = cached.copy(refreshed = 3705)
        assertTrue(checked.fresh(3764, show.start))
        assertFalse(checked.fresh(3765, show.start))
        assertTrue(checked.fresh(show.end + REFRESH_SECONDS, show.start))
        assertTrue(checked.copy(failed = true).fresh(3764, show.start))
        assertFalse(checked.copy(failed = true).fresh(3765, show.start))
        val ready = checked.copy(programs = listOf(show.copy(hasArchive = true)))
        assertTrue(ready.fresh(3765, show.start))
        assertFalse(ready.fresh(3705 + REFRESH_SECONDS, show.start))
        assertFalse(ready.copy(partial = true).fresh(3705, show.start))
        assertFalse(show.canReplay(3, 3765))
        assertTrue(show.canRequestArchive(3, 3765))
        assertFalse(show.canOpenArchive(3, 3765))
        assertFalse(show.canRequestArchive(0, 3765))
        assertFalse(show.copy(archiveStart = null).canRequestArchive(3, 3765))
        assertFalse(show.canRequestArchive(1, show.start + 86_401))
        assertFalse(show.canRequestArchive(3, show.start + 59))
    }

    @Test fun persistedGenreIdsStayStableAndUnknownIdsStayUntagged() {
        val stored = listOf(GuideGenre.Children, GuideGenre.Documentary, GuideGenre.Movies, GuideGenre.Sports,
            GuideGenre.News, GuideGenre.Music, GuideGenre.Entertainment)
        assertEquals((1..7).toList(), stored.map { it.id })
        assertEquals(stored, (1..7).map { GuideGenre.fromId(it) })
        assertNull(GuideGenre.fromId(0))
        assertNull(GuideGenre.fromId(255))
    }

    @Test fun specificProgramTagsWinInEitherOrderAndUnknownTagsRemainNeutral() {
        assertNull(GuideGenre.parse("Unclassified"))
        assertEquals(GuideGenre.Entertainment, GuideGenre.parse("Game Show"))
        assertEquals(GuideGenre.Sports, GuideGenre.parse("Series | Sports"))
        assertEquals(GuideGenre.Sports, GuideGenre.Sports.including(GuideGenre.Entertainment))
        assertEquals(GuideGenre.Sports, GuideGenre.Entertainment.including(GuideGenre.Sports))
    }

    @Test fun replayRequiresAPanelTimeAndExpiresAfterTheRetentionBoundary() {
        val airing = GuideProgram(100, 200, "Weather", "", archiveStart = "panel")
        assertFalse(airing.canReplay(1, 100))
        assertTrue(airing.canReplay(1, 101))
        assertFalse(airing.canReplay(1, 200))
        val archived = airing.copy(hasArchive = true)
        assertFalse(archived.copy(archiveStart = null).canReplay(1, 200))
        assertTrue(archived.canReplay(1, 86_500))
        assertFalse(archived.canReplay(1, 86_501))
    }

    @Test fun timeshiftRewindClearsTheProviderGuardWithoutAddingASecondFullDelay() {
        assertEquals(75_000L, archiveRewindStep(30_000, fromTimeshift = false))
        assertEquals(45_000L, archiveRewindStep(30_000, fromTimeshift = true))
        assertEquals(15_001L, archiveRewindStep(59_999, fromTimeshift = true))
        assertEquals(15_000L, archiveRewindStep(60_000, fromTimeshift = true))
    }

    @Test fun liveRewindRespectsPauseAndOnlyUsesEligibleAdjacentArchives() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-14:06-00")
        val previous = GuideProgram(0, 100, "Weather", "", "2026-12-14:05-58", true)
        val shows = listOf(previous, show)
        assertNull(show.rewindLive(shows, 0, 150_000, 0, paused = false))
        assertNull(show.rewindLive(listOf(show), 3, 150_000, 0, paused = false))
        assertNull(show.rewindLive(listOf(previous.copy(hasArchive = false), show), 3, 150_000, 0, false))
        assertEquals(ReplayRequest(previous, 75_000), show.rewindLive(shows, 3, 150_000, 0, false))
        assertEquals(ReplayRequest(show, 365_000, paused = true), show.rewindLive(shows, 3, 600_000, 120_000, true))
        assertFalse(show.canOpenArchive(3, 159))
        assertTrue(show.canOpenArchive(3, 160))
    }

    @Test fun onlyPlayingGrowingReplayCanRunIntoLiveAtSixtySeconds() {
        val show = GuideProgram(100, 3700, "News", "")
        val replay = ReplayRequest(show, 825_000)
        assertFalse(show.nearLive(1_000_000, replay.positionMs))
        assertTrue(show.nearLive(1_000_000, replay.step(15_000L).positionMs))
        assertTrue(replay.ranIntoLive(1_000_000, 840_000, playing = true))
        assertFalse(replay.ranIntoLive(1_000_001, 840_000, playing = true))
        assertFalse(replay.ranIntoLive(1_000_000, 845_000, playing = false))
        assertFalse(replay.ranIntoLive(3_700_000, 3_600_000, playing = true))
        assertFalse(replay.ranIntoLive(130_000, 0, playing = true))
    }

    @Test fun catchUpContinuesInOrderThroughTheCurrentlyAiringProgram() {
        val first = GuideProgram(100, 200, "News", "", "2026-12-12:20-00", true)
        val second = GuideProgram(200, 300, "Interview", "", "2026-12-12:20-30", true)
        val current = GuideProgram(300, 400, "Match", "", "2026-12-12:21-00")
        val programs = listOf(first, second, current)
        // The selected XMLTV cell can end slightly before the provider's listing.
        assertEquals(second, first.copy(end = 195).nextReplay(programs, 3, 350))
        assertEquals(current, second.nextReplay(programs, 3, 350))
        assertNull(current.nextReplay(programs, 3, 350))
        assertNull(second.nextReplay(programs, 3, 300))
        assertEquals(ReplayRequest(second), second.continueAt(0, 350, paused = false))
        assertEquals(ReplayRequest(second, positionMs = 8_000, paused = true),
            second.continueAt(8_000, 350, paused = true))
        assertEquals(4_999, current.continueAt(12_000, 305, paused = false).positionMs)
    }

    @Test fun catchUpNeverSkipsMissingUnavailableOrExpiredPrograms() {
        val current = GuideProgram(100, 200, "News", "")
        val next = GuideProgram(200, 300, "Interview", "", "2026-12-12:20-30", true)
        val later = GuideProgram(300, 400, "Match", "", "2026-12-12:21-00", true)
        assertNull(current.nextReplay(listOf(later), 3, 450))
        assertNull(current.nextReplay(listOf(next.copy(hasArchive = false), later), 3, 450))
        assertNull(current.nextReplay(listOf(next.copy(archiveStart = null)), 3, 450))
        assertNull(current.nextReplay(listOf(next), 1, 90_000))
        assertNull(current.nextReplay(listOf(next), 0, 450))
        assertEquals(next, current.copy(end = 199).nextReplay(listOf(next), 3, 450))
    }

    @Test fun pausedSkipsCrossOnlyTheScheduledBoundaryAndCarryJustTheRemainder() {
        val show = GuideProgram(100, 160, "First", "")
        val inside = ReplayRequest(show, 35_552, paused = true).step(15_000L)
        assertNull(inside.nextProgramOffsetMs(300_000))
        assertEquals(50_552L, inside.positionMs)
        assertTrue(inside.paused)
        assertEquals(5_552L, inside.step(15_000L).nextProgramOffsetMs(300_000))
        val exact = ReplayRequest(show, 45_000).step(15_000L)
        assertEquals(0L, exact.nextProgramOffsetMs(300_000))
        assertNull(exact.nextProgramOffsetMs(159_999))
    }

    @Test fun partialRecordingCanEndBeforeTheProgramEvenAfterTheBroadcastFinishes() {
        val replay = ReplayRequest(GuideProgram(100, 700, "Match", ""))
        assertTrue(replay.endedEarly(openedAt = 200, now = 300, playedMs = 100_000))
        assertTrue(replay.endedEarly(openedAt = 450, now = 800, playedMs = 350_000))
        assertFalse(replay.endedEarly(openedAt = 450, now = 900, playedMs = 598_000))
        assertFalse(replay.endedEarly(openedAt = 800, now = 1400, playedMs = 600_000))
    }

    @Test fun aFailedReadOnlyCountsAsCompletionAtTheEndOfAnAiredProgram() {
        val replay = ReplayRequest(GuideProgram(100, 1900, "Interview", ""))
        assertFalse(replay.reachedEnd(now = 1800, playedMs = 1_800_000))
        assertFalse(replay.reachedEnd(now = 2000, playedMs = 0))
        assertFalse(replay.reachedEnd(now = 2000, playedMs = 900_000))
        assertTrue(replay.reachedEnd(now = 2000, playedMs = 1_799_950))
        assertTrue(replay.reachedEnd(now = 2000, playedMs = 1_800_000))
    }

    @Test fun programButtonsOnlyConsiderTheImmediateContiguousNeighbor() {
        val previous = GuideProgram(100, 199, "Weather", "")
        val current = GuideProgram(200, 300, "News", "")
        val next = GuideProgram(300, 400, "Game", "")
        val programs = listOf(previous, current, next)
        assertEquals(previous, current.adjacent(programs, forward = false))
        assertEquals(next, current.adjacent(programs, forward = true))
        assertNull(previous.adjacent(programs, forward = false))
        assertNull(next.adjacent(programs, forward = true))
        val gapped = listOf(previous.copy(end = 198), current, next.copy(start = 302))
        assertNull(current.adjacent(gapped, forward = false))
        assertNull(current.adjacent(gapped, forward = true))
    }
}
