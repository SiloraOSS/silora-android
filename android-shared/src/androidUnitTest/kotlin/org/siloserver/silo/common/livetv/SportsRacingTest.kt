package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SportsRacingTest {
    private val day = "2026-12-20"
    private fun event(id: String, series: String, title: String, at: Long = kickoff) =
        SportsEvent(id, series, at, title, race = RaceSession(day, "2026"))
    private val cup = event("cup", "NASCAR_CUP", "Daytona 500")
    private val oreilly = event("o", "NASCAR_OREILLY", "United Rentals 300")
    private val truck = event("t", "NASCAR_TRUCK", "Fresh From Florida 250")

    @Test fun legacyNamesInChannelGroupAndTitleWorkOnStrictWithoutCrossingDivisions() = runBlocking {
        val aliases = mapOf(
            cup to listOf("NASCAR Cup", "Monster Energy NASCAR Cup Series", "Sprint Cup", "Nextel Cup",
                "Winston Cup", "NASCAR NCS"),
            oreilly to listOf("NASCAR O’Reilly Auto Parts Series", "O'Reilly Series", "O Reilly Series",
                "OReilly Series", "NASCAR Xfinity", "Xfinity Series", "Nationwide Series", "Busch Series",
                "Busch Grand National Series", "NASCAR NXS", "NASCAR NNS", "NASCAR NOAPS"),
            truck to listOf("NASCAR Truck Series", "NASCAR Trucks", "Craftsman Truck Series",
                "Camping World Truck Series", "Gander Outdoors Truck Series", "Gander RV and Outdoors Truck Series",
                "Gander RV & Outdoors Truck Series", "SuperTruck Series", "NASCAR NCTS", "NASCAR NCWTS"),
        )
        for ((target, names) in aliases) for (name in names) {
            val scanner = SportsDiscovery(aliases.keys.toList(), kickoff - 3600, kickoff + 7200, kickoff - 10,
                groups = mapOf("main" to mapOf("r" to name)))
            scanner.add(1, "Channel", guide("$name: ${target.title}"))
            scanner.add(2, "$name 02 | ${target.title} 18:00 UTC")
            val slot = LiveChannel(3, "03", groupId = "r", playlist = "main")
            scanner.visit(slot, listOf(guide(target.title)))
            scanner.add(4, "$name 04", guide(target.title))
            val rows = scanner.listings()
            assertEquals(3, rows.size, name)
            assertEquals(setOf(1L, 2L, 3L, 4L), rows.single { it.event == target }.ids().toSet(), name)
            assertTrue(rows.filter { it.event != target }.all { it.feeds.isEmpty() }, name)
            assertEquals(SportsChannelType.LeagueEvent, SportsFeed(slot, SportsEvidence.GuideTitle,
                SportsTiming.GuideStart).channelType(target, name), name)
        }
    }

    @Test fun oneSessionKeepsBothPlaylistFeedsAndMetadataCanArriveLater() {
        fun rows(vararg events: SportsEvent) = sportsDay(*events) {
            add(1, "Channel", guide("NASCAR Xfinity Series: United Rentals 300"))
            add(1, "Network", guide("O'Reilly Auto Parts Series: United Rentals 300"), playlist = "B")
            add(2, "NASCAR Xfinity Series | United Rentals 300 1PM ET", guide("Movie"))
            add(3, "Network", guide("NASCAR Xfinity Series: United Rentals 300 replay"))
        }
        val offline = rows().single()
        val online = rows(oreilly).single()
        assertTrue(offline.event.local)
        assertTrue(equivalentSportsEvent(online.event, offline.event))
        assertEquals(listOf("main", "B"), online.feeds.map { it.channel.playlist })
        assertEquals(online.feeds, offline.feeds)
        assertFalse(oreilly.sameBroadcastAs(oreilly.copy(title = "United Rentals 300 Qualifying")))
        assertFalse(oreilly.sameBroadcastAs(oreilly.copy(start = kickoff + 60)))
        assertFalse(oreilly.sameBroadcastAs(oreilly.copy(status = SportsStatus.CANCELED)))
    }

    @Test fun coverageCanPrecedeTheOfficialTimeWithoutLosingSelection() {
        fun scan(vararg scheduled: SportsEvent) = sportsDay(*scheduled) {
            add(1, "NXS 01", guide("NASCAR United Rentals 300", kickoff - 1800))
            add(2, "Network", guide("O'Reilly Series: United Rentals 300"))
        }
        val local = scan().single()
        val confirmed = scan(oreilly).single()
        assertTrue(equivalentSportsEvent(local.event, confirmed.event))
        assertEquals(listOf(1L, 2L), confirmed.ids())
        assertEquals(confirmed.feeds, local.feeds)
    }

    @Test fun sponsorsAndTimesCannotOverrideTheDivisionOrInventOpponents() {
        val race = cup.copy(title = "Xfinity 500")
        val results = sportsDay(race, oreilly, truck) {
            add(1, "FOX", guide("NASCAR Cup Series: Xfinity 500"))
            add(2, "Camping World Truck Series", guide("NASCAR Cup Series: Xfinity 500"))
            add(3, "Xfinity", guide("NASCAR at Daytona"))
            add(4, "NASCAR", guide("Kyle Busch interview"))
            add(5, "NASCAR Cup", guide("NASCAR Cup Series: Xfinity 500 Pre-Race"))
            add(6, "NASCAR Cup", guide("2024 NASCAR Cup Series: Xfinity 500"))
            add(7, "NASCAR Cup Series | Xfinity 500 1PM ET", guide("Truck Series 250"))
            add(8, "NASCAR", guide("ARCA: Xfinity 500"))
            add(9, "FOX", guide("NASCAR Xfinity 500"))
            add(10, "NASCAR Cup Series | Xfinity 500 18:10 UTC",
                guide("Movie").copy(start = kickoff - 3600, end = kickoff + 300))
        }
        assertEquals(listOf(1L, 9L), results.flatMap { it.ids() })
        assertEquals(3, results.size)
    }

    @Test fun missingCupQualifyingIsLocalWhileTheRaceAndOpenStaySeparate() {
        val allStar = cup.copy(title = "NASCAR All-Star Race")
        val open = cup.copy(id = "open", title = "NASCAR All-Star Open")
        val sponsor = cup.copy(id = "sponsor", title = "Straight Talk Wireless 500")
        val rows = sportsDay(allStar, open, sponsor) {
            add(1, "Network", guide("NASCAR Cup Series: All-Star Race"))
            add(2, "Network", guide("NASCAR Cup: All-Star Open"))
            add(3, "Network", guide("Sprint Cup: Straight Talk Wireless 500"))
            add(4, "Network", guide("NASCAR Cup Series Qualifying at Daytona"))
        }
        assertEquals(listOf(listOf(1L), listOf(2L), listOf(3L), listOf(4L)), rows.map { it.ids() })
        val local = rows.single { it.event.local }.event
        assertEquals("qualifying", local.raceSessionLabel())
        assertEquals("NASCAR_CUP", local.league)
        assertEquals("Daytona", local.raceMeeting())
    }

    @Test fun dateOnlyKeepsItsCalendarDayAndPerFeedTime() = runBlocking {
        val zone = ZoneId.systemDefault()
        val date = Instant.ofEpochSecond(kickoff).atZone(zone).toLocalDate()
        val from = date.atStartOfDay(zone).toEpochSecond()
        val unknown = cup.copy(start = 0, race = RaceSession(date.toString(), "2026", "Daytona Speedway"))
        val other = unknown.copy(id = "tomorrow", race = RaceSession(date.plusDays(1).toString(), "2026"))
        val scan = SportsDiscovery(listOf(unknown, other), from, from + 86400, kickoff - 60)
        scan.add(1, "TV", guide("NASCAR Cup Series: Daytona 500"))
        scan.add(2, "NASCAR Cup Series")
        scan.add(3, "Network", guide("NASCAR Cup Series: Daytona Speedway"))
        val listing = scan.listings().single()
        assertEquals(unknown, listing.event)
        assertEquals(kickoff, listing.feeds.single().coverageStart)
        assertFalse(unknown.sameBroadcastAs(cup))
    }

    @Test fun formulaOneUsesTheSessionAndMeetingAtEveryMatchingLevel() = runBlocking {
        val titles = listOf("Sprint Qualifying", "Sprint", "Qualifying", "", "Practice 2")
        val races = titles.mapIndexed { n, session -> event("$n", "F1", "Chinese Grand Prix $session".trim()) }
        for (level in SportsMatching.entries) {
            val scan = SportsDiscovery(races, kickoff - 3600, kickoff + 7200, kickoff - 60, matching = level)
            scan.add(1, "Network", guide("F1 China GP Sprint Qualifying"))
            scan.add(2, "F1 02 | Chinese Grand Prix Sprint 13:00 ET")
            scan.add(3, "Network", guide("Formula One: Chinese GP Qualifying"))
            scan.add(4, "Network", guide("Formula 1 Chinese Grand Prix"))
            scan.add(5, "Network", guide("F1 FP2"))
            scan.add(6, "F1", guide("Formula 2 Chinese GP"))
            scan.add(7, "F1 01")
            scan.add(8, "F1", guide("F1 Chinese GP Qualifying", desc = "Highlights"))
            scan.add(9, "Network", guide("Chinese GP Sprint and Qualifying"))
            scan.add(10, "F1", guide("F1 Academy Chinese Grand Prix"))
            assertEquals(listOf(listOf(1L), listOf(2L,9L), listOf(3L,9L), listOf(4L), listOf(5L)),
                scan.listings().map { it.ids() }, level.name)
        }
    }

    @Test fun testsPracticeAndQualifyingStayDistinctFromSupportClasses() {
        val sessions = listOf("Free Practice 1", "Practice", "Free Practice 2", "Qualifying 1", "Qualifying 2",
            "Sprint Race", "GP")
        val events = sessions.mapIndexed { i, part -> event("$i", "MOTOGP", "Spain $part") }
        val results = sportsDay(*events.toTypedArray()) {
            for ((i, part) in listOf("FP1", "Practice", "FP2", "Q1", "Q2", "Sprint", "GP").withIndex()) {
                add(i.toLong(), "Sports", guide("MotoGP Spain $part"))
            }
            add(10, "MotoGP", guide("Moto2 Spain GP"))
            add(11, "MotoGP", guide("Moto3 Spain Qualifying 1"))
        }
        assertEquals((0L..6L).map { listOf(it) }, results.map { it.ids() })
        for (status in listOf(SportsStatus.CANCELED, SportsStatus.POSTPONED, SportsStatus.FINAL)) {
            assertTrue(sportsDay(events.last().copy(status = status)) {
                add(1, "Channel", guide("MotoGP Spain GP"))
            }.single().feeds.isEmpty())
        }
    }

    @Test fun indyCarDoubleheaderCannotUseTimeAlone() {
        val parts = listOf("Fast Friday", "Qualifying 1", "Qualifying 2", "Qualifying 3")
        val events = parts.mapIndexed { i, part -> event("$i", "INDYCAR", "110th Running of the Indianapolis 500 $part") } +
            listOf(event("a", "INDYCAR", "Milwaukee First Qualifying"), event("b", "INDYCAR", "Milwaukee Second Qualifying"))
        val results = sportsDay(*events.toTypedArray()) {
            for ((i, part) in parts.withIndex()) add(i.toLong(), "Network", guide("IndyCar Indy 500 $part"))
            add(9, "IndyCar", guide("IndyCar Qualifying"))
            add(10, "Network", guide("Indy NXT Indy 500 Qualifying 1"))
        }
        assertEquals(listOf(listOf(0L), listOf(1L), listOf(2L), listOf(3L), emptyList(), emptyList()), results.map { it.ids() })
    }
}
