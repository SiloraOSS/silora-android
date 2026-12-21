package org.siloserver.silo.tv.ui.screens.livetv

import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.EpgRow
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.XmlGuideRow
import org.siloserver.silo.common.livetv.overlapsGuide
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LIVE_REWIND_STEP_MS
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.RewindHistoryMinutes
import org.siloserver.silo.common.livetv.ScheduleEntry
import org.siloserver.silo.common.livetv.progressAt
import org.siloserver.silo.common.livetv.seekLimit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.siloserver.silo.common.livetv.epgMatches
import org.siloserver.silo.common.livetv.epgSearchName

class GuidePositionTest {
    private val onePm = ZonedDateTime.of(2026, 12, 17, 13, 0, 0, 0, ZoneId.systemDefault()).toEpochSecond()
    private val unlisted = GuideListings(emptyList(), ScheduleEntry(emptyList(), onePm))

    @Test fun hourUsesPlayheadAndLimitsSelectionToRetainedVideoThroughBufferedLive() {
        val at = onePm + 47 * 60
        val hour = checkNotNull(unlisted.timeshiftHour(at, emptyList()) {
            ProgramSeekRange(it, at * 1000 + 8000, (at - 120) * 1000, 7, adaptiveDelayMs = 8000)
        })
        assertEquals(onePm, hour.program.start)
        assertEquals(onePm + 3600, hour.program.end)
        assertEquals(45 * 60_000L, hour.first)
        assertEquals(47 * 60_000L, hour.last)
        assertNull(hour.source(hour.first - 1))
        assertEquals(ProgramSeekSource.Local, hour.source(hour.first))
        assertEquals(ProgramSeekSource.Live, hour.source(hour.last))
        assertNull(hour.source(hour.last + 1))
        assertNull(hour.adjacentHour(false))
        assertNull(hour.adjacentHour(true))
    }

    @Test fun twoHoursOfHistoryCanSpanThreeBlocksIncludingAPartialOldestHour() {
        val live = (onePm + 47 * 60) * 1000
        val oldest = live - 120 * 60_000L
        val current = checkNotNull(unlisted.timeshiftHour(live / 1000, emptyList()) {
            ProgramSeekRange(it, live, oldest, archiveDays = 7)
        })
        val noon = checkNotNull(current.adjacentHour(false))
        assertEquals(onePm - 3600, noon.program.start)
        assertEquals(0L, noon.first)
        val eleven = checkNotNull(noon.adjacentHour(false))
        assertEquals(47 * 60_000L, eleven.first)
        assertEquals(120 * 60_000L, eleven.behindLiveMs(eleven.first))
        assertNull(eleven.adjacentHour(false))
        assertEquals(noon, eleven.adjacentHour(true))
        assertEquals(current, noon.adjacentHour(true))
        assertNull(current.adjacentHour(true))
        assertNull(noon.copy(oldestLocalMs = noon.program.start * 1000).adjacentHour(false))
        assertNull(noon.copy(latestLocalMs = onePm * 1000 - 1).adjacentHour(true))
    }

    @Test fun missingHistoryLoadingAndGapsInRealSchedulesNeverEnableHourBlocks() {
        fun range(span: GuideProgram) = ProgramSeekRange(span, onePm * 1000, (onePm - 90) * 1000, 3)
        val future = listOf(GuideProgram(onePm + 600, onePm + 900, "Later", ""))
        assertNull(unlisted.copy(api = null).timeshiftHour(onePm, emptyList(), ::range))
        assertNull(unlisted.copy(programs = future).timeshiftHour(onePm, emptyList(), ::range))
        assertNull(unlisted.timeshiftHour(onePm, future, ::range))
        assertNull(unlisted.timeshiftHour(onePm, emptyList()) { range(it).copy(oldestLocalMs = null) })
        assertNull(unlisted.timeshiftHour(onePm, emptyList()) { range(it).copy(oldestLocalMs = onePm * 1000) })
    }

