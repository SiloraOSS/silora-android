package org.siloserver.silo.common.livetv

import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

private const val HOUR = 3_600L

private fun game(code: String, a: String, b: String, start: Long = kickoff) = SportsEvent(
    "$code-$a-$start", code, start, "$a vs $b", home = SportsParticipant(a), away = SportsParticipant(b),
    status = SportsStatus.SCHEDULED,
)

internal fun guide(title: String, start: Long = kickoff, desc: String = "", duration: Long = 2 * HOUR) =
    GuideProgram(start, start + duration, title, desc)

internal fun sportsDay(
    vararg games: SportsEvent,
    now: Long = kickoff - 60L,
    from: Long = kickoff - 18 * HOUR,
    visit: SportsDiscovery.() -> Unit,
) = runBlocking {
    val scanner = SportsDiscovery(games.toList(), from, from + 24 * HOUR, now)
    scanner.visit()
    scanner.listings()
}

internal fun SportsDiscovery.add(
    id: Long,
    name: String,
    vararg programs: GuideProgram,
    playlist: String = "main",
    zone: ZoneId? = eastern,
) = visit(LiveChannel(id, name, playlist = playlist), programs.asList(), zone)

internal fun SportsListing.ids() = feeds.map { it.channel.id }

class SportsDiscoveryTest {
    @Test fun onlyIndependentConsistentGuideClocksCountForEachPlaylist() {
        val first = game("NCAAF", "Oregon", "Ohio State")
        val second = game("NCAAF", "Georgia", "Alabama")
        val third = game("NCAAF", "Michigan", "Texas")
        val goal = game("NCAAF", "Washington", "Arizona State")
        fun result(another: String?, conflicting: Boolean = false): SportsTiming {
            val games = sportsDay(first, second, third, goal) {
                add(1, "NCAAF 01: 13:00 ${goal.title}", zone = null)
                // Repeated feeds cannot establish a clock, even across groups.
                for (n in 2L..5L) add(n, "NCAAF $n: 13:00 ${first.title}", guide(first.title), zone = null)
                add(6, "NCAAF 06: 13:00 ${second.title}", guide(second.title), zone = null)
                add(7, "NCAAF 07: 13:00 ${third.title}", guide(third.title), playlist = "other", zone = null)
                add(8, "NCAAF 08: 13:00 ${third.title}", guide("Local News"), zone = null)
                add(9, "NCAAF 09: 18:00 UTC ${third.title}", guide(third.title), zone = null)
                if (another != null) add(10, "NCAAF 10: $another ${third.title}", guide(third.title), zone = null)
                if (conflicting) add(11, "NCAAF 11: 10:00 ${first.title}", guide(first.title), zone = null)
            }
            return games.single { it.event.id == goal.id }.feeds.single().timing
        }
        assertEquals(SportsTiming.Unverified, result(null))
        assertEquals(SportsTiming.Unverified, result("10:00"))
        assertEquals(SportsTiming.Unverified, result("13:00", conflicting = true))
        assertEquals(SportsTiming.ProviderClock, result("13:00"))
    }

    @Test fun freshLiveStatusExtendsOnlyTheIdentifiedMatchup() = runBlocking {
        val game = game("NFL", "Tennessee Titans", "Indianapolis Colts").copy(status = SportsStatus.LIVE)
        val other = game("NFL", "New York Giants", "Cleveland Browns")
        val events = listOf(game, other)
        val at = kickoff + 3 * HOUR
        val metadata = SportsMetadata(events, at)
        suspend fun scan(live: Set<String>): List<List<Long>> {
            val scanner = SportsDiscovery(events, kickoff - HOUR, kickoff + 6 * HOUR, at, live)
            val news = guide("Nightly News", at)
            scanner.add(1, "Affiliate", guide("NFL Colts at Titans"), news)
            scanner.add(2, "Network", guide("NFL Giants at Browns"), news)
            scanner.add(3, "NFL 02: Colts at Titans (12.20 1:00 PM ET)", news)
            scanner.add(4, "NFL Tennessee Titans", news)
            scanner.add(5, "Local", guide("NFL Highlights: Colts at Titans"), news)
            scanner.add(6, "NFL 03: Colts at Titans", guide("NFL Giants at Browns"), news)
            scanner.add(7, "Station", guide("NFL Colts at Titans", start = at - HOUR, duration = 900), news)
            return scanner.listings().map { it.ids() }
        }
        assertEquals(listOf(listOf(1L, 3L), emptyList()), scan(metadata.confirmedLiveGames(at, at)))
        assertEquals(listOf(emptyList<Long>(), emptyList()), scan(metadata.confirmedLiveGames(at - 241, at)))
        assertTrue(metadata.copy(updatedAt = null).confirmedLiveGames(at, at).isEmpty())
        assertTrue(metadata.copy(events = listOf(game.copy(local = true))).confirmedLiveGames(at, at).isEmpty())
    }

    @Test fun ongoingGameRechecksWhenAnotherProgramTakesOverItsNamedChannel() = runBlocking {
        // Kickoff is outside the rolling guide and its 15-minute tolerance.
        val game = game("NFL", "Tennessee Titans", "Indianapolis Colts", kickoff - 1800)
            .copy(status = SportsStatus.LIVE)
        suspend fun scan(at: Long): Pair<List<Long>, Long> {
            val scanner = SportsDiscovery(listOf(game), kickoff - HOUR, kickoff + 5 * HOUR, at)
            scanner.add(1, "NFL 04: Titans vs Colts", guide("Local News", kickoff + 90, duration = 60))
            scanner.add(2, "City Station", guide("Evening Weather", kickoff + 30, duration = 60))
            return scanner.listings().single().ids() to scanner.nextChange
        }
        assertEquals(listOf(1L) to kickoff + 90, scan(kickoff))
        assertEquals(emptyList<Long>() to kickoff + 150, scan(kickoff + 90))
        assertEquals(listOf(1L) to Long.MAX_VALUE, scan(kickoff + 150))
    }

