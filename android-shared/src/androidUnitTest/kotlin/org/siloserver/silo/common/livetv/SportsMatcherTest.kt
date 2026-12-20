package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal val eastern = ZoneId.of("America/New_York")
internal val kickoff = Instant.parse("2026-12-20T18:00:00Z").epochSecond
internal val colts = SportsGame("colts", "NFL", kickoff,
    SportsTeam("Indianapolis Colts", setOf("Colts", "IND")), SportsTeam("Tennessee Titans", setOf("Titans", "TEN")))
internal val browns = SportsGame("browns", "NFL", kickoff,
    SportsTeam("New York Giants", setOf("Giants", "NYG")), SportsTeam("Cleveland Browns", setOf("Browns", "CLE")))
internal val nets = SportsGame("nets", "NBA", kickoff + 7200,
    SportsTeam("Brooklyn Nets", setOf("Nets", "BKN")), SportsTeam("Washington Wizards", setOf("Wizards", "WAS")))

class SportsMatcherTest {
    private val slate = listOf(colts, browns, nets)
    private val matcher = SportsMatcher(slate)

    private fun match(
        label: String,
        guide: List<GuideProgram> = emptyList(),
        zone: ZoneId? = eastern,
        schedule: SportsMatcher = matcher,
    ) = schedule.match(LiveChannel(1, label), guide, zone).singleOrNull()

    private fun listing(title: String, description: String = "", start: Long = kickoff) =
        GuideProgram(start, start + 7200, title, description)

    @Test fun neitherRegionNorDeviceClockIsEvidenceOfTheProviderZone() {
        val label = "US | NFL E 10: 13:00 Tennessee Titans vs Indianapolis Colts (CBS) 12-20"
        val west = ZoneId.of("America/Los_Angeles")
        assertEquals(SportsTiming.ProviderClock, match(label)?.timing)
        assertEquals(SportsTiming.Unverified, match(label, zone = null)?.timing)
        assertNull(match(label, zone = west))
        assertEquals(colts, match(label.replace("13:00", "10:00"), zone = west)?.game)
        assertEquals(colts, match("NFL | 12/20 1:00 PM IND @ TEN | UHD")?.game)
        assertEquals(colts, match("NFL | 2026-12-20 13:00 Titans v. Colts HD")?.game)
        assertNull(match(label.replace("12-20", "12-21")))
        assertNull(match(label.replace("12-20", "12-12"), zone = null))
        assertNull(match(label.replace("12-20", "12-19"), zone = null))
        assertNull(match(label.replace("13:00", "99:99"), zone = null))
        assertNull(match(label.replace("13:00", "25:00")))
        assertEquals(colts, match("NFL B 05:13:00 Colts-Titans")?.game)
        assertEquals(colts, match("Colts/Titans")?.game)
        assertNull(match("NFL B 05: 13:00 Colts at Titans 2025-12-20"))
    }

    @Test fun clockAroundMidnightAndDaylightSavingNeverSilentlyChangesTheEvent() {
        fun time(s: String) = Instant.parse(s).epochSecond
        assertEquals(SportsTiming.ProviderClock,
            sportsFeedTime("23:55 12-31", time("2027-01-01T00:05:00Z"), ZoneOffset.UTC))
        assertNull(sportsFeedTime("02:30 03-08", time("2026-03-08T07:30:00Z"), eastern))
        assertEquals(SportsTiming.Unverified, sportsFeedTime("01:30 11-01", time("2026-11-01T06:30:00Z"), eastern))
    }

    @Test fun aNumberCityNetworkOrNicknameCannotIdentifyAGame() {
        for (raw in listOf("NFL 04:", "US | NFL", "New York", "New York vs Cleveland", "US CBS HD",
            "NFL Browns", "Giants", "Colts vs Someone", "NFL Colts vs Colts", "NFL 03: Indianapolis Colts",
            "NYG vs TEN", "Coltsville vs Titans", "NBA Live", "CBS East 13:00", "WAS")) {
            assertTrue(matcher.match(LiveChannel(4, raw, groupId = "Sports"), emptyList(), eastern).isEmpty(), raw)
        }
        assertEquals(SportsEvidence.TeamChannel, match("US | NFL INDIANAPOLIS COLTS UHD")?.evidence)
        assertNull(match("NBA Indianapolis Colts"))
    }

