package org.siloserver.silo.tv.ui.screens.livetv

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrStatus

class DvrLibraryTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private val channel = DvrChannel("lineup", 5, "One", "Test")
    private val start = LocalDateTime.of(2027, 1, 1, 17, 0).dvrInstant(zone)!!
    private val row = DvrAiring(DvrProgram(channel, start, start + 3600, "Daily"), DvrDestination(), start - 5)

    @Test fun activeAndRecentAreSeparateFromFutureAndSkipped() {
        val recent = row.copy(id = "stopped", status = DvrStatus.Stopped)
        val hidden = recent.copy(id = "deleted", hidden = true)
        val active = row.copy(id = "writing", status = DvrStatus.Reconnecting, start = start - 10)
        val missed = row.copy(id = "missed", status = DvrStatus.Missed, start = start + 10)
        val next = row.copy(id = "next", status = DvrStatus.Attention, start = start + 20)
        val skipped = row.copy(id = "skipped", status = DvrStatus.Skipped)
        val saved = listOf(recent, hidden, missed, next, skipped, row, active)
        assertEquals(listOf(active, missed, recent), saved.visibleAirings(scheduled = false))
        assertEquals(listOf(row, next), saved.visibleAirings(scheduled = true))
    }

    @Test fun filterKeepsSourceAndDateLocalEvenWhenChannelIdsCollide() {
        val day = LocalDate.of(2027, 1, 1)
        val filter = DvrFilter(channel = channel, date = day, status = DvrStatus.Pending)
        assertTrue(filter.accepts(row, zone))
        assertFalse(filter.accepts(row, ZoneId.of("UTC")))
        assertFalse(filter.accepts(row.copy(status = DvrStatus.Starting), zone))
        assertFalse(filter.accepts(row.copy(program = row.program.copy(channel = channel.copy(playlist = "copy"))), zone))
        assertTrue(filter.accepts(row.copy(program = row.program.copy(channel = channel.copy(name = "Renamed"))), zone))
    }

    @Test fun restoreByIdThenByNearestIndex() {
        val shelf = DvrShelf().apply { lastId = "second"; lastIndex = 1 }
        assertEquals(2, shelf.nearest(listOf("active", "first", "second")))
        assertEquals(1, shelf.nearest(listOf("first", "third")))
        assertEquals(0, shelf.nearest(listOf("first")))
        assertEquals(-1, shelf.nearest(emptyList()))
    }

    @Test fun overlapUsesEffectiveTimesForArmedTimersAndTheirSubscriptionAliases() {
        val padded = row.copy(end = row.end + 1800, status = DvrStatus.Scheduled)
        val alias = row.copy(id = "alias", start = row.end, end = row.end + 3600,
            program = row.program.copy(channel = channel.copy(playlist = "second")))
        val active = alias.copy(id = "active", status = DvrStatus.Recording)
        val skipped = alias.copy(id = "skipped", status = DvrStatus.Skipped)
        val blocked = alias.copy(id = "blocked", status = DvrStatus.Attention, issue = DvrIssue.Authorization)
        val adjacent = alias.copy(id = "adjacent", start = padded.end)
        val library = DvrLibrary(airings = listOf(padded, alias, active, skipped, blocked, adjacent))
        assertTrue(library.overlapsFor(padded) { a, b -> a.program.channel.same(b.program.channel) }.none())
        assertEquals(listOf(alias, active), library.overlapsFor(padded) { _, _ -> true }.toList())
        assertTrue(library.overlapsFor(row) { _, _ -> true }.none())
        assertTrue(library.overlapsFor(blocked) { _, _ -> true }.none())
    }

    @Test fun noSilentSpringJumpAndFirstFallOccurrence() {
        assertNull(LocalDateTime.of(2027, 3, 14, 2, 30).dvrInstant(zone))
        val fall = LocalDateTime.of(2027, 11, 7, 1, 30)
        val first = LocalDateTime.of(2027, 11, 7, 8, 30).dvrInstant(ZoneId.of("UTC"))
        assertEquals(first, fall.dvrInstant(zone))
    }

    @Test fun defaultManualTimerCrossesMidnightUsingLocalDates() {
        val now = LocalDateTime.of(2026, 12, 31, 22, 51).dvrInstant(zone)!!
        val next = dvrManualProgram(channel, now, zone)
        assertEquals(LocalDateTime.of(2026, 12, 31, 23, 0), dvrLocal(next.start, zone))
        assertEquals(LocalDateTime.of(2027, 1, 1, 0, 0), dvrLocal(next.end, zone))
        assertFalse(next.guide)
    }
}