    @Test fun schedulePlaceholdersAreNeitherLocalEventsNorEvidenceForTheNamedGame() {
        val official = game("NFL", "Tennessee Titans", "Indianapolis Colts")
        for (prefix in listOf("NFL GAME LATER TODAY", "TEAMS ARE WARMING UP", "POSSIBLE OVERTIME",
            "GAME OVER", "NFL GAME OVER", "Next Event:", "Upcoming:", "Ended:")) {
            val row = guide("$prefix Indianapolis Colts at Tennessee Titans")
            val label = "NFL 11: Colts vs. Titans (12.20 1:00 PM ET)"
            // Keep the guide slot occupied so the channel name cannot overrule it.
            val known = sportsDay(official) { add(1, label, row) }
            assertTrue(known.single().feeds.isEmpty(), prefix)
            assertTrue(sportsDay { add(1, label, row) }.isEmpty(), prefix)
        }
        val actual = sportsDay(official) {
            add(2, "Network", guide("Indianapolis Colts at Tennessee Titans (possible overtime)"))
        }
        assertEquals(listOf(2L), actual.single().ids())
    }

    @Test fun broadcastDatesDoNotCreateLocalGamesFromChannelsOrGuideRows() {
        val scheduled = game("NFL", "Los Angeles Rams", "Dallas Cowboys")
        val rows = sportsDay(scheduled) {
            add(1, "NFL: Fantasy Focus @ 20 Dec 01:00 PM ET")
            add(2, "Network", guide("NFL: RedZone @ 20 Dec 01:00 PM ET"))
            add(3, "Network", guide("NFL Football", desc = "RedZone at Dec 20"))
            add(4, "NFL: Cowboys @ Rams @ 20 Dec 01:00 PM ET")
            add(5, "Network", guide("NFL: San Francisco 49ers @ Seattle Seahawks"))
            add(6, "Network", guide("NBA: Philadelphia 76ers vs Boston Celtics"))
        }
        assertEquals(listOf(4L), rows.single { it.event.id == scheduled.id }.ids())
        assertEquals(setOf("San Francisco 49ers vs Seattle Seahawks", "Philadelphia 76ers vs Boston Celtics"),
            rows.filter { it.event.local }.map { it.event.title }.toSet())
    }

    @Test fun writtenDatesCannotBeEitherOpponent() {
        for (date in listOf("20 Dec", "dec 20", "20 December", "DEC. 20", "December 20th 2026", "1 Sep", "01-Jan")) {
            assertNull(localPair("RedZone @ $date"), date)
            assertNull(localPair("$date vs RedZone"), date)
        }
        assertNull(localPair("B 01 20 Dec vs RedZone"))
    }

    @Test fun condensedCoverageIsNotALiveFeedOrANewKickoff() {
        val match = game("BUNDESLIGA", "Freiburg", "Stuttgart")
        for (schedule in listOf(arrayOf(match), emptyArray())) {
            val rows = sportsDay(*schedule, from = kickoff - HOUR) {
                add(1, "Bundesliga", guide("Freiburg vs Stuttgart"))
                add(2, "Bundesliga", guide("Mini - Freiburg vs Stuttgart", kickoff + 14 * HOUR, duration = 1800))
                add(3, "Sports", guide("Bundesliga: Mini – SC Freiburg vs VfB Stuttgart"))
                add(4, "Bundesliga Mini Match: Freiburg vs Stuttgart")
                add(5, "Sports", guide("Bundesliga: Freiburg vs Stuttgart (Condensed Match)"))
            }
            assertEquals(listOf(1L), rows.single().ids())
        }
        // A participant name on its own is not a condensed program marker.
        assertFalse(sportsExcluded.containsMatchIn("Boxing: Mini Cooper vs Jamie Smith"))
    }

    @Test fun domesticAndEuropeanClubLabelsMatchBothOpponentsAndLeaveOtherClubsAlone() {
        val bundesliga = game("BUNDESLIGA", "Freiburg", "Stuttgart")
        val premier = game("EPL", "Arsenal", "Manchester United")
        val forest = game("EPL", "Nottingham Forest", "Everton")
        val liga = game("LALIGA", "Celta Vigo", "Atlético Madrid")
        val fixtures = sportsDay(bundesliga, premier, forest, liga) {
            add(1, "Coverage", guide("Bundesliga: SC Freiburg vs VfB Stuttgart", kickoff - 300))
            add(2, "Coverage", guide("Bundesliga: Freiburg vs VfB Stuttgart", kickoff - 600))
            add(3, "Coverage", guide("Premier League: Arsenal vs Man United"))
            add(4, "Coverage", guide("EPL: Arsenal vs United"))
            add(5, "Coverage", guide("EPL: Nott'm Forest vs Everton"))
            add(6, "Coverage", guide("La Liga: Celta de Vigo vs Atlético de Madrid (Spanish)"))
            add(7, "Coverage", guide("La Liga: Celta vs Atlético de Madrid"))
            add(8, "Coverage", guide("Bundesliga: SC Freiburg vs Stuttgart Kickers"))
            add(9, "Coverage", guide("Bundesliga: Freiburg vs VfB Stuttgart II"))
            add(10, "Coverage", guide("EPL: Everton vs Nottingham County"))
            add(11, "Coverage", guide("Bundesliga: SC Freiburg vs VfB Stuttgart", kickoff + 2 * HOUR))
            add(12, "Coverage", guide("La Liga: Celta de Vigo vs Atlético de Madrid Spanish", kickoff + 2 * HOUR))
        }
        assertEquals(listOf(1L, 2L), fixtures.single { it.event == bundesliga }.ids())
        assertEquals(listOf(3L), fixtures.single { it.event == premier }.ids())
        assertEquals(listOf(5L), fixtures.single { it.event == forest }.ids())
        assertEquals(listOf(6L, 7L), fixtures.single { it.event == liga }.ids())
        assertFalse(fixtures.any { it.event.local && it.event.start == kickoff + 2 * HOUR })
    }

