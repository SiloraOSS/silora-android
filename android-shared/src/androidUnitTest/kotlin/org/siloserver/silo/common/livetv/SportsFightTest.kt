package org.siloserver.silo.common.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SportsFightTest {
    private val main = SportsBout(SportsParticipant("Justin Gaethje"), SportsParticipant("Paddy Pimblett"),
        segment = "Main card")
    private val undercard = SportsBout(SportsParticipant("Alex Example"), SportsParticipant("Bruce Bravo"))
    private val ufc = SportsEvent("u", "UFC", kickoff, "UFC 324 Gaethje vs Pimblett",
        bouts = listOf(main, undercard), segments = listOf(
            SportsSegment("Early prelims", kickoff - 4 * 3600L),
            SportsSegment("Prelims", kickoff - 2 * 3600L),
            SportsSegment("Main card", kickoff),
        ))
    private val night = SportsEvent("fn", "UFC", kickoff, "UFC Fight Night 266 Bautista vs Oliveira")
    private val zuffa = SportsEvent("zub", "BOXING", kickoff, "Zuffa Boxing 1 Walsh vs Ocampo")
    private val boxing = SportsEvent("box", "BOXING", kickoff, "Amanda Serrano vs Reina Tellez")

    @Test fun aSpecialUfcSeriesKeepsItsNumberAndOpponentsWhenTheProviderPrefixesTheSport() {
        val special = SportsEvent("freedom", "UFC", kickoff, "UFC Freedom 250 Topuria vs Gaethje")
        val ppv = SportsEvent("ppv", "UFC", kickoff, "UFC 250 Nunes vs Spencer")
        val rows = sportsDay(special, ppv, now = kickoff - 3600) {
            add(1, "Station", guide("UFC: UFC Freedom 250 Topuria vs Gaethje"))
            add(2, "UFC Freedom 250 • Main Card")
            add(3, "UFC 250: Nunes vs Spencer")
            add(4, "UFC Freedom 250: Topuria vs Taylor")
            add(5, "UFC Freedom 250 (Encore)")
            add(6, "UFC 250: Topuria vs Gaethje")
        }
        val card = rows.single { it.event.id == special.id }
        assertEquals(listOf(1L, 2L), card.ids())
        assertEquals("Main card", card.feeds[1].segment)
        assertEquals(listOf(3L), rows.single { it.event.id == ppv.id }.ids())
        assertEquals(2, rows.size)
    }

    @Test fun aTrailingSlotSeparatorIsNotATitle() {
        val rows = sportsDay {
            (1L..30L).forEach { add(it, "UFC $it:") }
            add(31, "UFC 31: UFC 359 Prelims")
            add(32, "UFC 32 |")
            add(33, "UFC 33 -")
            add(34, "UFC 34:")
            add(35, "UFC 35: UFC 359 Main Card")
        }
        assertEquals(listOf("UFC 359"), rows.map { it.event.title })
        assertEquals(listOf(31L, 35L), rows.single().ids())
    }

    @Test fun emptyNumberedSlotsCannotInventFightsOrRenameTheCardAfterTheSlot() {
        val slots = sportsDay {
            (1L..30L).forEach { add(it, "UFC $it") }
            add(31, "UFC 31 HD")
            add(32, "UFC 32 | 1:00 PM")
        }
        assertEquals(emptyList(), slots)
        val standalone = sportsDay {
            add(22, "UFC 323", guide("News"))
            add(23, "UFC 324", playlist = "second")
            add(24, "UFC 325", guide("News"))
        }
        assertEquals(listOf(23L), standalone.single { it.event.title == "UFC 324" }.ids())
        val mixed = sportsDay(ufc, now = kickoff - 3 * 3600) {
            add(1, "UFC 324")
            add(2, "UFC 2 | UFC 324 Prelims")
            add(3, "UFC 3", guide("UFC 324: Main card"))
            add(4, "UFC 4 | UFC Fight Night 267: Vega vs Okada")
            add(5, "UFC 5", guide("UFC 340"))
            add(6, "UFC 340")
            add(7, "UFC 324 or UFC 326")
        }
        assertEquals(listOf(1L, 2L, 3L), mixed.single { it.event.id == ufc.id }.ids())
        assertEquals("Prelims", mixed.single { it.event.id == ufc.id }.feeds[1].segment)
        assertEquals(listOf(4L), mixed.single { it.event.title.startsWith("UFC Fight Night 267") }.ids())
        assertEquals(listOf(5L, 6L), mixed.single { it.event.title == "UFC 340" }.ids())
        assertEquals(3, mixed.size)
    }

    @Test fun aLoopOrAnEncoreCannotSupplyALiveFightFeedEvenWithTheSameTitle() {
        val listing = guide("UFC 324")
        val matches = sportsDay(ufc) {
            add(1, "PPV", listing)
            add(2, "24/7 | UFC", listing)
            add(3, "UFC Fight Pass", guide("UFC 324 (Encore)"))
            add(4, "Fight Channel", guide("UFC 324 (Reair)"))
            add(5, "24 / 7 • Boxing", guide("Boxing: Adams vs Reed"))
            add(6, "Station", guide("UFC 322", desc = "Repeat of last week's fight"))
            add(7, "UFC Fight Night 24", guide("UFC Fight Night 24"))
        }
        assertEquals(listOf(1L), matches.single { it.event.id == ufc.id }.ids())
        assertEquals(listOf(7L), matches.single { it.event.local }.ids())
    }

    @Test fun bareAliasesNeedBothFightersOnOneUnambiguousActiveCard() {
        val bout = SportsBout(SportsParticipant("Zoë O'Neal", aliases = setOf("Lady Blue")),
            SportsParticipant("Kira West", aliases = setOf("Sun Ray")))
        val event = boxing.copy(title = "Arena", bouts = listOf(bout))
        val matcher = FightMatcher(listOf(event), kickoff - 60)
        val row = guide("Sun Ray @ Lady Blue")
        assertEquals(event, matcher.program("Station", row, listOf(row))?.first)
        assertEquals(event, matcher.channel("O’Neal at West", emptyList(), eastern, null)?.first)
        assertNull(matcher.channel("Lady Blue vs East", emptyList(), eastern, null))
        val second = event.copy(id = "second", league = "UFC")
        val ambiguous = FightMatcher(listOf(event, second), kickoff - 60)
        assertNull(ambiguous.program("Station", row, listOf(row)))
        assertEquals(second, ambiguous.channel("UFC: Lady Blue vs Sun Ray", emptyList(), eastern, null)?.first)
    }

    @Test fun repeatedNumberedCardRetainsEachChannelsOwnSegmentAndConflictingWindow() {
        val matcher = FightMatcher(listOf(ufc.copy(segments = emptyList()), zuffa), kickoff - 60)
        val row = guide("UFC 324", kickoff + 60)
        val conflict = guide("Series", kickoff - 240, duration = 300)
        val raw = "UFC324: Main Card"
        assertEquals("Main card", matcher.program(raw, row, listOf(row))?.second?.segment)
        assertNull(matcher.program(raw, row, listOf(conflict, row)))
        assertEquals("Prelims", matcher.program("UFC 324 Prelims", row, listOf(row))?.second?.segment)
        assertNull(matcher.program("UFC 323 Main Card", row, listOf(row))?.second?.segment)
        assertEquals("Main card", matcher.program(raw, row.copy(), listOf(row))?.second?.segment)
        assertEquals(zuffa, matcher.channel("Zuffa Boxing1", emptyList(), eastern, null)?.first)
    }

    @Test fun promotionNumberBothOpponentsAndSegmentEvidenceRemainDistinct() {
        val events = sportsDay(ufc, night, zuffa, boxing, now = kickoff - 5 * 3600) {
            add(1, "US | UFC 324: Early Prelims")
            add(2, "PPV | UFC 324 Prelims")
            add(3, "UFC 324 Gaethje vs Pimblett - Main Card UHD")
            add(4, "World Sports", guide("UFC 324: Prelims", kickoff - 7200))
            add(5, "PPV | UFC Fight Night 266: Bautista vs Oliveira")
            add(6, "PPV | UFC 266")
            add(7, "US | Zuffa Boxing 1: Undercard")
            add(8, "Boxing: Ocampo vs Walsh")
            add(9, "Amanda Serrano vs Reina Tellez")
            add(10, "Station", guide("Boxing", desc = "Reina Téllez vs Amanda Serrano"))
            add(11, "UFC")
            add(12, "PPV 04")
            add(13, "Boxing")
            add(14, "LIVE | UFC Fight Night")
            add(15, "Serrano")
            add(16, "UFC 324 Highlights")
            add(17, "Boxing 01")
            add(18, "US PPV", guide("UFC 324 Early Prelims", kickoff + 3600))
            add(19, "Special", guide("UFC 324", desc = "Replay"))
            add(20, "UFC 324", guide("News"))
        }
        val matches = events.filterNot { it.event.local }
        assertEquals(listOf(1L, 2L, 3L, 4L), matches[0].ids())
        assertEquals(listOf("Early prelims", "Prelims", "Main card", "Prelims"),
            matches[0].feeds.map { it.segment })
        assertEquals(listOf(5L), matches[1].ids())
        assertEquals(listOf(7L, 8L), matches[2].ids())
        assertEquals(listOf(9L, 10L), matches[3].ids())
        assertEquals(listOf(6L), events.single { it.event.local }.ids())
    }

    @Test fun replacingAnOpponentCannotReuseAPreviousSlotOrResurrectACanceledFight() {
        val changed = ufc.copy(title = "UFC 324 Gaethje vs Taylor", bouts = listOf(
            main.copy(status = SportsStatus.CANCELED),
            main.copy(second = SportsParticipant("New Taylor")),
        ))
        val events = sportsDay(changed) {
            add(1, "UFC 324: Gaethje vs Pimblett")
            add(2, "UFC 324: Gaethje vs Taylor")
            add(3, "UFC 324")
            add(4, "UFC PPV", guide("UFC 324: Justin Gaethje vs Paddy Pimblett"))
            add(5, "UFC PPV", guide("UFC 324: Justin Gaethje vs New Taylor"))
            add(6, "UFC 324: Canceled")
            add(7, "UFC 324: Taylor")
            add(8, "UFC", guide("UFC 324", desc = "Justin Gaethje vs Paddy Pimblett"))
            add(9, "UFC: Justin Gaethje vs Paddy Pimblett")
        }
        assertEquals(listOf(2L, 3L, 5L, 7L), events.single().ids())
        assertFalse(equivalentSportsEvent(ufc, changed))
    }

    @Test fun localCardWithNoFightListKeepsSegmentsAndNeverClaimsASpecificBout() {
        val events = sportsDay(now = kickoff - 3 * 3600) {
            add(1, "US PPV | UFC 337 Early Prelims", zone = null)
            add(2, "UFC 337: Main Card", zone = null)
            add(3, "UFC 337", zone = null)
            add(4, "UFC 337 replay")
            add(5, "Boxing: Main Card")
            add(6, "Combat Sports", guide("UFC 337: Prelims", kickoff - 2 * 3600))
        }
        val listing = events.single()
        assertEquals(listOf(1L, 2L, 3L, 6L), listing.ids())
        assertTrue(listing.event.bouts.isEmpty())
        assertEquals(SportsStatus.UNKNOWN, listing.event.status)
        assertEquals("UFC 337", listing.event.title)
        assertEquals(listOf("Early prelims", "Main card", null, "Prelims"), listing.feeds.map { it.segment })
    }

    @Test fun boxingWithoutAServiceUsesNamedCardsAndGroupsExplicitSegments() {
        val events = sportsDay {
            add(1, "Zuffa Boxing 1: Walsh vs Ocampo")
            add(2, "Zuffa Boxing 1 | Main Card")
            add(3, "UK | Boxing: Amanda Serrano vs Reina Tellez")
            add(4, "Combat", guide("Boxing: Amanda Serrano vs Reina Tellez"))
            add(5, "U-Next Boxing 8: Prelims")
            add(6, "Combat", guide("Boxing"))
            add(7, "PPV")
        }
        assertEquals(3, events.size)
        assertEquals(listOf(1L, 2L), events.single { it.event.title.startsWith("Zuffa") }.ids())
        assertEquals(listOf(3L, 4L), events.single { "Serrano" in it.event.title }.ids())
        assertEquals(listOf(5L), events.single { it.event.title.startsWith("U-Next") }.ids())
        assertTrue(events.all { it.event.status == SportsStatus.UNKNOWN })
    }

    @Test fun rematchesAndASecondCardSharingOneNameStillNeedBothOpponents() {
        val rematch = boxing.copy(id = "rematch", start = kickoff + 3 * 3600)
        val other = SportsEvent("another", "BOXING", kickoff, "Amanda Serrano vs Example Opponent")
        val list = sportsDay(boxing, rematch, other) {
            add(1, "US | Boxing: Serrano vs Tellez", zone = null)
            add(2, "US | Boxing: Serrano vs Tellez 13:00 ET", zone = null)
            add(3, "US | Boxing: Serrano vs Tellez 16:00 ET", zone = null)
            add(4, "Boxing: Serrano")
            add(5, "Boxing: Amanda Serrano vs Example Opponent")
            add(6, "US", guide("Amanda Serrano vs Reina Tellez II"))
            add(7, "Boxing: Amanda Serrano vs Reina Tellez III")
        }
        assertEquals(listOf(2L, 3L, 5L), list.map { it.ids().single() })
        assertFalse(equivalentSportsEvent(boxing, rematch))
    }

    @Test fun conflictingOpponentsOnANumberedLocalCardNeverShareAKeyOrFeed() {
        fun SportsDiscovery.disputed() {
            add(1, "UFC 324: Gaethje vs Pimblett", zone = null)
            add(2, "UFC 324: Gaethje vs Taylor", zone = null)
        }
        assertTrue(sportsDay { disputed() }.isEmpty())
        val list = sportsDay {
            add(3, "UFC 324", zone = null)
            disputed()
        }
        assertEquals("UFC 324", list.single().event.title)
        assertEquals(listOf(3L), list.single().ids())
        assertTrue(list.single().event.bouts.isEmpty())
        val confirmed = sportsDay(ufc) { disputed() }
        assertEquals(listOf(1L), confirmed.single().ids())
    }

    @Test fun rollingListingsOverrideStartedSegmentsButNotAnUpcomingMainCard() {
        val now = kickoff - 3600L
        val current = guide("Local News", now - 300, duration = 600L)
        val past = guide("Local News", now - 900, duration = 300L)
        for (status in listOf(SportsStatus.SCHEDULED, SportsStatus.LIVE)) {
            val listing = sportsDay(ufc.copy(status = status), now = now) {
                add(1, "UFC 324 Prelims", current)
                add(2, "UFC 324 Prelims", past)
                add(3, "UFC 324 Main Card", current)
            }.single()
            assertEquals(listOf(2L, 3L), listing.ids(), status.name)
        }
    }

    @Test fun successiveSegmentListingsRetainTheirTimeAndFeedWithoutClaimingExpiredCoverage() {
        val card = ufc.copy(segments = emptyList())
        fun SportsDiscovery.rows() {
            add(1, "UFC 324: Prelims", guide("UFC 324"))
            add(2, "UFC 324", guide("UFC 324", desc = "Early Prelims"))
            add(3, "PPV", guide("UFC 324 Prelims", kickoff - 7200))
            add(4, "World Sports", guide("UFC 324 Prelims", kickoff - 7200), guide("UFC 324 Main card"))
            add(5, "UFC 324 Prelims", guide("UFC 324 Prelims", kickoff - 7200))
        }
        val before = sportsDay(card) { rows() }.single()
        assertEquals(listOf("Prelims", "Early prelims", "Prelims", "Prelims · Main card", "Prelims"),
            before.feeds.map { it.segment })
        val later = sportsDay(card, now = kickoff + 3600) { rows() }.single()
        assertEquals(listOf(1L, 2L, 4L), later.ids())
        assertEquals("Main card", later.feeds.last().segment)
        val afterStart = sportsDay(ufc, now = kickoff + 60) {
            add(1, "UFC 324 Early prelims")
            add(2, "UFC 324 Prelims")
            add(3, "UFC 324 Main Card")
        }
        assertEquals(listOf(3L), afterStart.single().ids())
    }

    @Test fun localNumberedCardMayListDistinctFightersInSeparateSegments() {
        val card = sportsDay {
            add(1, "UFC 337: Early Prelims Alex Example vs Bruce Bravo")
            add(2, "UFC 337 Main Card: Justin Gaethje vs Paddy Pimblett")
        }.single()
        assertEquals(listOf(1L, 2L), card.ids())
        assertEquals(2, card.event.bouts.size)
    }

    @Test fun localRematchesAndDifferentFightersWithASharedSurnameKeepTheirOwnFeeds() {
        val cards = sportsDay {
            add(1, "PPV", guide("Boxing: Amanda Serrano vs Reina Tellez"))
            add(2, "PPV", guide("Boxing: Amanda Serrano vs Reina Tellez", kickoff + 4 * 3600))
            add(3, "Boxing: Serrano vs Tellez")
        }
        assertEquals(listOf(listOf(1L), listOf(2L)), cards.map { it.ids() })
        val distinct = sportsDay(boxing) {
            add(1, "Boxing: Amanda Serrano vs Reina Tellez")
            add(2, "Boxing: Other Serrano vs Different Boxer")
        }
        assertEquals(listOf(listOf(1L), listOf(2L)), distinct.map { it.ids() })
    }

    @Test fun bulletSeparatedSegmentsPreserveTheConfirmedStartAndNeverBorrowABoutTime() {
        val card = ufc.copy(start = kickoff - 4 * 3600)
        val market = boxing.copy(segments = listOf(
            SportsSegment("Undercard", kickoff - 3600), SportsSegment("Main card", kickoff),
        ))
        val rows = sportsDay(card, market, now = kickoff - 5 * 3600) {
            add(1, "UFC 324: Gaethje vs Pimblett • Early prelims")
            add(2, "Station", guide("UFC 324: Gaethje vs Pimblett · Main card"))
            add(3, "Station", guide("Boxing: Serrano vs Tellez • Undercard", kickoff - 3600))
            add(4, "Boxing: Serrano vs Tellez • Main card")
        }
        assertEquals(listOf("Early prelims", "Main card", "Undercard", "Main card"),
            rows.flatMap { it.feeds }.map { it.segment })
        assertEquals(kickoff - 4 * 3600, card.segmentStart("Early prelims"))
        assertEquals(kickoff, card.segmentStart("Main card"))
        assertNull(card.segmentStart("Undercard"))
        assertNull(card.copy(segments = card.segments + SportsSegment("Main Card", kickoff - 600)).segmentStart("Main card"))
        assertNull(card.copy(segments = emptyList(), bouts = listOf(main.copy(start = kickoff))).segmentStart("Main card"))
    }

    @Test fun distinctiveUnnumberedFightTitleRequiresATimedListingOrExplicitClock() {
        val event = SportsEvent("untitled", "BOXING", kickoff, "Boxing: Harbor Lights")
        fun SportsDiscovery.rows() {
            add(1, "Station", guide("Boxing: Harbor Lights", desc = "Harbor Boxing presents Boxing: Harbor Lights."))
            add(2, "Boxing: Harbor Lights")
            add(3, "Station", guide("Boxing: Harbor Lights Replay"))
            add(4, "Station", guide("Boxing: Fight Night"))
            add(5, "Station", guide("Boxing: World Championship"))
            add(6, "Station", guide("Boxing: Harbor"))
        }
        val remote = sportsDay(event) { rows() }.single()
        assertEquals(listOf(1L), remote.ids())
        val local = sportsDay { rows() }.single()
        assertEquals(listOf(1L), local.ids())
        assertTrue(equivalentSportsEvent(local.event, event))
        assertTrue(local.event.bouts.isEmpty())
    }

    @Test fun aLocalUndercardEndKeepsUntimedLaterCoverageAndDoesNotPlaceFightersInPrelims() {
        val cards = sportsDay(now = kickoff + 3600) {
            add(1, "Arena", guide("UFC 418: Vega vs Okada • Early prelims", kickoff - 7200))
            add(2, "UFC 418 • Prelims", zone = null)
            add(3, "UFC 418 • Main card", zone = null)
            add(4, "Other", guide("UFC 418: Vega vs Okada • Main card", kickoff), playlist = "second")
            add(5, "Ringside", guide("Boxing: Torres vs Quinn • Undercard", kickoff - 7200))
            add(6, "Boxing: Torres vs Quinn • Main card", zone = null)
        }
        val ufc = cards.single { it.event.league == "UFC" }
        assertEquals(listOf(3L, 4L), ufc.ids())
        assertEquals(listOf(SportsSegment("Main card", kickoff)), ufc.event.segments.filter { it.name == "Main card" })
        val boxing = cards.single { it.event.league == "BOXING" }
        assertEquals(listOf(6L), boxing.ids())
        assertNull(boxing.event.segmentStart("Main card"))
        assertNull(boxing.event.end)
        assertTrue(cards.all { it.event.bouts.single().segment == null })
    }

    @Test fun scheduledCardsRetainDistinctGuideTimesWithoutAssigningThemToFighters() {
        val event = ufc.copy(start = kickoff - 7200, segments = emptyList())
        fun SportsDiscovery.rows() {
            add(1, "UFC 324 • Prelims", zone = null)
            add(2, "UFC 324 • Main card", zone = null)
            add(3, "Other", guide("UFC 324: Gaethje vs Pimblett • Main card"), playlist = "second")
        }
        val before = sportsDay(event) { rows() }.single()
        assertEquals(listOf(1L, 2L, 3L), before.ids())
        assertEquals(kickoff, before.event.segmentStart("Main card"))
        assertNull(before.event.segmentStart("Prelims"))
        assertEquals(event.segments, before.event.segments)
        assertEquals(event.bouts, before.event.bouts)
        assertEquals(event.status, before.event.status)
        val current = sportsDay(event, now = kickoff) { rows() }.single()
        assertEquals(listOf(2L, 3L), current.ids())
    }

    @Test fun conflictingGuideTimesWrongOpponentsAndSupersededTimesCannotExpireAFeed() {
        val event = ufc.copy(start = kickoff - 7200, segments = emptyList())
        val wrong = sportsDay(event, now = kickoff + 60) {
            add(1, "UFC 324 • Prelims", zone = null)
            add(2, "Other", guide("UFC 324: Gaethje vs Taylor • Main card"))
            add(3, "Other", guide("UFC 324: Main card", kickoff + 7 * 3600))
        }.single()
        assertEquals(listOf(1L), wrong.ids())
        assertNull(wrong.event.segmentStart("Main card"))
        val conflicting = sportsDay(event, now = kickoff + 60) {
            add(1, "UFC 324 • Prelims", zone = null)
            add(2, "Other", guide("UFC 324: Main card"))
            add(3, "Other", guide("UFC 324: Main card", kickoff + 3600))
        }.single()
        assertEquals(listOf(1L, 2L, 3L), conflicting.ids())
        assertNull(conflicting.event.segmentStart("Main card"))
        val timed = event.copy(segments = listOf(SportsSegment("Main card", kickoff + 3600)))
        val official = sportsDay(timed, now = kickoff + 60) {
            add(1, "UFC 324 • Prelims", zone = null)
            add(2, "Other", guide("UFC 324: Main card"))
        }.single()
        assertEquals(listOf(1L), official.ids())
        assertEquals(kickoff + 3600, official.event.segmentStart("Main card"))
        val outOfOrder = sportsDay(timed, now = kickoff + 4500) {
            add(1, "UFC 324 • Main card", zone = null)
            add(2, "UFC 324 • Prelims", zone = null)
            add(3, "Other", guide("UFC 324: Prelims", kickoff + 4200))
        }.single()
        assertEquals(listOf(1L), outOfOrder.ids())
    }

    @Test fun aBroadcastMayContinueOverMidnightWithoutClaimingTheBoutsStatus() {
        val midnight = kickoff + 6 * 3600
        val after = ufc.copy(start = midnight - 1800, end = midnight + 3600, status = SportsStatus.LIVE,
            segments = emptyList())
        val events = sportsDay(after, from = midnight, now = midnight + 10) {
            add(1, "US PPV", guide("UFC 324", start = after.start))
            add(2, "UFC 324: Prelims 12-19 13:00")
        }
        assertEquals(listOf(1L), events.single().ids())
        assertEquals(SportsStatus.UNKNOWN, events.single().event.bouts.first().status)
        assertNull(events.single().event.bouts.first().start)
    }
}
