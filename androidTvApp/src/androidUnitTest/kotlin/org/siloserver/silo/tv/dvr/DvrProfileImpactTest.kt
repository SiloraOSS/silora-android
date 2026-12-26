package org.siloserver.silo.tv.dvr

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class DvrProfileImpactTest {
    private val now = 1_800_000_000L
    private val disk = DvrDestination()
    private val usb = DvrDestination("usb")
    private fun row(id: String, from: Int, until: Int, playlist: String = "main"): DvrAiring {
        val channel = DvrChannel(playlist, 1, "Station", "Lineup")
        return DvrAiring(DvrProgram(channel, now + from, now + until, "Show"), disk, now, id = id)
    }

    private fun library(vararg rows: DvrAiring) = DvrLibrary(airings = rows.toList())
    private val selected = row("review", 0, 60)
    private val other = row("other", 20, 80)
    private val two = mapOf("main" to 2)

    private fun DvrLibrary.conflicts(
        proposed: Collection<DvrAiring>,
        others: Collection<DvrLibrary>,
        limits: Map<String, Int?> = emptyMap(),
        aliases: Map<String, Set<String>> = emptyMap(),
    ) = otherProfileConflict(proposed, others, aliases, limits, now)

    @Test fun aliasesShareTheStrictestKnownCapacityAndUnknownGroupsAssumeOne() {
        val aliases = mapOf("main" to setOf("bridge"), "bridge" to setOf("mirror"))
        val mirror = row("mirror", 10, 70, "mirror")
        val theirs = listOf(library(other))
        val mine = library(mirror)
        assertFalse(mine.conflicts(listOf(mirror), theirs))
        assertTrue(mine.conflicts(listOf(mirror), theirs, aliases = aliases))
        assertTrue(mine.conflicts(listOf(mirror), theirs, mapOf("main" to null, "mirror" to 0), aliases))
        assertFalse(mine.conflicts(listOf(mirror), theirs, mapOf("main" to 2, "mirror" to null), aliases))
        assertTrue(mine.conflicts(listOf(mirror), theirs, mapOf("main" to 4, "bridge" to 1), aliases))
    }

    @Test fun onlySimultaneousUseDuringAnActualProposalCanTriggerTheOtherProfileWarning() {
        val long = row("proposal", 0, 240)
        val local = row("existing", 0, 90)
        val mine = library(local, long)
        val adjacent = row("theirs", 90, 160)
        assertFalse(mine.conflicts(listOf(long), listOf(library(adjacent)), two))
        assertTrue(mine.conflicts(listOf(long), listOf(library(adjacent.copy(start = now + 89))), two))
        assertFalse(mine.conflicts(listOf(long), listOf(library(row("after", 240, 300)))))
        assertFalse(mine.conflicts(listOf(long), listOf(library(row("past", -60, 0)))))
        assertFalse(mine.conflicts(listOf(long), listOf(library())))
        assertFalse(mine.conflicts(emptyList(), listOf(library(other))))
        val elsewhere = row("other proposal", 30, 120, "unrelated")
        assertFalse(mine.conflicts(listOf(elsewhere), listOf(library(other))))
    }

    @Test fun overlappingProposalsReplaceOldWindowsAndEachTicketCountsOnce() {
        val next = row("next", 55, 120)
        val mine = library(selected, next)
        val theirs = library(other)
        assertTrue(mine.conflicts(listOf(selected, next), listOf(theirs), two))
        val moved = next.copy(start = selected.end)
        assertFalse(mine.conflicts(listOf(selected, moved, moved), listOf(theirs, theirs), two))
        assertFalse(mine.conflicts(listOf(selected, next), listOf(mine), two))
        val shared = selected.copy(ruleIds = setOf("series", "manual"))
        assertFalse(library(shared).conflicts(listOf(shared, shared), listOf(theirs), two))
        val third = library(row("third", 25, 45))
        assertTrue(library(shared).conflicts(listOf(shared), listOf(theirs, third), two))
    }

    @Test fun eligibleAndActiveContendersCountButInactiveAndExpiredWindowsDoNot() {
        val mine = library(selected)
        for (status in listOf(DvrStatus.Starting, DvrStatus.Recording, DvrStatus.Finishing, DvrStatus.Reconnecting,
            DvrStatus.Pending, DvrStatus.Scheduled, DvrStatus.Attention)) {
            val issue = when (status) {
                DvrStatus.Attention -> DvrIssue.Conflict
                DvrStatus.Reconnecting -> DvrIssue.Network
                else -> DvrIssue.None
            }
            val row = other.copy(status = status, issue = issue)
            assertTrue(mine.conflicts(listOf(selected), listOf(library(row))))
        }
        val blocked = other.copy(status = DvrStatus.Attention, issue = DvrIssue.Authorization)
        for (row in listOf(blocked, blocked.copy(issue = DvrIssue.Source), blocked.copy(issue = DvrIssue.Timeout),
            other.copy(status = DvrStatus.Stopped), other.copy(status = DvrStatus.Completed),
            other.copy(status = DvrStatus.Skipped), other.copy(status = DvrStatus.Missed),
            other.copy(end = other.start), other.copy(hidden = true), row("ended", -60, 0))) {
            assertFalse(mine.conflicts(listOf(selected), listOf(library(row))))
            assertFalse(library().conflicts(listOf(row), listOf(mine)))
        }
    }

    private fun DvrLibrary.withSample(playlist: String = "main", bytes: Long = 60_000_000L): DvrLibrary {
        val history = row("history-$playlist", -120, -60, playlist).copy(status = DvrStatus.Completed)
        val sample = DvrRecording(history.id, listOf(DvrPart("file", bytes, 60_000, history.start)))
        return replace(history).index(sample)
    }

    @Test fun storageCountsEachAdditionalOverlappingWindowOnceOnTheSameVolume() {
        val next = row("next", 120, 180)
        val local = row("existing", 20, 70)
        val mine = library(selected, local, next).withSample()
        val proposals = listOf(selected, selected, next)
        val spans = row("spans", 50, 140)
        val running = row("live", -30, 30).copy(status = DvrStatus.Recording)
        val otherOwner = library(spans, running, row("between", 60, 120),
            other.copy(destination = usb), row("later", 180, 220),
            row("skipped", 20, 40).copy(status = DvrStatus.Skipped),
            row("disabled", 30, 50).copy(status = DvrStatus.Attention, issue = DvrIssue.Source))
            .withSample(bytes = 600_000_000L)
        // 120 seconds of proposals + 50 local + 90 spanning + 30 remaining.
        assertEquals(DvrEstimate(170_000_000L, true), mine.estimate(proposals, disk, now))
        assertEquals(DvrEstimate(290_000_000L, true),
            mine.estimate(proposals, disk, now, listOf(otherOwner, otherOwner)))
        assertEquals(DvrEstimate(230_000_000L, true), mine.estimate(selected, now, listOf(otherOwner)))
        assertEquals(DvrEstimate(0, true), mine.estimate(proposals, usb, now, listOf(otherOwner)))
    }

    @Test fun storageUsesOnlyTheReviewingProfilesSamplesAndKeepsKnownLowerBounds() {
        val mine = library(selected)
        val foreign = library(other).withSample()
        assertEquals(DvrEstimate(0, false), mine.estimate(selected, now, listOf(foreign)))
        val unknown = row("unmeasured", 30, 70, "another")
        val extra = library(unknown).withSample("another")
        val measured = mine.withSample()
        val lowerBound = measured.estimate(selected, now, listOf(foreign, extra))
        assertEquals(120_000_000L, lowerBound.minimum)
        assertNull(lowerBound.display)
        assertEquals(60_000_000L, measured.estimate(selected, now).display)
        // The destination edit supersedes this owner's old reservation.
        val moved = other.copy(destination = usb)
        val changed = measured.replace(other).estimate(listOf(selected, moved), disk, now, listOf(extra))
        assertEquals(DvrEstimate(60_000_000L, false), changed)
    }
}
