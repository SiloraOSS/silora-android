package org.siloserver.silo.tv.dvr

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.ProviderLogin

class DvrReviewTest {
    private val now = 1_800_000_000L
    private val channel = DvrChannel("source", 1, "Channel", "Source")
    private val show = DvrProgram(channel, now + 60, now + 3600, "Episode")
    private val next = show.copy(start = now + 7200, end = now + 10800)
    private val disk = DvrDestination()
    private val usb = DvrSettings(DvrDestination("drive"), DvrPadding(1, 2))
    private val empty = DvrLibrary(settings = DvrSettings(disk))
    private val timer = DvrAiring(show, disk, now)
    private val rule = DvrRule(show, now, zone = "UTC")
    private val before = empty.replace(timer)

    private fun changed(block: () -> Unit) {
        assertEquals(DvrIssue.ReviewChanged, assertFailsWith<DvrFailure>(block = block).issue)
    }

    @Test fun destinationReviewSurvivesWriterProgressWithoutRevertingCheckpointsOrMovingActiveMedia() {
        val writer = timer.copy(id = "recording", status = DvrStatus.Recording, start = now - 60)
        val initial = before.replace(writer).index(DvrRecording(writer.id))
        val reviewed = DvrSchedule.settings(initial, usb, now)
        val token = DvrReviewToken(initial, reviewed)
        val media = DvrRecording(writer.id, listOf(DvrPart("part", 1880, 5000, writer.start)), resumeMs = 123)
        val progressed = initial.index(media)
        assertEquals(initial.reviewState(), progressed.reviewState())
        assertTrue(token.matches(progressed))
        val updated = token.checked(progressed, emptyMap(), null) { DvrSchedule.settings(it, usb, now + 1) }
        assertEquals(media, updated.recordings[writer.id])
        assertEquals(writer, updated.airing(writer.id))
        assertEquals(usb.destination, updated.reviewAirings(initial).single().destination)
        // A newly recovered index can pin a pending writer even before a
        // status update reaches the UI. Never silently move that writer.
        val recovered = progressed.index(DvrRecording(timer.id))
        changed { token.checked(recovered, emptyMap(), null) { DvrSchedule.settings(it, usb, now + 1) } }
    }

    @Test fun autonomousCorrectionsExpansionAndSettingsChangesInvalidateConfirmationBeforeAnyWrite() {
        val scheduled = DvrSchedule.saveRule(empty, rule, listOf(show), now)
        val reviewed = DvrSchedule.settings(scheduled, usb, now)
        val token = DvrReviewToken(scheduled, reviewed)
        fun refresh(vararg programs: DvrProgram) = DvrSchedule.reconcile(
            scheduled, listOf(DvrGuideRow(channel, programs.toList())), now,
        )
        val corrected = refresh(show.copy(start = show.start + 300, end = show.end + 300))
        val expanded = refresh(show, next)
        val reconfigured = DvrSchedule.settings(scheduled, DvrSettings(disk, DvrPadding(0, 4)), now)
        val skipped = DvrSchedule.skip(scheduled, scheduled.airings.single().id)
        for (state in listOf(corrected, expanded, reconfigured, skipped)) {
            assertFalse(token.matches(state))
            changed { token.checked(state, emptyMap(), null) { error("An obsolete proposal must never be applied") } }
            assertTrue(state.airings.all { it.destination == disk })
        }
        // Even without a repository emission the time boundary can change
        // which future timer would move to the chosen destination.
        changed { token.checked(scheduled, emptyMap(), null) { DvrSchedule.settings(it, usb, show.end) } }
    }

    @Test fun freshSeriesExpansionAllowsGeneratedIdsButRequiresTheSameEpisodesAndGuideRevision() {
        fun schedule(vararg programs: DvrProgram) = DvrSchedule.saveRule(empty, rule, programs.toList(), now)
        val reviewed = schedule(show, next)
        val token = DvrReviewToken(empty, reviewed, guideVersion = 4)
        val actual = token.checked(empty, emptyMap(), 4) { schedule(show, next) }
        assertNotEquals(reviewed.airings.first().id, actual.airings.first().id)
        assertEquals(listOf(show, next), actual.reviewAirings(empty, rule = rule).map { it.program })
        changed { token.checked(empty, emptyMap(), 5) { schedule(show, next) } }
        changed { token.checked(empty, emptyMap(), 4) { schedule(show, next.copy(start = next.start + 60)) } }
        changed { token.checked(empty, emptyMap(), 4) { schedule(show) } }
        changed { token.checked(empty, emptyMap(), 4) { schedule(show, next, next.copy(start = next.end, end = next.end + 60)) } }
    }