    @Test fun hourlyMarkerStaysInTheOriginalHourThroughRolloverAndDetails() {
        val at = onePm - 5
        val hour = checkNotNull(unlisted.timeshiftHour(at, emptyList()) {
            ProgramSeekRange(it, (onePm + 5) * 1000, (at - 120) * 1000, 0, adaptiveDelayMs = 10_000)
        })
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        banner.beginLiveSeek(hour, 0, hourly = true)
        banner.moveMarker(-1, 0, hour.last, hour)
        banner.up(0, 0)
        banner.down(null)
        assertNull(banner.seekProgram)
        assertEquals(onePm, banner.seekSpan?.end)
        assertEquals(3585_000L, banner.liveMarker(hour.copy(nowMs = hour.nowMs + 15_000)))
        banner.back()
        assertNull(banner.seekSpan)
        assertEquals(LiveBanner.Controls, banner.panel)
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

    @Test fun seekbarFollowsBufferedLiveUntilRewound() {
        val show = GuideProgram(100, 3700, "News", "", "2026-12-16:16-00")
        val range = ProgramSeekRange(show, nowMs = 300_000, oldestLocalMs = 270_000, archiveDays = 3,
            adaptiveDelayMs = 10_000)
        val banner = LiveBannerState()
        banner.beginLiveSeek(range, behindMs = 0)
        assertEquals(192_000L, banner.liveMarker(range.copy(nowMs = 303_000, adaptiveDelayMs = 11_000)))
        banner.beginLiveSeek(range, behindMs = 15_000)
        assertEquals(175_000L, banner.liveMarker(range))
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

    @Test fun inProgressSeekMarkerStopsAtRecordedTime() {
        val hour = GuideProgram(100, 3700, "News", "")
        val now = hour.start + 900
        val target = 839_000L
        val limit = hour.seekLimit(900_000, now)
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        banner.up(target, limit)
        assertEquals(target, banner.seekTarget)
        banner.moveMarker(-1, 0, limit = 0L)
        assertEquals(target, banner.seekTarget)
        repeat(8) { banner.moveMarker(1, 0, limit) }
        assertEquals(limit, banner.seekTarget)
    }

    @Test fun halfwayThroughAnHourEveryStorageSizeCanReachTheStart() {
        val live = 121 * 60_000L
        val show = GuideProgram(91 * 60L, 151 * 60L, "News", "", "2026-12-16:16-00")
        for (minutes in RewindHistoryMinutes) {
            val range = ProgramSeekRange(show, live, live - minutes * 60_000L, 3, live)
            val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
            banner.beginLiveSeek(range, 0L)
            assertEquals(.5f, show.progressAt(banner.liveMarker(range)))
            repeat(30) { banner.moveMarker(-1, 15, range.last, range) }
            assertEquals(0L, banner.liveMarker(range))
        }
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

    @Test fun aLeftPressCanReachTheAdjacentTitleBeyondTheCurrentWindowBeforeDetailsLoad() {
        val left = guideTick(86_400)
        val now = left + 17 * 60
        val before = GuideProgram(left - GUIDE_TICK, left, "Previous", "")
        val ended = GuideProgram(left, left + 12 * 60, "Ended", "")
        val live = GuideProgram(ended.end, left + 3600, "Current", "")
        val provider = EpgSource.PROVIDER.id
        val row = XmlGuideRow(listOf(live), recent = listOf(before, ended))
        val listings = EpgRow(listOf(provider), mapOf(provider to row)).listings(emptyList(), forGrid = true)
        val atNow = GuidePosition(now)
        val previous = atNow.unpin(listings, now)
        assertEquals(ended.start, previous.time)
        assertFalse(before.overlapsGuide(previous.window))
        val earlier = previous.step(listings, -1, now)
        assertEquals(before.start, earlier.time)
        assertTrue(before.overlapsGuide(earlier.window))
        assertEquals(atNow, earlier.pinned(now))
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