    @Test fun twoEnglishClubsKeepTheOfficialKickoffWithoutOfferingALaterReplay() {
        val match = game("EPL", "Brighton and Hove Albion", "Ipswich Town")
        val fixtures = sportsDay(match) {
            add(1, "Network", guide("Premier League: Brighton vs Ipswich Town", kickoff - 600))
            add(2, "Network", guide("Premier League: Brighton vs Ipswich"))
            add(3, "EPL | 13:00 Ipswich vs Brighton HD")
            add(4, "Network", guide("Premier League: Brighton vs Ipswich", kickoff + 2 * HOUR))
            add(5, "EPL: Brighton vs Ipswich 15:00")
            add(6, "EPL: Brighton vs Ipswich Replay")
            add(7, "Network", guide("EPL: Ipswich Town vs Brighton & Hove Albion (Network)"))
        }
        assertEquals(listOf(match), fixtures.map { it.event })
        assertEquals(listOf(1L, 2L, 3L, 7L), fixtures.single().ids())

        val local = sportsDay {
            add(1, "Sports", guide("EPL: Brighton vs Ipswich Town", kickoff - 600))
            add(2, "Sports", guide("EPL: Ipswich vs Brighton & Hove Albion"))
        }.single()
        assertEquals(listOf(1L, 2L), local.ids())
        assertTrue(equivalentSportsEvent(local.event, match))
    }

    @Test fun shortEnglishClubNamesDoNotTruncateOtherClubsOrChooseBetweenCompetitions() {
        val domestic = game("EPL", "Brighton and Hove Albion", "Ipswich Town")
        val cup = domestic.copy(id = "cup", league = "UCL")
        val fixtures = sportsDay(domestic, cup) {
            add(1, "Network", guide("EPL: Brighton vs Ipswich"))
            add(2, "UCL: Ipswich vs Brighton")
            add(3, "Brighton vs Ipswich")
            add(4, "Network", guide("EPL: Brighton vs Ipswich United"))
            add(5, "EPL: Ipswich vs Brighton and Hove United")
            add(6, "Network", guide("EPL: West Brighton vs Ipswich"))
            add(7, "MLS: Brighton vs Ipswich")
            add(8, "EPL: Albion vs Town")
        }
        assertEquals(listOf(1L), fixtures.single { it.event == domestic }.ids())
        assertEquals(listOf(2L), fixtures.single { it.event == cup }.ids())
    }

    @Test fun ampersandsAndSpelledConjunctionsIdentifyTheSameClubsAndSchools() {
        val club = game("EPL", "Brighton and Hove Albion", "Ipswich Town")
        val school = game("NCAAB", "Texas A and M", "North Florida")
        val women = game("WNCAAB", "Loyola Maryland Women", "William & Mary Women")
        val rows = sportsDay(club, school, women) {
            add(1, "Coverage", guide("Premier League: Brighton & Hove Albion vs Ipswich Town"))
            add(2, "Early", guide("Premier League: Brighton & Hove Albion vs Ipswich Town", kickoff - 1800))
            add(3, "College", guide("NCAA Men's Basketball: Texas A&M vs North Florida"))
            add(4, "College", guide("NCAA Women's Basketball: Loyola Maryland Women vs William and Mary Women"))
            add(5, "Other campus", guide("NCAA Men's Basketball: Texas A&M Corpus Christi vs North Florida"))
        }
        assertEquals(listOf(1L), rows.single { it.event.id == club.id }.ids())
        assertEquals(listOf(3L), rows.single { it.event.id == school.id }.ids())
        assertEquals(listOf(4L), rows.single { it.event.id == women.id }.ids())
        assertTrue(rows.none { it.event.local && it.event.league == "EPL" })
    }

    @Test fun alternateShowingsOfKnownLeagueGamesDoNotCreateMoreKickoffs() {
        val football = game("NFL", "Kansas City Chiefs", "Cincinnati Bengals")
        val soccer = game("EPL", "Liverpool", "Tottenham Hotspur")
        val late = kickoff + 3 * HOUR
        val rows = sportsDay(football, soccer) {
            add(1, "East", guide("NFL Football - Kansas City Chiefs vs Cincinnati Bengals"))
            add(2, "West", guide("NFL Football - Kansas City Chiefs vs Cincinnati Bengals", late))
            add(3, "Network", guide("Premier League: Liverpool vs Tottenham Hotspur", kickoff - 3 * HOUR, duration = 4 * HOUR))
            add(4, "Network", guide("EPL: Tottenham vs Liverpool", late))
            add(5, "Network", guide("Premier League: Liverpool vs Tottenham Hotspur"))
            add(6, "Provider", guide("NFL Football - Buffalo Bills vs Miami Dolphins", late))
            add(7, "Other", guide("NFL: Miami Dolphins vs Buffalo Bills", late))
            add(8, "Lower division", guide("2. Bundesliga: North vs South", late))
        }
        assertEquals(listOf(1L), rows.single { it.event.id == football.id }.ids())
        assertEquals(listOf(5L), rows.single { it.event.id == soccer.id }.ids())
        val local = rows.single { it.event.local }
        assertEquals("Buffalo Bills vs Miami Dolphins", local.event.title)
        assertEquals(listOf(6L, 7L), local.ids())
    }

    @Test fun superscriptProviderBadgesNeverChangeTheOpponentOrConfirmLivePlay() {
        val women = game("WNCAAB", "LSU Women", "UConn Women")
        for (slate in listOf(listOf(women), emptyList())) {
            val rows = sportsDay(*slate.toTypedArray()) {
                add(1, "Station", guide("NCAA Women's Basketball: UConn vs LSU ᴸᶦᵛᵉ"))
                add(2, "Station", guide("NCAA Women's Basketball: LSU vs UConn ᴸᶦᵛᵉ"))
                add(3, "WBB: UConn vs LSU ᴸᴵⱽᴱ")
                add(4, "Station", guide("WBB: UConn vs LSU ᴺᵉʷ ᴴᴰ"))
                add(5, "MBB: UConn vs LSU ᴸᶦᵛᵉ", guide("Local News"))
            }
            val row = rows.single()
            assertEquals(listOf(1L, 2L, 3L, 4L), row.ids())
            assertEquals(slate.isEmpty(), row.event.local)
            assertFalse(row.event.title.contains('ᴸ'))
            assertFalse(row.event.status == SportsStatus.LIVE)
        }
    }

