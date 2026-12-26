package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import android.text.format.DateFormat
import androidx.test.core.app.ApplicationProvider
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SportsMotorPresentationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val day = LocalDate.parse("2027-02-21")
    private val now = day.atTime(12, 0).atZone(ZoneId.systemDefault()).toEpochSecond()
    private val daytona = SportsEvent("cup", "NASCAR_CUP", 0L, "Daytona 500",
        race = RaceSession(day.toString(), "2027", "Daytona International Speedway", "1"))
    private fun view(
        filters: SportsFilters = SportsFilters(),
        settings: SportsPreferences = SportsPreferences(),
        stale: Boolean = false,
        hidden: Set<ChannelKey> = emptySet(),
    ) = SportsPresentation(context, now, day, mapOf("a" to "First", "b" to "Second"),
        filters, settings, stale = stale, hiddenChannels = hidden)

    private fun row(event: SportsEvent, vararg feeds: SportsFeed) = SportsRowText(SportsListing(event, feeds.toList()))

    @Test fun sixSeriesAppearOnceAndAliasesRespectTheSelectedDivision() {
        val sport = view().menus().single { it.filter == SportsFilter.SPORT }.options.single { it.label == "Motorsports" }
        val filters = SportsFilters(sport = sport.id)
        val series = view(filters).menus().single { it.filter == SportsFilter.LEAGUE }
        assertEquals("Series", series.title)
        assertEquals(listOf("All series", "NASCAR Cup Series", "NASCAR O’Reilly Auto Parts Series",
            "NASCAR Craftsman Truck Series", "Formula 1", "IndyCar Series", "MotoGP"), series.options.map { it.label })
        val rows = listOf(row(daytona),
            row(daytona.copy(id = "o", league = "NASCAR_OREILLY", title = "United Rentals 300")),
            row(daytona.copy(id = "t", league = "NASCAR_TRUCK", title = "Fresh From Florida 250")),
            row(SportsEvent("ae", "AEW", now, "AEW Dynamite")))
        fun results(query: String, series: String = "") =
            view(filters.copy(query = query, league = series)).cards(rows).map { it.id }.toSet()
        assertEquals(setOf("cup", "o", "t"), results("NASCAR"))
        assertEquals(setOf("cup"), results("Sprint Cup"))
        assertEquals(setOf("t"), results("Camping World Truck Series"))
        for (alias in listOf("Xfinity", "Busch Series", "O'Reilly", "O’Reilly", "OReilly", "O Reilly", "NOAPS")) {
            assertEquals(setOf("o"), results(alias), alias)
            assertTrue(results(alias, "NASCAR_CUP").isEmpty(), alias)
        }
        assertEquals(setOf("o"), results("Daytona", "NASCAR_OREILLY"))
        assertEquals(setOf("o"), results("NNS"))
        assertFalse(row(daytona.copy(title = "Pennsylvania 500")).matches("nns"))
        assertTrue(results("Dynamite").isEmpty())
        assertTrue(view(filters.copy(favoritesOnly = true)).cards(rows).isEmpty())
    }

    @Test fun sessionNamesLeadEachRowAndSearchUsesShortCodesAndCircuits() {
        val event = daytona.copy(league = "F1", start = now + 600,
            race = RaceSession(day.toString(), "2027", "Shanghai International Circuit"))
        val rows = listOf("Sprint Qualifying", "Sprint", "Qualifying", "Practice 1", "").mapIndexed { i, suffix ->
            row(event.copy(id = "$i", title = "Chinese Grand Prix $suffix".trim()))
        }
        val cards = view().cards(rows)
        assertEquals(listOf("Sprint qualifying", "Sprint", "Qualifying", "Practice 1", "Race")
            .map { "$it · Chinese Grand Prix" }, cards.map { it.title })
        assertTrue(cards.all { it.isMotorsport && it.upcoming && !it.favorite && it.participants.isEmpty() })
        for (query in listOf("F1", "Formula 1", "Chinese Grand Prix", "Shanghai")) {
            assertEquals(5, view(SportsFilters(query = query)).cards(rows).size, query)
        }
        assertEquals("3", view(SportsFilters(query = "FP1")).cards(rows).single().id)
        assertEquals("0", view(SportsFilters(query = "sprint qualifying")).cards(rows).single().id)
        assertFalse(row(event.copy(title = "Chinese Grand Prix Qualifying 10")).matches("q1"))
        fun title(code: String, raw: String) = view().card(row(event.copy(league = code, title = raw))).title
        assertEquals("Testing 1, day 2 · Bahrain", title("F1", "Bahrain Testing 1 Day 2"))
        assertEquals("Fast Friday · Indianapolis 500", title("INDYCAR", "Indianapolis 500 Fast Friday"))
        assertEquals("Qualifying 3 · Indianapolis 500", title("INDYCAR", "Indianapolis 500 Qualifying 3"))
        assertEquals("Free practice 2 · Spain", title("MOTOGP", "Spain Free Practice 2"))
        assertEquals("Sprint · Spain", title("MOTOGP", "Spain Sprint Race"))
        assertEquals("NASCAR All-Star Race", title("NASCAR_CUP", "NASCAR All-Star Race"))
    }

    @Test fun dateOnlyRowsFollowTimedSessionsAndCoverageNeverBecomesTheOfficialStart() {
        val feed = SportsFeed(LiveChannel(1, "01", playlist = "a", originalName = "NASCAR Cup 01"),
            SportsEvidence.GuideTitle, SportsTiming.GuideStart, coverageStart = now + 900)
        val second = feed.copy(channel = LiveChannel(1, "Motorsports", playlist = "b"), coverageStart = now + 1800)
        val session = row(daytona, feed, second)
        val finished = row(daytona.copy(id = "done", start = now - 7200, status = SportsStatus.FINAL))
        val soon = row(daytona.copy(id = "soon", start = now + 1200))
        val render = view(settings = SportsPreferences(channelsOnly = false))
        val rows = render.cards(listOf(session, finished, soon))
        assertEquals(listOf("soon", "done", "cup"), rows.map { it.id })
        assertTrue(rows.first().upcoming)
        val tbd = rows.last()
        assertEquals("Time TBD", tbd.time)
        assertEquals(tbd.time, tbd.status)
        assertFalse(tbd.live)
        assertFalse(tbd.upcoming)
        assertEquals("2 channels", tbd.count)
        val details = render.card(session)
        assertFalse(details.upcoming)
        assertTrue(details.warnEarlyTune)
        val feeds = details.feeds
        assertEquals("NASCAR Cup 01", feeds.first().name)
        assertEquals(2, feeds.size)
        for (source in listOf(feed, second)) {
            val choice = feeds.single { it.channel.key == source.channel.key }
            val clock = DateFormat.getTimeFormat(context).format(Date(requireNotNull(source.coverageStart) * 1000L))
            assertTrue(choice.subtitle.startsWith("Coverage starts $clock"))
            assertEquals(source.coverageStart, choice.coverageStart)
            assertFalse(choice.canOmitReason)
        }
        assertEquals(second.channel.key, view(hidden = setOf(feed.channel.key)).card(session).feeds.single().key)
        assertFalse(render.card(row(daytona)).hasChannels)
        assertEquals("Time TBD", render.card(row(daytona)).status)
    }

    @Test fun noSpoilersOrTeamControlsAndLiveRequiresFreshSessionStatus() {
        val known = daytona.copy(start = now, title = "Round 1 · Xfinity 500", status = SportsStatus.LIVE)
        val card = view().card(row(known))
        assertEquals("Race · Round 1 · Xfinity 500", card.title)
        assertTrue(card.live)
        assertFalse(view(stale = true).card(row(known)).live)
        assertFalse(view().card(row(known.copy(status = SportsStatus.UNKNOWN))).live)
        assertFalse(view().card(row(daytona.copy(status = SportsStatus.LIVE))).live)
        assertEquals("Canceled", view().card(row(daytona.copy(status = SportsStatus.CANCELED))).status)
        val feed = SportsFeed(LiveChannel(1, "Driver wins Daytona 500", playlist = "a"),
            SportsEvidence.GuideTitle, SportsTiming.GuideStart)
        val spoiled = row(known.copy(title = "Driver wins Daytona 500", result = "Driver wins",
            period = "P1", clock = "1:28"), feed)
        val masked = view(settings = SportsPreferences(hideScores = true)).card(spoiled)
        assertFalse(masked.title.contains("Driver"))
        assertEquals("Hidden", "Driver on pole".sportsChannelLabel("Hidden"))
        assertFalse(masked.feeds.single().name.contains("Driver"))
        // "wins" alone is also a legitimate prefix of the former Winston Cup.
        assertFalse(spoiled.matches("driver wins"))
        assertFalse(spoiled.matches("driver"))
        assertTrue(spoiled.matches("winston cup"))
        assertTrue(masked.bouts.isEmpty() && masked.participants.isEmpty())
        assertNull(view().card(spoiled).score)
        assertNull(view().card(spoiled).progress)
    }
}
