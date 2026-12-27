package org.siloserver.silo.tv.ui.screens.settings

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.StorageVolumeBuilder
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.INTERNAL_REWIND_FOLDER
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.RewindHistoryMinutes
import org.siloserver.silo.common.watchparty.WatchPartyExperiment
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.data.preferences.LiveGuideInactivityTimeout
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.GuideFocusStyle
import org.siloserver.silo.tv.data.preferences.PlaylistLayout
import org.siloserver.silo.tv.data.preferences.TvStartupScreen
import org.siloserver.silo.tv.data.preferences.TvTrailerButtonPreference
import org.siloserver.silo.tv.ui.screens.livetv.MULTIVIEW_BACKGROUND_MS
import org.siloserver.silo.tv.ui.screens.livetv.hasLiveFolderPicker
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveTvExperimentTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun startupScreenDefaultsToHomeAndPersistsAcrossLaunches() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_startup_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        assertEquals(TvStartupScreen.Home, liveTv.startupScreen.value)
        liveTv.setStartupScreen(TvStartupScreen.Guide)
        liveTv.setEnabled(false)
        assertEquals(TvStartupScreen.Guide, LiveTvExperiment(prefs).startupScreen.value)
        liveTv.setStartupScreen(TvStartupScreen.Fullscreen)
        assertFalse(LiveTvExperiment(prefs).enabled.value)
        assertEquals(TvStartupScreen.Fullscreen, LiveTvExperiment(prefs).startupScreen.value)
        liveTv.setStartupScreen(TvStartupScreen.Home)
        assertEquals(TvStartupScreen.Home, LiveTvExperiment(prefs).startupScreen.value)
        prefs.edit().putString("live_tv_startup_screen", "unknown").apply()
        assertEquals(TvStartupScreen.Home, LiveTvExperiment(prefs).startupScreen.value)
    }

    @Test
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun startupPickerOpensAtExistingChoiceAndBackKeepsTheSelection() {
        val prefs = ui.activity.getSharedPreferences("tv_startup", 0)
        prefs.edit().putString("live_tv_startup_screen", "Guide").apply()
        val liveTv = LiveTvExperiment(prefs)
        ui.setContent { Column { TvStartupScreenRow(liveTv) } }
        fun open() {
            ui.onNodeWithText("Startup screen").performSemanticsAction(SemanticsActions.RequestFocus)
                .performSemanticsAction(SemanticsActions.OnClick)
        }
        fun press(label: String, key: Key) {
            ui.onNode(hasText(label) and isFocused() and hasAnyAncestor(isDialog())).performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        open()
        press("Live TV guide", Key.DirectionDown)
        press("Live TV full screen", Key.DirectionCenter)
        assertEquals(TvStartupScreen.Fullscreen, LiveTvExperiment(prefs).startupScreen.value)
        open()
        press("Live TV full screen", Key.DirectionUp)
        ui.onNodeWithText("Live TV guide").assertIsFocused()
        // Back belongs to the dialog window, not the Compose view inside it.
        ui.runOnIdle {
            val dialog = ShadowDialog.getShownDialogs().last { it.isShowing }
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        ui.onNodeWithText("Live TV guide").assertDoesNotExist()
        ui.onNodeWithText("Startup screen").assertIsFocused()
        assertEquals(TvStartupScreen.Fullscreen, LiveTvExperiment(prefs).startupScreen.value)
    }

    @Test fun confirmExitDefaultsOnAndPreservesExistingRewindPreference() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_exit_test", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("live_tv_local_timeshift", true).apply()
        val liveTv = LiveTvExperiment(prefs)
        assertTrue(liveTv.guide.value.confirmExit)
        liveTv.setGuide(liveTv.guide.value.copy(confirmExit = false))
        val restored = LiveTvExperiment(prefs).guide.value
        assertFalse(restored.confirmExit)
        assertTrue(restored.localTimeshift)
        assertFalse(restored.storageRewind)
        assertNull(restored.rewindFolder)
        assertTrue(restored.adaptiveBuffering)
        assertTrue(restored.preloadNextReplay)
    }

    @Test fun storageRewindDefaultsOffAndPersistsOnlySupportedHistoryLengths() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_storage_rewind_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        val defaults = liveTv.guide.value
        assertFalse(defaults.localTimeshift)
        assertFalse(defaults.storageRewind)
        assertNull(defaults.rewindFolder)
        assertEquals(120, defaults.rewindMinutes)
        assertEquals(listOf(30, 60, 120), RewindHistoryMinutes)
        val folder = "content://com.android.externalstorage.documents/tree/primary%3ARewind"
        val storage = defaults.copy(localTimeshift = true, storageRewind = true, rewindFolder = folder)
        ui.setContent {
            val guide by liveTv.guide.collectAsState()
            Column { LiveRewindRows(guide, liveTv) {} }
        }
        ui.onNodeWithText("Maximum Timeshift history").assertDoesNotExist()
        liveTv.setGuide(storage)
        ui.onNodeWithText("120 minutes").assertExists()
        for (minutes in RewindHistoryMinutes) {
            val choice = storage.copy(rewindMinutes = minutes)
            liveTv.setGuide(choice)
            assertEquals(choice, LiveTvExperiment(prefs).guide.value)
            ui.onNodeWithText("$minutes minutes").assertExists()
        }
        prefs.edit().putInt("live_tv_rewind_minutes", 15).apply()
        assertEquals(120, LiveTvExperiment(prefs).guide.value.rewindMinutes)
        val memory = storage.copy(storageRewind = false)
        liveTv.setGuide(memory)
        ui.onNodeWithText("Maximum Timeshift history").assertDoesNotExist()
        assertEquals(memory, LiveTvExperiment(prefs).guide.value)
        liveTv.setGuide(memory.copy(rewindFolder = null))
        assertNull(LiveTvExperiment(prefs).guide.value.rewindFolder)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun frameworkStubStillAllowsUsbBrowsingAndCancelKeepsMemoryEnabled() {
        ShadowEnvironment.addExternalDir("primary")
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        val manager = shadowOf(ui.activity.packageManager)
        val stub = ComponentName("com.android.tv.frameworkpackagestubs", "DocumentsStub")
        val handler = manager.addActivityIfNotPresent(stub)
        manager.setResolveInfosForIntent(intent, listOf(ResolveInfo().apply { activityInfo = handler }))
        assertEquals(stub, intent.resolveActivity(ui.activity.packageManager))
        assertFalse(ui.activity.hasLiveFolderPicker())
        val usb = ui.activity.cacheDir.resolve("usb").apply { mkdir() }
        usb.resolve("Download").mkdir()
        val storage = checkNotNull(ui.activity.getSystemService(StorageManager::class.java))
        shadowOf(storage).addStorageVolume(
            StorageVolumeBuilder("test", usb, "Test USB", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
                .setFsUuid("ABCD-1234").setIsRemovable(true).setIsEmulated(false).setIsPrimary(false).build(),
        )
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_rewind_cancel_test", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("live_tv_local_timeshift", true).apply()
        val liveTv = LiveTvExperiment(prefs)
        var requested = false
        ui.setContent {
            val guide by liveTv.guide.collectAsState()
            Column { LiveRewindRows(guide, liveTv) { requested = true } }
        }
        ui.onNodeWithText("Timeshift").performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Storage").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        awaitLocation("USB drive")
        ui.onNodeWithText("Android folder picker").assertDoesNotExist()
        if (BuildConfig.ALL_FILES_ACCESS_SUPPORTED) {
            awaitLocation("All files access")
            ui.onNodeWithText("All files access").performSemanticsAction(SemanticsActions.OnClick)
            awaitLocation("Open Android settings")
            ui.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
            awaitLocation("USB drive")
            assertNull(shadowOf(ui.activity.application).nextStartedActivity)
        }
        ui.onNodeWithText("USB drive").performSemanticsAction(SemanticsActions.OnClick)
        awaitLocation("Browse")
        ui.onNodeWithText("Browse").performSemanticsAction(SemanticsActions.OnClick)
        awaitLocation("Download")
        ui.onNodeWithText("Use this folder").assertDoesNotExist()
        ui.onNodeWithText("Download").performSemanticsAction(SemanticsActions.OnClick)
        awaitLocation("Use this folder")
        ui.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertFalse(requested)
        val restored = LiveTvExperiment(prefs).guide.value
        assertTrue(restored.localTimeshift)
        assertFalse(restored.storageRewind)
        assertNull(restored.rewindFolder)
    }

    private fun awaitLocation(label: String) = ui.waitUntil(5_000) {
        ui.onAllNodes(hasText(label) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun restoredStorageNeedsAnExplicitChoiceEvenWithASavedInternalLocation() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_rewind_location_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        val restored = liveTv.guide.value.copy(rewindFolder = INTERNAL_REWIND_FOLDER, rewindFolderNeedsSelection = true)
        liveTv.setGuide(restored)
        var requested = false
        ui.setContent {
            val guide by liveTv.guide.collectAsState()
            Column { LiveRewindRows(guide, liveTv) { requested = true } }
        }
        ui.onNodeWithText("Timeshift").performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Storage").performSemanticsAction(SemanticsActions.OnClick)
        awaitLocation("Internal storage")
        ui.onNodeWithText("Internal storage").performSemanticsAction(SemanticsActions.OnClick)
        awaitLocation("Default folder")
        assertFalse(requested)
        // Only a successful storage probe may enable writes.
        assertEquals(restored, LiveTvExperiment(prefs).guide.value)
    }

    @Test fun forwardSkipDefaultsToThirtySecondsAndPersistsEveryOption() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_forward_skip_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        assertEquals(30, liveTv.guide.value.forwardSkip.seconds)
        assertEquals(listOf(15, 30, 60), LiveForwardSkip.entries.map { it.seconds })
        for (option in LiveForwardSkip.entries) {
            liveTv.setGuide(liveTv.guide.value.copy(forwardSkip = option))
            assertEquals(option, LiveTvExperiment(prefs).guide.value.forwardSkip)
        }
    }

    @Test fun adaptiveChoicesSurviveTogglingAndDefaultOnUpgradeOrInvalidValues() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_adaptive_test", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("live_tv_adaptive_buffering", true).apply()
        val live = LiveTvExperiment(prefs)
        val upgraded = live.guide.value
        assertTrue(upgraded.adaptiveBuffering)
        assertEquals(AdaptiveBufferTarget.Higher, upgraded.adaptiveTarget)
        assertEquals(AdaptiveBufferSpeed.Speed0950, upgraded.adaptiveSpeed)
        val custom = upgraded.copy(adaptiveTarget = AdaptiveBufferTarget.Standard, adaptiveSpeed = AdaptiveBufferSpeed.Speed0970)
        live.setGuide(custom)
        live.setGuide(live.guide.value.copy(adaptiveBuffering = false))
        assertEquals(custom.copy(adaptiveBuffering = false), LiveTvExperiment(prefs).guide.value)
        prefs.edit().putInt("live_tv_adaptive_target_ms", 21_000)
            .putInt("live_tv_adaptive_slowdown_percent", 0).apply()
        assertEquals(upgraded.copy(adaptiveBuffering = false), LiveTvExperiment(prefs).guide.value)
    }

    @Test fun surroundPreferenceDefaultsOffAndIsIndependentOfCodecDisplayAndAdaptiveBuffering() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_surround_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        assertFalse(liveTv.guide.value.preferSurroundSound)
        liveTv.setGuide(liveTv.guide.value.copy(showAudioCodec = true, adaptiveBuffering = true))
        assertFalse(LiveTvExperiment(prefs).guide.value.preferSurroundSound)
        liveTv.setGuide(liveTv.guide.value.copy(preferSurroundSound = true))
        val saved = LiveTvExperiment(prefs).guide.value
        assertTrue(saved.preferSurroundSound)
        assertTrue(saved.showAudioCodec)
        assertTrue(saved.adaptiveBuffering)
        liveTv.setGuide(saved.copy(preferSurroundSound = false))
        assertFalse(LiveTvExperiment(prefs).guide.value.preferSurroundSound)
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun keepMultiviewPlayingDefaultsOnAndPersistsIndependentlyOfPreload() {
        val prefs = ui.activity.getSharedPreferences("live_tv_multiview_playback", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("live_tv_preload_next_replay", false).apply()
        val liveTv = LiveTvExperiment(prefs)
        val focus = FocusRequester()
        ui.setContent {
            val guide by liveTv.guide.collectAsState()
            Column { LiveTvPlaybackRows(guide, liveTv, focus) {} }
        }
        val toggle = ui.onNodeWithText("Keep other Multiview streams playing in full screen")
        ui.onNodeWithText("play silently for ${MULTIVIEW_BACKGROUND_MS / 60_000L} minutes", substring = true).assertExists()
        toggle.assertIsOn().performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOff()
        assertFalse(LiveTvExperiment(prefs).guide.value.keepMultiviewPlaying)
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        toggle.assertIsOn()
        val saved = LiveTvExperiment(prefs).guide.value
        assertTrue(saved.keepMultiviewPlaying)
        assertFalse(saved.preloadNextReplay)
    }

    @Test fun guideInactivityDefaultsToTenMinutesAndCanBeTurnedOff() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_guide_inactivity_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        assertEquals(600_000L, liveTv.guide.value.inactivityTimeout.durationMs)
        liveTv.setGuide(liveTv.guide.value.copy(inactivityTimeout = LiveGuideInactivityTimeout.Off))
        assertEquals(LiveGuideInactivityTimeout.Off, LiveTvExperiment(prefs).guide.value.inactivityTimeout)
    }

    @Test fun savingGuideAppearancePreservesTheLegacyGenreChoiceForOtherAccounts() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("live_tv_genre_colors_test", Context.MODE_PRIVATE)
        val liveTv = LiveTvExperiment(prefs)
        assertEquals(GuideFocusStyle.Outline, liveTv.guide.value.focusStyle)
        assertTrue(liveTv.guide.value.genreMarkers)
        assertTrue(liveTv.guide.value.genreFills)
        assertEquals(25, liveTv.guide.value.genreColorStrength)
        assertEquals(20, liveTv.guide.value.genreColorDarkness)
        liveTv.setGuide(liveTv.guide.value.copy(showChannelNumbers = false))
        assertFalse(liveTv.legacyGenreColors)
        assertFalse(prefs.contains("live_tv_guide_genre_colors"))
        prefs.edit().putBoolean("live_tv_guide_genre_colors", true).apply()
        val colors = liveTv.guide.value.copy(genreColorStrength = 65, focusStyle = GuideFocusStyle.Solid)
        for (markers in listOf(false, true)) for (fills in listOf(false, true)) {
            val choice = colors.copy(genreMarkers = markers, genreFills = fills)
            liveTv.setGuide(choice)
            assertEquals(choice, LiveTvExperiment(prefs).guide.value)
        }
        for (darkness in 0..50 step 5) {
            val choice = colors.copy(genreColorDarkness = darkness)
            liveTv.setGuide(choice)
            assertEquals(choice, LiveTvExperiment(prefs).guide.value)
        }
        assertTrue(LiveTvExperiment(prefs).legacyGenreColors)
        val guide = LiveTvExperiment(prefs).guide.value
        assertEquals(65, guide.genreColorStrength)
        assertEquals(50, guide.genreColorDarkness)
        assertFalse(guide.showChannelNumbers)
        for (invalid in listOf(-5, 22, 55)) {
            prefs.edit().putInt("live_tv_guide_genre_color_darkness", invalid).apply()
            assertEquals(guide.copy(genreColorDarkness = 20), LiveTvExperiment(prefs).guide.value)
        }
    }

    @Test fun liveTvOptInPersistsIndependentlyOfWatchParty() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences(WatchPartyExperiment.PREFS_NAME, Context.MODE_PRIVATE)
        val watchParty = WatchPartyExperiment(prefs, defaultEnabled = false, onDisabled = {})
        watchParty.setEnabled(true)
        val liveTv = LiveTvExperiment(prefs)
        assertFalse(liveTv.enabled.value)
        assertEquals(LivePlaybackBuffer.Smart, liveTv.guide.value.playbackBuffer)
        assertTrue(liveTv.guide.value.loopChannels)
        assertFalse(liveTv.guide.value.reverseGuidePaging)
        assertTrue(liveTv.guide.value.showCombinedGroups)
        assertFalse(liveTv.guide.value.scrollGroupNames)
        assertFalse(liveTv.guide.value.changeGroupsOnFocus)
        assertEquals(PlaylistLayout.OneAtATime, liveTv.guide.value.playlistLayout)
        assertTrue(liveTv.guide.value.showChannelNumbers)
        liveTv.setGuide(liveTv.guide.value.copy(
            showCombinedGroups = false, reverseGuidePaging = true, playlistLayout = PlaylistLayout.Stacked,
            scrollGroupNames = true, changeGroupsOnFocus = true, showChannelNumbers = false,
        ))
        assertFalse(LiveTvExperiment(prefs).guide.value.showCombinedGroups)
        assertEquals(PlaylistLayout.Stacked, LiveTvExperiment(prefs).guide.value.playlistLayout)
        assertTrue(LiveTvExperiment(prefs).guide.value.scrollGroupNames)
        assertTrue(prefs.getBoolean("live_tv_guide_preview_groups_on_focus", false))
        assertTrue(LiveTvExperiment(prefs).guide.value.changeGroupsOnFocus)
        assertFalse(LiveTvExperiment(prefs).guide.value.scrollNames)
        assertTrue(LiveTvExperiment(prefs).guide.value.reverseGuidePaging)
        assertFalse(LiveTvExperiment(prefs).guide.value.showChannelNumbers)
        assertFalse(liveTv.guide.value.showAudioCodec)
        assertFalse(liveTv.guide.value.nerdStatistics)
        assertFalse(liveTv.guide.value.debugLogging)
        liveTv.setGuide(liveTv.guide.value.copy(nerdStatistics = true))
        assertTrue(LiveTvExperiment(prefs).guide.value.nerdStatistics)
        assertFalse(LiveTvExperiment(prefs).guide.value.debugLogging)
        liveTv.setGuide(liveTv.guide.value.copy(nerdStatistics = false, debugLogging = true))
        assertFalse(LiveTvExperiment(prefs).guide.value.nerdStatistics)
        assertTrue(LiveTvExperiment(prefs).guide.value.debugLogging)
        assertFalse(liveTv.guide.value.localTimeshift)
        assertTrue(liveTv.guide.value.adaptiveBuffering)
        assertTrue(liveTv.guide.value.preloadNextReplay)
        liveTv.setGuide(liveTv.guide.value.copy(adaptiveBuffering = false, preloadNextReplay = false))
        assertFalse(LiveTvExperiment(prefs).guide.value.preloadNextReplay)
        assertFalse(LiveTvExperiment(prefs).guide.value.adaptiveBuffering)
        liveTv.setGuide(liveTv.guide.value.copy(adaptiveBuffering = true, showAudioCodec = true))
        assertTrue(LiveTvExperiment(prefs).guide.value.adaptiveBuffering)
        assertFalse(liveTv.legacyLiveHls)
        prefs.edit().putBoolean("live_tv_hls", true).apply()
        prefs.edit().putInt("live_tv_playback_buffer_seconds", 99).apply()
        assertEquals(LivePlaybackBuffer.Smart, LiveTvExperiment(prefs).guide.value.playbackBuffer)
        prefs.edit().putInt("live_tv_playback_buffer_seconds", 3).apply()
        assertEquals(LivePlaybackBuffer.Three, LiveTvExperiment(prefs).guide.value.playbackBuffer)
        assertEquals(LiveBufferSize.Default, liveTv.guide.value.bufferSize)
        for (size in LiveBufferSize.entries) {
            for (startup in LivePlaybackBuffer.entries) {
                liveTv.setGuide(liveTv.guide.value.copy(bufferSize = size, playbackBuffer = startup))
                val saved = LiveTvExperiment(prefs).guide.value
                assertEquals(size, saved.bufferSize)
                assertEquals(startup, saved.playbackBuffer)
                assertTrue(saved.showAudioCodec)
                assertFalse(saved.localTimeshift)
            }
        }
        assertTrue(LiveTvExperiment(prefs).guide.value.adaptiveBuffering)
        assertTrue(LiveTvExperiment(prefs).legacyLiveHls)
        liveTv.setGuide(liveTv.guide.value.copy(loopChannels = false, localTimeshift = true, adaptiveBuffering = false))
        assertFalse(LiveTvExperiment(prefs).guide.value.adaptiveBuffering)
        assertTrue(LiveTvExperiment(prefs).guide.value.localTimeshift)
        assertFalse(LiveTvExperiment(prefs).guide.value.preloadNextReplay)
        liveTv.setGuide(liveTv.guide.value.copy(preloadNextReplay = true))
        assertTrue(LiveTvExperiment(prefs).guide.value.preloadNextReplay)
        assertFalse(LiveTvExperiment(prefs).guide.value.loopChannels)
        liveTv.setGuide(liveTv.guide.value.copy(showAudioCodec = false, showChannelNumbers = true))
        assertTrue(LiveTvExperiment(prefs).guide.value.showChannelNumbers)
        assertFalse(LiveTvExperiment(prefs).guide.value.showAudioCodec)

        val trailerButton = TvTrailerButtonPreference(prefs)
        ui.setContent { TvExperimentalSettingsGroup(liveTv, trailerButton) }
        assertTrue(trailerButton.enabled.value)
        val trailerToggle = ui.onNodeWithText("Show Trailer button")
        trailerToggle.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertFalse(trailerButton.enabled.value)
        assertFalse(TvTrailerButtonPreference(prefs).enabled.value)
        assertFalse(liveTv.enabled.value)
        val toggle = ui.onNodeWithText("Live TV")
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertTrue(liveTv.enabled.value)
        assertTrue(LiveTvExperiment(prefs).enabled.value)
        toggle.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertFalse(LiveTvExperiment(prefs).enabled.value)
        assertFalse(trailerButton.enabled.value)
        trailerToggle.performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertTrue(TvTrailerButtonPreference(prefs).enabled.value)
        assertTrue(WatchPartyExperiment(prefs, defaultEnabled = false, onDisabled = {}).enabled.value)
    }
}