    @Test fun collegeAliasesRespectSportSchoolRankAndBroadcastDate() {
        val state = game("NCAAB", "Florida State", "Houston")
        val florida = game("NCAAB", "Florida", "Houston")
        val football = game("NCAAF", "Florida State", "Houston")
        val saints = game("NCAAB", "Saint Louis", "Saint Joseph’s")
        val abbreviated = game("NCAAB", "St. John’s", "Iowa St.")
        val rows = sportsDay(state, florida, football, saints, abbreviated) {
            add(1, "ESPN 08 NCAA Mens Basketball: Florida St. vs Houston 12/20 1:00 PM ET")
            add(2, "Network", guide("NCAAM: #24 Florida State at No. 4 Houston"))
            add(3, "MBB: Florida State Seminoles vs Houston Cougars")
            add(4, "MBB: Florida vs Houston")
            add(5, "NCAA Football: Florida St. vs Houston")
            add(6, "MBB: St. Louis vs St. Joseph’s")
            add(7, "MBB: Saint John’s vs Iowa State")
            add(8, "NCAA MBB: Florida St. vs Houston 12/18 1:00 PM ET")
            add(9, "NCAA MBB: Seminoles vs Cougars")
            add(10, "Network", guide("NCAAM: Florida State at #4 Houston"))
        }
        assertEquals(5, rows.size)
        assertEquals(listOf(1L, 2L, 3L, 10L), rows.single { it.event.id == state.id }.ids())
        assertEquals(listOf(4L), rows.single { it.event.id == florida.id }.ids())
        assertEquals(listOf(5L), rows.single { it.event.id == football.id }.ids())
        assertEquals(listOf(6L), rows.single { it.event.id == saints.id }.ids())
        assertEquals(listOf(7L), rows.single { it.event.id == abbreviated.id }.ids())
    }

    @Test fun womensSchoolVariantsKeepOneGameWithOrWithoutASchedule() {
        val women = game("WNCAAB", "Wyoming Women", "Boise State Women")
        for (slate in listOf(listOf(women), emptyList())) {
            val rows = sportsDay(*slate.toTypedArray()) {
                add(1, "Network", guide("WBB: Wyoming Women's vs Boise State Women’s"))
                add(2, "WNCAAB: Wyoming Women vs Boise St. Women")
                add(3, "Network", guide("WBB: Wyoming vs Boise St."))
                add(4, "Network", guide("WBB: Women's Wyoming vs Boise State"))
                add(5, "NCAAM: Wyoming Women vs Boise State Women")
            }
            val listing = rows.single()
            assertEquals(slate.isEmpty(), listing.event.local)
            assertEquals(listOf(1L, 2L, 3L, 4L), listing.ids().sorted())
        }
    }

    @Test fun collegeBasketballHeadingsKeepSameOpponentGamesAndCampusesSeparate() {
        val men = game("NCAAB", "Boston College", "Florida State")
        val women = game("WNCAAB", "Boston College Women", "Florida State Women")
        val ohio = game("NCAAB", "Miami (OH)", "Toledo")
        val south = game("NCAAB", "Miami (FL)", "Toledo")
        val text = guide("College Basketball: Boston College vs Florida State")
        val rows = sportsDay(men, women, ohio, south) {
            add(1, "NCAA MBB: Boston College at Florida St.")
            add(2, "WBB: Boston College Eagles vs Florida State Seminoles")
            add(3, "Regional", guide("WBB", desc = "Boston College vs Florida State"))
            add(4, "Regional", text)
            add(5, "MBB", text)
            add(6, "WBB", text)
            add(7, "MBB/WBB: Boston College vs Florida State")
            add(8, "MBB: Miami (OH) vs Toledo")
            add(9, "Network", guide("NCAA MBB: Toledo vs Miami (FL)"))
        }
        assertEquals(4, rows.size)
        assertEquals(listOf(1L, 5L), rows.single { it.event.id == men.id }.ids())
        assertEquals(listOf(2L, 3L, 6L), rows.single { it.event.id == women.id }.ids())
        assertEquals(listOf(8L), rows.single { it.event.id == ohio.id }.ids())
        assertEquals(listOf(9L), rows.single { it.event.id == south.id }.ids())
    }

    private val samples = listOf(
        game("NFL", "Tennessee Titans", "Indianapolis Colts") to "NFL",
        game("NCAAF", "Towson", "Maine") to "FCS",
        game("NCAAF", "LSU", "Iowa State") to "FBS",
        game("NBA", "Brooklyn Nets", "Washington Wizards") to "NBA",
        game("NCAAB", "Villanova", "Notre Dame") to "NCAA Men's Basketball",
        game("WNCAAB", "Villanova Women", "Notre Dame Women") to "Women's College Basketball",
        game("NHL", "St. Louis Blues", "Dallas Stars") to "NHL",
        game("MLB", "New York Yankees", "Boston Red Sox") to "MLB",
        game("EPL", "Manchester City", "Coventry City") to "Premier League",
        game("LALIGA", "Deportivo Alavés", "Getafe") to "La Liga",
        game("BUNDESLIGA", "RB Leipzig", "Borussia Mönchengladbach") to "Bundesliga",
        game("SERIEA", "AC Milan", "Juventus") to "Serie A",
        game("LIGUE1", "Paris Saint Germain", "Lille") to "Ligue 1",
        game("MLS", "St. Louis City SC", "Charlotte FC") to "MLS",
        game("LIGAMX", "Atlas", "Tigres UANL") to "Liga MX",
        game("UCL", "Manchester City", "Juventus") to "UEFA Champions League",
    )

    @Test fun sharedDescriptionCannotCombineDifferentCompetitionsOrRematches() {
        val description = "Michigan at Ohio State"
        val events = sportsDay {
            add(1, "Station", guide("NCAAF", desc = description))
            add(2, "Station", guide("NCAAB", desc = description))
            add(3, "Station", guide("NCAAB", kickoff + 4 * HOUR, description))
            add(4, "Station", guide("NCAAB", desc = description), playlist = "other")
        }
        assertEquals(listOf(1L), events.single { it.event.league == "NCAAF" }.ids())
        val sameLeague = events.filter { it.event.league == "NCAAB" }
        assertEquals(listOf(2L, 4L), sameLeague.single { it.event.start == kickoff }.ids())
        assertEquals(listOf(3L), sameLeague.single { it.event.start == kickoff + 4 * HOUR }.ids())
    }

