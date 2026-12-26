package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SportsFuzzyDiscoveryTest {
    private val game = SportsEvent(
        "game", "NFL", kickoff, "Kansas City Chiefs vs New England Patriots",
        SportsParticipant("Kansas City Chiefs"), SportsParticipant("New England Patriots"), SportsStatus.SCHEDULED,
    )

    private fun scan(
        matching: SportsMatching,
        events: List<SportsEvent> = listOf(game),
        visit: SportsDiscovery.() -> Unit,
    ) = runBlocking {
        val scanner = SportsDiscovery(events, kickoff - 3600, kickoff + 18_000, kickoff - 60, matching = matching)
        scanner.visit()
        scanner.listings()
    }

    @Test fun eachLevelAddsFeedsAndKeepsExactMatchesUnmarked() {
        val stations: SportsDiscovery.() -> Unit = {
            add(1, "Network", guide("MNF Patriots at Chiefs"))
            add(2, "Network", guide("SNF Patriots at Chiefs"))
            add(3, "Network", guide("TNF Chiefs vs Patriots"))
            add(4, "Network", guide("Prime Feed Patriots at Chiefs"))
            add(5, "Network", guide("Field Pass Patriots at Chiefs"))
            add(6, "Network", guide("NFL: Patriots take on Chiefs"))
            add(7, "Network", guide("NFL: Patriots vs Cheifs"))
            add(8, "Network", guide("NFL: Patri vs Chiefs"))
        }
        val default = sportsDay(game, visit = stations).single { it.event == game }
        assertEquals((1L..4L).toList(), default.ids().sorted())
        assertTrue(default.feeds.none { it.fuzzy })
        val levels = listOf(
            SportsMatching.Strict to 4L, SportsMatching.Flexible to 6L,
            SportsMatching.Relaxed to 7L, SportsMatching.Aggressive to 8L,
        )
        for ((level, last) in levels) {
            val listing = scan(level, visit = stations).single { it.event == game }
            assertEquals((1L..last).toList(), listing.ids().sorted(), level.name)
            assertEquals(default.ids().sorted(), listing.feeds.filterNot { it.fuzzy }.map { it.channel.id }.sorted(), level.name)
        }
    }

    @Test fun allowlistedHeadingsNeedExactOpponentsAndKeepTheNormalGuards() {
        val labels = listOf("MNF", "SNF", "TNF", "Prime Feed", "Special Feed", "4K", "Prime NextGen Stats",
            "MNF Playbook with Next Gen Stats", "On-Field with Pat McAfee", "MNF with Peyton and Eli",
            "MNF Field Pass with The Pat McAfee Show")
        for (mode in SportsMatching.entries) {
            val row = scan(mode) {
                labels.forEachIndexed { i, label ->
                    add(i.toLong() + 1, "Network", guide("$label Patriots at Chiefs"))
                    add(i.toLong() + 101, "NFL 01: $label Patriots at Chiefs (12.20 1:00 PM ET)")
                }
                add(201, "Network", guide("Prime Feed"))
                add(202, "Network", guide("MNF Chiefs"))
                add(203, "Network", guide("Replay Prime Feed Patriots at Chiefs"))
                add(204, "Network", guide("Prime Feed Patriots at Chiefs", kickoff + 901))
                add(205, "NFL 01: Prime Feed Patriots at Chiefs (12.20 1:00 PM ET)", guide("Local News"))
                add(206, "Network", guide("Other Feed Patriots at Chiefs"))
            }.single { it.event == game }
            assertEquals((1L..labels.size.toLong()).toList() + (101L..100L + labels.size).toList(), row.ids().sorted(), mode.name)
            assertTrue(row.feeds.none { it.fuzzy })
        }
    }

    @Test fun womensCollegeSuffixesAreExactOnlyForTheWomensGame() {
        val women = SportsEvent("w", "WNCAAB", kickoff, "Wyoming vs Boise",
            SportsParticipant("Wyoming"), SportsParticipant("Boise"))
        val men = women.copy(id = "m", league = "NCAAB")
        val pair = "Wyoming Women vs Boise Women"
        val channel = "WNCAAB 03: Wyoming Women's vs Boise Women’s 13:00 ET"
        for (level in SportsMatching.entries) {
            val rows = scan(level, listOf(men, women)) {
                add(1, "Network", guide(pair))
                add(2, channel)
                add(3, channel, guide(pair))
                add(4, "Network", guide("WBB: Wyoming vs Boise"))
                add(5, "Network", guide("College Basketball", desc = "Boise Womens at Wyoming"))
                add(6, "Network", guide("MBB: Wyoming vs Boise"))
                add(7, "Network", guide("Wyoming vs Boise"))
                add(8, channel, guide("Local News"))
                add(9, "Network", guide("Wyoming Women vs Boise State Women"))
                add(10, "Network", guide(pair, kickoff + 901))
            }
            val listing = rows.single { it.event == women }
            assertEquals((1L..5L).toList(), listing.ids().sorted(), level.name)
            assertTrue(listing.feeds.none { it.fuzzy }, level.name)
            assertEquals(channel, listing.feeds.single { it.channel.id == 2L }.channel.providerName)
            assertEquals(listOf(6L), rows.single { it.event == men }.ids(), level.name)
            assertEquals(2, rows.size, level.name)
        }
    }

    @Test fun broadcastDecorationsLeaveBothTeamsIntact() {
        val titles = listOf(
            "On-Field with Pat McAfee Patriots vs Chiefs",
            "MNF Field Pass with The Pat McAfee Show Patriots at Chiefs",
            "NFL: Prime NextGen Stats Patriots at Chiefs",
            "Patriots (Away) vs Chiefs (Home)",
            "Special Feed Patriots at Chiefs 4K",
        )
        val row = scan(SportsMatching.Flexible) {
            titles.forEachIndexed { i, title -> add(i.toLong() + 1, "Network", guide(title)) }
        }.single { it.event == game }
        assertEquals((1L..titles.size.toLong()).toList(), row.ids().sorted())
    }

    @Test fun sameNumberAcrossPlaylistsKeepsOneGameAndPrefersExactGuideEvidence() {
        val label = "NFL 01: Patriots vs Cheifs (12.20 1:00 PM ET)"
        val row = scan(SportsMatching.Relaxed) {
            add(1, label, zone = null)
            add(1, label, guide("MNF Patriots at Chiefs"), playlist = "second", zone = null)
            add(1, "Network", guide("NFL: Cheifs at Patriots"), playlist = "third")
        }.single()
        assertEquals(game, row.event)
        assertEquals(3, row.feeds.size)
        val feeds = row.feeds.associateBy { it.channel.playlist }
        assertEquals(mapOf("main" to true, "second" to false, "third" to true), feeds.mapValues { it.value.fuzzy })
        assertEquals(SportsTiming.ProviderClock, feeds.getValue("main").timing)
        assertEquals(SportsEvidence.GuideTitle, feeds.getValue("second").evidence)
    }

    @Test fun guideToleranceAndSlotOwnershipStillApplyAtTheHighestLevel() {
        val title = "NFL: Patriots take on Chiefs"
        val row = scan(SportsMatching.Aggressive) {
            add(1, "Station", guide(title, kickoff - 900))
            add(2, "Station", guide(title, kickoff + 900))
            add(3, "Station", guide(title, kickoff - 901))
            add(4, "Station", guide(title, kickoff + 901))
            add(5, "$title 13:00", zone = null)
            add(6, "$title 13:00 PT")
            add(7, "$title 13:00 ET", guide("Local News"))
            add(8, "Station", guide("Upcoming: $title"))
            add(9, "Station", guide(title, desc = "Replay"))
            add(10, "Station", guide("NFL GAME OVER Patriots take on Chiefs"))
            add(11, "Station", guide("Local News", duration = 300), guide(title, kickoff + 300))
        }.single()
        assertEquals(listOf(1L, 2L), row.ids())
        assertTrue(row.feeds.all { it.fuzzy && it.timing == SportsTiming.GuideStart })
    }

    @Test fun uniqueGameAndOneExactOpponentAreRequired() {
        val listing = scan(SportsMatching.Aggressive) {
            add(1, "Station", guide("NBA: Patriots take on Chiefs"))
            add(2, "Station", guide("Patri vs Chiefs"))
            add(3, "Station", guide("NFL: Patr take on Chiefs"))
            add(4, "Station", guide("NFL: Patroits take on Cheifs"))
            add(5, "Station", guide("NFL: Patriots take on Bills"))
        }.single()
        assertTrue(listing.feeds.isEmpty())
        val rematch = game.copy(id = "other", start = kickoff + 600)
        val ambiguous = scan(SportsMatching.Aggressive, listOf(game, rematch)) {
            add(1, "Station", guide("NFL: Patriots take on Chiefs", kickoff + 300))
        }
        assertTrue(ambiguous.all { it.feeds.isEmpty() })
    }

    @Test fun aBroadcastLabelDoesNotExcuseATypoOrAnExtraQualifier() {
        val stations: SportsDiscovery.() -> Unit = {
            add(1, "Network", guide("Prime Feed Patriots vs Cheifs"))
            add(2, "Network", guide("MNF Patriots vs Chie"))
            add(3, "Network", guide("NFL: Patriots (SD) take on Chiefs"))
            add(4, "Network", guide("Prime Feed Patriots vs Chiefs Game 2 Replay"))
            add(5, "Network", guide("NFL: Patriots take on Chiefs or Giants vs Jets"))
        }
        for (level in SportsMatching.entries) {
            val row = scan(level, visit = stations).single { it.event == game }
            assertEquals(if (level >= SportsMatching.Relaxed) listOf(1L) else emptyList(), row.ids(), level.name)
            assertTrue(row.feeds.all { it.fuzzy })
        }
    }

    @Test fun typoToleranceIsBoundedAndDoesNotMergeDoubleheaders() {
        val second = game.copy(id = "later", start = kickoff + 3 * 3600)
        val listings = scan(SportsMatching.Relaxed, listOf(game, second)) {
            add(1, "Station", guide("Patriots take on Chieffs"))
            add(2, "Station", guide("Patriots take on Chefs"))
            add(3, "Station", guide("Patriots take on Chieps"))
            add(4, "Station", guide("Patriots take on Cheifs", second.start))
            add(5, "Station", guide("Patriots take on Chiepss"))
            add(6, "Station", guide("Patriots take on Cheifs Game 2"))
        }
        assertEquals(listOf(1L, 2L, 3L), listings.single { it.event == game }.ids().sorted())
        assertEquals(listOf(4L), listings.single { it.event == second }.ids())
    }

    @Test fun sameCityAndAmbiguousPrefixesAreNotOpponents() {
        val giants = game.copy(id = "ny", title = "New York Giants vs New England Patriots",
            home = SportsParticipant("New York Giants"))
        val listings = scan(SportsMatching.Aggressive, listOf(giants)) {
            add(1, "Station", guide("NFL: New York take on Patriots"))
            add(2, "Station", guide("NFL: New York Jets take on Patriots"))
            add(3, "Station", guide("NFL: Giats take on Patriots"))
        }
        assertEquals(listOf(3L), listings.single { it.event == giants }.ids())
    }

    @Test fun locallyDiscoveredGamesStillRequireExactFeeds() {
        val row = scan(SportsMatching.Aggressive, emptyList()) {
            add(1, "Station", guide("NFL: Patriots vs Chiefs"))
            add(2, "Station", guide("NFL: Patriots take on Chiefs"), playlist = "second")
        }.single()
        assertTrue(row.event.local)
        assertEquals(listOf(1L), row.ids())
        assertFalse(row.feeds.single().fuzzy)
    }

    @Test fun fuzzyLabelsCannotResurrectAnUnavailableGameAsALocalFixture() {
        for (status in listOf(SportsStatus.CANCELED, SportsStatus.POSTPONED, SportsStatus.FINAL)) {
            val event = game.copy(status = status)
            val listing = scan(SportsMatching.Aggressive, listOf(event)) {
                add(1, "Station", guide("NFL: Cheifs vs Patriots"))
                add(2, "NFL 03: Patriots vs Cheifs (12.20 1:00 PM ET)")
            }.single()
            assertEquals(event, listing.event)
            assertTrue(listing.feeds.isEmpty(), status.name)
        }
    }
}
