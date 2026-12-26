package org.siloserver.silo.tv.dvr

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test

class DvrScheduleTest {
    private val channel = DvrChannel("playlist", 1, "Station", "Lineup")
    private val disk = DvrDestination()
    private val library = DvrLibrary(settings = DvrSettings(disk))
    private val now = Instant.parse("2026-12-25T16:00:00Z").epochSecond
    private val program = DvrProgram(channel, now + 3600, now + 7200, "A  Match")
    private val series = DvrRule(program, now, zone = "UTC")
    private val request = DvrAiring(program, disk, now)
    private fun DvrProgram.shift(seconds: Long) = copy(start = start + seconds, end = end + seconds)
    private fun DvrLibrary.refresh(vararg shows: DvrProgram, stale: Boolean = false) =
        DvrGuideSnapshot(listOf(DvrGuideRow(channel, shows.toList(), stale)), null).apply(this, now)
    private fun schedule(show: DvrProgram = program) = DvrSchedule.save(library, request.copy(program = show), now)

    @Test fun oneAiringAcrossGuideSearchSeriesAndRefreshes() {
        val one = schedule()
        val duplicate = request.copy(id = dvrId(), created = now + 1)
        assertEquals(one, DvrSchedule.save(one, duplicate, now))
        val both = DvrSchedule.saveRule(one, series, listOf(program, program), now)
        val scheduled = both.airings.single()
        assertTrue(scheduled.independent)
        assertEquals(setOf(series.id), scheduled.ruleIds)
        assertEquals(request.id, scheduled.id)
        assertEquals(both, DvrSchedule.saveRule(both, series.copy(id = dvrId()), listOf(program), now))
        assertEquals(both, both.refresh(program, program).refresh(program))
        val fromRule = DvrSchedule.saveRule(library, series, listOf(program), now)
        val shared = DvrSchedule.save(fromRule, duplicate, now).airings.single()
        assertTrue(shared.independent)
        assertEquals(setOf(series.id), shared.ruleIds)
        assertEquals(fromRule.airings.single().id, shared.id)
    }

    @Test fun exactTitleOnlyWithinChannelAndPlaylistPreservesReruns() {
        val second = program.shift(7200).copy(title = " a\tMatch ")
        val rows = listOf(program, second, program.shift(3600).copy(title = "A Match 2027"),
            program.shift(10800).copy(title = "A Match S01E02"),
            program.copy(channel = channel.copy(playlist = "different")),
            program.copy(channel = channel.copy(id = 2)))
        val result = DvrSchedule.saveRule(library, series, rows, now)
        assertEquals(listOf(program, second), result.airings.map { it.program })
        assertEquals(rows[3].end, result.rules.single().through)
        val noMatches = DvrSchedule.saveRule(result, series.copy(program = program.copy(title = "Other")), rows, now)
        assertTrue(noMatches.airings.isEmpty())
        assertEquals(rows[3].end, noMatches.rules.single().through)
    }

    @Test fun seriesFiltersUseChosenLocalWeekdayAndWrapAcrossMidnight() {
        val nightly = series.copy(weekdays = setOf(5, 6), fromMinute = 22 * 60, untilMinute = 2 * 60)
        val evening = program.shift(5 * 3600)
        val midnight = evening.shift(2 * 3600)
        val late = midnight.shift(2 * 3600)
        val sunday = midnight.shift(86400)
        val rows = listOf(program, evening, midnight, late, sunday)
        val result = DvrSchedule.saveRule(library, nightly, rows, now)
        assertEquals(listOf(evening, midnight), result.airings.map { it.program })
        val edited = DvrSchedule.saveRule(result, nightly.copy(weekdays = setOf(6)), rows, now)
        assertEquals(result.airings.last().id, edited.airings.single().id)
    }

    @Test fun correctionKeepsIdentityAndPaddingButInvalidatesOldRevision() {
        val timer = DvrSchedule.save(library, request.copy(padding = DvrPadding(3, 30)), now)
        val moved = program.shift(900)
        val next = timer.refresh(moved, moved).airings.single()
        assertEquals(request.id, next.id)
        assertEquals(request.revision + 1, next.revision)
        assertEquals(program, next.previous)
        assertEquals(moved.start - 180, next.start)
        assertEquals(moved.end + 1800, next.end)
        assertFailsWith<IllegalArgumentException> { DvrSchedule.save(timer.refresh(moved), request, now) }
        // A sequence of small changes cannot walk the timer into a different episode.
        val drift = timer.refresh(program.shift(2400)).refresh(program.shift(3800)).airings.single()
        assertEquals(program.shift(2400), drift.program)
        assertEquals(DvrIssue.GuideChange, drift.issue)
    }

    @Test fun ambiguousOrRemovedListingsKeepOneFallbackButMissingCoverageDoesNotFlagIt() {
        val result = DvrSchedule.saveRule(library, series, listOf(program), now)
        val missing = result.refresh(program.shift(86400))
        assertEquals(result.airings.single(), missing.airings.first())
        val failed = result.refresh(program.shift(1200), stale = true)
        assertEquals(DvrIssue.GuideStale, failed.rules.single().issue)
        assertEquals(result.airings, failed.airings)
        val removed = result.refresh(program.copy(title = "Different"))
        assertEquals(DvrIssue.GuideChange, removed.airings.single().issue)
        val ambiguous = result.refresh(program.copy(end = program.start + 1800), program.copy(start = program.start + 1800))
        assertEquals(DvrIssue.GuideChange, ambiguous.airings.single().issue)
        assertEquals(program, ambiguous.airings.single().program)
        assertEquals(DvrIssue.None, ambiguous.refresh(program).airings.single().issue)
    }

