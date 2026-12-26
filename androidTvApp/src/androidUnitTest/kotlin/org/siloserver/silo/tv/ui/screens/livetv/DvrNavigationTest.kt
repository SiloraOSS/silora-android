package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.index
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrPart
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrReview
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrSchedule
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.DvrSpace
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class DvrNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val channel = DvrChannel("lineup", 1L, "One", "Studio")
    private val now = clockSeconds()
    private val program = DvrProgram(channel, now + 3600, now + 7200, "Matinee")
    private val internal = DvrDestination()
    private val library = DvrLibrary(settings = DvrSettings(internal))
    private var closed = false
    private var played = false

    private class Controls(snapshot: DvrLibrary) : DvrControls {
        override val library = MutableStateFlow(snapshot)
        override var alarmAccess = true
        override val pickerAvailable = false
        var asked = false
        var switch = false
        var saves = 0
        var media = DvrIssue.None
        var available = DvrIssue.None
        var conflicts = listOf<DvrAiring>()
        var selectable: List<DvrChannel>? = null
        var recorded: DvrAiring? = null
        var deleted: String? = null
        var skipped: String? = null
        var reads = 0
        override fun openAlarmSettings() { asked = true }
        override suspend fun space(destination: DvrDestination) = DvrSpace(1_000_000, available)
        override suspend fun persist(uri: Uri) = error("No picker")
        override fun abandon(uri: Uri) = Unit
        override suspend fun settings(settings: DvrSettings): DvrIssue {
            library.value = library.value.copy(settings = settings)
            return DvrIssue.None
        }
        override suspend fun channels(): List<DvrChannel> = selectable ?: error("Unexpected channel lookup")
        override suspend fun search(query: String): List<DvrProgram> = error("Unexpected search")
        override suspend fun review(airing: DvrAiring) =
            DvrReview(airings = listOf(airing), overlaps = conflicts, willSwitch = switch, issue = available)
        override suspend fun review(rule: DvrRule) = DvrReview()
        override suspend fun review(settings: DvrSettings) = DvrReview(changed = 1)
        override suspend fun save(airing: DvrAiring): DvrIssue {
            saves++
            if (switch && airing.immediate && !airing.allowSwitch) return DvrIssue.Conflict
            recorded = airing
            library.value = library.value.replace(airing.copy(
                status = if (airing.immediate) DvrStatus.Recording else DvrStatus.Scheduled,
            ))
            return DvrIssue.None
        }
        override suspend fun save(rule: DvrRule) = error("Unexpected schedule")
        override suspend fun skip(id: String): DvrIssue {
            skipped = id
            conflicts = conflicts.filterNot { it.id == id }
            library.value = DvrSchedule.skip(library.value, id)
            return DvrIssue.None
        }
        override suspend fun stopRule(id: String) = error("Unexpected rule change")
        override suspend fun extend(id: String, end: Long) = error("Unexpected extension")
        override suspend fun stop(id: String) = error("Unexpected stop")
        override suspend fun delete(id: String): DvrIssue {
            deleted = id
            library.value = library.value.copy(airings = library.value.airings.filterNot { it.id == id })
            return DvrIssue.None
        }
        override suspend fun validate(id: String): DvrIssue {
            reads++
            return media
        }
        override suspend fun retry(id: String) = DvrIssue.None
        override suspend fun updateGuide(playlist: String) = error("Unexpected guide refresh")
    }

    private fun launch(controls: Controls, page: DvrPage, dialog: Boolean = false) {
        ui.setContent {
            SiloTvTheme {
                if (dialog) {
                    TvNavigationDialog({ closed = true }, DialogProperties(usePlatformDefaultWidth = false)) {
                        DvrScreen(controls, page, onPlay = { _, _ -> played = true }, onClose = { closed = true })
                    }
                } else {
                    DvrScreen(controls, page, onPlay = { _, _ -> played = true }, onClose = { closed = true })
                }
            }
        }
    }

    private fun action(text: String) = ui.onNode(hasText(text) and hasClickAction())

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun send(text: String, key: Key = Key.DirectionCenter) {
        ui.onNode(hasText(text) and hasClickAction() and isFocused()).assertIsFocused().performKeyInput { pressKey(key) }
        ui.mainClock.advanceTimeBy(150)
        ui.waitForIdle()
    }

    @Test fun firstUseReturnsToPinnedChannelAndRequiresExplicitViewerHandoff() {
        val controls = Controls(DvrLibrary()).apply { switch = true }
        launch(controls, DvrPage.Record(channel, null))
        action("Internal storage").assertIsFocused()
        action("USB folder").assertDoesNotExist()
        send("Internal storage", Key.DirectionDown)
        send("Check storage", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send("Save")
        send("30 min")
        send("Record now")
        send("Cancel")
        ui.runOnIdle { assertEquals(null, controls.recorded) }
        send("Record now")
        send("Cancel", Key.DirectionDown)
        send("Stop live TV and record")
        ui.runOnIdle {
            val job = requireNotNull(controls.recorded)
            assertTrue(job.immediate && job.allowSwitch)
            assertEquals(channel, job.program.channel)
            assertEquals(internal, job.destination)
            assertFalse(closed || played)
        }
    }

    @Test fun timerWithNoAlarmAccessNeverLooksReady() {
        val controls = Controls(library).apply { alarmAccess = false }
        launch(controls, DvrPage.Schedule(program))
        send("Review recording")
        action("Save schedule").assertDoesNotExist()
        send("Allow alarms")
        ui.runOnIdle { assertTrue(controls.asked && controls.recorded == null) }
    }

    @Test fun lastConnectionBecomingBusyDuringReviewNeedsAnotherDecision() {
        val controls = Controls(library)
        launch(controls, DvrPage.Record(channel, null))
        send("30 min")
        ui.runOnIdle { controls.switch = true }
        send("Record now")
        ui.runOnIdle {
            assertEquals(1, controls.saves)
            assertEquals(null, controls.recorded)
        }
        send("Record now")
        send("Cancel")
        ui.runOnIdle {
            assertEquals(1, controls.saves)
            assertEquals(null, controls.recorded)
        }
    }

    @Test fun unwritableDestinationCannotRecordOrInterruptViewing() {
        val controls = Controls(library).apply {
            available = DvrIssue.NoSpace
            switch = true
        }
        launch(controls, DvrPage.Record(channel, null))
        send("30 min")
        action("Record now").assertDoesNotExist()
        action("Retry").assertIsFocused()
        ui.runOnIdle { assertTrue(controls.recorded == null) }
    }

    @Test fun missingUsbNeverOffersPlayOrDismissUntilVerified() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Missed, issue = DvrIssue.Drive)
        val controls = Controls(library.replace(row)).apply { media = DvrIssue.Drive }
        launch(controls, DvrPage.Details(row.id))
        action("Retry").assertIsFocused()
        action("Dismiss").assertDoesNotExist()
        action("Play").assertDoesNotExist()
        action("Delete recording").assertDoesNotExist()
        ui.runOnIdle { controls.media = DvrIssue.None }
        send("Retry")
        action("Dismiss").assertExists()
        ui.runOnIdle { assertTrue(controls.reads >= 2 && controls.deleted == null) }
    }

    @Test fun interruptedDeletionStillHasSafeInitialFocusAndRequiresConfirmation() {
        val row = DvrAiring(program, internal, now, status = DvrStatus.Missed, deletionPending = true)
        val controls = Controls(library.replace(row).index(DvrRecording(row.id)))
        launch(controls, DvrPage.Details(row.id))
        action("Back").assertIsFocused()
        send("Back", Key.DirectionUp)
        send("Retry deletion")
        action("Cancel").assertIsFocused()
        send("Cancel")
        ui.runOnIdle { assertEquals(null, controls.deleted) }
    }

    @Test fun partiallyDeletedUsbFilesCanBeRetriedWithoutLosingTheIndex() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Completed, deletionPending = true)
        val media = DvrRecording(row.id, listOf(DvrPart("part", 1880, 17_000, now)))
        val controls = Controls(library.replace(row).index(media)).apply { this.media = DvrIssue.Drive }
        launch(controls, DvrPage.Details(row.id))
        action("Retry").assertIsFocused()
        action("Retry deletion").assertExists()
        action("Play").assertDoesNotExist()
        ui.runOnIdle { assertEquals(media, controls.library.value.recordings[row.id]) }
    }

    @Test fun shortRecordingValidatesBeforePlaybackAndDestructiveFocusStartsOnCancel() {
        val row = DvrAiring(program, internal, now, status = DvrStatus.Partial)
        val media = DvrRecording(row.id, listOf(DvrPart("part", 1880, 17_000, now)))
        val controls = Controls(library.replace(row).copy(recordings = mapOf(row.id to media)))
        launch(controls, DvrPage.Details(row.id))
        action("Play").assertIsFocused()
        ui.onNodeWithText("Saved 00:17", substring = true).assertExists()
        send("Play", Key.DirectionDown)
        send("Delete recording", Key.DirectionCenter)
        send("Cancel")
        ui.runOnIdle {
            assertTrue(controls.reads >= 1)
            assertFalse(played || closed)
            assertEquals(null, controls.deleted)
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun interruptedPendingTimerWithMissingDriveFocusesRetryAndCanStopWithoutLosingFootage() {
        val row = DvrAiring(program, DvrDestination("tree"), now, fixed = true, status = DvrStatus.Attention,
            issue = DvrIssue.Authorization)
        val media = DvrRecording(row.id, listOf(DvrPart("saved", 1880, 17_000, now)), resumeMs = 3000)
        val state = library.replace(row).copy(recordings = mapOf(row.id to media))
        val controls = Controls(state).apply { this.media = DvrIssue.Drive }
        launch(controls, DvrPage.Details(row.id))
        action("Retry").assertIsFocused()
        action("Edit this airing").assertDoesNotExist()
        action("Skip this airing").assertDoesNotExist()
        action("Delete recording").assertDoesNotExist()
        send("Retry", Key.DirectionDown)
        send("Stop and keep")
        send("Cancel", Key.DirectionDown)
        ui.onNode(hasText("Stop and keep") and hasClickAction() and hasAnyAncestor(isDialog()))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        action("Retry").assertIsFocused()
        ui.runOnIdle {
            assertEquals(DvrStatus.Stopped, controls.library.value.airing(row.id)?.status)
            assertEquals(media, controls.library.value.recordings[row.id])
            assertFalse(closed || played)
        }
    }

    @Test fun fullButPresentDriveAllowsDismissalOfEmptyFailures() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Missed, issue = DvrIssue.NoSpace)
        val state = library.replace(row).copy(recordings = mapOf(row.id to DvrRecording(row.id)))
        val controls = Controls(state).apply { media = DvrIssue.NoSpace }
        launch(controls, DvrPage.Details(row.id))
        send("Dismiss")
        ui.runOnIdle { assertEquals(row.id, controls.deleted) }
    }

    @Test fun shortRecordingWindowShowsBothSecondsInsteadOfRepeatingTheSameMinute() {
        val minute = now / 60 * 60
        ui.setContent {
            SiloTvTheme { Text(dvrWindow(minute + 5, minute + 35, ZoneId.of("UTC"))) }
        }
        ui.onNode(hasText(":05", substring = true) and hasText(":35", substring = true)).assertExists()
    }

    @Test fun scheduledCardsAndDetailsWarnWhenLaterExpansionOverlapsExtraMinutes() {
        val first = DvrAiring(program, internal, now, status = DvrStatus.Scheduled, end = program.end + 60)
        val controls = Controls(library.replace(first))
        launch(controls, DvrPage.Library)
        send("Recordings", Key.DirectionDown)
        send("Scheduled")
        ui.onNode(hasText("Matinee") and hasText("Possible overlap")).assertDoesNotExist()
        val later = program.copy(title = "Next", start = program.end, end = program.end + 3600)
        ui.runOnIdle {
            controls.library.value = controls.library.value.replace(
                DvrAiring(later, internal, now, status = DvrStatus.Scheduled, ruleIds = setOf("new series")),
            )
        }
        ui.onNode(hasText("Matinee") and hasText("Possible overlap")).assertExists()
        send("Matinee")
        action("Overlapping recordings").assertExists()
        ui.runOnIdle { assertEquals(first, controls.library.value.airing(first.id)) }
    }

    @Test fun duplicateSeriesOffersTheExistingScheduleInsteadOfAnEmptyPreview() {
        val existing = DvrRule(program, now)
        val controls = Controls(library.copy(rules = listOf(existing)))
        launch(controls, DvrPage.Schedule(program, series = true))
        send("Review recording")
        send("View schedule")
        action("Edit rule").assertIsFocused()
        ui.runOnIdle { assertEquals(listOf(existing), controls.library.value.rules) }
    }

    @Test fun finishingBehindPlaybackKeepsFocusOnPlayAcrossTheLastResumeWrite() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Recording)
        val media = DvrRecording(row.id, listOf(DvrPart("saved", 1880, 17_000, now)))
        val controls = Controls(library.replace(row).copy(recordings = mapOf(row.id to media)))
        val playing = mutableStateOf(false)
        ui.setContent {
            SiloTvTheme {
                TvNavigationDialog({ closed = true }, DialogProperties(usePlatformDefaultWidth = false)) {
                    DvrScreen(controls, DvrPage.Details(row.id), onPlay = { _, _ -> playing.value = true },
                        onClose = { closed = true }, playbackShowing = playing.value)
                    if (playing.value) {
                        DvrDialog("Playback", { playing.value = false }) { first ->
                            DvrRow("Close player", first = first) { playing.value = false }
                        }
                    }
                }
            }
        }
        send("Watch from start")
        ui.runOnIdle {
            controls.library.value = controls.library.value.replace(row.copy(status = DvrStatus.Completed))
                .copy(recordings = mapOf(row.id to media.copy(resumeMs = 3000)))
        }
        send("Close player")
        ui.onNode(hasText("Resume at", substring = true) and hasClickAction()).assertIsFocused()
        ui.runOnIdle {
            controls.library.value = controls.library.value.copy(recordings = mapOf(row.id to media))
        }
        send("Play")
        action("Close player").assertIsFocused()
        ui.runOnIdle { assertFalse(closed || controls.deleted != null) }
    }

    @Test fun libraryOpensOfflineAndKeepsNearbyFocusAfterDeletion() {
        val first = DvrAiring(program, internal, now, status = DvrStatus.Missed)
        val next = DvrAiring(program.copy(title = "Earlier"), internal, now, start = now, status = DvrStatus.Missed)
        val controls = Controls(library.copy(airings = listOf(first, next)))
        launch(controls, DvrPage.Library)
        send("Recordings", Key.DirectionCenter)
        send("Matinee", Key.DirectionCenter)
        send("Dismiss")
        action("Earlier").assertIsFocused()
        ui.runOnIdle {
            assertEquals(first.id, controls.deleted)
            assertEquals(0, controls.reads)
            assertFalse(played || closed)
        }
    }

    @Test fun backFromReviewKeepsEditorAndSecondBackExitsTheDialog() {
        val controls = Controls(library)
        launch(controls, DvrPage.Schedule(program), dialog = true)
        send("Review recording")
        send("Save schedule", Key.Back)
        action("Review recording").assertIsFocused()
        ui.runOnIdle { assertFalse(closed) }
        send("Review recording", Key.Back)
        ui.runOnIdle { assertTrue(closed && controls.recorded == null) }
    }

    @Test fun lateLibraryItemsKeepScrollAndFocusWhenReturningFromDetails() {
        val rows = (1..12).map { index ->
            DvrAiring(program.copy(title = "Movie $index"), internal, now, start = now - index, status = DvrStatus.Missed)
        }
        val controls = Controls(library.copy(airings = rows))
        launch(controls, DvrPage.Library, dialog = true)
        send("Recordings", Key.DirectionRight)
        for (index in 1..7) send("Movie $index", Key.DirectionDown)
        send("Movie 8")
        send("Dismiss", Key.Back)
        action("Movie 8").assertIsFocused()
        ui.runOnIdle { assertFalse(closed) }
    }

    @Test fun enteringScheduledWithTheRemoteSelectsItsFirstAiring() {
        val row = DvrAiring(program, internal, now, status = DvrStatus.Scheduled)
        val controls = Controls(library.replace(row))
        launch(controls, DvrPage.Library, dialog = true)
        send("Recordings", Key.DirectionDown)
        send("Scheduled")
        send("Matinee")
        send("Edit this airing", Key.Back)
        action("Matinee").assertIsFocused()
        ui.runOnIdle { assertFalse(closed || played) }
    }

    @Test fun overlappingTimerRequiresExplicitSelectionAndConfirmationToSkip() {
        val other = DvrAiring(program.copy(title = "Other"), internal, now)
        val controls = Controls(library.replace(other)).apply { conflicts = listOf(other) }
        launch(controls, DvrPage.Schedule(program))
        send("Review recording")
        send("Save with overlap", Key.DirectionDown)
        send("Overlapping recordings", Key.DirectionDown)
        send("Choose a timer to skip")
        send("Other")
        send("Cancel", Key.DirectionDown)
        ui.runOnIdle { assertEquals(null, controls.skipped) }
        send("Skip this airing")
        action("Save schedule").assertIsFocused()
        ui.runOnIdle {
            assertEquals(other.id, controls.skipped)
            assertEquals(null, controls.recorded)
        }
    }

    @Test fun overlapReviewCannotSkipARecoveringRecordingWithAnEmptyIndex() {
        val existing = DvrAiring(program.copy(title = "Recovering"), internal, now,
            status = DvrStatus.Attention, issue = DvrIssue.Conflict, fixed = true)
        val state = library.replace(existing).copy(recordings = mapOf(existing.id to DvrRecording(existing.id)))
        val controls = Controls(state).apply { conflicts = listOf(existing) }
        launch(controls, DvrPage.Schedule(program))
        send("Review recording")
        action("Overlapping recordings").assertExists()
        action("Choose a timer to skip").assertDoesNotExist()
        ui.runOnIdle { assertEquals(null, controls.skipped) }
    }

    @Test fun changedDefaultsRequireReviewBeforeMovingFutureWrites() {
        val usb = DvrDestination("tree")
        val controls = Controls(library.copy(settings = DvrSettings(usb)))
        launch(controls, DvrPage.Setup)
        send("Internal storage")
        send("Internal storage", Key.DirectionDown)
        send("Check storage", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send("Save")
        ui.onNodeWithText("1 upcoming timer will change.").assertExists()
        ui.runOnIdle { assertEquals(usb, controls.library.value.settings.destination) }
        send("Apply changes")
        ui.runOnIdle {
            assertTrue(closed)
            assertEquals(internal, controls.library.value.settings.destination)
        }
    }

    @Test fun editingOneGuideAiringPinsTheRevisedStopWithoutChangingItsIdentity() {
        val guide = program.copy(end = program.end / 60 * 60)
        val row = DvrAiring(guide, internal, now, status = DvrStatus.Scheduled, ruleIds = setOf("series"))
        val controls = Controls(library.replace(row))
        launch(controls, DvrPage.Details(row.id))
        send("Edit this airing")
        send("Review recording", Key.DirectionDown)
        send("Name", Key.DirectionDown)
        send("Choose airing", Key.DirectionDown)
        send("Choose channel", Key.DirectionDown)
        send("Start", Key.DirectionDown)
        send("End")
        send("Date", Key.DirectionDown)
        send("Hour", Key.DirectionDown)
        send("Minute", Key.DirectionRight)
        send("Minute", Key.DirectionDown)
        send("Select")
        send("End", Key.DirectionUp)
        send("Start", Key.DirectionUp)
        send("Choose channel", Key.DirectionUp)
        send("Choose airing", Key.DirectionUp)
        send("Name", Key.DirectionUp)
        send("Review recording")
        ui.runOnIdle { assertEquals(null, controls.recorded) }
        send("Save schedule")
        ui.runOnIdle {
            val revised = requireNotNull(controls.recorded)
            assertTrue(revised.fixed)
            assertEquals(row.id, revised.id)
            assertEquals(row.ruleIds, revised.ruleIds)
            assertEquals(guide.end + 60, revised.end)
            assertEquals(guide.start, revised.start)
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun missingChannelCanOnlyBeRemappedAfterAnExplicitSelection() {
        val replacement = channel.copy(playlist = "new", name = "Two", source = "Second playlist")
        val row = DvrAiring(program, internal, now, status = DvrStatus.Attention, issue = DvrIssue.Channel)
        val controls = Controls(library.replace(row)).apply { selectable = listOf(replacement) }
        launch(controls, DvrPage.Details(row.id))
        send("Edit this airing")
        send("Review recording", Key.DirectionDown)
        send("Name", Key.DirectionDown)
        send("Choose airing", Key.DirectionDown)
        send("Choose channel")
        ui.onNode(hasSetTextAction()).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        send("Two")
        send("Choose channel", Key.DirectionUp)
        send("Choose airing", Key.DirectionUp)
        send("Name", Key.DirectionUp)
        send("Review recording")
        ui.runOnIdle {
            assertEquals(channel, controls.library.value.airing(row.id)?.program?.channel)
            assertEquals(null, controls.recorded)
        }
        send("Save schedule")
        ui.runOnIdle { assertEquals(replacement, controls.recorded?.program?.channel) }
    }
}
