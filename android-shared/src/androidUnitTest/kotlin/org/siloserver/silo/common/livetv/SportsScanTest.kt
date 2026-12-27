package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class SportsScanTest {
    private val rows = SportsSchedule(emptyList(), true)

    @Test fun displayWakesAtTheStartingSoonCutoffWithoutMovingTheScanDeadline() {
        val game = SportsEvent("game", "NFL", 100, "A vs B", status = SportsStatus.SCHEDULED)
        val schedule = rows.copy(listings = listOf(SportsListing(game, emptyList())))
        assertEquals(30L, schedule.secondsToNextDisplayTick(600, null))
        assertEquals(5L, schedule.secondsToNextDisplayTick(690, 695))
        assertEquals(10L, schedule.secondsToNextDisplayTick(690, 720))
        assertEquals(20L, schedule.secondsToNextDisplayTick(700, 720))
    }

    @Test fun scorePollsAndQuickReturnsDoNotRenewTheFourMinuteListingWindow() = runTest {
        val game = SportsEvent("game", "NFL", 100, "A vs B", status = SportsStatus.LIVE, period = "Q2")
        var events = listOf(game)
        var read: SportsRead? = null
        val starts = mutableListOf<Long>()
        val ticks = MutableStateFlow(0L)
        fun now() = currentTime / 1_000
        fun open() = backgroundScope.launch {
            observeSportsScans(ticks, { true }, { at ->
                starts += at
                val snapshot = SportsRead(emptyList(), events, 0, 86_400, at, elapsed = at)
                delay(27_000)
                snapshot
            }, { read = it }, ::now, reusable = { at ->
                read?.current(emptyList(), events, 0, 86_400, at, rows, elapsedNow = at) == true
            })
        }
        val initial = open()
        advanceTimeBy(60_000)
        initial.cancelAndJoin()
        val second = open()
        advanceTimeBy(60_000)
        events = listOf(game.copy(period = "HT", homeScore = 7, awayScore = 0))
        ticks.value = now()
        advanceTimeBy(119_000)
        second.cancelAndJoin()
        open()
        advanceTimeBy(1_000)
        assertEquals(listOf(0L), starts)
        ticks.value = now()
        advanceTimeBy(1_000)
        assertEquals(listOf(0L, 240L), starts)
    }

    @Test fun onlyCompleteUnchangedReadsBeforeTheNextBoundaryAreReusable() {
        val game = SportsEvent("1", "NFL", 10, "A vs B", status = SportsStatus.LIVE)
        val other = game.copy(id = "2", league = "NBA")
        val events = listOf(game, other)
        val read = SportsRead(emptyList(), events, 0, 86_400, 100, elapsed = 0)
        fun reusable(
            at: Long, schedule: SportsSchedule = rows, slate: List<SportsEvent> = events,
            from: Long = 0, elapsed: Long = at - 100,
        ) = read.current(emptyList(), slate, from, from + 86_400, at, schedule, elapsed)
        assertTrue(reusable(339, slate = listOf(other, game.copy(homeScore = 14))))
        assertFalse(reusable(340))
        assertFalse(reusable(101, rows.copy(complete = false)))
        assertFalse(reusable(101, slate = listOf(game)))
        assertFalse(reusable(101, slate = listOf(game.copy(status = SportsStatus.FINAL), other)))
        assertFalse(reusable(101, from = 86_400))
        assertFalse(reusable(99))
        assertFalse(reusable(170, elapsed = 10))
        val changing = rows.copy(nextChange = 125)
        assertTrue(reusable(124, changing))
        assertFalse(reusable(125, changing))
        val beforeHour = SportsRead(emptyList(), events, 0, 86_400, 3_580, elapsed = 0)
        assertEquals(3_600L, beforeHour.expiresAt(rows))
    }

    @Test fun theFourMinuteRefreshCanReuseCompetitorsForOneFeedButNotAcrossARealChange() {
        val game = SportsEvent("1", "NFL", 200, "A vs B", status = SportsStatus.LIVE)
        val events = listOf(game)
        val schedule = SportsSchedule(emptyList(), true, events, nextChange = 600)
        val read = SportsRead(emptyList(), events, 0, 86_400, 100, elapsed = 0)
        fun evidence(at: Long, rows: SportsSchedule = schedule, event: SportsEvent = game, elapsed: Long = at - 100) =
            read.tuneEvidence(emptyList(), listOf(event), 0, 86_400, at, rows, elapsed)
        assertFalse(read.current(emptyList(), events, 0, 86_400, 340, schedule, elapsedNow = 240))
        assertEquals(schedule, evidence(340, event = game.copy(homeScore = 17)))
        assertNull(evidence(340, schedule.copy(complete = false)))
        val early = schedule.copy(complete = false, evidence = emptyList(),
            playlistOffsets = mapOf("test" to java.time.ZoneOffset.ofHours(-5)))
        assertEquals(early, evidence(340, early))
        assertNull(evidence(600, early))
        assertFalse(read.current(emptyList(), events, 0, 86_400, 110, early, elapsedNow = 10))
        assertNull(evidence(340, event = game.copy(status = SportsStatus.FINAL)))
        assertNull(evidence(340, elapsed = 100))
        assertNull(evidence(600))
        assertNull(evidence(3_600, schedule.copy(nextChange = Long.MAX_VALUE)))
    }

    @Test fun aScheduleThatArrivesDuringASelectionCanChangeTheMatchButScoresAloneCannot() {
        val bout = SportsBout(SportsParticipant("A"), SportsParticipant("B"))
        val card = SportsEvent("card", "UFC", 123, "UFC 320", bouts = listOf(bout))
        val known = listOf(card)
        assertFalse(emptyList<SportsEvent>().sameSlate(known))
        assertFalse(known.sameSlate(listOf(card.copy(status = SportsStatus.CANCELED))))
        assertFalse(known.sameSlate(listOf(card.copy(bouts = listOf(bout.copy(start = 456))))))
        assertTrue(known.sameSlate(listOf(card.copy(result = "W", bouts = listOf(bout.copy(result = "W"))))))
        val game = SportsEvent("1", "NFL", 123, "A vs B", status = SportsStatus.LIVE, period = "Q2", clock = "0:12")
        assertTrue(listOf(game).sameSlate(listOf(game.copy(clock = "0:05"))))
        assertTrue(listOf(game).sameSlate(listOf(game.copy(period = "HT", clock = null))))
        assertFalse(listOf(game).sameSlate(listOf(game.copy(status = SportsStatus.FINAL))))
    }

    @Test fun slowReaderPublishesAcrossTheWallClockBoundaryAndObservesTheNextPoll() = runTest {
        val polls = MutableStateFlow(0L)
        val starts = mutableListOf<Long>()
        val published = mutableListOf<Long>()
        fun now() = 119L + currentTime / 1_000
        backgroundScope.launch {
            observeSportsScans(polls, { true }, { at ->
                starts += at
                delay(50_000)
                rows
            }, { published += now() }, ::now)
        }
        advanceTimeBy(4_000)
        // The poll at open failed, or returned the same slate.
        polls.value = 119
        advanceTimeBy(50_000)
        assertEquals(listOf(119L), starts)
        assertEquals(listOf(169L), published)
        advanceTimeBy(70_000)
        polls.value = now()
        advanceTimeBy(51_000)
        assertEquals(listOf(119L, 243L), starts)
        assertEquals(listOf(169L, 293L), published)
    }

    @Test fun pollsDuringAnOverlongScanCoalesceAndNeverStarvePublication() = runTest {
        val polls = MutableStateFlow(0L)
        val starts = mutableListOf<Long>()
        val published = mutableListOf<Long>()
        fun now() = currentTime / 1_000
        backgroundScope.launch {
            observeSportsScans(polls, { true }, { at ->
                starts += at
                delay(250_000)
                rows
            }, { published += now() }, ::now)
        }
        repeat(2) {
            advanceTimeBy(SPORTS_REFRESH_SECONDS * 1_000)
            polls.value = now()
        }
        advanceTimeBy(11_000)
        assertEquals(listOf(0L, 250L), starts)
        assertEquals(listOf(250L), published)
    }

    @Test fun readerReplacementAndChangedFixturesCannotPublishObsoleteRows() = runTest {
        val polls = MutableStateFlow(0L)
        val published = mutableListOf<Int>()
        var revision = 1
        fun observe(key: Int) = backgroundScope.launch {
            observeSportsScans(polls, { revision == key }, {
                delay(5_000)
                rows
            }, { published += key }, { currentTime / 1_000 })
        }
        val first = observe(1)
        advanceTimeBy(1_000)
        first.cancelAndJoin()
        revision = 2
        val second = observe(2)
        advanceTimeBy(1_000)
        revision = 3 // changed after the scan started but before recomposition
        advanceTimeBy(6_000)
        second.cancelAndJoin()
        observe(3)
        advanceTimeBy(6_000)
        assertEquals(listOf(3), published)
    }
}