    @Test fun originalAndCorrectedSlotsStayConsumedAfterSkipAndDelete() {
        val later = program.shift(7200)
        val scheduled = DvrSchedule.saveRule(library, series, listOf(program, later), now)
        val first = scheduled.airings.first()
        val second = scheduled.airings.last()
        val skipped = DvrSchedule.skip(scheduled, first.id)
        val saved = skipped.replace(second.copy(status = DvrStatus.Completed))
            .copy(recordings = mapOf(second.id to DvrRecording(second.id)))
        val refreshed = saved.refresh(program.shift(300), later.shift(-300))
        assertEquals(listOf(DvrStatus.Skipped, DvrStatus.Completed), refreshed.airings.map { it.status })
        val deleted = DvrSchedule.dismiss(refreshed, second.id)
        assertTrue(deleted.airing(second.id)!!.hidden)
        assertTrue(deleted.recordings.isEmpty())
        assertEquals(2, deleted.refresh(program, later).airings.size)
        assertEquals(saved.airings, DvrSchedule.stopRule(saved, series.id).airings)
        assertEquals(saved.recordings, DvrSchedule.stopRule(saved, series.id).recordings)
    }

    @Test fun fixedExceptionSurvivesARefreshAndAChangedDefault() {
        val next = program.shift(7200)
        val result = DvrSchedule.saveRule(library, series, listOf(program, next), now)
        val altered = program.shift(600).copy(guide = false)
        val edit = result.airings.first().copy(program = altered, fixed = true, padding = DvrPadding(0, 1))
        val edited = DvrSchedule.save(result, edit, now)
        val refreshed = edited.refresh(program.shift(1200), next)
        val changed = DvrSchedule.settings(refreshed, DvrSettings(disk, DvrPadding(1, 3)), now)
        assertEquals(2, changed.airings.size)
        assertEquals(altered, changed.airing(edit.id)?.program)
        assertEquals(altered.end + 60, changed.airing(edit.id)?.end)
        assertEquals(next.end + 180, changed.airings.single { it.id != edit.id }.end)
    }

    @Test fun mergedRulePaddingIsReversibleAndNeverMutatesTheWriter() {
        val timer = DvrSchedule.save(library, request.copy(padding = DvrPadding(5, 3)), now)
        val result = DvrSchedule.saveRule(timer, series.copy(padding = DvrPadding(1, 30)), listOf(program), now)
        val row = result.airings.single()
        assertEquals(program.start - 300, row.start)
        assertEquals(program.end + 1800, row.end)
        val independent = DvrSchedule.stopRule(result, series.id).airings.single()
        assertEquals(DvrPadding(5, 3), independent.padding)
        assertEquals(program.end + 180, independent.end)
        val active = result.replace(row.copy(status = DvrStatus.Recording))
        val changed = DvrSchedule.settings(active, DvrSettings(DvrDestination("usb"), DvrPadding(5, 10)), now)
        assertEquals(active.airings, changed.refresh(program.shift(300)).airings)
        assertEquals(active.airings, DvrSchedule.stopRule(changed, series.id).airings)
        assertFailsWith<IllegalArgumentException> { DvrSchedule.skip(active, row.id) }
        assertFailsWith<IllegalArgumentException> { DvrSchedule.dismiss(active, row.id) }
    }

    @Test fun manualAndSeriesAtTheSameTimeShareOnlyUntilTheSeriesMoves() {
        val manual = program.copy(guide = false, title = "Time slot")
        val timer = schedule(manual)
        val result = DvrSchedule.saveRule(timer, series, listOf(program), now)
        assertEquals(setOf(series.id), result.airings.single().ruleIds)
        val moved = result.refresh(program.shift(900))
        assertEquals(2, moved.airings.size)
        assertEquals(manual, moved.airing(request.id)?.program)
        assertTrue(moved.airing(request.id)!!.ruleIds.isEmpty())
        assertEquals(program.shift(900), moved.airings.single { !it.independent }.program)
        val back = moved.refresh(program)
        val together = back.airings.single()
        assertEquals(manual, together.program)
        assertEquals(setOf(series.id), together.ruleIds)
        assertEquals(request.id, together.id)
        assertEquals(back, back.refresh(program))
    }

    @Test fun sharedSeriesKeepsItsOriginalAnchorWhenMovingBeyondItsTimeFilter() {
        val clock = schedule(program.copy(guide = false, title = "Fixed time"))
        val filtered = series.copy(fromMinute = 17 * 60, untilMinute = 17 * 60 + 10)
        val merged = DvrSchedule.saveRule(clock, filtered, listOf(program), now)
        val moved = merged.refresh(program.shift(1200))
        val shifted = moved.airings.single { !it.independent }
        assertEquals(program, shifted.previous)
        assertEquals(program, shifted.original)
        assertEquals(program.shift(1200), shifted.program)
        assertEquals(setOf(filtered.id), shifted.ruleIds)
        val drift = moved.refresh(program.shift(3600))
        assertEquals(DvrIssue.GuideChange, drift.airing(shifted.id)?.issue)
        assertEquals(2, drift.airings.size)
        val padded = filtered.copy(padding = DvrPadding(2, 5))
        val staleEdit = DvrSchedule.saveRule(merged, padded, emptyList(), now)
        assertEquals(setOf(series.id), staleEdit.airings.single().ruleIds)
        val recentEdit = DvrSchedule.saveRule(merged, padded, listOf(program.shift(1200)), now)
        val corrected = recentEdit.airings.single { !it.independent }
        assertEquals(shifted.program, corrected.program)
        assertEquals(padded.padding, corrected.padding)
    }