    @Test fun aDifferentContinentalOrNationalCompetitionCannotBecomeUEFAOrEnglishPremierLeague() {
        val europe = game("UCL", "Arsenal", "Liverpool")
        val english = game("EPL", "Brighton", "Everton")
        val result = sportsDay(europe, english) {
            add(1, "Station", guide("CAF Champions League: Zamalek vs Young Africans"))
            add(2, "Station", guide("Zamalek vs Young Africans - CAF Champions League"))
            add(3, "AFC Champions League Elite: Al Hilal vs Ulsan")
            add(4, "Station", guide("Concacaf Champions League: Miami vs LA Galaxy"))
            add(5, "Station", guide("Indian Premier League: Mumbai vs Delhi"))
            add(6, "Station", guide("Premier League: Brighton vs Everton"))
            add(7, "Station", guide("UEFA Champions League: Arsenal vs Liverpool"))
            add(8, "Station", guide("CAF Champions League: Arsenal vs Liverpool"))
        }
        assertEquals(listOf(europe, english), result.map { it.event })
        assertEquals(listOf(7L, 6L), result.flatMap { it.ids() })
    }

    @Test fun everyTeamCompetitionSupportsScheduleXmlAndEventOnlySources() {
        val matches = sportsDay(*samples.map { it.first }.toTypedArray()) {
            samples.forEachIndexed { i, (event, code) ->
                val id = i * 10L
                val matchup = event.title.replace(" Women", "")
                add(id, "US | $code 12: 13:00 $matchup HD")
                add(id + 1, "Regional sports", guide("$code: $matchup"))
                add(id + 2, "Local", guide(code, desc = matchup))
                add(id + 3, "$code 01")
                add(id + 4, "$code $matchup", guide("World News"))
                add(id + 5, "$code $matchup 22:00")
                add(id + 6, "$code Full Replay: $matchup")
                add(id + 7, "Network", guide("$code: $matchup highlights"))
                add(id + 8, "$code $matchup", guide("$code: Another School at Other Club"))
                add(id + 9, "US Live Sports")
            }
        }
        val listed = matches.filterNot { it.event.local }
        assertEquals(samples.map { it.first.id }, listed.map { it.event.id })
        // A different pairing in XMLTV legitimately creates its own local listing.
        val others = matches.filter { it.event.local }
        assertEquals(samples.map { it.first.league }.toSet(), others.map { it.event.league }.toSet())
        assertEquals(samples.indices.map { it * 10L + 8 }, others.flatMap { it.ids() }.sorted())
        for ((i, item) in listed.withIndex()) {
            assertEquals(listOf(i * 10L, i * 10L + 1, i * 10L + 2), item.ids(), item.event.title)
        }
    }

    @Test fun allCompetitionsCanBeDiscoveredWithoutServiceOrGenreTags() {
        for ((event, code) in samples) {
            val list = sportsDay {
                add(1, "$code C 10: 13:00 ${event.title} (National) HD")
                add(2, "US | Network", guide("$code: ${event.title}"))
                add(3, "$code 10")
                add(4, "Network", guide("$code: ${event.title} Highlights"))
            }
            assertEquals(1, list.size, code)
            assertTrue(list.single().event.local)
            assertEquals(event.league, list.single().event.league)
            assertEquals(listOf(1L, 2L), list.single().ids(), code)
            assertTrue(equivalentSportsEvent(list.single().event, event), code)
        }
    }

