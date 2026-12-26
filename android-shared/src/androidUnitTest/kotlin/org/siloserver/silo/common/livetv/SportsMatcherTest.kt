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
    @Test fun samplesUseBroadcastStartAndNeedOnePossibleCivilOffset() {
        fun time(value: String) = Instant.parse(value).epochSecond
        val start = time("2026-12-23T01:30:00Z")
        assertEquals(ZoneOffset.ofHours(-5), observedFeedOffset("20:30 Wildcats vs Huskies 12-22", start))
        assertEquals(ZoneOffset.ofHoursMinutes(5, 45), observedFeedOffset("7:15 AM Lions vs Bears", start))
        assertNull(observedFeedOffset("20:30 ET Wildcats vs Huskies", start))
        assertNull(observedFeedOffset("20:30 Wildcats vs Huskies 12-20", start))
        assertNull(observedFeedOffset("Dec 20 20:30 Wildcats vs Huskies", start))
        assertNull(observedFeedOffset("20:30 Wildcats vs Huskies 21:00", start))
        assertNull(observedFeedOffset("20:29 Wildcats vs Huskies", start))
        // UTC+13 and UTC-11 put the clock on different dates.
        assertNull(observedFeedOffset("14:30 Wildcats vs Huskies", start))
        assertEquals(ZoneOffset.ofHours(13), observedFeedOffset("14:30 Wildcats vs Huskies 12-23", start))
        val offset = ZoneOffset.ofHours(-5)
        assertTrue(matchesPlaylistClock("Dec 22 20:15 Wildcats vs Huskies", start, offset))
        assertFalse(matchesPlaylistClock("Dec 23 20:15 Wildcats vs Huskies", start, offset))
        assertFalse(matchesPlaylistClock("20:30 Wildcats vs Huskies 21:00", start, offset))
        assertFalse(matchesPlaylistClock("20:30 PT Wildcats vs Huskies", start, offset))
    }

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

    @Test fun screeningRetainsEverySeparatorAndTheFirstWordOfAccentedAliases() {
        val game = colts.copy(second = SportsTeam("Montréal", setOf("St. John's", "San José")))
        val check = SportsMatcher(listOf(game))
        for (separator in listOf(" v ", " VS. ", " versus ", " At ", "@", "–", "—", "/", "|", "-")) {
            for (opponent in listOf("Montréal", "St. John’s", "San José")) {
                val title = "Indianapolis Colts$separator$opponent"
                assertTrue(check.possiblePair(title), title)
                assertEquals(game, match("Station", listOf(listing(title)), schedule = check)?.game, title)
            }
        }
        assertFalse(check.possiblePair("Program at Noon"))
    }

    @Test fun repeatedEventChannelsUseTheirOwnProgramWindowAndProviderClock() {
        val first = LiveChannel(1, "NFL | 13:00 TEN @ IND", playlist = "first")
        val other = LiveChannel(1, first.name, playlist = "other")
        assertEquals(first, matcher.match(first, emptyList(), eastern).single().channel)
        assertTrue(matcher.match(other, listOf(listing("Evening News")), eastern).isEmpty())
        assertTrue(matcher.match(other, emptyList(), ZoneId.of("America/Denver")).isEmpty())
        assertEquals(other, matcher.match(other, emptyList(), eastern).single().channel)
        val program = listing("NFL Football", "Kickoff: IND @ TEN.")
        assertEquals(SportsEvidence.GuideDescription, matcher.match(other, listOf(program), eastern).single().evidence)
    }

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

    @Test fun earlyCoverageNeedsBothOpponentsAndAConfirmedKickoffOnTheEventChannel() {
        val label = "NFL 11: Titans vs. Colts (12.20 1:00 PM ET)"
        val early = listing("Indianapolis Colts at Tennessee Titans", start = kickoff - 25 * 60)
        fun check(name: String, program: GuideProgram = early) =
            match(name, listOf(program), zone = null)
        assertEquals(colts, check(label)?.game)
        // Even a shared XMLTV row cannot give an unrelated channel the same exception.
        for (name in listOf("CBS", "NFL 11: Colts vs Titans", "NFL 11: Titans vs Colts 13:00",
            "CBS Colts vs Titans 1:00 PM ET", label.replace("1:00", "1:01"),
            label.replace("12.20", "12.19"), label.replace("1:00", "2:00"),
            label.replace("Titans", "Browns"), "Replay $label")) {
            assertNull(check(name), name)
        }
        assertNull(check(label, early.copy(title = "Indianapolis Colts at New York Giants")))
        assertNull(check(label, early.copy(title = "${early.title} - Dec 19 1:00 PM (EST)")))
        assertNull(check(label, early.copy(title = "${early.title} - Dec 20 1:05 PM (EST)")))
        assertNull(check(label, early.copy(title = "Replay: ${early.title}")))
        assertNull(check(label, early.copy(description = "Replay of yesterday's game")))
        assertNull(match(label, listOf(early.copy(end = kickoff), listing("Local News"))))
        assertNull(match(label, listOf(early, listing("Local News"))))
        assertNull(match(label, listOf(early), schedule = SportsMatcher(slate, now = early.end)))
        assertNull(check(label, early.copy(start = kickoff - 90 * 60)))
    }

    @Test fun incompleteSchedulesCannotDecideBetweenRegionalAlternatives() {
        val late = browns.copy(start = kickoff + 1800)
        val partial = SportsMatcher(listOf(colts))
        val both = SportsMatcher(listOf(colts, late))
        for (source in listOf(partial, both)) {
            val choices = "Colts at Titans OR Browns vs Giants depending on region"
            assertNull(match("CBS", listOf(listing("NFL Football", choices)), schedule = source))
            assertNull(match("CBS", listOf(listing("NFL Football: $choices")), schedule = source))
            assertNull(match("NFL 03: $choices", schedule = source))
            assertEquals(colts, match("CBS", listOf(listing("NFL Football", "Colts at Titans at 1 PM")),
                schedule = source)?.game)
        }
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
        val labeled = "USC Trojans Women vs Notre Dame Fighting Irish Women's"
        assertEquals(women, match(labeled, schedule = both)?.game)
        assertEquals(women, match("Women's $pair", schedule = both)?.game)
        assertEquals(women, match("ESPN", listOf(listing("Women’s $pair")), schedule = both)?.game)
        assertNull(match(labeled, schedule = SportsMatcher(listOf(men))))
        assertNull(match("NCAA Men's Basketball: $labeled", schedule = both))
        assertNull(match("NCAAM Basketball: $labeled", schedule = both))
        assertNull(match("ESPN", listOf(listing("MBB: $labeled")), schedule = both))
        assertNull(match("ESPN", listOf(listing("NCAA Women's Basketball", pair)), schedule = SportsMatcher(listOf(men))))
        assertNull(match("College Basketball: Nets vs Wizards"))
        assertNull(match("NCAAF Colts vs Titans"))
        assertNull(match("WNBA: Nets vs Wizards"))
    }

    @Test fun aLongerSchoolNameCannotBeReducedToAnotherTeam() {
        val game = SportsGame("uva", "NCAAB", kickoff, SportsTeam("Virginia"), SportsTeam("Duke"))
        val slate = SportsMatcher(listOf(game))
        for (wrong in listOf("West Virginia vs Duke", "Duke vs West Virginia", "West-Virginia at Duke",
            "West Virginia Wildcats vs Duke")) {
            assertNull(match("US | NCAAB 03: $wrong", schedule = slate), wrong)
            assertNull(match("Network", listOf(listing("NCAAB $wrong")), schedule = slate), wrong)
            assertNull(match("Network", listOf(listing("College Basketball", wrong)), schedule = slate), wrong)
        }
        for (correct in listOf("NCAAB Virginia vs Duke", "Virginia vs Duke Blue Devils", "Duke Blue Devils at Virginia",
            "US | NCAAB C 09: 13:00 ET Virginia vs Duke", "College Basketball: Virginia at Duke",
            "US | Regional Feed - Virginia vs Duke", "ESPN2 Virginia vs Duke")) {
            assertEquals(game, match(correct, schedule = slate)?.game, correct)
        }
        val event = SportsEvent(game.id, game.league, kickoff, "Virginia vs Duke",
            SportsParticipant("Virginia"), SportsParticipant("Duke"))
        val results = sportsDay(event) {
            add(1, "NCAAB West Virginia vs Duke")
            add(2, "Network", guide("NCAAB West Virginia vs Duke"))
            add(3, "NCAAB Virginia vs Duke")
        }
        assertEquals(listOf(3L), results.single { !it.event.local }.ids())
        assertEquals(listOf(1L, 2L), results.single { it.event.local }.ids())
    }

    @Test fun aNicknameCannotEraseAnotherMarket() {
        val game = SportsGame("nyg", "NFL", kickoff,
            SportsParticipant("New York Giants").asTeam("NFL"), SportsParticipant("Arizona Cardinals").asTeam("NFL"))
        val slate = SportsMatcher(listOf(game))
        for (wrong in listOf("San Francisco Giants vs Cardinals", "St. Louis Cardinals vs Giants",
            "US | San Francisco Giants at Cardinals", "MLB: San Francisco Giants vs St. Louis Cardinals")) {
            assertNull(match(wrong, schedule = slate), wrong)
            assertNull(match("Network", listOf(listing(wrong)), schedule = slate), wrong)
        }
        for (correct in listOf("Giants vs Cardinals", "NY Giants vs Cardinals", "US | Giants vs Cardinals",
            "NFL E 10: 13:00 Giants vs Cardinals", "Premium feed: Giants at Arizona Cardinals",
            "NFL 02 FHD Giants at Cardinals", "Sunday Night Football Giants vs Cardinals")) {
            assertEquals(game, match(correct, schedule = slate)?.game, correct)
        }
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