    @Test fun guideAndRecurringClockSharingOneSlotSplitWithoutMovingTheClock() {
        val clock = series.copy(id = dvrId(), program = program.copy(title = "Time slot", guide = false))
        val shared = DvrSchedule.saveRule(
            DvrSchedule.saveRule(library, series, listOf(program), now), clock, emptyList(), now,
        )
        val first = shared.airings.single { it.program.start == program.start }
        assertEquals(setOf(series.id, clock.id), first.ruleIds)
        val moved = shared.refresh(program.shift(600))
        assertEquals(setOf(series.id), moved.airing(first.id)?.ruleIds)
        assertEquals(setOf(clock.id), moved.airings.single { it.program.start == program.start }.ruleIds)
        assertTrue(moved.airings.filter { it.id != first.id }.all { !it.program.guide })
        assertEquals(moved, moved.refresh(program.shift(600)))
        val restored = moved.refresh(program)
        assertEquals(shared.airings.size, restored.airings.size)
        assertEquals(setOf(series.id, clock.id), restored.airings.single { it.program.start == program.start }.ruleIds)
    }

    @Test fun oneOffGuideTimerRejoinsRecurringClockWithItsOriginalIdAndPadding() {
        val clock = series.copy(program = program.copy(guide = false), padding = DvrPadding(10, 15))
        val merged = DvrSchedule.saveRule(schedule(), clock, emptyList(), now)
        val shifted = merged.refresh(program.shift(900))
        assertEquals(merged.airings.size + 1, shifted.airings.size)
        val rejoined = shifted.refresh(program)
        assertEquals(merged.airings.size, rejoined.airings.size)
        val together = rejoined.airing(request.id)!!
        assertEquals(setOf(clock.id), together.ruleIds)
        assertEquals(clock.padding, together.padding)
        assertEquals(program, together.program)
        assertEquals(rejoined, rejoined.refresh(program))
    }

    @Test fun manualWindowSharingAnAmbiguousSeriesDoesNotFanOutIntoMultipleTimers() {
        val manual = program.copy(guide = false, title = "Fixed time")
        val merged = DvrSchedule.saveRule(schedule(manual), series, listOf(program), now)
        val ambiguous = merged.refresh(program.copy(end = program.start + 1800), program.copy(start = program.start + 1800))
        assertEquals(manual, ambiguous.airings.single().program)
        assertEquals(DvrIssue.GuideChange, ambiguous.airings.single().issue)
        assertEquals(DvrIssue.None, DvrSchedule.stopRule(ambiguous, series.id).airings.single().issue)
        assertEquals(DvrIssue.None, ambiguous.refresh(program).airings.single().issue)
        val skipped = DvrSchedule.skip(merged, request.id)
        assertEquals(DvrStatus.Skipped, skipped.refresh(program.shift(900)).airings.single().status)
    }

    @Test fun endingOneOfTwoRulesRemovesItsTimingPolicyOnly() {
        val clock = series.copy(id = dvrId(), program = program.copy(guide = false, title = "Manual"))
        val guideFirst = DvrSchedule.saveRule(library, series, listOf(program), now)
        val timeFirst = DvrSchedule.saveRule(library, clock, emptyList(), now)
        val mergedGuide = DvrSchedule.saveRule(guideFirst, clock, emptyList(), now)
        val mergedTime = DvrSchedule.saveRule(timeFirst, series, listOf(program), now)
        for (merged in listOf(mergedGuide, mergedTime)) {
            val timeOnly = DvrSchedule.stopRule(merged, series.id).refresh(program.shift(600))
            assertEquals(timeFirst.airings.map { it.program }, timeOnly.airings.map { it.program })
            val guideOnly = DvrSchedule.stopRule(merged, clock.id).refresh(program.shift(600))
            assertEquals(program.shift(600), guideOnly.airings.single().program)
            assertEquals(setOf(series.id), guideOnly.airings.single().ruleIds)
        }
    }

    @Test fun editingPaddingAgainstAFreshGuideMovesOneAiringWithoutCreatingAnother() {
        val saved = DvrSchedule.saveRule(library, series, listOf(program), now)
        val edited = series.copy(padding = DvrPadding(3, 5))
        val shifted = program.shift(1800)
        val changed = DvrSchedule.saveRule(saved, edited, listOf(shifted, shifted), now)
        val once = changed.airings.single()
        assertEquals(saved.airings.single().id, once.id)
        assertEquals(shifted.start - 180, once.start)
        assertEquals(shifted.end + 300, once.end)
        assertEquals(changed, changed.refresh(shifted))
        val incomplete = changed.refresh(program.copy(title = "Other"))
        assertEquals(once, incomplete.airings.single())
    }

