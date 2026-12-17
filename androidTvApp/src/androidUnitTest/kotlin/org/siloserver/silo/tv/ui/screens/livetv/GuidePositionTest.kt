package org.siloserver.silo.tv.ui.screens.livetv

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.tv.data.preferences.LiveForwardSkip
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuidePositionTest {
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

    @Test fun rapidRewindAnchorsToBroadcastTimeAndOpensOnlyTheFinalRequest() = runTest {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-14:06-00")
        val now = 1_000_000L
        val skips = ReplaySkips(this)
        val opens = mutableListOf<ReplayRequest>()
        val first = checkNotNull(show.rewindLive(listOf(show), 3, now, 0, paused = false))
        assertEquals(825_000L, first.positionMs)
        skips.submit(first, false) { opens += it }
        repeat(3) {
            delay(180)
            skips.submit(checkNotNull(skips.pending).step(-LIVE_REWIND_STEP_MS), false) { opens += it }
        }
        delay(349)
        assertTrue(opens.isEmpty())
        delay(2)
        assertEquals(listOf(first.copy(positionMs = 780_000)), opens)
        assertNull(skips.pending)
        skips.submit(first, false) { opens += it }
        skips.submit(first.step(-LIVE_REWIND_STEP_MS), true) { opens += it }
        assertEquals(810_000L, opens.last().positionMs)
        skips.submit(first, false) { opens += it }
        skips.cancel()
        delay(400)
        assertEquals(2, opens.size)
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

    @Test fun assignedListingsOnlyUseArchiveFlagsAndLocalTimesFromTheTunedChannel() {
        val source = GuideProgram(100, 200, "Game", "", "donor", true)
        val next = source.copy(start = 200, end = 300, title = "Highlights")
        val target = source.copy(title = "Wrong title", archiveStart = "target", hasArchive = false,
            genre = GuideGenre.Movies)
        val result = withChannelArchive(listOf(source, next), listOf(target))
        assertEquals(source.copy(archiveStart = "target", hasArchive = false), result.first())
        assertEquals(next.copy(archiveStart = null, hasArchive = false), result.last())
        assertEquals(false, result.last().canReplay(7, 250))
    }

    @Test fun assignmentFindsFeedVariantsAcrossTheFullLineupByNameOrEpgId() {
        val target = LiveChannel(1, "US | ESPN (4K/UHD)")
        val source = LiveChannel(2, "US ESPN 1080p")
        val alternate = LiveChannel(3, "ESPN2")
        val channels = listOf(target, alternate) + (4L..10_005L).map { LiveChannel(it, "Other") } + source
        val query = epgSearchName(target.name)
        assertEquals("ESPN", query)
        val ids = mapOf(source.id to "Sports.One")
        assertEquals(listOf(source, alternate), epgMatches(target.id, query, channels, ids))
        assertEquals(listOf(source), epgMatches(target.id, "sports.one", channels, ids))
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

    @Test fun configuredForwardSkipsCarryTheRemainderAcrossTheProgramBoundary() {
        val show = GuideProgram(100, 160, "First", "")
        val paused = ReplayRequest(show, 50_000L, paused = true)
        val expectedOffsets = listOf(5_000L, 20_000L, 50_000L)
        for ((option, expected) in LiveForwardSkip.entries.zip(expectedOffsets)) {
            val target = paused.step(option.durationMs)
            assertEquals(expected, target.nextProgramOffsetMs(300_000))
            assertTrue(target.paused)
        }
    }

    @Test fun forwardSkipUsesTheOriginalProgramClockAfterAMinuteSeek() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-14:10-00")
        val window = ReplayWindow.forTarget(hour, 3_533_561, hour.end)
        val target = ReplayRequest(hour, window.position(64_330)).step(15_000L)
        assertEquals(3_559_330L, target.positionMs)
        assertNull(target.nextProgramOffsetMs(5_000_000))
        assertEquals(10_000L, target.copy(positionMs = 3_595_000).step(15_000L).nextProgramOffsetMs(5_000_000))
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

    @Test fun recordingSeekIsBoundedByMediaAndAvailableAirtime() {
        val show = GuideProgram(100, 700, "Match", "")
        assertEquals(0L, show.seekLimit(-1, 200))
        assertEquals(0L, show.seekLimit(200_000, 100))
        assertEquals(99_999L, show.seekLimit(200_000, 200))
        assertEquals(199_999L, show.seekLimit(200_000, 700))
        assertEquals(599_999L, show.seekLimit(800_000, 900))
    }

    @Test fun liveSeekUsesTheFullHourAndPrefersTheTenMinutesRetainedLocally() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val start = hour.start * 1000
        val range = ProgramSeekRange(hour, start + 1_800_000, start + 1_200_000, archiveDays = 3)
        assertTrue(range.canSeek)
        assertEquals(0L, range.first)
        assertEquals(.5f, hour.progressAt(range.last))
        assertEquals(ProgramSeekSource.Archive, range.source(0))
        assertEquals(ProgramSeekSource.Archive, range.source(1_199_999))
        assertEquals(ProgramSeekSource.Local, range.source(1_200_000))
        assertEquals(ProgramSeekSource.Local, range.source(1_799_999))
        assertEquals(ProgramSeekSource.Live, range.source(1_800_000))
        assertNull(range.source(1_800_001))
        assertNull(range.source(-1))
    }

    @Test fun seekbarFollowsBufferedLiveButProviderGuardUsesWallTime() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(show, nowMs = 300_000, oldestLocalMs = 270_000, archiveDays = 3,
            adaptiveDelayMs = 10_000)
        assertEquals(ProgramSeekSource.Archive, range.source(140_000))
        assertNull(range.source(140_001))
        assertEquals(ProgramSeekSource.Local, range.source(175_000))
        assertEquals(ProgramSeekSource.Live, range.source(190_000))
        assertNull(range.source(190_001))
        val banner = LiveBannerState()
        banner.beginLiveSeek(range, behindMs = 0)
        assertEquals(192_000L, banner.liveMarker(range.copy(nowMs = 303_000, adaptiveDelayMs = 11_000)))
        banner.beginLiveSeek(range, behindMs = 15_000)
        assertEquals(175_000L, banner.liveMarker(range))
        val boundary = range.copy(nowMs = 3_705_000)
        assertTrue(boundary.airing)
        assertEquals(ProgramSeekSource.Live, boundary.source(3_595_000))
    }

    @Test fun withoutCatchUpTheMarkerStopsAtTheOldestRetainedPoint() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(hour, nowMs = 1_900_000, oldestLocalMs = 1_300_000, archiveDays = 0)
        assertTrue(range.canSeek)
        assertEquals(1_200_000L, range.first)
        assertEquals(1_800_000L, range.last)
        assertEquals(range.first, range.constrain(0, forward = false))
        assertNull(range.source(range.first - 1))
        assertEquals(ProgramSeekSource.Local, range.source(range.first))
        assertFalse(range.copy(oldestLocalMs = null).canSeek)
        val unmatched = range.copy(program = hour.copy(archiveStart = null), archiveDays = 3)
        assertNull(unmatched.source(0))
        assertEquals(ProgramSeekSource.Local, unmatched.source(range.first))
    }

    @Test fun shortLocalHistoryDoesNotBypassTheArchiveGuard() {
        val hour = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(hour, nowMs = 300_000, oldestLocalMs = 280_000, archiveDays = 3)
        assertEquals(ProgramSeekSource.Archive, range.source(140_000))
        assertNull(range.source(140_001))
        assertNull(range.source(179_999))
        assertEquals(140_000L, range.constrain(160_000, forward = false))
        assertEquals(180_000L, range.constrain(160_000, forward = true))
        assertEquals(range.last, range.copy(oldestLocalMs = null).constrain(160_000, forward = true))
        assertEquals(ProgramSeekSource.Local, range.source(180_000))
        assertNull(range.copy(oldestLocalMs = 281_000).source(180_000))
    }

    @Test fun retainedHistoryAcrossShowsStopsAtBothProgramBoundaries() {
        val show = GuideProgram(100, 200, "Weather", "")
        val range = ProgramSeekRange(show, nowMs = 250_000, oldestLocalMs = 50_000, archiveDays = 0)
        assertEquals(0L, range.first)
        assertEquals(99_999L, range.last)
        assertEquals(ProgramSeekSource.Local, range.source(0))
        assertEquals(ProgramSeekSource.Local, range.source(range.last))
        assertNull(range.source(100_000))
    }

    @Test fun liveSeekKeepsItsProgramThroughDetailsThenCancelsWithoutLosingFocus() {
        val show = GuideProgram(100, 3700, "News", "")
        val range = ProgramSeekRange(show, 1_900_000, 1_300_000, archiveDays = 0)
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        banner.beginLiveSeek(range, behindMs = 0)
        assertEquals(LiveBanner.Seek, banner.panel)
        assertEquals(1_805_000L, banner.liveMarker(range.copy(nowMs = 1_905_000)))
        banner.moveMarker(-1, 15, range.last, range)
        banner.up(0, 0)
        assertEquals(LiveBanner.Details, banner.panel)
        banner.down(null)
        assertEquals(LiveBanner.Seek, banner.panel)
        assertEquals(show, banner.seekProgram)
        assertEquals(1_740_000L, banner.liveMarker(range))
        banner.back()
        assertEquals(LiveBanner.Controls, banner.panel)
        assertEquals(LiveControl.PlayPause, banner.control)
        assertNull(banner.seekTarget)
        assertNull(banner.seekProgram)
        banner.beginLiveSeek(range.copy(oldestLocalMs = null), 0)
        assertEquals(LiveBanner.Details, banner.panel)
    }

    @Test fun pausedLiveCannotSeekPastTheLastIndexedPacketWithoutAnArchive() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(show, 1_900_000, 1_300_000, archiveDays = 0, latestLocalMs = 1_600_000)
        assertNull(range.source(1_600_000))
        assertEquals(1_500_000L, range.constrain(1_600_000, forward = false))
        assertEquals(1_800_000L, range.constrain(1_600_000, forward = true))
        assertEquals(ProgramSeekSource.Archive, range.copy(archiveDays = 3).source(1_600_000))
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

    @Test fun inProgressSeekMarkerUsesTheWholeHourAndStopsAtRecordedTime() {
        val hour = GuideProgram(100, 3700, "News", "")
        val now = hour.start + 900
        val target = 839_000L
        val limit = hour.seekLimit(900_000, now)
        assertEquals(839f / 3600, hour.progressAt(target))
        assertEquals(899_999L, limit)
        // An open stream can grow past the duration reported when it was first opened.
        assertEquals(925_000L, hour.seekLimit(900_000, now + 90, positionMs = 925_000))
        assertEquals(limit, hour.seekLimit(900_000, now, positionMs = 925_000))
        assertEquals(900_000L, hour.recordedMs(3_600_000, now))
        assertEquals(870_000L, hour.recordedMs(870_000, now))
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        banner.up(target, limit)
        assertEquals(target, banner.seekTarget)
        banner.moveMarker(-1, 0, limit = 0L)
        assertEquals(target, banner.seekTarget)
        repeat(8) { banner.moveMarker(1, 0, limit) }
        assertEquals(limit, banner.seekTarget)
        assertTrue(hour.progressAt(limit) <= .25f)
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

    @Test fun replayHistoryReservesSpaceForForwardPlaybackAndCapsAtTwoMinutes() {
        val mib = 1024 * 1024
        assertEquals(0, replayHistoryMs(24 * mib))
        assertEquals(46_000, replayHistoryMs(96 * mib))
        assertEquals(120_000, replayHistoryMs(192 * mib))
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

    @Test fun guideKeepsFocusInTheThirdSlotUntilTheLastPageIsFull() {
        fun slots(count: Int, visible: Int) = (0 until count).map { it - firstGuideRow(it, count, visible) + 1 }
        assertEquals(listOf(1, 2, 3, 3, 3, 4, 5, 6, 7), slots(9, 7))
        assertEquals(listOf(1, 2, 3, 3, 3, 3, 4, 5), slots(8, 5))
        assertEquals(listOf(1, 2), slots(2, 7))
        assertEquals(listOf(1, 1, 1), slots(3, 1))
    }

    @Test fun verticalMovesPreserveTheInstantInsideALongProgram() {
        val channels = (1L..7).map { LiveChannel(it, "Channel $it") }
        val movie = GuideProgram(100, 500, "Movie", "")
        val nextChannel = listOf(GuideProgram(100, 300, "First", ""), GuideProgram(300, 500, "Second", ""))
        val cursor = GuidePosition(time = 320, channelKey = channels.first().key)
        val moved = cursor.row(6, channels)
        assertEquals(4, firstGuideRow(moved.indexIn(channels), channels.size, visible = 3))
        assertEquals(movie.title, movie.takeIf { cursor.time in it.start until it.end }?.title)
        assertEquals("Second", nextChannel.single { moved.time in it.start until it.end }.title)
        assertEquals(cursor.window, moved.window)
    }

    @Test fun leftFromAFutureListingFirstReturnsToAnUnlistedLiveSlot() {
        val future = listOf(GuideProgram(7500, 8000, "Future", ""))
        val start = GuidePosition(350, window = 0)
        val listing = start.step(future, 1, start.time)
        val live = listing.step(future, -1, start.time)
        assertEquals(start.time, live.time)
        assertEquals(true, live.followNow)
        assertEquals(live, live.step(future, -1, start.time))
    }

    @Test fun directionalStepsCrossGapsAndStopAtScheduleBounds() {
        val now = 350L
        val programs = listOf(GuideProgram(100, 250, "Past", ""), GuideProgram(270, 400, "Current", ""),
            GuideProgram(7500, 8000, "Future", ""))
        val start = GuidePosition(now, window = 0)
        val end = start.step(programs, 1, now)
        assertEquals(7500L, end.time)
        assertEquals(true, end.time in end.window until end.window + GUIDE_SPAN)
        assertEquals(end, end.step(programs, 1, now))
        assertEquals(start.time, end.step(programs, -1, now).time)
        assertEquals(start, start.step(programs, -1, now))
        assertEquals(7500L, start.at(700).step(programs, 1, now).time)
    }

    @Test fun unpinStaysUnlockedAcrossNowAndRowsUntilBack() {
        val now = 10_500L
        val programs = (1..4).map { GuideProgram(it * 3600L, (it + 1) * 3600L, "Program $it", "") }
        val initial = GuidePosition(now, channelKey = ChannelKey("", 1))
        val past = initial.unpin(programs, now)
        assertEquals(3600L, past.time)
        assertEquals(false, past.followNow)
        assertEquals(past, past.step(programs, -1, now))
        val moved = past.row(1, listOf(LiveChannel(1, "One"), LiveChannel(2, "Two")))
        assertEquals(past.time, moved.time)
        val current = moved.step(programs, 1, now)
        val future = current.step(programs, 1, now)
        assertEquals(true, future.freeScroll)
        assertEquals(moved, future.step(programs, -1, now).step(programs, -1, now))
        val pinned = future.pinned(now + 60)
        assertEquals(GuidePosition(now + 60, channelKey = ChannelKey("", 2), channelIndex = 1), pinned)
        assertEquals(pinned, pinned.step(programs, -1, now + 60))
    }

    @Test fun emptyRowCanUnpinAndReturnToTheLiveGap() {
        val now = 10_500L
        val history = GuidePosition(now).unpin(emptyList(), now)
        assertEquals(now - GUIDE_TICK, history.time)
        assertEquals(now, history.step(emptyList(), 1, now).time)
        assertEquals(true, history.step(emptyList(), 1, now).freeScroll)
    }
}