    @Test fun oneOffFollowsFreshGuideBeforeReviewAndRejectsALaterUnreviewedMove() {
        val moved = show.copy(start = show.start + 300, end = show.end + 300)
        val later = moved.copy(start = moved.start + 180, end = moved.end + 180)
        fun guide(listing: DvrProgram, stale: Boolean = false) =
            DvrGuideSnapshot(listOf(DvrGuideRow(channel, listOf(listing), stale)), null)
        val request = timer.copy(padding = DvrPadding(1, 2))
        val reviewed = empty.planAiring(request, guide(moved), now)
        val effective = reviewed.reviewAirings(empty, candidate = request).single()
        assertEquals(request.id, effective.id)
        assertEquals(show, effective.previous)
        assertEquals(moved, effective.program)
        assertEquals(moved.start - 60, effective.start)
        assertEquals(moved.end + 120, effective.end)
        val token = DvrReviewToken(empty, reviewed)
        assertEquals(reviewed, token.checked(empty, emptyMap(), null) { it.planAiring(request, guide(moved), now + 5) })
        changed { token.checked(empty, emptyMap(), null) { it.planAiring(request, guide(later), now + 5) } }
        val fallback = empty.planAiring(request, guide(moved, stale = true), now)
        assertEquals(show, fallback.airings.single().program)
        assertEquals(DvrIssue.None, fallback.airings.single().issue)
        assertEquals(show, empty.planAiring(request.copy(fixed = true), guide(moved), now).airings.single().program)
    }

    @Test fun contestedGuideCorrectionDoesNotTakeAnExistingTimerOrRetargetAnotherRule() {
        val moved = show.copy(start = show.start + 300, end = show.end + 300)
        val reserved = DvrAiring(moved, disk, now)
        val current = empty.replace(reserved).copy(rules = listOf(rule))
        val guide = DvrGuideSnapshot(listOf(DvrGuideRow(channel, listOf(moved, next))), null)
        val planned = current.planAiring(timer, guide, now)
        assertEquals(2, planned.airings.size)
        assertEquals(reserved, planned.airing(reserved.id))
        assertEquals(show, planned.airing(timer.id)?.program)
        assertEquals(DvrIssue.GuideChange, planned.airing(timer.id)?.issue)
        assertEquals(current.rules, planned.rules)
    }

    @Test fun recordNowCanStartLaterButCannotExtendOrSwitchWithoutReview() {
        val current = show.copy(start = now - 60)
        val request = DvrAiring(current, disk, now, immediate = true, start = now, end = now + 900)
        val reviewed = DvrSchedule.save(empty, request, now)
        val token = DvrReviewToken(empty, reviewed, willSwitch = true)
        val accepted = request.copy(allowSwitch = true, start = now + 3)
        val result = token.checked(empty, emptyMap(), null) { DvrSchedule.save(it, accepted, now + 4) }
        assertEquals(now + 4, result.airings.single().start)
        assertEquals(request.end, result.airings.single().end)
        changed { token.checked(empty, emptyMap(), null) { DvrSchedule.save(it, accepted.copy(end = request.end + 1), now + 4) } }
        changed { token.checked(empty, emptyMap(), null) { DvrSchedule.save(it, accepted, now - 1) } }
        val noSwitch = DvrReviewToken(empty, reviewed)
        changed { noSwitch.checked(empty, emptyMap(), null) { DvrSchedule.save(it, accepted, now + 4) } }
    }

    @Test fun newProviderAliasInvalidatesAnOldOverlapDecisionAndCatchesTheConflictingWindow() {
        val login = ProviderLogin("https://fixture.example", "subscriber", "fixture")
        val first = LivePlaylist(login, "First")
        val second = LivePlaylist(login.copy(address = "https://mirror.example"), "Mirror")
        val old = DvrSource.aliases(listOf(first))
        val fresh = DvrSource.aliases(listOf(first, second))
        val a = timer.copy(program = show.copy(channel = channel.copy(playlist = first.key)))
        val b = timer.copy(id = "other", program = show.copy(channel = channel.copy(playlist = second.key)))
        assertFalse(a.sharesConnection(b, old))
        assertTrue(a.sharesConnection(b, fresh))
        assertFalse(a.sharesConnection(b.copy(start = a.end), fresh))
        val token = DvrReviewToken(before, aliases = old)
        assertFalse(token.matches(before, fresh))
        changed { token.checked(before, fresh, null) { it } }
    }
}