    @Test fun lateGuideCallbackCannotUndoAConcurrentCancelOrOneOffEdit() {
        val saved = DvrSchedule.saveRule(library, series, listOf(program), now)
        val first = saved.airings.single()
        val pending = DvrGuideSnapshot(listOf(DvrGuideRow(channel, listOf(program.shift(1800)))), null)
        val cancelled = DvrSchedule.skip(saved, first.id)
        assertEquals(DvrStatus.Skipped, pending.apply(cancelled, now).airings.single().status)
        val changed = DvrSchedule.save(saved, first.copy(program = program.shift(9000)), now)
        assertEquals(changed.airings, pending.apply(changed, now).airings)
        val late = DvrSchedule.saveRule(changed, series.copy(padding = DvrPadding(3, 1)), listOf(program), now)
        assertEquals(changed.airings, late.airings)
        val confirmed = DvrSchedule.save(cancelled, request.copy(created = now + 1), now + 1)
        assertTrue(confirmed.airings.single().pending)
        assertTrue(confirmed.airings.single().revision > cancelled.airings.single().revision)
        assertFailsWith<IllegalArgumentException> { DvrSchedule.save(cancelled, first, now) }
    }

    @Test fun partialGuideCoverageAndRetimedSkipDoNotMoveOtherShows() {
        val saved = DvrSchedule.saveRule(library, series, listOf(program), now)
        val partial = program.copy(title = "Different", end = program.end - 1200)
        assertEquals(saved.airings, saved.refresh(partial).airings)
        val moved = saved.refresh(program.shift(-300))
        val skipped = DvrSchedule.skip(moved, moved.airings.single().id)
        val later = program.shift(3600)
        val refreshed = skipped.refresh(program.shift(300), later)
        assertEquals(later, refreshed.airings.single { it.pending }.program)
        assertEquals(1, refreshed.airings.count { it.status == DvrStatus.Skipped })
    }

    @Test fun disabledSeriesCannotAcquireMoreTimersDuringRefresh() {
        val result = DvrSchedule.saveRule(library, series, listOf(program), now)
        val disabled = result.copy(
            rules = listOf(series.copy(suspended = true, issue = DvrIssue.Source)),
            airings = result.airings.map { it.copy(status = DvrStatus.Attention, issue = DvrIssue.Source) },
        )
        val row = DvrGuideRow(channel, listOf(program.shift(1800), program.shift(7200)))
        val snapshot = DvrGuideSnapshot(listOf(row), now + 60)
        assertEquals(disabled, snapshot.apply(disabled, now))
        val confirmed = DvrSchedule.saveRule(disabled, series, listOf(program), now)
        assertTrue(confirmed.airings.single().canArm)
        assertFalse(confirmed.rules.single().suspended)
        val removed = DvrSchedule.stopRule(result, series.id)
        assertEquals(removed, snapshot.apply(removed, now))
        assertNull(removed.airings.firstOrNull())
    }

    private fun DvrRule.onHls() = copy(program = program.copy(channel = program.channel.copy(hls = true)))
    private fun DvrLibrary.paused() = suspendSchedules(DvrIssue.Source, channel.playlist, removed = false)

    @Test fun reviewedTransportSurvivesMissingCoverageCorrectionsAndLateExpansions() {
        val later = program.shift(7200)
        val scheduled = DvrSchedule.saveRule(library, series, listOf(program, later), now).paused()
        val hls = series.onHls()
        for (guide in listOf(emptyList(), listOf(hls.program))) {
            val restarted = DvrSchedule.saveRule(scheduled, hls, guide, now)
            assertEquals(scheduled.airings.map { it.id }, restarted.airings.map { it.id })
            for (old in scheduled.airings) {
                val row = restarted.airing(old.id)!!
                assertTrue(row.canArm && row.revision > old.revision)
                assertEquals(old.program.copy(channel = hls.program.channel), row.program)
            }
            // This snapshot started before the TS -> HLS switch.
            val listings = listOf(program.shift(300), later, later.shift(7200))
            val refreshed = restarted.refresh(*listings.toTypedArray())
            assertEquals(listings.map { it.copy(channel = hls.program.channel) }, refreshed.airings.map { it.program })
            assertEquals(restarted.airings.first().id, refreshed.airings.first().id)
            val back = DvrSchedule.saveRule(refreshed.paused(), series, emptyList(), now)
            assertEquals(listings, back.airings.map { it.program })
            assertTrue(back.airings.all { it.canArm })
        }
    }

    @Test fun restartingSharedSeriesKeepsTheIndependentClockWhenItSplitsAndRejoins() {
        val manual = program.copy(guide = false, title = "My time slot")
        val independent = DvrSchedule.save(library, request.copy(program = manual, padding = DvrPadding(3, 1)), now)
        val first = DvrSchedule.saveRule(independent, series, listOf(program), now)
        val other = series.copy(id = dvrId(), padding = DvrPadding(1, 2))
        val both = DvrSchedule.saveRule(first, other, listOf(program), now).paused()
        val hls = series.onHls()
        val restarted = DvrSchedule.saveRule(both, hls, listOf(hls.program), now)
        val clock = restarted.airings.single()
        assertTrue(clock.independent && clock.canArm)
        assertEquals(manual.copy(channel = hls.program.channel), clock.program)
        assertEquals(DvrPadding(3, 1), clock.ownPadding)
        assertEquals(clock.ownPadding, clock.padding)
        assertEquals(setOf(other.id, series.id), clock.ruleIds)
        assertTrue(restarted.rules.single { it.id == other.id }.suspended)
        val split = restarted.refresh(program.shift(600))
        assertEquals(setOf(other.id), split.airing(request.id)?.ruleIds)
        assertEquals(hls.program.shift(600), split.airings.single { !it.independent }.program)
        val together = split.refresh(program).airings.single()
        assertEquals(clock.id, together.id)
        assertEquals(clock.ruleIds, together.ruleIds)
        assertEquals(clock.program, together.program)
    }

