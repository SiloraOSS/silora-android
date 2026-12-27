package org.siloserver.silo.tv.ui.screens.livetv

import android.app.AppOpsManager
import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.format.DateFormat
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.tv.material3.Text
import java.time.ZoneId
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.siloserver.silo.common.livetv.LiveStorageUse
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrCheckedMedia
import org.siloserver.silo.tv.dvr.index
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrPart
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrReview
import org.siloserver.silo.tv.dvr.DvrReviewToken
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

    @Test fun returningWithoutDvrClearsTheRetainedRecordingsShelf() {
        val app = ui.activity.application
        val store = LiveTvStore(app.getSharedPreferences("recordings-return", 0), app.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val visit = ui.runOnIdle {
            ViewModelProvider(ui.activity)["recordings:${store.profileVisitKey}", DvrLibraryVisit::class.java]
                .apply { shelf.value = DvrShelf() }
        }
        ui.setContent {
            DvrHost(store) { Text(if (LocalDvr.current == null) "Guide" else "Recordings") }
        }
        ui.onNodeWithText("Guide").assertExists()
        ui.runOnIdle { assertNull(visit.shelf.value) }
    }

    @Test fun anOvernightReviewKeepsEachDateAndItsFullClockTogether() {
        val midnight = (now / 86_400 + 1) * 86_400
        ui.setContent {
            SiloTvTheme {
                Text(dvrWindow(midnight - 60, midnight + 60, ZoneId.of("UTC"), separateDates = true))
            }
        }
        ui.onNode(hasText(":59", substring = true) and hasText("\n", substring = true) and
            hasText(":01", substring = true)).assertExists()
    }

    @Test fun leavingSetupDuringAnInFlightProbeNeverKeepsAnUnsavedGrant() = runBlocking {
        val acquired = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val abandoned = mutableListOf<Uri>()
        val picker = object : DvrControls by Controls(library) {
            override suspend fun persist(uri: Uri): DvrIssue {
                acquired.complete(Unit)
                resume.await()
                return DvrIssue.None
            }
            override fun abandon(uri: Uri) { abandoned.add(uri) }
        }
        val uri = Uri.parse("content://fixture/tree/recordings")
        val choice = DvrFolderChoice(picker)
        val selecting = async { choice.select(uri) }
        acquired.await()
        choice.close()
        resume.complete(Unit)
        assertEquals(DvrIssue.Authorization, selecting.await())
        assertEquals(listOf(uri), abandoned)
        val kept = DvrFolderChoice(picker)
        assertEquals(DvrIssue.None, kept.select(uri))
        kept.saved()
        kept.close()
        assertEquals(listOf(uri), abandoned)
    }

    private class Controls(snapshot: DvrLibrary) : DvrControls {
        override val library = MutableStateFlow(snapshot)
        override val recordingsEnabled = MutableStateFlow(true)
        override suspend fun setRecordingsEnabled(enabled: Boolean): DvrIssue {
            recordingsEnabled.value = enabled
            return DvrIssue.None
        }
        override suspend fun hasRecordingPlans() =
            library.value.airings.any { it.pending || it.active } || library.value.rules.any { !it.suspended }
        override val aliases = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
        val version = MutableStateFlow(0L)
        override fun guideVersion(channel: DvrChannel) = version
        override var alarmAccess = true
        override val pickerAvailable = false
        var asked = false
        var switch = false
        var saves = 0
        var reviews = 0
        var stale = false
        var reviewed: DvrReviewToken? = null
        var confirmed: DvrReviewToken? = null
        var minimumBytes = 0L
        var previewRow: (DvrAiring) -> DvrAiring = { it }
        var media = DvrIssue.None
        var available = DvrIssue.None
        var conflicts = listOf<DvrAiring>()
        var selectable: List<DvrChannel>? = null
        var recorded: DvrAiring? = null
        var transport: Boolean? = null
        override suspend fun currentTransport(channel: DvrChannel) = channel.copy(hls = transport ?: channel.hls)
        var deleted: String? = null
        var failDelete = false
        var skipped: String? = null
        var reads = 0
        override fun openAlarmSettings() { asked = true }
        override suspend fun space(destination: DvrDestination) = DvrSpace(1_000_000, available)
        override suspend fun persist(uri: Uri) = error("No picker")
        override fun abandon(uri: Uri) = Unit
        override suspend fun settings(settings: DvrSettings, token: DvrReviewToken?): DvrIssue {
            confirmed = token
            if (stale) return DvrIssue.ReviewChanged
            library.value = library.value.copy(settings = settings)
            return DvrIssue.None
        }
        override suspend fun channels(): List<DvrChannel> = selectable ?: error("Unexpected channel lookup")
        override suspend fun search(query: String): List<DvrProgram> = error("Unexpected search")
        private fun token(): DvrReviewToken {
            reviews++
            return DvrReviewToken(library.value, aliases = aliases.value).also { reviewed = it }
        }

        override suspend fun review(airing: DvrAiring) =
            DvrReview(airings = listOf(previewRow(airing)), overlaps = conflicts, willSwitch = switch, issue = available,
                minimumBytes = minimumBytes, token = token())
        override suspend fun review(rule: DvrRule) = DvrReview(overlaps = conflicts, token = token())
        override suspend fun review(settings: DvrSettings) = DvrReview(changed = 1, token = token())
        override suspend fun save(airing: DvrAiring, token: DvrReviewToken?): DvrIssue {
            saves++
            confirmed = token
            if (stale) return DvrIssue.ReviewChanged
            if (switch && airing.immediate && !airing.allowSwitch) return DvrIssue.Conflict
            recorded = airing
            library.value = library.value.replace(airing.copy(
                status = if (airing.immediate) DvrStatus.Recording else DvrStatus.Scheduled,
            ))
            return DvrIssue.None
        }
        override suspend fun save(rule: DvrRule, token: DvrReviewToken?) = error("Unexpected schedule")
        override suspend fun skip(id: String): DvrIssue {
            skipped = id
            conflicts = conflicts.filterNot { it.id == id }
            library.value = DvrSchedule.skip(library.value, id)
            return DvrIssue.None
        }
        override suspend fun stopRule(id: String) = error("Unexpected rule change")
        override suspend fun extend(id: String, end: Long, token: DvrReviewToken?) = error("Unexpected extension")
        override suspend fun stop(id: String) = error("Unexpected stop")
        override suspend fun delete(id: String): DvrIssue {
            deleted = id
            if (failDelete) {
                library.value = library.value.replace(requireNotNull(library.value.airing(id)).copy(deletionPending = true))
                inspected = DvrCheckedMedia(DvrIssue.Storage, damaged = true)
                return DvrIssue.Delete
            }
            library.value = library.value.copy(airings = library.value.airings.filterNot { it.id == id })
            return DvrIssue.None
        }
        var inspected: DvrCheckedMedia? = null
        override suspend fun inspect(id: String): DvrCheckedMedia {
            reads++
            return inspected ?: DvrCheckedMedia(media, library.value.recordings[id]?.takeIf { media == DvrIssue.None })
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
        action("30 min").assertExists()
        send("Save")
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

    @Test fun durationSelectionUpdatesTheDraftAndStillNeedsReview() {
        val controls = Controls(library)
        launch(controls, DvrPage.Record(channel, null), dialog = true)
        action("30 min").assertIsSelected()
        send("Save", Key.DirectionUp)
        send("3 hours", Key.DirectionUp)
        send("1 hour")
        send("1 hour", Key.DirectionDown)
        action("1 hour").assertIsSelected()
        send("3 hours", Key.DirectionDown)
        ui.runOnIdle { assertEquals(0, controls.reviews) }
        send("Save")
        ui.runOnIdle { assertEquals(0, controls.saves) }
        send("Record now")
        ui.runOnIdle {
            val job = requireNotNull(controls.recorded)
            assertTrue(job.end - job.start in 3590L..3600L)
        }
    }

    @Test fun recordNowShowsAndConfirmsTheLiveStartForAnInProgressProgram() {
        val live = program.copy(start = now - 1800, end = now + 1800)
        val controls = Controls(library.copy(settings = DvrSettings(internal, DvrPadding(early = 5, late = 2)))).apply {
            // Simulate a provider review whose initial time is already two minutes old.
            previewRow = { it.copy(start = it.start - 120) }
        }
        val format = DateFormat.getTimeFormat(ui.activity)
        val opened = clockSeconds()
        fun liveTime(prefix: String) = hasText(prefix + format.format(Date(opened * 1000)), substring = true) or
            hasText(prefix + format.format(Date(clockSeconds() * 1000)), substring = true)
        launch(controls, DvrPage.Record(channel, live))
        ui.onNode(liveTime("Starts ")).assertExists()
        ui.onNodeWithText("Recording starts at the live broadcast", substring = true).assertExists()
        send("Save")
        ui.onNode(liveTime(" · ")).assertExists()
        ui.runOnIdle {
            assertEquals(1, controls.reviews)
            assertEquals(0, controls.saves)
        }
        val confirmed = clockSeconds()
        send("Record now")
        ui.runOnIdle {
            val job = requireNotNull(controls.recorded)
            assertTrue(job.immediate && job.start in confirmed..clockSeconds())
            assertEquals(live, job.program)
            assertEquals(live.end + 120, job.end)
            assertTrue(controls.confirmed != null && controls.confirmed === controls.reviewed)
        }
    }

    @Test fun recordingCardKeepsItsSelectionAndReportsDurationAndStatus() {
        val row = DvrAiring(program, internal, now, status = DvrStatus.Stopped)
        val media = DvrRecording(row.id, listOf(DvrPart("saved", 1880, 17_000, now)))
        val controls = Controls(library.replace(row).copy(recordings = mapOf(row.id to media)))
        launch(controls, DvrPage.Library, dialog = true)
        ui.onNodeWithText("Recordings").assertExists()
        send("Recorded", Key.DirectionRight)
        action("Recorded").assertIsSelected()
        send("Scheduled", Key.DirectionLeft)
        send("Recorded", Key.DirectionDown)
        ui.onNode(hasText("Matinee") and hasText("Under a minute") and hasText("Stopped by you"))
            .assertIsFocused()
        action("Recorded").assertIsSelected()
        send("Matinee", Key.DirectionUp)
        action("Matinee").assertIsSelected()
        action("Recorded").assertIsFocused()
    }

    @Test fun recordingSettingsShortcutRestoresItsFocusAndScheduledAiringWithPreview() {
        val row = DvrAiring(program, internal, now, status = DvrStatus.Scheduled)
        val controls = Controls(library.replace(row))
        val shelf = DvrShelf()
        val settings = mutableStateOf<DvrShelf?>(null)
        ui.setContent {
            SiloTvTheme {
                if (settings.value == null) {
                    DvrScreen(controls, DvrPage.Library, onPlay = { _, _ -> played = true }, onClose = { closed = true },
                        previewSpace = 320.dp, shelf = shelf, onRecordingSettings = { settings.value = it })
                } else Text("Recording settings")
            }
        }
        send("Recorded", Key.DirectionRight)
        send("Scheduled")
        send("Matinee", Key.DirectionUp)
        send("Scheduled", Key.DirectionUp)
        send("Add schedule", Key.DirectionRight)
        send("Filters", Key.DirectionRight)
        ui.runOnIdle { assertNull(settings.value) }
        send("Settings")
        ui.onNodeWithText("Recording settings").assertExists()
        ui.runOnIdle {
            assertTrue(settings.value === shelf)
            assertEquals(DvrSection.Scheduled, shelf.section)
            assertEquals(row.id, shelf.lastId)
            assertFalse(closed || played)
            // Recreate the library with the same visit after leaving Live TV settings.
            settings.value = null
        }
        send("Settings", Key.DirectionDown)
        send("Scheduled", Key.DirectionDown)
        action("Matinee").assertIsFocused()
    }

    @Test fun pausedTimerShowsTheNewTransportBeforeSavingTheSameChannel() {
        val row = DvrAiring(program, internal, now, issue = DvrIssue.Source, status = DvrStatus.Attention)
        val controls = Controls(library.replace(row)).apply { transport = true }
        launch(controls, DvrPage.Details(row.id))
        send("Edit this airing")
        send("Save")
        ui.onNodeWithText("HLS (experimental)", substring = true).assertExists()
        ui.runOnIdle { assertEquals(null, controls.recorded) }
        send("Save schedule")
        ui.runOnIdle { assertEquals(channel.copy(hls = true), controls.recorded?.program?.channel) }
    }

    @Test fun timerWithNoAlarmAccessNeverLooksReady() {
        val controls = Controls(library).apply { alarmAccess = false }
        launch(controls, DvrPage.Schedule(program))
        send("Save")
        action("Save schedule").assertDoesNotExist()
        send("Allow alarms")
        ui.runOnIdle { assertTrue(controls.asked && controls.recorded == null) }
    }

    @Test fun lastConnectionBecomingBusyDuringReviewNeedsAnotherDecision() {
        val controls = Controls(library)
        launch(controls, DvrPage.Record(channel, null))
        action("30 min").assertExists()
        send("Save")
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

    @Test fun guideAndRuleUpdatesReplaceOverlapReviewsAndRequireFreshConfirmation() {
        val other = DvrAiring(program.copy(title = "Other"), internal, now)
        val controls = Controls(library).apply { minimumBytes = 15_000_000 }
        launch(controls, DvrPage.Schedule(program))
        send("Save")
        action("Save schedule").assertIsFocused()
        ui.onNodeWithText("At least ", substring = true).assertExists()
        ui.runOnIdle {
            controls.conflicts = listOf(other)
            controls.version.value++
        }
        action("Save with overlap").assertIsFocused()
        ui.onNodeWithText("The schedule changed.", substring = true).assertExists()
        send("Save with overlap", Key.DirectionDown)
        send("Overlapping recordings")
        action("Other").assertIsFocused()
        ui.runOnIdle {
            controls.conflicts = emptyList()
            controls.library.value = library.copy(rules = listOf(DvrRule(other.program, now)))
        }
        action("Other").assertDoesNotExist()
        action("Save schedule").assertIsFocused()
        ui.runOnIdle {
            assertEquals(0, controls.saves)
            assertEquals(3, controls.reviews)
        }
        send("Save schedule")
        ui.runOnIdle {
            assertTrue(controls.confirmed != null && controls.confirmed === controls.reviewed)
            assertEquals(1, controls.saves)
        }
    }

    @Test fun playbackProgressKeepsTheSwitchDecisionButProviderChangesDismissIt() {
        val other = DvrAiring(program.copy(channel = channel.copy(id = 3L)), internal, now,
            status = DvrStatus.Recording)
        val media = DvrRecording(other.id, listOf(DvrPart("part", 1880, 17_000, now)))
        val controls = Controls(library.replace(other).index(media)).apply { switch = true }
        launch(controls, DvrPage.Record(channel, null))
        action("30 min").assertExists()
        send("Save")
        send("Record now")
        send("Cancel", Key.DirectionDown)
        ui.runOnIdle { controls.library.value = controls.library.value.index(media.copy(resumeMs = 7500)) }
        action("Stop live TV and record").assertIsFocused()
        ui.runOnIdle {
            assertEquals(1, controls.reviews)
            controls.aliases.value = mapOf(channel.playlist to setOf("second"))
        }
        action("Stop live TV and record").assertDoesNotExist()
        action("Record now").assertIsFocused()
        ui.runOnIdle {
            assertEquals(2, controls.reviews)
            assertEquals(0, controls.saves)
        }
        send("Record now")
        send("Cancel", Key.DirectionDown)
        send("Stop live TV and record")
        ui.runOnIdle {
            assertTrue(controls.recorded?.allowSwitch == true)
            assertTrue(controls.confirmed != null && controls.confirmed === controls.reviewed)
        }
    }

    @Test fun openOneOffReviewDisplaysCorrectedAndAmbiguousGuideChangesBeforeSaving() {
        val controls = Controls(library)
        launch(controls, DvrPage.Schedule(program))
        send("Save")
        ui.onNodeWithText("Previously", substring = true).assertDoesNotExist()
        ui.runOnIdle {
            val moved = program.copy(start = program.start + 60, end = program.end + 60)
            controls.previewRow = { it.copy(program = moved, start = moved.start, end = moved.end, previous = program) }
            controls.version.value++
        }
        ui.onNodeWithText("Previously", substring = true).assertExists()
        action("Save schedule").assertIsFocused()
        ui.runOnIdle {
            controls.previewRow = { it.copy(issue = DvrIssue.GuideChange) }
            controls.version.value++
        }
        ui.onNodeWithText("Previously", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Check guide change.", substring = true).assertExists()
        action("Save schedule").assertIsFocused()
        ui.runOnIdle { assertEquals(0, controls.saves) }
    }

    @Test fun changedDefaultsRefreshDestinationAndInheritedMinutesBeforeSaving() {
        val controls = Controls(library)
        launch(controls, DvrPage.Schedule(program))
        send("Save")
        val next = DvrSettings(DvrDestination("tree"), DvrPadding(early = 3, late = 5))
        ui.runOnIdle { controls.library.value = library.copy(settings = next) }
        action("Save schedule").assertIsFocused()
        send("Save schedule")
        ui.runOnIdle {
            val saved = requireNotNull(controls.recorded)
            assertEquals(next.destination, saved.destination)
            assertEquals(program.start - 180, saved.start)
            assertEquals(program.end + 300, saved.end)
            assertEquals(null, saved.padding)
            assertTrue(controls.confirmed != null && controls.confirmed === controls.reviewed)
        }
    }

    @Test fun consecutiveStaleSaveRejectionsEachRequireANewReviewAndRemotePress() {
        val controls = Controls(library).apply { stale = true }
        launch(controls, DvrPage.Schedule(program))
        send("Save")
        repeat(2) { index ->
            send("Save schedule")
            action("Save schedule").assertIsFocused()
            ui.onNodeWithText("The schedule changed.", substring = true).assertExists()
            ui.runOnIdle {
                assertEquals(index + 1, controls.saves)
                assertEquals(index + 2, controls.reviews)
                assertTrue(controls.confirmed !== controls.reviewed)
                assertEquals(null, controls.recorded)
            }
        }
        ui.runOnIdle { controls.stale = false }
        send("Save schedule")
        ui.runOnIdle { assertTrue(controls.confirmed != null && controls.confirmed === controls.reviewed) }
    }

    @Test fun pickerStartsAtTheDocumentButKeepsTheOriginalFolderGrant() {
        val authority = "com.android.externalstorage.documents"
        val id = "ABCD-1234:TV/Saved recordings"
        val tree = DocumentsContract.buildTreeDocumentUri(authority, id)
        val initial = dvrPickerStart(tree)
        assertEquals(DocumentsContract.buildDocumentUri(authority, id), initial)
        assertTrue(initial != tree)
        assertEquals(null, dvrPickerStart(initial))
        assertEquals(null, dvrPickerStart(Uri.parse("content://bad/tree")))
        assertEquals(null, dvrPickerStart(Uri.parse("file:///tree/not-a-document")))
        assertEquals(null, dvrPickerStart(null))
    }

    @Test fun unwritableDestinationCannotRecordOrInterruptViewing() {
        val controls = Controls(library).apply {
            available = DvrIssue.NoSpace
            switch = true
        }
        launch(controls, DvrPage.Record(channel, null))
        action("30 min").assertExists()
        send("Save")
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
        ui.onNodeWithText("The folder is available again.", substring = true).assertExists()
        ui.onNodeWithText("Reconnect the USB drive", substring = true).assertDoesNotExist()
        ui.runOnIdle { assertTrue(controls.reads >= 2 && controls.deleted == null) }
    }

    @Test fun damagedTailOffersOnlyTheVerifiedPrefixAndKeepsTheOriginalIndex() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Partial, issue = DvrIssue.Drive)
        val full = DvrRecording(row.id, listOf(DvrPart("a", 1880, 17_000, now), DvrPart("b", 1880, 20_000, now + 17)),
            resumeMs = 30_000)
        val prefix = full.copy(parts = full.parts.take(1))
        val controls = Controls(library.replace(row).index(full.compact()))
        controls.inspected = DvrCheckedMedia(DvrIssue.Storage, prefix, damaged = true)
        var selected: DvrPlayTarget? = null
        ui.setContent {
            SiloTvTheme {
                DvrScreen(controls, DvrPage.Details(row.id), onPlay = { item, at ->
                    selected = item
                    assertEquals(0L, at)
                }, onClose = {})
            }
        }
        action("Play").assertIsFocused()
        action("Retry").assertExists()
        action("Delete recording").assertExists()
        ui.onNodeWithText("Saved 00:17", substring = true).assertExists()
        ui.onNodeWithText("Reconnect the USB drive", substring = true).assertDoesNotExist()
        ui.onNodeWithText("missing or damaged", substring = true).assertExists()
        send("Play")
        ui.runOnIdle {
            assertEquals(prefix, selected?.recording)
            assertTrue(requireNotNull(selected).damaged)
            assertEquals(full.compact(), controls.library.value.recordings[row.id])
        }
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

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun failedDeletionRechecksTheSurvivingFilesWithoutReopeningTheDetails() {
        val row = DvrAiring(program, DvrDestination("tree"), now, status = DvrStatus.Completed)
        val media = DvrRecording(row.id, listOf(DvrPart("a", 1880, 17_000, now), DvrPart("b", 1880, 20_000, now + 17)))
        val controls = Controls(library.replace(row).index(media)).apply { failDelete = true }
        launch(controls, DvrPage.Details(row.id))
        send("Play", Key.DirectionDown)
        send("Delete recording")
        send("Cancel", Key.DirectionDown)
        ui.onNode(hasText("Delete recording") and hasClickAction() and hasAnyAncestor(isDialog()))
            .assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitForIdle()
        action("Play").assertDoesNotExist()
        action("Retry").assertIsFocused()
        action("Retry deletion").assertExists()
        ui.runOnIdle {
            assertTrue(controls.reads >= 2)
            assertEquals(media, controls.library.value.recordings[row.id])
        }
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
        send("Recorded", Key.DirectionRight)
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
        send("Save")
        send("View schedule")
        action("Edit rule").assertIsFocused()
        ui.runOnIdle { assertEquals(listOf(existing), controls.library.value.rules) }
    }

    @Test fun duplicateSeriesCreatedDuringReviewOffersTheExistingSchedule() {
        val controls = Controls(library)
        launch(controls, DvrPage.Schedule(program, series = true))
        send("Save")
        action("Save schedule").assertIsFocused()
        val existing = DvrRule(program, now)
        ui.runOnIdle { controls.library.value = library.copy(rules = listOf(existing)) }
        action("Save schedule").assertDoesNotExist()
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
        send("Recorded", Key.DirectionCenter)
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
        send("Save")
        send("Save schedule", Key.Back)
        action("Save").assertIsFocused()
        ui.runOnIdle { assertFalse(closed) }
        send("Save", Key.Back)
        ui.runOnIdle { assertTrue(closed && controls.recorded == null) }
    }

    @Test fun lateLibraryItemsKeepScrollAndFocusWhenReturningFromDetails() {
        val rows = (1..12).map { index ->
            DvrAiring(program.copy(title = "Movie $index"), internal, now, start = now - index, status = DvrStatus.Missed)
        }
        val controls = Controls(library.copy(airings = rows))
        launch(controls, DvrPage.Library, dialog = true)
        send("Recorded", Key.DirectionDown)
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
        send("Recorded", Key.DirectionRight)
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
        send("Save")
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
        send("Save")
        action("Overlapping recordings").assertExists()
        action("Choose a timer to skip").assertDoesNotExist()
        ui.runOnIdle { assertEquals(null, controls.skipped) }
    }

    private fun awaitStorageRow(text: String) = ui.waitUntil(5_000) {
        ui.onAllNodes(hasText(text) and isFocused()).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun allFilesAccessOpensSettingsOnlyOnConfirmationAndRefreshesWithoutChoosingAFolder() {
        val app = ui.activity.application
        val android = shadowOf(app)
        val ops = shadowOf(checkNotNull(app.getSystemService(AppOpsManager::class.java)))
        fun access(mode: Int) =
            ops.setMode("android:manage_external_storage", app.applicationInfo.uid, app.packageName, mode)
        access(AppOpsManager.MODE_IGNORED)
        ShadowEnvironment.addExternalDir("primary")
        ui.setContent {
            SiloTvTheme {
                LiveStoragePicker(LiveStorageUse.Recordings, null, false, null,
                    onDismiss = { error("Unexpected dismissal") }, onChoose = { error("Unexpected write probe") })
            }
        }
        awaitStorageRow("Internal storage")
        if (!BuildConfig.ALL_FILES_ACCESS_SUPPORTED) {
            action("All files access").assertDoesNotExist()
            return
        }
        action("All files access").assertExists()
        send("Internal storage", Key.DirectionDown)
        send("All files access")
        awaitStorageRow("Cancel")
        send("Cancel")
        awaitStorageRow("All files access")
        assertNull(android.nextStartedActivity)
        send("All files access")
        awaitStorageRow("Cancel")
        assertNull(android.nextStartedActivity)
        send("Cancel", Key.DirectionDown)
        send("Open Android settings")
        val intent = assertNotNull(android.nextStartedActivity)
        assertEquals(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, intent.action)
        assertEquals("package:${app.packageName}", intent.dataString)

        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        access(AppOpsManager.MODE_ALLOWED)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("On · Manage in Android settings")).fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(android.nextStartedActivity)
    }

    @Test fun backCancelsInAppProbeWithoutApplyingItsResult() {
        val pending = CompletableDeferred<Unit>()
        var accepted = false
        var cancelled = false
        val visible = mutableStateOf(true)
        ui.setContent {
            SiloTvTheme {
                if (visible.value) LiveStoragePicker(LiveStorageUse.Recordings, null, false, null,
                    onDismiss = { visible.value = false },
                    onChoose = {
                        try {
                            pending.await()
                            accepted = true
                            null
                        } finally {
                            cancelled = !accepted
                        }
                    })
            }
        }
        awaitStorageRow("Internal storage")
        send("Internal storage")
        awaitStorageRow("Default folder")
        send("Default folder")
        ui.onNodeWithText("Checking storage…").assertExists()
        ui.runOnIdle {
            val dialog = ShadowDialog.getShownDialogs().last { it.isShowing }
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            pending.complete(Unit)
        }
        ui.waitForIdle()
        assertFalse(visible.value || accepted)
        assertTrue(cancelled)
    }

    @Test fun changedDefaultsRequireReviewBeforeMovingFutureWrites() {
        val usb = DvrDestination("tree")
        val controls = Controls(library.copy(settings = DvrSettings(usb)))
        launch(controls, DvrPage.Setup, dialog = true)
        send("USB folder")
        awaitStorageRow("Internal storage")
        action("Android folder picker").assertDoesNotExist()
        send("Internal storage")
        awaitStorageRow("Default folder")
        send("Default folder")
        send("Internal storage", Key.DirectionDown)
        send("Check storage", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send("Save")
        ui.onNodeWithText("1 upcoming timer will change.").assertExists()
        val token = ui.runOnIdle {
            assertEquals(usb, controls.library.value.settings.destination)
            requireNotNull(controls.reviewed)
        }
        send("Apply changes")
        ui.runOnIdle {
            assertTrue(closed)
            assertTrue(controls.confirmed === token)
            assertEquals(internal, controls.library.value.settings.destination)
        }
    }

    @Test fun firstUseDoesNotReplaceAnExternallyConfiguredDestination() {
        val controls = Controls(DvrLibrary())
        launch(controls, DvrPage.Setup)
        send("Internal storage", Key.DirectionDown)
        send("Check storage", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        val changed = DvrSettings(DvrDestination("tree"), DvrPadding(late = 10))
        ui.runOnIdle { controls.library.value = library.copy(settings = changed) }
        send("Save")
        action("Apply changes").assertIsFocused()
        ui.runOnIdle {
            assertEquals(changed, controls.library.value.settings)
            assertEquals(null, controls.confirmed)
            assertFalse(closed)
        }
    }

    @Test fun editingOneGuideAiringPinsTheRevisedStopWithoutChangingItsIdentity() {
        val guide = program.copy(end = program.end / 60 * 60)
        val row = DvrAiring(guide, internal, now, status = DvrStatus.Scheduled, ruleIds = setOf("series"))
        val controls = Controls(library.replace(row))
        launch(controls, DvrPage.Details(row.id))
        send("Edit this airing")
        send("Save", Key.DirectionUp)
        send("Stop late", Key.DirectionUp)
        send("Start early", Key.DirectionUp)
        send("Use defaults", Key.DirectionUp)
        ui.onNodeWithText("Set the date and time to stop", substring = true).assertExists()
        send("End")
        send("Date", Key.DirectionDown)
        send("Hour", Key.DirectionDown)
        send("Minute", Key.DirectionRight)
        send("Minute", Key.DirectionDown)
        send("Save")
        send("End", Key.DirectionDown)
        send("Use defaults", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send("Save")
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
        send("Save", Key.DirectionUp)
        send("Stop late", Key.DirectionUp)
        send("Start early", Key.DirectionUp)
        send("Use defaults", Key.DirectionUp)
        send("End", Key.DirectionUp)
        send("Start", Key.DirectionUp)
        send("Choose channel")
        ui.onNode(hasSetTextAction()).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        send("Two")
        send("Choose channel", Key.DirectionDown)
        send("Start", Key.DirectionDown)
        send("End", Key.DirectionDown)
        send("Use defaults", Key.DirectionDown)
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send("Save")
        ui.runOnIdle {
            assertEquals(channel, controls.library.value.airing(row.id)?.program?.channel)
            assertEquals(null, controls.recorded)
        }
        send("Save schedule")
        ui.runOnIdle { assertEquals(replacement, controls.recorded?.program?.channel) }
    }
}
