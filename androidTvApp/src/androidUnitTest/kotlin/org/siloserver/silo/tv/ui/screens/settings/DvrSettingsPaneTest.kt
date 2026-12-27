package org.siloserver.silo.tv.ui.screens.settings

import android.app.Application
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrReview
import org.siloserver.silo.tv.dvr.DvrReviewToken
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrSchedule
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.DvrSpace
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.dvrNow
import org.siloserver.silo.tv.dvr.reviewAirings
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class DvrSettingsPaneTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val ready = mutableStateOf(true)
    private val controls = SettingsControls()

    private fun launch(recordingsShortcut: Boolean = false) {
        val liveTv = LiveTvExperiment(ui.activity.getSharedPreferences("recordings_pane", 0))
        ui.setContent {
            SiloTvTheme {
                val rail = remember { FocusRequester() }
                val first = remember { FocusRequester() }
                Row(Modifier.fillMaxSize()) {
                    SettingsActionRow("Settings", {}, focusRequester = rail, modifier = Modifier.width(200.dp))
                    Column(Modifier.weight(1f)) {
                        val category = TvSettingsCategory.LiveTv
                        SettingsPaneHeader(category.icon, stringResource(category.title), stringResource(category.blurb))
                        LiveTvSettingsPane(rememberLazyListState(), first, rail, Modifier, liveTv,
                            initialRecordingSettings = recordingsShortcut,
                            recordingController = { controls.takeIf { ready.value } })
                    }
                }
            }
        }
        if (!recordingsShortcut) ui.onNodeWithText("General").performSemanticsAction(SemanticsActions.RequestFocus)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun send(label: String, key: Key = Key.DirectionCenter, dialog: Boolean = false) {
        val action = hasText(label) and hasClickAction() and isFocused()
        ui.onNode(if (dialog) action and hasAnyAncestor(isDialog()) else action).performKeyInput { pressKey(key) }
        ui.mainClock.advanceTimeBy(150)
        ui.waitForIdle()
    }

    private fun back() {
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    private fun openFourthEntry() {
        send("General", Key.DirectionDown)
        send("Playback", Key.DirectionDown)
        send("Interface & EPG", Key.DirectionDown)
        send("Recordings")
    }

    private fun moveToStartEarly() {
        send("Enable recordings", Key.DirectionDown)
        send("Recording destination", Key.DirectionDown)
        send("Check storage", Key.DirectionDown)
    }

    private fun chooseOneMinute(row: String) {
        send(row)
        send("On time", Key.DirectionDown, dialog = true)
        send("1 min", dialog = true)
    }

    private fun addTimer(ownPadding: DvrPadding? = null, destination: DvrDestination = DvrDestination()): DvrAiring {
        val now = dvrNow()
        val program = DvrProgram(DvrChannel("lineup", 1, "One", "Studio"), now + 3600, now + 7200, "Matinee")
        val timer = DvrAiring(program, destination, now, status = DvrStatus.Scheduled,
            padding = ownPadding, ownPadding = ownPadding)
        controls.library.value = DvrLibrary(DvrSettings(destination), listOf(timer))
        return timer
    }

    @Test fun recordingsShortcutWaitsForTheFirstRowThenBackReturnsToTheSectionList() {
        ready.value = false
        launch(recordingsShortcut = true)
        ui.onNodeWithText("Settings").performSemanticsAction(SemanticsActions.RequestFocus)
        ui.onNodeWithText("Live TV").assertExists()
        ui.onNodeWithText("RECORDINGS").assertExists()
        ui.onNodeWithText("General").assertDoesNotExist()
        ui.mainClock.advanceTimeBy(3_000)
        ui.runOnIdle { ready.value = true }
        ui.onNodeWithText("Enable recordings").assertIsFocused().assertIsOn()
        ui.onNode(isDialog()).assertDoesNotExist()
        back()
        send("Recordings", Key.DirectionUp)
        send("Interface & EPG", Key.DirectionUp)
        send("Playback", Key.DirectionUp)
        send("General")
        ui.onNodeWithText("Playlists").assertIsFocused()
        back()
        ui.onNodeWithText("General").assertIsFocused()
    }

    @Test fun recordingsOpensLikeGeneralAfterSlowProfileLoadAndBackKeepsBothNewDefaults() {
        launch()
        send("General")
        ui.onNodeWithText("Playlists").assertIsFocused()
        back()
        ready.value = false
        openFourthEntry()
        ui.mainClock.advanceTimeBy(3_000)
        ui.runOnIdle { ready.value = true }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText("Live TV").assertExists()
        ui.onNodeWithText("RECORDINGS").assertExists()
        ui.onNodeWithText("Save").assertDoesNotExist()
        ui.onNodeWithText("Cancel").assertDoesNotExist()
        moveToStartEarly()
        chooseOneMinute("Start early")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(hasText("Start early") and hasText("1 min")).assertIsFocused()
        assertEquals(DvrPadding(early = 1), controls.library.value.settings.padding)
        send("Start early", Key.DirectionDown)
        chooseOneMinute("Stop late")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(hasText("Stop late") and hasText("1 min")).assertIsFocused()
        assertEquals(DvrPadding(early = 1, late = 1), controls.library.value.settings.padding)
        back()
        ui.onNodeWithText("Recordings").assertIsFocused()
        assertEquals(2, controls.saves)
        send("Recordings")
        ui.onNode(hasText("Start early") and hasText("1 min")).assertExists()
        ui.onNode(hasText("Stop late") and hasText("1 min")).assertExists()
        ui.onNodeWithText("Enable recordings").assertIsFocused().assertIsOn()
    }

    @Test fun disabledRowsSkipFocusAndStorageChecksUntilEnabled() {
        controls.recordingsEnabled.value = false
        controls.pinProtected = true
        controls.library.value = DvrLibrary()
        launch()
        openFourthEntry()
        val toggle = "Enable recordings"
        val rows = listOf("Recording destination", "Check storage", "Start early", "Stop late", "Record while profile is locked")
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOff()
        rows.forEach { ui.onNodeWithText(it).assertIsNotEnabled() }
        ui.onNode(hasText("Recording destination") and hasText("Choose a folder")).assertExists()
        send(toggle, Key.DirectionDown)
        ui.onNodeWithText(toggle).assertIsFocused()
        ui.onNodeWithText("Checking storage…").assertDoesNotExist()
        assertEquals(0, controls.probes)

        send(toggle)
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOn()
        rows.forEach { ui.onNodeWithText(it).assertIsEnabled() }
        assertEquals(1, controls.probes)
        send(toggle, Key.DirectionDown)
        ui.onNode(hasText("Recording destination") and hasText("Choose a folder")).assertIsFocused()
        assertNull(controls.library.value.settings.destination)
        send("Recording destination", Key.DirectionUp)
        send(toggle)
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOff()
        back()
        send("Recordings")
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOff()
        assertEquals(1, controls.probes)
        assertEquals(0, controls.saves)
    }

    @Test fun disablingChecksPlansAcrossProfilesAndDefaultsToCancel() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        controls.plansOnDevice = true
        launch()
        openFourthEntry()
        val toggle = "Enable recordings"
        send(toggle)
        ui.onNodeWithText("Turn off recordings?").assertExists()
        send("Cancel", dialog = true)
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOn()
        send(toggle)
        send("Cancel", Key.DirectionRight, dialog = true)
        send("Turn off", dialog = true)
        ui.onNodeWithText(toggle).assertIsFocused().assertIsOff()
        ui.onNodeWithText("Recording destination").assertIsNotEnabled()
        assertEquals(0, controls.saves)
    }

    @Test fun changingPaddingBeforeChoosingStorageDoesNotEnableThePlayerShortcut() {
        controls.library.value = DvrLibrary()
        launch()
        openFourthEntry()
        moveToStartEarly()
        chooseOneMinute("Start early")
        assertEquals(DvrSettings(padding = DvrPadding(early = 1)), controls.library.value.settings)
        ui.onNode(hasText("Recording destination") and hasText("Choose a folder")).assertExists()
    }

    @Test fun scheduledTimerWithItsOwnPaddingDoesNotPromptForUnrelatedDefault() {
        val timer = addTimer(ownPadding = DvrPadding())
        launch()
        openFourthEntry()
        moveToStartEarly()
        chooseOneMinute("Start early")
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(hasText("Start early") and hasText("1 min")).assertIsFocused()
        assertEquals(DvrPadding(early = 1), controls.library.value.settings.padding)
        assertEquals(timer, controls.library.value.airings.single())
        assertEquals(1, controls.saves)
    }

    @Test fun changedTimerWaitsForConfirmationAndBackingOutKeepsThePreviousValue() {
        val timer = addTimer()
        launch()
        openFourthEntry()
        moveToStartEarly()
        chooseOneMinute("Start early")
        ui.onNodeWithText("1 upcoming timer will change.").assertExists()
        assertEquals(0, controls.saves)
        ui.runOnIdle {
            val dialog = ShadowDialog.getShownDialogs().last { it.isShowing }
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        ui.onNode(isDialog()).assertDoesNotExist()
        ui.onNode(hasText("Start early") and hasText("On time")).assertIsFocused()
        assertEquals(DvrPadding(), controls.library.value.settings.padding)
        assertEquals(timer, controls.library.value.airings.single())
        chooseOneMinute("Start early")
        send("Apply changes", dialog = true)
        ui.onNode(hasText("Start early") and hasText("1 min")).assertIsFocused()
        assertEquals(DvrPadding(early = 1), controls.library.value.settings.padding)
        assertEquals(timer.start - 60, controls.library.value.airings.single().start)
        assertEquals(1, controls.saves)
    }

    @Test fun switchingStorageReviewsFutureWritesEvenIfTimerHasItsOwnPadding() {
        val timer = addTimer(ownPadding = DvrPadding(), destination = DvrDestination("tree"))
        launch()
        openFourthEntry()
        fun choose(label: String) {
            ui.waitUntil(5_000) {
                ui.onAllNodes(hasText(label) and isFocused() and hasAnyAncestor(isDialog()))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            send(label, dialog = true)
        }
        send("Enable recordings", Key.DirectionDown)
        send("Recording destination")
        choose("Internal storage")
        choose("Default folder")
        assertEquals(0, controls.saves)
        assertEquals(timer, controls.library.value.airings.single())
        choose("Apply changes")
        ui.onNode(hasText("Recording destination") and hasText("Internal storage")).assertIsFocused()
        assertEquals(DvrDestination(), controls.library.value.settings.destination)
        assertEquals(DvrDestination(), controls.library.value.airings.single().destination)
        assertEquals(1, controls.saves)
    }

    @Test fun lockedProfileChangeRequiresConfirmationEvenWithoutTimersAndCancelLeavesItOff() {
        val row = "Record while profile is locked"
        controls.pinProtected = true
        launch()
        openFourthEntry()
        moveToStartEarly()
        send("Start early", Key.DirectionDown)
        send("Stop late", Key.DirectionDown)
        send(row)
        send("Apply changes", Key.DirectionDown, dialog = true)
        send("Cancel", dialog = true)
        ui.onNodeWithText(row).assertIsFocused().assertIsOff()
        assertEquals(0, controls.saves)
        send(row)
        assertFalse(controls.library.value.settings.recordWhileLocked)
        send("Apply changes", dialog = true)
        ui.onNodeWithText(row).assertIsFocused().assertIsOn()
        assertEquals(1, controls.saves)
        assertTrue(controls.library.value.settings.recordWhileLocked)
        back()
        ui.onNodeWithText("Recordings").assertIsFocused()
    }

    private class SettingsControls : DvrControls {
        override val recordingsEnabled = MutableStateFlow(true)
        override val library = MutableStateFlow(DvrLibrary(settings = DvrSettings(DvrDestination())))
        override var pinProtected = false
        override val alarmAccess = true
        override val pickerAvailable = false
        var saves = 0
        var probes = 0
        var plansOnDevice = false
        private var reviewed: DvrReviewToken? = null
        override suspend fun hasRecordingPlans() = plansOnDevice
        override suspend fun setRecordingsEnabled(enabled: Boolean): DvrIssue {
            recordingsEnabled.value = enabled
            return DvrIssue.None
        }
        override suspend fun space(destination: DvrDestination): DvrSpace {
            probes++
            return DvrSpace(10_000_000)
        }
        override suspend fun review(settings: DvrSettings): DvrReview {
            val before = library.value
            val proposed = DvrSchedule.settings(before, settings, dvrNow())
            val changed = proposed.reviewAirings(before)
            return DvrReview(airings = changed, changed = changed.size,
                token = DvrReviewToken(before, proposed).also { reviewed = it })
        }
        override suspend fun settings(settings: DvrSettings, token: DvrReviewToken?): DvrIssue {
            if (token == null || token !== reviewed) return DvrIssue.ReviewChanged
            library.value = token.checked(library.value, aliases.value, null) {
                DvrSchedule.settings(it, settings, dvrNow())
            }
            saves++
            return DvrIssue.None
        }

        override fun openAlarmSettings() = error("Unexpected alarm access")
        override suspend fun persist(uri: Uri) = error("No picker")
        override fun abandon(uri: Uri) = error("No picker")
        override suspend fun channels() = error("Unexpected channel lookup")
        override suspend fun search(query: String) = error("Unexpected search")
        override suspend fun review(airing: DvrAiring) = error("Unexpected timer")
        override suspend fun review(rule: DvrRule) = error("Unexpected rule")
        override suspend fun save(airing: DvrAiring, token: DvrReviewToken?) = error("Unexpected timer")
        override suspend fun save(rule: DvrRule, token: DvrReviewToken?) = error("Unexpected rule")
        override suspend fun skip(id: String) = error("Unexpected timer")
        override suspend fun stopRule(id: String) = error("Unexpected rule")
        override suspend fun extend(id: String, end: Long, token: DvrReviewToken?) = error("Unexpected timer")
        override suspend fun stop(id: String) = error("Unexpected timer")
        override suspend fun delete(id: String) = error("Unexpected deletion")
        override suspend fun inspect(id: String) = error("Unexpected media inspection")
        override suspend fun retry(id: String) = error("Unexpected timer")
        override suspend fun updateGuide(playlist: String) = error("Unexpected guide update")
    }
}