    @Test fun correctionOntoASuspendedOneOffKeepsTheReviewedSharedFallback() {
        val manual = program.copy(guide = false, title = "Fixed window")
        val shared = DvrSchedule.saveRule(schedule(manual), series, listOf(program), now)
        val moved = program.shift(600)
        val other = DvrAiring(moved.copy(title = "Separate timer"), disk, now)
        val paused = DvrSchedule.save(shared, other, now).paused()
        val restarted = DvrSchedule.saveRule(paused, series.onHls(), emptyList(), now)
        val corrected = restarted.refresh(moved)
        assertEquals(paused.airing(other.id), corrected.airing(other.id))
        val fallback = corrected.airings.single { it.canArm }
        assertTrue(fallback.channel.hls && fallback.independent)
        assertEquals(request.id, fallback.id)
        assertEquals(setOf(series.id), fallback.ruleIds)
        assertEquals(DvrIssue.GuideChange, fallback.issue)
        assertEquals(DvrIssue.None, corrected.refresh(program).airing(request.id)?.issue)
    }

    @Test fun reactivatingManualAndSeriesRulesOnlyUpdatesSameChannelExceptions() {
        for (guide in listOf(false, true)) {
            val rule = series.copy(program = program.copy(guide = guide))
            val scheduled = DvrSchedule.saveRule(library, rule, listOf(program), now)
            val first = scheduled.airings.first()
            val pinned = program.shift(900).copy(guide = !guide, title = "My exception")
            val edit = first.copy(program = pinned, padding = DvrPadding(2, 5))
            val paused = DvrSchedule.save(scheduled, edit, now).paused()
            val hls = rule.onHls()
            val restarted = DvrSchedule.saveRule(paused, hls, listOf(program), now).refresh(program)
            assertEquals(scheduled.airings.size, restarted.airings.size)
            val kept = restarted.airing(first.id)!!
            assertTrue(kept.canArm && kept.fixed && kept.independent)
            assertEquals(pinned.copy(channel = hls.program.channel), kept.program)
            assertEquals(first.program, kept.original)
            assertEquals(edit.padding, kept.padding)
            assertTrue(restarted.airings.all { it.channel.hls })

            val other = edit.copy(program = pinned.copy(channel = channel.copy(playlist = "other")))
            val blocked = DvrSchedule.save(scheduled, other, now)
                .suspendSchedules(DvrIssue.Authorization, null, removed = false)
            val confirmed = DvrSchedule.saveRule(blocked, hls, listOf(program), now)
            assertEquals(blocked.airing(first.id), confirmed.airing(first.id))
            assertFalse(confirmed.airing(first.id)!!.canArm)
            assertEquals(scheduled.airings.size, confirmed.airings.size)
        }
    }

    @Test fun onlyTheRestartedReasonCanRecordAfterASharedClockAndSeriesSeparate() {
        val clock = series.copy(id = dvrId(), program = program.copy(guide = false))
        val padded = series.copy(padding = DvrPadding(late = 30))
        val guideFirst = DvrSchedule.saveRule(library, padded, listOf(program), now)
        val shared = DvrSchedule.saveRule(guideFirst, clock, emptyList(), now).paused()
        val clocks = DvrSchedule.saveRule(shared, clock.onHls(), emptyList(), now)
        assertTrue(clocks.airings.all { it.canArm && it.channel.hls })
        assertEquals(program.end, clocks.airings.first().end)
        assertEquals(padded.padding, clocks.rules.single { it.suspended }.padding)
        assertEquals(clocks, clocks.refresh(program.shift(600)))
        val both = DvrSchedule.saveRule(clocks, padded.onHls(), listOf(program), now)
        assertEquals(program.end + 1800, both.airings.first().end)
        assertTrue(both.airings.all { it.channel.hls && it.canArm })
        val left = DvrSchedule.stopRule(clocks, clock.id).airings.single()
        assertEquals(setOf(series.id), left.ruleIds)
        assertFalse(left.canArm)

        val clockFirst = DvrSchedule.saveRule(library, clock, emptyList(), now)
        val sharedClock = DvrSchedule.saveRule(clockFirst, series, listOf(program), now).paused()
        val shows = DvrSchedule.saveRule(sharedClock, series.onHls(), emptyList(), now)
        val shifted = shows.refresh(program.shift(600))
        assertEquals(series.onHls().program.shift(600), shifted.airings.single { it.canArm }.program)
        assertTrue(shifted.airings.filter { clock.id in it.ruleIds }.all { !it.canArm })
        val restored = shifted.refresh(program)
        val together = restored.airings.single { it.canArm }
        assertEquals(series.onHls().program, together.program)
        assertEquals(setOf(clock.id, series.id), together.ruleIds)
        assertTrue(restored.rules.single { it.id == clock.id }.suspended)
        assertEquals(restored, restored.refresh(program))
    }

