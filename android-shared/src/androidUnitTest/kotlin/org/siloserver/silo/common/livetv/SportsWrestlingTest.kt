package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SportsWrestlingTest {
    private val dynamite = SportsEvent("d", "AEW", kickoff, "AEW Dynamite #377 Holiday Bash")
    private val collision = SportsEvent("c", "AEW", kickoff, "AEW Collision #176 Holiday Bash")
    private val ppv = SportsEvent("p", "AEW", kickoff, "AEW Worlds End")

    @Test fun distinctShowsWithSameTimeAndSubtitleDoNotShareFeedsOrReplays() {
        val byId = sportsDay(dynamite, collision) {
            add(1, "US TBS", guide("All Elite Wrestling: Dynamite  ᴸᶦᵛᵉ"))
            add(1, "TSN 2", guide("AEW Dynamite", kickoff + 60), playlist = "second")
            add(3, "TNT", guide("AEW: Collision"))
            add(4, "TBS West", guide("All Elite Wrestling: Dynamite  ᴺᵉʷ", kickoff + 10800))
            add(5, "Local", guide("AEW Dynamite #376"))
            add(6, "AEW Collision #176", guide("Basketball"))
            add(7, "AEW 01 | Dynamite 1:00 PM ET")
            add(8, "AEW Dynamite 4:00 PM ET")
            add(9, "AEW Dynamite 24/7", guide("AEW Dynamite"))
            add(10, "US TNT", guide("AEW: Collision", desc = "Replay"))
        }.associate { it.event.id to it.ids() }
        assertEquals(mapOf("d" to listOf(1L, 1L, 7L), "c" to listOf(3L)), byId)
    }

    @Test fun ppvsUseOriginalNamesAndKeepLeadInsSeparate() {
        val zero = ppv.copy(id = "z", title = "AEW Worlds End Zero Hour", start = kickoff - 3600)
        val byId = sportsDay(ppv, zero, now = kickoff - 3601) {
            add(1, "UK DAZN 008 | All Elite Wrestling | AEW Worlds End 2026 (2026-12-20 18:00:05)", zone = ZoneOffset.UTC)
            add(2, "Network", guide("AEW PPV - World's End"))
            add(3, "PPV", guide("AEW Worlds End Zero Hour", kickoff - 3600, duration = 3600))
            add(4, "AEW Worlds End 2025")
            add(5, "AEW Worlds End (2026-12-17 18:00:00)", zone = ZoneOffset.UTC)
            add(6, "AEW 03 | Worlds End Zero Hour")
        }.associate { it.event.id to it.ids() }
        assertEquals(mapOf("p" to listOf(1L, 2L), "z" to listOf(3L, 6L)), byId)
    }

    @Test fun localOnlyFeedsNeedSpecificBroadcastEvidenceAndExpire() {
        val results = sportsDay {
            add(1, "Local", guide("All Elite Wrestling: Collision : San Antonio"))
            add(2, "Local", guide("AEW Collision"), playlist = "second")
            add(3, "LIVE EVENT 28 - 1PM ET AEW Saturday Tailgate Brawl")
            add(4, "AEW PPV")
            add(5, "Local", guide("WWE: Collision"), guide("Dynamite"), guide("All Elite Wrestling"),
                guide("AEW PPV"), guide("Upcoming: AEW Dynamite"), guide("AEW Dynamite: Highlights"),
                guide("AEW Full Gear replay"), guide("AEW Dynamite", kickoff - 10800))
        }
        assertTrue(results.all { it.event.local && it.event.status == SportsStatus.UNKNOWN })
        assertEquals(mapOf("AEW Collision" to listOf(1L, 2L), "AEW Saturday Tailgate Brawl" to listOf(3L)),
            results.associate { it.event.title to it.ids() })
        assertTrue(results.all { it.event.start == kickoff })
        assertTrue(equivalentSportsEvent(results.first { it.event.title == "AEW Collision" }.event, collision))
        assertFalse(dynamite.sameBroadcastAs(collision.copy(id = dynamite.id)))
    }

    @Test fun explicitPreShowsKeepTheirOwnFeedsWithOrWithoutASchedule() {
        val zero = ppv.copy(title = "AEW Worlds End Zero Hour")
        for (events in listOf(emptyList(), listOf(zero))) {
            val listings = sportsDay(*events.toTypedArray()) {
                add(1, "PPV", guide("AEW Worlds End Zero Hour (Pre-Show)"))
                add(2, "PPV", guide("AEW Worlds End Zero Hour", desc = "Pre-show"))
                add(3, "PPV", guide("AEW Worlds End Pre-show"))
                add(4, "PPV", guide("AEW Worlds End Zero Hour", desc = "Pre-show replay"))
                add(5, "PPV", guide("AEW Worlds End", desc = "Pre-show"))
            }
            assertEquals("AEW Worlds End Zero Hour", listings.single().event.title)
            assertEquals(listOf(1L, 2L), listings.single().ids())
        }
    }

    @Test fun datedNewYearsEveSlotsUseTheBroadcastDate() {
        val start = Instant.parse("2027-01-01T01:00:00Z").epochSecond
        val show = dynamite.copy(start = start)
        val matches = sportsDay(show, now = start - 60, from = start - 3600) {
            add(1, "AEW Dynamite 2026-12-31 8PM ET")
            add(2, "AEW Dynamite 2025-12-31 8PM ET")
            add(3, "AEW Dynamite 2027-12-31 8PM ET")
        }
        assertEquals(listOf(1L), matches.single().ids())
    }

    @Test fun finalAndCanceledShowsCannotReappearAsLocalMatches() = runBlocking {
        for (status in listOf(SportsStatus.CANCELED, SportsStatus.FINAL, SportsStatus.POSTPONED)) {
            val event = dynamite.copy(status = status)
            val scan = SportsDiscovery(listOf(event), kickoff - 3600, kickoff + 14400, kickoff)
            scan.add(1, "TBS", guide("AEW Dynamite"))
            scan.add(2, "AEW Dynamite 1PM ET")
            assertEquals(listOf(SportsListing(event, emptyList())), scan.listings())
        }
    }
}
