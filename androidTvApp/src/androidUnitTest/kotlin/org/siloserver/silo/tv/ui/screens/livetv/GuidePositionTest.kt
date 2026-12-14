package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class GuidePositionTest {
    @Test fun recordingSeekIsBoundedByMediaAndAvailableAirtime() {
        val show = GuideProgram(100, 700, "Match", "")
        assertEquals(0L, show.seekLimit(-1, 200))
        assertEquals(0L, show.seekLimit(200_000, 100))
        assertEquals(99_999L, show.seekLimit(200_000, 200))
        assertEquals(199_999L, show.seekLimit(200_000, 700))
        assertEquals(599_999L, show.seekLimit(800_000, 900))
    }

    @Test fun verticalMovesPreserveTheInstantInsideALongProgram() {
        val channels = (1L..7).map { LiveChannel(it, "Channel $it") }
        val movie = GuideProgram(100, 500, "Movie", "")
        val nextChannel = listOf(GuideProgram(100, 300, "First", ""), GuideProgram(300, 500, "Second", ""))
        val cursor = GuidePosition(time = 320, channelKey = channels.first().key)
        val moved = cursor.row(6, channels, visible = 3)
        assertEquals(4, moved.topRow)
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
        val moved = past.row(1, listOf(LiveChannel(1, "One"), LiveChannel(2, "Two")), 2)
        assertEquals(past.time, moved.time)
        val current = moved.step(programs, 1, now)
        val future = current.step(programs, 1, now)
        assertEquals(true, future.freeScroll)
        assertEquals(moved, future.step(programs, -1, now).step(programs, -1, now))
        val pinned = future.pinned(now + 60)
        assertEquals(GuidePosition(now + 60, channelKey = ChannelKey("", 2)), pinned)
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