    @Test fun reactivationLeavesSkipsFilesAndRecoveryOnTheirOriginalTransport() {
        val shows = (0L..4L).map { program.shift(it * 7200) }
        val scheduled = DvrSchedule.saveRule(library, series, shows, now)
        val (skipped, completed, recovering, active, pending) = scheduled.airings
        val media = listOf(completed, recovering, active).associate { it.id to DvrRecording(it.id) }
        val paused = DvrSchedule.skip(scheduled, skipped.id)
            .replace(completed.copy(status = DvrStatus.Completed))
            .replace(recovering.copy(fixed = true, issue = DvrIssue.Interrupted))
            .replace(active.copy(status = DvrStatus.Recording))
            .copy(recordings = media).paused()
        val restarted = DvrSchedule.saveRule(paused, series.onHls(), shows, now)
        assertEquals(media, restarted.recordings)
        assertEquals(shows.size, restarted.airings.size)
        assertEquals(pending.id, restarted.airings.single { it.canArm && it.channel.hls }.id)
        for (row in paused.airings.filter { it.id != pending.id }) assertEquals(row, restarted.airing(row.id))
    }

    @Test fun oneOffFromNowUsesExactlyTheReviewedEnd() {
        val current = program.shift(-4400)
        val airing = request.copy(program = current, immediate = true, end = now + 600)
        val currentSettings = library.copy(settings = DvrSettings(disk, DvrPadding(3, 10)))
        val result = DvrSchedule.save(currentSettings, airing, now)
        assertEquals(now, result.airings.single().start)
        assertEquals(now + 600, result.airings.single().end)
        assertEquals(current, result.airings.single().program)
        assertFailsWith<IllegalArgumentException> { DvrSchedule.save(library, airing, current.end) }
    }

    @Test fun recordNowAgainPreservesEarlierFilesMissesAndDismissalsAsSeparateAttempts() {
        val live = program.shift(-4400)
        val again = DvrAiring(live, disk, now, immediate = true, end = now + 600)
        for (status in listOf(DvrStatus.Stopped, DvrStatus.Missed, DvrStatus.Partial, DvrStatus.Completed)) {
            val previous = DvrAiring(live, DvrDestination("drive"), now - 700, status = status,
                fixed = true, original = live.shift(-300), ruleIds = setOf(series.id), revision = 4)
            val parts = if (status == DvrStatus.Missed) emptyList() else listOf(DvrPart("kept", 1880, 30_000, live.start))
            val saved = library.replace(previous).copy(recordings = mapOf(previous.id to DvrRecording(previous.id, parts)))
            for (before in listOf(saved, DvrSchedule.dismiss(saved, previous.id))) {
                assertNull(before.requestMatch(again))
                assertEquals(before, DvrSchedule.save(before, again.copy(immediate = false), now))
                val after = DvrSchedule.save(before, again, now + 1)
                assertEquals(2, after.airings.size)
                assertEquals(before.airing(previous.id), after.airing(previous.id))
                assertEquals(before.recordings, after.recordings)
                val next = after.airings.single { it.pending }
                assertEquals(again.copy(start = now + 1), next)
                assertEquals(next, after.requestMatch(again))
                assertEquals(before.airing(previous.id), after.requestMatch(previous))
                assertFailsWith<IllegalArgumentException> {
                    DvrSchedule.save(after, again.copy(id = previous.id), now + 2)
                }
                assertFailsWith<IllegalArgumentException> {
                    DvrSchedule.save(before, again.copy(end = live.end + 60), live.end)
                }
            }
        }
    }

    @Test fun recordNowDoubleConfirmationKeepsTheFirstTicketAndNeverStartsTwoWriters() {
        val live = program.shift(-4400)
        val previous = DvrAiring(live, disk, now - 600, status = DvrStatus.Stopped)
        val draft = DvrAiring(live, disk, now, immediate = true, end = now + 600)
        val pending = DvrSchedule.save(library.replace(previous), draft, now)
        val saved = pending.airings.single { it.pending }
        for (status in listOf(DvrStatus.Pending, DvrStatus.Starting, DvrStatus.Recording,
            DvrStatus.Reconnecting, DvrStatus.Finishing)) {
            val row = saved.copy(status = status)
            val queue = pending.replace(row)
            for (state in listOf(queue, DvrSchedule.dismiss(queue, previous.id))) {
                for (id in listOf(draft.id, dvrId())) {
                    val second = draft.copy(id = id, start = now + 3, end = now + 900)
                    assertEquals(row, state.requestMatch(second))
                    assertSame(state, DvrSchedule.save(state, second, now + 3))
                }
            }
        }
    }

