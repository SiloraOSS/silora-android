package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl

class SportsRaceSessionTest {
    private val day = LocalDate.parse("2027-02-21")
    private val daytona = SportsEvent("d", "NASCAR_CUP", 0, "Daytona 500", race = RaceSession("$day", "2027"))

    @Test fun daytonaHasNoInventedSaturdayStartOrScore() {
        val pacific = ZoneId.of("America/Los_Angeles")
        assertTrue(daytona.validRace(day))
        assertEquals(day, daytona.raceDay(pacific))
        assertFalse(daytona.copy(status = SportsStatus.LIVE).validRace(day))
        assertFalse(daytona.copy(homeScore = 0).validRace(day))
        assertFalse(daytona.copy(clock = "P1").validRace(day))
        assertFalse(daytona.validRace(day.plusDays(1)))
        val actualMidnight = daytona.copy(start = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond())
        assertTrue(actualMidnight.validRace(day))
        assertEquals(day.minusDays(1), actualMidnight.raceDay(pacific))
        assertEquals(day, daytona.copy(start = Instant.parse("2027-02-21T19:00:00Z").epochSecond).raceDay(pacific))
    }

    @Test fun aSelectedDaytonaFollowsItsIdWhenTheTimeArrives() {
        val zone = ZoneId.of("America/Los_Angeles")
        val confirmed = daytona.copy(start = day.atStartOfDay(ZoneOffset.UTC).toEpochSecond())
        assertEquals(day.minusDays(1), daytona.confirmedDay(listOf(confirmed), day.minusDays(2), zone))
        assertEquals(null, daytona.confirmedDay(listOf(confirmed), day, zone))
        assertEquals(null, daytona.confirmedDay(listOf(confirmed.copy(id = "other")), day.minusDays(2), zone))
    }

    @Test fun calendarRequestsDateOnlyPageEvenAcrossExtremeOffsets() = runBlocking {
        for (zone in listOf(ZoneOffset.ofHours(14), ZoneOffset.ofHours(-12), ZoneId.of("America/Los_Angeles"))) {
            val from = day.atStartOfDay(zone).toEpochSecond()
            val calendar = SportsCalendar("https://example.invalid/".toHttpUrl()) { _, page ->
                SportsMetadata(if (page == day) listOf(daytona) else emptyList(), from)
            }
            assertEquals(daytona, calendar.read(from, from + 86400, from).events.single())
        }
    }

    @Test fun sessionNumbersAndNamedSessionsSurviveTheSplit() {
        val cases = mapOf(
            "Chinese Grand Prix Sprint Qualifying" to "sprint qualifying",
            "Chinese Grand Prix Sprint" to "sprint",
            "Chinese Grand Prix Qualifying" to "qualifying",
            "Chinese Grand Prix" to "race",
            "Bahrain Testing 1 Day 2" to "test 1 day 2",
            "Indianapolis 500 Fast Friday" to "fast friday",
            "Indianapolis 500 Qualifying 3" to "qualifying 3",
            "Spain Free Practice 1" to "free practice 1",
            "Spain Practice" to "practice",
            "Spain Free Practice 2" to "free practice 2",
            "Spain Sprint Race" to "sprint",
            "NASCAR All-Star Race" to "race",
            "Xfinity 500" to "race",
        )
        for ((title, expected) in cases) assertEquals(expected, parseRaceTitle(title).session, title)
        assertEquals("Indianapolis 500", parseRaceTitle("Indianapolis 500 Fast Friday").meeting)
        assertEquals("NASCAR All-Star Race", parseRaceTitle("NASCAR All-Star Race").meeting)
    }
}