    @Test fun titleOutranksDescriptionAndTheNetworkAloneNeverDecides() {
        val program = listing("NFL Football: Browns at Giants", "Colts at Titans will follow.")
        assertEquals(browns, match("CBS", listOf(program))?.game)
        assertEquals(SportsEvidence.GuideTitle, match("CBS", listOf(program))?.evidence)
        assertEquals(SportsEvidence.GuideDescription,
            match("CBS", listOf(listing("NFL Football", "Today, Cleveland Browns at New York Giants.")))?.evidence)
        assertNull(match("CBS", listOf(listing("NFL Football"))))
        assertNull(match("CBS", listOf(listing("Local News", "Colts at Titans"))))
        assertNull(match("CBS", listOf(listing("NFL Football", "Browns at Giants and Colts at Titans"))))
        assertNull(match("CBS", listOf(listing("NFL: Bears vs Lions", "Browns at Giants is up next"))))
        assertNull(match("CBS", listOf(listing("Colts at Titans", "Replay of the season opener."))))
        assertNull(match("CBS", listOf(listing("NFL Football", "NCAAF: Colts at Titans"))))
        assertNull(match("CBS", listOf(listing("Browns at Giants", start = kickoff + 3600))))
        assertNull(match("CBS", listOf(GuideProgram(kickoff - 120, kickoff, "Giants at Browns", ""))))
    }

    @Test fun overlappingSourcesCannotMakeAClippedProgramWinAtKickoff() {
        val news = GuideProgram(kickoff - 1800, kickoff + 600, "News", "")
        val merged = fillGuideGaps(listOf(news), listOf(listing("Titans vs Colts")))
        assertNull(match("CBS", merged))
        assertNull(match("NFL C 05: 13:00 Titans at Colts", merged))
    }

    @Test fun unrelatedTitlesDoNotRequireDescriptionReads() {
        for (title in listOf("News at Noon", "Movie - Episode 1", "Documentary / Music", "US | Local 13")) {
            assertFalse(matcher.plausibleTitle(title), title)
        }
        assertTrue(matcher.plausibleTitle("NFL Football"))
        assertTrue(matcher.plausibleTitle("Titans vs Colts"))
    }

    @Test fun canceledStudioAndReusedSlotsAreRejected() {
        for (prefix in listOf("NFL pre-game", "NFL Studio", "Postgame", "Highlights", "Replay", "Rerun",
            "Cancelled", "Canceled", "Postponed", "NFL Preview", "NFL Classic")) {
            val text = "$prefix: Browns vs Giants"
            assertNull(match(text), text)
            assertNull(match("CBS", listOf(listing(text))), text)
        }
        assertNull(match("NFL Browns at Giants", schedule = SportsMatcher(listOf(browns.copy(canceled = true)))))
        val stale = "NFL C 06: 13:00 Giants vs Browns"
        assertNull(match(stale, listOf(listing("News"))))
        assertEquals(colts, match(stale, listOf(listing("Colts at Titans")))?.game)
        assertEquals(SportsEvidence.GuideTitle, match(stale, listOf(listing("Browns at Giants")))?.evidence)
    }

    @Test fun doubleheadersNeedATimeAndTeamChannelsMustBeUnique() {
        val later = colts.copy(id = "second", start = kickoff + 4 * 3600)
        val two = SportsMatcher(listOf(colts, later))
        assertNull(match("NFL Indianapolis Colts", schedule = two))
        assertNull(match("NFL Colts at Titans", schedule = two))
        assertNull(match("NFL Colts at Titans 17:00", zone = null, schedule = two))
        assertEquals(later, match("NFL Colts at Titans 17:00", schedule = two)?.game)
        val games = listOf(listing("Colts vs Titans"), listing("Titans at Colts", start = later.start))
        assertEquals(listOf(colts, later), two.match(LiveChannel(11, "Network"), games, eastern).map { it.game })
    }

    @Test fun leagueAndGenderDisambiguateSharedNames() {
        val men = SportsGame("m", "NCAAB", kickoff, SportsTeam("USC Trojans"), SportsTeam("Notre Dame Fighting Irish"))
        val women = men.copy(id = "w", league = "WNCAAB")
        val both = SportsMatcher(listOf(men, women))
        val pair = "USC Trojans vs Notre Dame Fighting Irish"
        assertNull(match(pair, schedule = both))
        assertEquals(women, match("WNCAAB | $pair", schedule = both)?.game)
        assertEquals(men, match("NCAAM: $pair", schedule = both)?.game)
        assertEquals(women, match("ESPN", listOf(listing("Women's College Basketball", pair)), schedule = both)?.game)
        assertNull(match("ESPN", listOf(listing("NCAA Women's Basketball", pair)), schedule = SportsMatcher(listOf(men))))
        assertNull(match("College Basketball: Nets vs Wizards"))
        assertNull(match("NCAAF Colts vs Titans"))
        assertNull(match("WNBA: Nets vs Wizards"))
    }

    @Test fun accentsQualityAndPunctuationDontChangeTheMatch() {
        val game = SportsGame("cup", "MLS", kickoff, SportsTeam("Montréal"), SportsTeam("San José"))
        val cup = SportsMatcher(listOf(game))
        for (label in listOf("CA | MLS Montréal – San Jose 1080p", "MLS: SAN JOSE vs. MONTREAL",
            "UK | MLS | Montreal / San José [HD]", "MLS 03: Montreal @ San Jose")) {
            assertEquals(game, match(label, schedule = cup)?.game, label)
        }
    }
}