    @Test fun retryOfASeriesOccurrenceStaysIndependentAcrossCorrectionsRuleEditsAndAnotherMiss() {
        val live = program.shift(-4400)
        val rule = series.copy(program = live)
        val scheduled = DvrSchedule.saveRule(library, rule, listOf(live), now)
        val first = scheduled.airings.single()
        val draft = DvrAiring(live, disk, now, immediate = true, end = now + 600)
        val one = DvrSchedule.save(scheduled, draft, now)
        assertEquals(first.id, one.requestMatch(draft)?.id)
        assertEquals(1, one.airings.size)
        assertSame(one, DvrSchedule.save(one, draft, now + 1))
        val saved = one.replace(one.airings.single().copy(status = DvrStatus.Stopped))
        val second = DvrSchedule.save(saved, draft.copy(id = dvrId()), now + 2)
        val retried = second.airings.single { it.pending }
        assertTrue(retried.independent && retried.ruleIds.isEmpty())
        val moved = live.shift(120)
        val later = live.shift(7200)
        val edited = DvrSchedule.saveRule(second, rule.copy(padding = DvrPadding(1, 2)), listOf(moved, later), now + 3)
        val updated = edited.refresh(moved, later)
        assertEquals(retried, updated.airing(retried.id))
        assertEquals(later, updated.airings.single { !it.independent }.program)
        val ended = DvrSchedule.stopRule(updated, rule.id)
        assertEquals(second.airings, ended.airings)
        val missed = ended.replace(retried.copy(status = DvrStatus.Missed, issue = DvrIssue.Network))
        val third = DvrSchedule.save(DvrSchedule.dismiss(missed, retried.id), draft.copy(id = dvrId()), now + 4)
        assertEquals(3, third.airings.size)
        assertEquals(now + 4, third.airings.single { it.pending }.start)
        assertEquals(DvrStatus.Stopped, third.airing(first.id)?.status)
        assertTrue(third.airing(retried.id)!!.hidden)
    }

    @Test fun aPendingRecordNowAlsoProtectsACorrectedListingBeforeTheWriterStarts() {
        val live = program.shift(-4400)
        val pending = DvrSchedule.save(library, DvrAiring(live, disk, now, immediate = true), now)
        val moved = live.shift(300)
        val rule = series.copy(program = moved)
        val result = DvrSchedule.saveRule(pending, rule, listOf(moved), now)
        assertEquals(pending.airings, result.refresh(moved).airings)
    }

    @Test fun userSettingsAndGuideChangesCannotRedirectAnInterruptedWriter() {
        val current = program.shift(-4000)
        val recovering = request.copy(program = current, fixed = true, start = now - 5, end = now + 60,
            ruleIds = setOf(series.id), independent = false, issue = DvrIssue.Interrupted)
        val restored = library.copy(rules = listOf(series), airings = listOf(recovering))
        val moved = DvrSchedule.settings(restored, DvrSettings(DvrDestination("usb"), DvrPadding(3, 5)), now)
        val refreshed = moved.refresh(current.shift(60))
        assertEquals(recovering, refreshed.airings.single())
        assertEquals(recovering, DvrSchedule.stopRule(refreshed, series.id).airings.single())
    }

    // Reconstruct the durable state after an interrupted active writer is returned
    // to the queue, then preflight replaces the original interruption reason.
    private fun recovered(issue: DvrIssue, playable: Boolean): DvrLibrary {
        val current = program.shift(-4000)
        val usb = DvrDestination("drive")
        val active = DvrAiring(current, usb, now - 900, status = DvrStatus.Recording, independent = false,
            ruleIds = setOf(series.id))
        val pending = active.copy(status = DvrStatus.Pending, fixed = true, issue = DvrIssue.Interrupted,
            revision = active.revision + 1)
        val checked = pending.copy(status = DvrStatus.Attention, issue = issue, revision = pending.revision + 1)
        val index = if (playable) DvrRecording(active.id, listOf(DvrPart("saved", 1880, 30_000, current.start)),
            resumeMs = 15_000) else DvrRecording(active.id)
        return DvrLibrary(DvrSettings(usb), listOf(checked), listOf(series.copy(program = current)), mapOf(active.id to index))
    }

    @Test fun cancellingBlockedRecoveryKeepsTheIndexAndHistoryEvenBeforeUsbReturns() {
        for (playable in listOf(true, false)) {
            val restored = recovered(DvrIssue.Authorization, playable)
            val row = restored.airings.single()
            val cancelled = DvrSchedule.skip(restored, row.id)
            val kept = cancelled.airings.single()
            assertEquals(if (playable) DvrStatus.Stopped else DvrStatus.Missed, kept.status)
            assertEquals(if (playable) DvrIssue.None else DvrIssue.Interrupted, kept.issue)
            assertFalse(kept.hidden || kept.canArm)
            assertTrue(kept.revision > row.revision)
            assertEquals(row.program, kept.program)
            assertEquals(row.destination, kept.destination)
            assertEquals(restored.recordings, cancelled.recordings)
            assertEquals(kept, cancelled.refresh(row.program.shift(120)).airings.single())
            assertEquals(kept, DvrSchedule.stopRule(cancelled, series.id).airings.single())
        }
    }

    @Test fun indexedTimersStayPinnedWhenRecoveryIssueChangesOrClears() {
        for (issue in listOf(DvrIssue.Authorization, DvrIssue.Alarm, DvrIssue.Conflict, DvrIssue.None)) {
            for (playable in listOf(true, false)) {
                val restored = recovered(issue, playable)
                val row = restored.airings.single()
                val moved = DvrSchedule.settings(restored, DvrSettings(disk, DvrPadding(2, 4)), now)
                assertEquals(row, moved.airings.single())
                val changed = DvrSchedule.saveRule(moved, series.copy(padding = DvrPadding(1, 3)),
                    listOf(row.program.shift(60)), now)
                assertEquals(row, changed.refresh(row.program.shift(60)).airings.single())
                val stopped = DvrSchedule.stopRule(changed, series.id)
                assertEquals(row, stopped.airings.single())
                assertEquals(restored.recordings, stopped.recordings)
                val replacement = row.program.copy(channel = channel.copy(playlist = "replacement"))
                assertFailsWith<IllegalArgumentException> {
                    DvrSchedule.save(stopped, row.copy(program = replacement, destination = disk), now)
                }
                assertFailsWith<IllegalArgumentException> {
                    DvrSchedule.save(stopped, row.copy(program = row.program.shift(60)), now)
                }
                assertFailsWith<IllegalArgumentException> {
                    DvrSchedule.save(stopped, DvrAiring(row.program, disk, now, immediate = true), now)
                }
            }
        }
    }