    @Test fun qualificationUsesFullOriginalNamesAndConsolidatesAliasesAndReversedOrders() {
        val list = sportsDay {
            add(1, "NFL B 05: 13:00 Colts at Titans")
            add(2, "NFL C 06: 13:00 Tennessee Titans vs Indianapolis Colts (CBS) 12/20")
            add(3, "NFL Indianapolis Colts")
            add(4, "National", guide("NFL Football", desc = "Indianapolis Colts at Tennessee Titans"))
            add(5, "NFL Tennessee Titans")
            add(6, "NFL: Game Recap")
            add(7, "NFL 04")
            add(8, "US CBS")
        }
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), list.single().ids())
        assertTrue(equivalentSportsEvent(list.single().event, samples[0].first))
    }

    @Test fun sameNumericIdsAcrossProvidersSurviveRefreshOnlyAsLongAsTheMatchIsCurrent() {
        val game = samples.first().first
        val before = sportsDay(game) {
            add(22, "NFL 02: Colts vs Titans", guide("NFL Football: Colts at Titans"))
            add(22, "Network", guide("NFL Football", desc = "Titans vs Colts"), playlist = "second")
        }
        assertEquals(listOf(ChannelKey("main", 22), ChannelKey("second", 22)),
            before.single().feeds.map { it.channel.key })
        val after = sportsDay(game) {
            add(22, "NFL 02: Colts vs Titans", guide("NFL Football: Cleveland Browns at New York Giants"))
            add(22, "Network", guide("Movie"), playlist = "second")
        }
        assertTrue(after.single { it.event.id == game.id }.feeds.isEmpty())
        assertEquals(22L, after.single { it.event.local }.feeds.single().channel.id)
    }

    @Test fun repeatedNamesKeepBothProviderClocksAndChannelSpecificConflicts() {
        val raw = "NFL: Titans vs Colts 13:00"
        val list = sportsDay {
            add(1, raw)
            add(2, raw, guide("Movie"))
            add(1, raw, playlist = "west", zone = ZoneId.of("America/Denver"))
            add(3, raw, playlist = "west", zone = ZoneId.of("America/Denver"))
        }
        assertEquals(listOf(kickoff, kickoff + 2 * HOUR), list.map { it.event.start })
        assertEquals(listOf(ChannelKey("main", 1)), list.first().feeds.map { it.channel.key })
        assertEquals(listOf(ChannelKey("west", 1), ChannelKey("west", 3)), list.last().feeds.map { it.channel.key })
    }

    @Test fun sharedListingEvidenceStillChecksTheChannelAndDescription() {
        val pair = guide("Michigan vs Ohio State")
        val list = sportsDay {
            add(1, "NCAAF", pair)
            add(2, "NCAAB", pair)
            add(3, "NCAAF", pair.copy(description = "Highlights"))
            add(4, "NCAAB", pair.copy())
        }
        assertEquals(listOf(1L), list.single { it.event.league == "NCAAF" }.ids())
        assertEquals(listOf(2L, 4L), list.single { it.event.league == "NCAAB" }.ids())
    }

    @Test fun aRepeatedCardTitleStillUsesTheLocalBroadcastSegment() {
        val listing = guide("UFC 324")
        val list = sportsDay {
            add(1, "Station", listing)
            add(2, "UFC 324: Prelims", listing.copy())
            add(3, "UFC 324: Main Card", listing)
        }
        assertEquals(listOf(null, "Prelims", "Main card"), list.single().feeds.map { it.segment })
    }

    @Test fun titleScreeningKeepsAccentsApostrophesAndTheKickoffTolerance() {
        val event = game("MLS", "Montréal", "San José")
        val club = game("NCAAB", "St. John's", "Hawaiʻi")
        val list = sportsDay(event, club) {
            add(1, "Station", guide("Montréal – San José", kickoff - 900))
            add(2, "Station", guide("Montréal – San José", kickoff + 900))
            add(3, "Station", guide("Montréal – San José", kickoff + 901))
            add(4, "Station", guide("St. John’s – Hawaiʻi"))
        }
        assertEquals(listOf(1L, 2L), list.first().ids())
        assertEquals(listOf(4L), list.last().ids())
    }

    @Test fun exactRegionalListingsNeedTimingGuideAndUniqueStationEvidence() {
        val event = samples[3].first.copy(broadcasters = listOf("YES", "NBC Sports Washington", "CBS"))
        val row = guide("NBA Basketball")
        val options = sportsDay(event) {
            add(1, "US | YES Network HD", row)
            add(2, "USA Monumental Sports Network", row)
            add(3, "CBS East", row)
            add(4, "YES WEST", row)
            add(5, "MNMT", guide("NBA Basketball", desc = "Studio"))
            add(6, "YES", guide("NBA Basketball", desc = "Updates from other games"))
            add(7, "MNMT", guide("NHL Hockey"))
            add(8, "USA YES", guide("NBA Basketball", start = kickoff + 910))
            add(9, "YES")
            add(10, "CA | YES Network", row)
        }
        assertEquals(listOf(1L, 2L), options.single().ids())
        assertEquals(SportsEvidence.RegionalListing, options.single().feeds.first().evidence)
        val two = sportsDay(event, game("NBA", "Chicago Bulls", "Miami Heat").copy(broadcasters = listOf("YES"))) {
            add(1, "YES Network", row)
        }
        assertTrue(two.flatMap { it.feeds }.isEmpty())
    }

    @Test fun schoolGenderClubCompetitionAndNicknameCollisionsRequireContext() {
        val a = samples[4].first
        val b = samples[5].first
        val c = samples[8].first
        val d = c.copy(id = "cup", league = "UCL")
        val list = sportsDay(a, b, c, d) {
            add(1, "Villanova vs Notre Dame")
            add(2, "NCAAM | Villanova vs Notre Dame")
            add(3, "NCAAW | Villanova vs Notre Dame")
            add(4, "Network", guide("College Basketball: Villanova at Notre Dame"))
            add(5, "Man City vs Coventry City")
            add(6, "EPL: Man City vs Coventry City")
            add(7, "UCL: Man City vs Coventry City")
            add(8, "La Liga: Man City vs Coventry City")
            add(9, "Network", guide("NCAA W Basketball", desc = "Villanova vs Notre Dame"))
        }
        assertEquals(listOf(listOf(2L), listOf(3L, 9L), listOf(6L), listOf(7L)), list.map { it.ids() })
    }

    @Test fun localUnknownTimesAndDayBoundariesDoNotInventAnEventOrTimezone() {
        val today = sportsDay {
            add(1, "NFL B 05: 13:00 Colts at Titans", zone = null)
            add(2, "NFL C 02: Colts vs Titans 2025-12-19", zone = null)
            add(3, "NFL B 06: 03:00 Chiefs at Bills 12-22", zone = null)
        }
        assertEquals(0L, today.single().event.start)
        assertEquals(listOf(1L), today.single().ids())
        assertEquals(SportsTiming.Unverified, today.single().feeds.single().timing)
        val tomorrow = sportsDay(from = kickoff + 6 * HOUR) {
            add(1, "NFL B 05: 13:00 Colts at Titans", zone = null)
            add(2, "NFL C 05: 13:00 ET Colts vs Titans 12/21", zone = null)
            add(3, "NFL E 05: 25:00 ET Colts vs Titans 12/21", zone = null)
        }
        assertEquals(kickoff + 24 * HOUR, tomorrow.single().event.start)
        assertEquals(listOf(2L), tomorrow.single().ids())
    }

    @Test fun aDeliberateCancellationCannotReappearAsLocalOrBeConfusedWithFinals() {
        for (status in listOf(SportsStatus.CANCELED, SportsStatus.POSTPONED, SportsStatus.FINAL)) {
            val list = sportsDay(samples.first().first.copy(status = status)) {
                add(1, "NFL Titans at Colts")
                add(2, "NFL 02", guide("NFL: Colts vs Titans"))
                add(3, "NFL Indianapolis Colts")
            }
            assertEquals(1, list.size)
            assertTrue(list.single().feeds.isEmpty(), status.name)
        }
    }

    @Test fun adjacentMetadataBlocksResurrectedFixturesWithoutAddingAnotherDay() {
        val midnight = kickoff - 18 * HOUR
        val next = midnight + 24 * HOUR
        val pairing = samples.first().first
        for (status in listOf(SportsStatus.POSTPONED, SportsStatus.CANCELED, SportsStatus.FINAL)) {
            val before = pairing.copy(start = midnight - 120, status = status)
            val after = pairing.copy(id = "after", start = next + 120, status = status)
            val listings = sportsDay(before, after, now = midnight + 600) {
                add(1, "First", guide("NFL Colts at Titans", midnight + 120))
                add(2, "Second", guide("NFL Titans vs Colts", next - 120))
                add(3, "NFL Titans vs Colts")
            }
            assertTrue(listings.isEmpty(), status.name)
        }
    }

    @Test fun ongoingCoverageAndEarlyListingsStillMatchTheRightSideOfMidnight() {
        val midnight = kickoff - 18 * HOUR
        val playing = samples[0].first.copy(start = midnight - 120, status = SportsStatus.LIVE)
        val early = samples[3].first.copy(start = midnight + 120)
        val next = samples[7].first.copy(start = midnight + 24 * HOUR + 120)
        val now = midnight + 600
        val upcoming = guide("MLB Yankees vs Red Sox", next.start - 240)
        val today = sportsDay(playing, early, next, now = now) {
            add(1, "First", guide("NFL Colts at Titans", midnight + 120))
            add(2, "Second", guide("NBA Nets vs Wizards", midnight - 120))
            add(3, "Third", upcoming)
        }
        assertEquals(listOf(playing.id, early.id), today.map { it.event.id })
        assertEquals(listOf(listOf(1L), listOf(2L)), today.map { it.ids() })
        val tomorrow = sportsDay(next, from = midnight + 24 * HOUR, now = now) {
            add(3, "Third", upcoming)
        }
        assertEquals(next.id, tomorrow.single().event.id)
        assertEquals(listOf(3L), tomorrow.single().ids())
    }

    @Test fun nearbyFixturesStillDisambiguateTheNextGameAndDoNotHideATimedRematch() {
        val midnight = kickoff - 18 * HOUR
        val first = samples[7].first.copy(start = midnight - 120, status = SportsStatus.FINAL)
        val later = first.copy(id = "later", start = midnight + 3 * HOUR, status = SportsStatus.SCHEDULED)
        val latest = later.start + 4 * HOUR
        val listings = sportsDay(first, later, now = midnight + 600) {
            add(1, "First", guide("MLB Yankees vs Red Sox", midnight + 240))
            add(2, "MLB Yankees vs Red Sox")
            add(3, "Second", guide("MLB Yankees vs Red Sox", later.start))
            add(4, "Third", guide("MLB New York Yankees vs Boston Red Sox", latest))
            add(5, "MLB Yankees vs Red Sox (Game 1)")
            add(6, "MLB Yankees vs Red Sox (Game 2)")
        }
        assertEquals(listOf(later.start, latest), listings.map { it.event.start })
        assertEquals(listOf(3L, 6L), listings.first().ids())
        assertEquals(listOf(4L), listings.last().ids())
    }

    @Test fun localCoverageUsesTheLastKnownEndButOnlyKeepsUnexpiredFeeds() {
        for (order in listOf(listOf("short", "long"), listOf("long", "short"))) {
            val listing = sportsDay(now = kickoff + 2 * HOUR + 600) {
                for (source in order) {
                    val duration = if (source == "short") 2 * HOUR else 3 * HOUR
                    add(1, "Station", guide("NFL Colts at Titans", duration = duration), playlist = source)
                }
            }.single()
            assertEquals(kickoff + 3 * HOUR, listing.event.end)
            assertEquals("long", listing.feeds.single().channel.playlist)
        }
    }

    @Test fun afternoonAndEveningGamesStayDistinctButUntimedChoicesRemainAmbiguous() {
        val early = samples[7].first
        val late = early.copy(id = "late", start = kickoff + 4 * HOUR)
        val options = sportsDay(early, late) {
            add(1, "MLB Yankees at Red Sox", zone = null)
            add(2, "MLB: Red Sox vs Yankees 17:00")
            add(3, "MLB: Yankees @ Red Sox 13:00")
            add(4, "MLB Boston Red Sox")
            add(5, "US Local", guide("MLB: Boston Red Sox vs New York Yankees"),
                guide("MLB: Red Sox at Yankees", start = late.start))
        }
        assertEquals(listOf(3L, 5L), options.first().ids())
        assertEquals(listOf(2L, 5L), options.last().ids())
        assertFalse(equivalentSportsEvent(early, late))
    }

    @Test fun conflictingGuideNearKickoffAndDuringLiveCoverageRulesOutRawLabel() {
        for (status in listOf(SportsStatus.LIVE, SportsStatus.SCHEDULED, SportsStatus.UNKNOWN)) {
            val first = samples[0].first.copy(status = status)
            val list = sportsDay(first, now = kickoff + HOUR) {
                add(1, "NFL Titans vs Colts", guide("NFL Other Team vs Four Bears", kickoff + 60))
                add(2, "NFL Titans vs Colts", guide("News", kickoff + 2700))
                add(3, "NFL Titans vs Colts", guide("NFL Titans vs Colts", kickoff + 60))
                add(4, "NFL Titans vs Colts", guide("News", kickoff + 5400))
                add(5, "NFL Titans vs Colts", guide("News", kickoff + 900))
                add(6, "NFL Tennessee Titans", guide("News", kickoff + 1800))
                add(7, "NFL Indianapolis Colts")
            }
            assertEquals(listOf(3L, 4L, 7L), list.single { it.event.id == first.id }.ids(), status.name)
            assertEquals(listOf(1L), list.single { it.event.local }.ids())
        }
    }

    @Test fun overlappingCollegesRequireCompatibleSportsGenderAndChannelHints() {
        val schedule = game("NCAAB", "Michigan", "Ohio State")
        val list = sportsDay(schedule) {
            add(1, "NCAAF 01", guide("Michigan vs Ohio State"))
            add(2, "Network", guide("Football: Michigan vs Ohio State"))
            add(3, "Network", guide("Soccer: Michigan vs Ohio State"))
            add(4, "Network", guide("Women's Basketball: Michigan vs Ohio State"))
            add(5, "Network", guide("College Baseball: Michigan vs Ohio State"))
            add(6, "NCAAB", guide("Michigan Wolverines vs Ohio State Buckeyes"))
            add(7, "Network", guide("Basketball: Michigan vs Ohio State"))
            add(8, "Network", guide("March Madness: Michigan vs Ohio State"))
            add(9, "NCAAF 01", guide("NCAA Men's Basketball: Michigan vs Ohio State"))
        }
        assertEquals(listOf(6L, 7L, 8L, 9L), list.single().ids())
    }

    @Test fun aSchoolNameDoesNotAbsorbDifferentCampusesOrItsInStateRivals() {
        val schedule = game("NCAAF", "Michigan", "Ohio State")
        val games = sportsDay(schedule) {
            add(1, "Network", guide("NCAAF: Ohio State vs Michigan State"))
            add(2, "NCAAF: Ohio State vs Michigan State")
            add(3, "NCAAF: Ohio State at Michigan Tech")
            add(4, "Network", guide("NCAAF", desc = "Ohio State at Michigan State"))
            add(5, "Network", guide("NCAAF: Ohio State vs Michigan"))
            add(6, "Network", guide("NCAAF: Ohio State vs Michigan Wolverines"))
            add(7, "Network", guide("NCAAF: Ohio State vs Miami (OH)"))
            add(8, "Network", guide("NCAAF: Ohio State vs Miami (FL)"))
        }
        assertEquals(listOf(5L, 6L), games.single { !it.event.local }.ids())
        assertEquals(listOf(listOf(1L, 2L, 4L), listOf(3L), listOf(7L), listOf(8L)),
            games.filter { it.event.local }.map { it.ids() }.sortedBy { it.first() })
    }

    @Test fun aBroadcastLabelOrGenericDescriptionDoesNotCreateAFixture() {
        val labels = listOf(
            "NFL Now at Noon", "NBA TV - West", "NFL Football - Playoffs", "NHL Hockey - Atlantic Division",
            "MLB Baseball - World Series", "NFL Sunday Ticket - Toronto", "Premier League Extra Time - Peacock",
            "Boxing Network - Canada", "UFC 13:00", "NCAAB Basketball - AAC Conference",
        )
        val list = sportsDay {
            labels.forEachIndexed { i, title ->
                add(i.toLong(), title)
                add(i.toLong() + 10, "Network", guide(title))
            }
            add(100, "US | Network", guide("NFL Football - Playoffs", desc = "Colts vs Titans"))
            add(101, "Network", guide("NFL", desc = "Live at the stadium."))
        }
        assertEquals(listOf(100L), list.single().ids())
        assertEquals(SportsEvidence.GuideDescription, list.single().feeds.single().evidence)
    }

    @Test fun regionalHockeyTournamentAndTwoLegTiesKeepCompetitionAndTime() {
        val hockey = samples[6].first.copy(broadcasters = listOf("Monumental Sports Network"))
        val cup = samples.last().first
        val laterLeg = cup.copy(id = "second", start = kickoff + 4 * HOUR)
        val list = sportsDay(hockey, cup, laterLeg) {
            add(1, "Regional", guide("NHL Winter Classic: St. Louis Blues vs Dallas Stars"))
            add(2, "Monumental Sports Network", guide("NHL Hockey"))
            add(3, "NBC", guide("NHL Hockey"))
            add(4, "Network", guide("NHL Classic: St. Louis Blues vs Dallas Stars"))
            add(5, "Network", guide("UEFA Champions League: Manchester City vs Juventus"))
            add(6, "Network", guide("UEFA Champions League: Juventus vs Man City", laterLeg.start))
            add(7, "UCL: Manchester City vs Juventus")
            add(8, "UCL: Manchester City vs Juventus 17:00")
            add(9, "MLS Next: Manchester City vs Juventus")
        }
        assertEquals(listOf(listOf(1L, 2L), listOf(5L), listOf(6L, 8L)), list.map { it.ids() })
    }

    @Test fun partialBaseballScheduleStillFindsSecondGameWhenItsDateIsKnown() {
        val early = samples[7].first
        val late = early.copy(id = "late", start = kickoff + 4 * HOUR)
        val list = sportsDay(early) {
            add(1, "MLB Yankees at Red Sox")
            add(2, "MLB: Boston Red Sox vs New York Yankees 17:00")
            add(3, "MLB: Yankees @ Red Sox 13:00")
            add(4, "Network", guide("MLB: New York Yankees vs Boston Red Sox", late.start))
            add(5, "Network", guide("MLB: Yankees vs Red Sox", kickoff + 1800))
        }
        assertEquals(listOf(3L), list.single { !it.event.local }.ids())
        val second = list.single { it.event.local }
        assertEquals(listOf(2L, 4L), second.ids())
        assertTrue(equivalentSportsEvent(second.event, late))
    }

    @Test fun finishedFirstGameDoesNotHandItsChannelsToTheSecondGame() {
        val early = samples[7].first.copy(status = SportsStatus.FINAL)
        val late = samples[7].first.copy(id = "late", start = kickoff + 4 * HOUR)
        val list = sportsDay(early, late, now = kickoff + 3 * HOUR) {
            add(1, "MLB 01 - New York Yankees vs Boston Red Sox (Game 1)")
            add(2, "MLB 02 - New York Yankees vs Boston Red Sox (Game 2)")
            add(3, "MLB 03 - New York Yankees vs Boston Red Sox")
            add(4, "MLB 01 - New York Yankees vs Boston Red Sox (Game 1) 17:00")
            add(5, "MLB 02: Yankees vs Red Sox 17:00")
        }
        assertTrue(list.first().feeds.isEmpty())
        assertEquals(listOf(2L, 5L), list.last().ids())
    }

    @Test fun daylightSavingAndStaleClocksDoNotGetGuessedFromRegion() {
        fun time(value: String) = java.time.Instant.parse(value).epochSecond
        val from = time("2026-03-08T05:00:00Z")
        val until = time("2026-03-09T04:00:00Z")
        assertNull(localFeedStart("02:30 03/08", eastern, from, until, from))
        assertEquals(from + 2 * HOUR, localFeedStart("03:00 03/08", eastern, from, until, from))
        assertEquals(0L, localFeedStart("US 03:00 03/08", null, from, until, from))
        val start = time("2026-11-01T04:00:00Z")
        assertEquals(0L, localFeedStart("01:00 11/01", eastern, start, start + 25 * HOUR, start))
        assertEquals(kickoff, localFeedStart("13:00 ET 12/20", ZoneOffset.UTC, kickoff, kickoff + HOUR, kickoff))
        assertNull(localFeedStart("12/21 23:00", null, kickoff - 18 * HOUR, kickoff + 6 * HOUR, kickoff))
        assertNull(localFeedStart("22:00 ET", null, kickoff - 18 * HOUR, kickoff + 6 * HOUR, kickoff))
    }
}
