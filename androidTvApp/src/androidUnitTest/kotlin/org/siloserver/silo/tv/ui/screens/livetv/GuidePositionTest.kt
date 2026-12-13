package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals

class GuidePositionTest {
    @Test fun verticalMovesPreserveTheInstantInsideALongProgram() {
        val channels = (1L..7).map { LiveChannel(it, "Channel $it") }
        val movie = GuideProgram(100, 500, "Movie", "")
        val nextChannel = listOf(GuideProgram(100, 300, "First", ""), GuideProgram(300, 500, "Second", ""))
        val cursor = GuidePosition(time = 320, channelId = channels.first().id)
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
}
