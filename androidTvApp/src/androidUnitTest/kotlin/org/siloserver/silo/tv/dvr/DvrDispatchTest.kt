package org.siloserver.silo.tv.dvr

import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class DvrDispatchTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val owner = DvrOwner("server", "account", "profile")
    private val start = 1_800_000_000L
    private val channel = DvrChannel("key", 1, "One", "Stations")
    private val item = DvrAiring(DvrProgram(channel, start, start + 60, "Show"), DvrDestination(), start - 100)
    private val watch = DvrRecording(item.id,
        listOf(DvrPart("opaque.ts", 60_000_000, 60_000, start)), firstWrite = start, lastWrite = start + 59)

    @After fun restoreAccess() {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
    }

    @Test fun denialRegrantRevisionReplacementAndCancellationUseOneExactWakeup() {
        val alarms = DvrAlarms(context)
        val manager = shadowOf(checkNotNull(context.getSystemService(AlarmManager::class.java)))
        val first = item.copy(start = dvrNow() + 120)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(alarms.arm(first))
        assertTrue(manager.scheduledAlarms.isEmpty())
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(alarms.arm(first))
        assertTrue(alarms.arm(first))
        val initial = manager.scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, initial.type)
        assertTrue(initial.isAllowWhileIdle)
        assertEquals((first.start - DVR_LEAD_SECONDS) * 1000, initial.triggerAtMs)
        val wakeup = checkNotNull(alarms.upcoming.value)
        assertEquals(first.ticket, wakeup.ticket)
        assertEquals(initial.triggerAtMs, wakeup.atMillis)
        assertTrue(alarms.arm(first))
        assertTrue(wakeup === alarms.upcoming.value)
        assertTrue(alarms.arm(first, force = true))
        assertTrue(wakeup !== alarms.upcoming.value)
        assertEquals(initial.triggerAtMs, alarms.upcoming.value?.atMillis)
        val next = first.copy(start = first.start + 30, revision = 2)
        assertTrue(alarms.arm(next))
        assertEquals((next.start - DVR_LEAD_SECONDS) * 1000, manager.scheduledAlarms.single().triggerAtMs)
        assertEquals(next.ticket, alarms.upcoming.value?.ticket)
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        assertFalse(alarms.arm(next))
        assertNull(alarms.upcoming.value)
        assertTrue(manager.scheduledAlarms.isEmpty())
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        assertTrue(alarms.arm(next))
        assertTrue(alarms.arm(null))
        assertNull(alarms.upcoming.value)
        assertTrue(manager.scheduledAlarms.isEmpty())
    }

    @Test fun ticketRejectsMissingOrWrongRevisionAndNeverContainsGuideOrPlaylistData() {
        assertNull(DvrTicket.read(Intent()))
        val intent = item.ticket.put(Intent())
        assertEquals(setOf("airing", "revision"), intent.extras?.keySet())
        assertEquals(item.ticket, DvrTicket.read(intent))
        assertFalse(item.ticket.matches(item.copy(revision = 2)))
        assertFalse(item.ticket.matches(item.copy(id = dvrId())))
    }

    private fun due(
        vararg rows: DvrAiring,
        running: Set<String> = emptySet(),
        ticket: DvrTicket? = item.ticket,
        exact: Boolean = true,
        now: Long = start,
    ) = dueRecordings(mapOf(owner to DvrLibrary(airings = rows.toList())), running, ticket, exact, now).map { it.second }

    @Test fun staleDuplicateDisabledAndSkippedDeliveriesCannotOpenAnyStream() {
        val other = item.copy(id = dvrId())
        assertTrue(due(item.copy(revision = 2), other).isEmpty())
        assertTrue(due(item, other, running = setOf(item.id)).isEmpty())
        for (issue in listOf(DvrIssue.Authorization, DvrIssue.Source, DvrIssue.Channel, DvrIssue.Busy)) {
            assertTrue(due(item.copy(status = DvrStatus.Attention, issue = issue), other).isEmpty())
        }
        val skipped = DvrSchedule.skip(DvrLibrary(airings = listOf(item)), item.id).airing(item.id)!!
        assertTrue(due(skipped, other, ticket = skipped.ticket).isEmpty())
        assertTrue(due(item, exact = false).isEmpty())
        assertTrue(due(item.copy(immediate = true), ticket = null).isEmpty())
        assertEquals(listOf(item.copy(immediate = true)), due(item.copy(immediate = true), exact = false))
    }

    @Test fun simultaneousRestoresKeepFullCheckpointsWhenAnotherPassFinalizesTheFirstItem() {
        val first = item.copy(status = DvrStatus.Finishing)
        val second = item.copy(id = dvrId(), status = DvrStatus.Recording)
        val saved = DvrRecording(first.id, listOf(DvrPart("one", 188, 500, first.start)))
        val live = DvrLibrary(airings = listOf(first, second)).index(saved)
        val inspection = live.orphaned(emptySet(), emptySet())
        val later = live.replace(first.copy(status = DvrStatus.Stopped)).index(saved.compact())
        assertEquals(listOf(second to DvrRecording(second.id)), later.orphaned(emptySet(), emptySet()))
        assertEquals(listOf(first to saved, second to DvrRecording(second.id)), inspection)
        assertTrue(live.orphaned(setOf(first.id), setOf(second.ticket)).isEmpty())
    }

    @Test fun failedAndSuspendedImmediateHandoffsNeverTurnIntoUnattendedAlarms() {
        val requested = item.copy(immediate = true)
        val failed = requested.handoffFailed()
        assertEquals(DvrStatus.Missed, failed.status)
        assertEquals(DvrIssue.Busy, failed.issue)
        assertFalse(failed.recoverable())
        assertTrue(requested.recoverable())
        assertTrue(requested.copy(status = DvrStatus.Recording).recoverable())
        assertEquals(DvrStatus.Attention, item.handoffFailed().status)
        for (failure in listOf(DvrIssue.Authorization, DvrIssue.Source, DvrIssue.Busy)) {
            val blocked = requested.copy(status = DvrStatus.Attention, issue = failure)
            assertFalse(blocked.recoverable())
            val retired = DvrLibrary(airings = listOf(requested))
                .suspendSchedules(failure, null, removed = false).airings.single()
            assertTrue(retired.finished)
            assertEquals(failure, retired.issue)
            assertTrue(due(retired).isEmpty())
        }
    }

    @Test fun preRollLateAndExpiredWindowsRespectClosedEndAndStablePriority() {
        val b = item.copy(id = "b", created = start - 200)
        val a = b.copy(id = "a")
        val later = b.copy(id = "future", start = start + DVR_LEAD_SECONDS + 1)
        assertTrue(due(item, now = start - DVR_LEAD_SECONDS - 1).isEmpty())
        assertEquals(listOf(item), due(item, now = start - DVR_LEAD_SECONDS))
        assertEquals(listOf(item), due(item, now = item.end - 1))
        assertTrue(due(item, now = item.end).isEmpty())
        assertEquals(listOf(a, b, item), due(item, later, b, a))
        assertEquals(listOf(a, item), due(item, later, b, a, running = setOf(b.id)))
    }

    @Test fun activeServiceAndDeferredAndroidAlarmShareOneClaimForAdjacentTimers() {
        val adjacent = item.copy(id = "adjacent", start = item.end, end = item.end + 60)
        val now = adjacent.start - DVR_LEAD_SECONDS
        fun deliver(running: Set<String>, row: DvrAiring = adjacent, exact: Boolean = true) =
            due(item, row, running = running, ticket = adjacent.ticket, exact = exact, now = now)
        val running = setOf(item.id)
        assertEquals(listOf(adjacent), deliver(running))
        assertTrue(deliver(running + adjacent.id).isEmpty())
        assertTrue(deliver(running, exact = false).isEmpty())
        assertTrue(deliver(running, adjacent.copy(revision = adjacent.revision + 1)).isEmpty())
        assertTrue(due(adjacent, ticket = adjacent.ticket, now = adjacent.end).isEmpty())
    }

    @Test fun missingUsageSampleKeepsTheKnownLowerBoundForOverlappingPaddedRecordings() {
        val unknown = item.copy(id = "unknown", program = item.program.copy(channel = channel.copy(id = 2)))
        val other = item.copy(id = "other", end = item.end + 30)
        val library = DvrLibrary(airings = listOf(item, other, unknown), recordings = mapOf(item.id to watch))
        assertEquals(DvrEstimate(150_000_000, false), library.estimate(item, start))
        assertNull(library.estimate(item, start).display)
        val separate = library.replace(unknown.copy(destination = DvrDestination("external")))
        assertEquals(90_000_000, separate.estimate(item, start + 30).display)
        assertEquals(60_000_000, separate.replace(other.copy(start = item.end)).estimate(item, start).display)
    }

    @Test fun reviewTotalsEveryAffectedWindowAndEachOverlappingReservationOnceOnTheChosenDrive() {
        fun window(id: String, from: Long, to: Long) = item.copy(id = id, start = start + from, end = start + to,
            program = item.program.copy(start = start + from, end = start + to))
        val next = window("next", 90, 150)
        val spans = window("spans", 30, 120)
        val active = window("active", -30, 30).copy(status = DvrStatus.Recording)
        val adjacent = window("after", 150, 180)
        val suspended = window("blocked", 10, 100).copy(status = DvrStatus.Attention, issue = DvrIssue.Source)
        val elsewhere = window("other-drive", 10, 130).copy(destination = DvrDestination("drive"))
        val unknown = window("other-channel", 110, 140).copy(program = item.program.copy(channel = channel.copy(id = 2)))
        val library = DvrLibrary(airings = listOf(item, next, spans, active, adjacent, suspended, elsewhere),
            recordings = mapOf(item.id to watch))
        val requested = listOf(item, item, next, elsewhere)
        // 60 + 60 seconds in two episodes, one 90-second overlapping timer,
        // and the active writer's 30 remaining seconds. Rate is 1 MB/s.
        assertEquals(DvrEstimate(240_000_000, true), library.estimate(requested, item.destination, start))
        val partial = library.replace(unknown).estimate(requested, item.destination, start)
        assertEquals(DvrEstimate(240_000_000, false), partial)
        assertNull(partial.display)
        assertEquals(DvrEstimate(120_000_000, true), library.estimate(requested, elsewhere.destination, start))
    }

    @Test fun reviewDoesNotLoseSpaceRequirementsToOverflowOrAnUnknownFirstEpisode() {
        val unknown = item.copy(id = "unknown", program = item.program.copy(channel = channel.copy(id = 2)))
        val last = item.copy(id = "last", start = start + 3600, end = start + 3660)
        val rows = listOf(unknown, item, last)
        val state = DvrLibrary(airings = rows, recordings = mapOf(item.id to watch))
        assertEquals(DvrEstimate(120_000_000, false), state.estimate(rows, item.destination, start))
        val huge = watch.copy(parts = listOf(watch.parts.single().copy(bytes = Long.MAX_VALUE)))
        assertEquals(DvrEstimate(Long.MAX_VALUE, false), state.index(huge).estimate(rows, item.destination, start))
    }

    @Test fun signOutFinalizesRecoveredMediaAndNeverLeavesARearmableRequest() {
        val recovering = item.copy(status = DvrStatus.Attention, issue = DvrIssue.Alarm)
        val new = item.copy(id = "new")
        val rule = DvrRule(item.program, start)
        val original = DvrLibrary(DvrSettings(item.destination), listOf(recovering, new), listOf(rule),
            mapOf(item.id to watch))
        val saved = original.suspendSchedules(DvrIssue.Authorization, null, removed = true)
        assertTrue(saved.rules.isEmpty())
        assertNull(saved.settings.destination)
        assertEquals(watch, saved.recordings[item.id])
        assertEquals(DvrStatus.Partial, saved.airings.single().status)
        assertFalse(saved.airings.single().canArm)
        val paused = original.suspendSchedules(DvrIssue.Source, channel.playlist, removed = false)
        assertEquals(2, paused.airings.size)
        assertTrue(paused.airings.none { it.canArm })
        assertTrue(paused.rules.single().suspended)
        assertEquals(original, original.suspendSchedules(DvrIssue.Source, "unrelated", removed = false))
    }

    @Test fun outcomesUseReadableDurationAndGapsIncludingNonAlignedHlsStop() {
        fun status(media: DvrRecording?, issue: DvrIssue = DvrIssue.None, stopped: Boolean = false) =
            item.outcome(media, issue, stopped).status
        assertEquals(DvrStatus.Completed, status(watch))
        assertEquals(DvrStatus.Missed, status(DvrRecording(item.id), stopped = true))
        assertEquals(DvrStatus.Missed, status(null, DvrIssue.NoSpace))
        assertEquals(DvrStatus.Stopped, status(watch, stopped = true))
        assertEquals(DvrStatus.Partial, status(watch.copy(gaps = listOf(DvrGap(start + 10, start + 15)))))
        assertEquals(DvrStatus.Partial, status(watch.copy(lastWrite = start + 50)))
        assertEquals(DvrStatus.Partial, status(watch.copy(firstWrite = start + 4)))
        val hls = item.copy(program = item.program.copy(channel = channel.copy(hls = true)))
        assertEquals(DvrStatus.Completed, hls.outcome(watch.copy(lastWrite = start + 50), DvrIssue.None, false).status)
        val short = watch.copy(parts = listOf(watch.parts.single().copy(durationMs = 50_000)))
        assertEquals(DvrStatus.Partial, hls.outcome(short, DvrIssue.None, false).status)
    }
}