    @Test fun invalidOrFullyElapsedRequestsFailBeforeAdmission() {
        assertFailsWith<IllegalArgumentException> { schedule(program.copy(end = program.start)) }
        assertFailsWith<IllegalArgumentException> { schedule(program.copy(title = "  ")) }
        assertFailsWith<IllegalArgumentException> { schedule(program.shift(-7200)) }
        assertFailsWith<IllegalArgumentException> { schedule(program.copy(end = program.start + dvrMaxSeconds + 1)) }
        assertFailsWith<IllegalArgumentException> { DvrSchedule.saveRule(library, series.copy(weekdays = emptySet()), emptyList(), now) }
        assertFailsWith<IllegalArgumentException> { DvrSchedule.saveRule(library, series.copy(zone = "missing"), emptyList(), now) }
        val overlong = program.shift(7200).copy(end = program.start + 7200 + dvrMaxSeconds + 1)
        val automatic = DvrSchedule.saveRule(library, series, listOf(program), now).refresh(program, overlong)
        assertEquals(DvrIssue.Timeout, automatic.airings.last().issue)
        assertEquals(DvrStatus.Attention, automatic.airings.last().status)
    }

    private val la = ZoneId.of("America/Los_Angeles")
    private fun local(date: String) = LocalDateTime.parse(date).atZone(la).toEpochSecond()
    private fun recurring(start: String, end: String) = series.copy(
        program = program.copy(start = local(start), end = local(end), guide = false), zone = la.id,
    )

    @Test fun manualRulePersistsItsZoneEvenWhenEqualToTheCurrentSystemDefault() {
        val rule = DvrRule(program.copy(guide = false), now)
        val text = Json.encodeToString(rule)
        assertEquals(ZoneId.systemDefault().id, Json.parseToJsonElement(text).jsonObject["zone"]?.jsonPrimitive?.content)
        assertEquals(rule, Json.decodeFromString<DvrRule>(text))
    }

    @Test fun midnightDoesNotDiscardTheUnelapsedPartOfYesterday() {
        val rule = recurring("2026-03-06T23:30", "2026-03-07T00:30")
        val requested = local("2026-03-07T00:15")
        val one = DvrSchedule.saveRule(library, rule, emptyList(), requested)
        assertEquals(rule.program, one.airings.first().program)
        assertEquals(one, DvrSchedule.expand(one, requested + 1))
    }

    @Test fun midnightAndWeekdaysStayInTheOriginalZoneAcrossClockChanges() {
        val rule = recurring("2026-03-06T23:30", "2026-03-07T00:30").copy(weekdays = setOf(5, 7))
        val time = local("2026-03-06T16:00")
        val scheduled = DvrSchedule.saveRule(library, rule, emptyList(), time)
        val first = scheduled.airings.first()
        val sunday = scheduled.airings[1]
        assertEquals(local("2026-03-08T23:30"), sunday.start)
        assertEquals(local("2026-03-09T00:30"), sunday.end)
        assertEquals(47 * 3600L, sunday.start - first.start)
        assertEquals("2026-03-09T06:30", LocalDateTime.ofEpochSecond(sunday.start, 0, ZoneOffset.UTC).toString())
        val expanded = DvrSchedule.expand(scheduled, sunday.start + 900)
        assertEquals(first, expanded.airing(first.id))
        assertEquals(sunday, expanded.airing(sunday.id))
        assertTrue(expanded.airings.size > scheduled.airings.size)
    }

    @Test fun springsForwardBySkippingNonexistentStartsOrStops() {
        for (rule in listOf(recurring("2026-03-07T02:15", "2026-03-07T03:15"), recurring("2026-03-07T01:15", "2026-03-07T02:15"))) {
            val time = local("2026-03-06T16:00")
            val result = DvrSchedule.saveRule(library, rule, emptyList(), time)
            assertEquals(listOf(LocalDate.parse("2026-03-08")), DvrSchedule.skippedDates(rule, time))
            assertFalse(result.airings.any { Instant.ofEpochSecond(it.start).atZone(la).dayOfMonth == 8 })
            assertTrue(result.airings.any { Instant.ofEpochSecond(it.start).atZone(la).dayOfMonth == 9 })
        }
    }

    @Test fun repeatedFallTimeOccursOnlyOnceAtTheFirstOffsetEvenAfterReexpansion() {
        val rule = recurring("2026-10-31T01:15", "2026-10-31T01:45")
        val time = local("2026-10-31T00:00")
        val result = DvrSchedule.saveRule(library, rule, emptyList(), time)
        val again = DvrSchedule.expand(result, local("2026-11-01T01:20"))
        val once = again.airings.single { Instant.ofEpochSecond(it.start).atZone(la).dayOfMonth == 1 }
        assertEquals(Instant.parse("2026-11-01T08:15:00Z").epochSecond, once.start)
        assertEquals(1800L, once.end - once.start)
        assertEquals(result.airings[1].id, once.id)
    }
}
