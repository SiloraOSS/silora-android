package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveTracks

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class LivePlayerToolsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun press(code: Int) = ui.runOnIdle {
        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    @Test fun separateVideoGroupsShareTheToolsRowWithAudioAndCaptions() {
        fun group(vararg formats: Format) = Tracks.Group(TrackGroup(*formats), false,
            IntArray(formats.size) { C.FORMAT_HANDLED }, BooleanArray(formats.size))
        fun labeled(mime: String, name: String) = Format.Builder().setSampleMimeType(mime).setLabel(name).build()
        val captions = group(labeled(MimeTypes.TEXT_VTT, "English"), labeled(MimeTypes.TEXT_VTT, "French"))
        val audio = group(labeled(MimeTypes.AUDIO_AAC, "Main"), labeled(MimeTypes.AUDIO_AAC, "Alternate"))
        val first = group(labeled(MimeTypes.VIDEO_H264, "Camera A"))
        val second = group(labeled(MimeTypes.VIDEO_H264, "Camera B"))
        val tracks = LiveTracks(Tracks(listOf(captions, audio, first, second)))
        val banner = LiveBannerState().apply { panel = LiveBanner.Tools }
        val player = ui.runOnIdle { ExoPlayer.Builder(ui.activity).build() }
        try {
            ui.setContent { LivePlayerTools(banner, tracks, player, {}, false) {} }
            ui.onNodeWithText("Closed captions").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.onNodeWithText("Off").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Audio").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            val button = ui.onNodeWithText("Video")
            button.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            ui.onNodeWithText("Camera B", substring = true).assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            button.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_UP)
            ui.runOnIdle { banner.back() }
            button.assertIsFocused()
            ui.runOnIdle {
                val overrides = player.trackSelectionParameters.overrides
                assertEquals(3, overrides.size)
                assertEquals(0, overrides[captions.mediaTrackGroup]?.trackIndices?.single())
                assertEquals(1, overrides[audio.mediaTrackGroup]?.trackIndices?.single())
                assertEquals(0, overrides[second.mediaTrackGroup]?.trackIndices?.single())
            }
        } finally {
            ui.runOnIdle { player.release() }
        }
    }

    @Test fun multiviewSharesTheRowWithVideoAndStatisticsAndReturnsFocusToSearchWhenHidden() {
        val video = TrackGroup(
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1280).build(),
            Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setWidth(1920).build(),
        )
        val tracks = LiveTracks(Tracks(listOf(Tracks.Group(video, false,
            IntArray(2) { C.FORMAT_HANDLED }, booleanArrayOf(true, false)))))
        val banner = LiveBannerState().apply { panel = LiveBanner.Tools }
        val player = ui.runOnIdle { ExoPlayer.Builder(ui.activity).build() }
        var opened = 0
        val shortcut = mutableStateOf<(() -> Unit)?>({ opened++ })
        try {
            ui.setContent { LivePlayerTools(banner, tracks, player, {}, true, shortcut.value) {} }
            ui.onNodeWithText("Video").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Settings").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Search").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            val button = ui.onNodeWithText("Multiview")
            button.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.runOnIdle { assertEquals(1, opened) }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Nerd statistics").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            button.assertIsFocused()
            ui.runOnIdle { shortcut.value = null }
            button.assertDoesNotExist()
            ui.onNodeWithText("Search").assertIsFocused()
        } finally {
            ui.runOnIdle { player.release() }
        }
    }

    @Test fun playerToolsMovesDirectlyFromSearchToStatisticsWithoutRecord() {
        val tracks = LiveTracks(Tracks.EMPTY)
        val banner = LiveBannerState().apply { panel = LiveBanner.Tools }
        val player = ui.runOnIdle { ExoPlayer.Builder(ui.activity).build() }
        try {
            ui.setContent { LivePlayerTools(banner, tracks, player, {}, true) {} }
            ui.onNodeWithText("Record").assertDoesNotExist()
            ui.onNodeWithText("Recording").assertDoesNotExist()
            ui.onNodeWithText("Settings").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Search").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            ui.onNodeWithText("Nerd statistics").assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            ui.onNodeWithText("Search").assertIsFocused()
        } finally {
            ui.runOnIdle { player.release() }
        }
    }

    @Test fun videoChoiceUsesOriginalIndexAndAutoPreservesAudioCaptionsAndPausedPosition() {
        fun video(width: Int, height: Int) = Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(width).setHeight(height).setFrameRate(60f).build()
        val group = TrackGroup(video(1280, 720), video(3840, 2160), video(1920, 1080))
        val adaptive = Tracks.Group(group, true,
            intArrayOf(C.FORMAT_HANDLED, C.FORMAT_EXCEEDS_CAPABILITIES, C.FORMAT_HANDLED),
            booleanArrayOf(true, false, true))
        val tracks = mutableStateOf(LiveTracks(Tracks(listOf(adaptive))))
        val audio = TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        val audioSelection = TrackSelectionOverride(audio, 0)
        val banner = LiveBannerState().apply { panel = LiveBanner.Tools }
        val player = ui.runOnIdle {
            ExoPlayer.Builder(ui.activity).build().apply {
                setMediaItem(MediaItem.fromUri("https://live.invalid/replay.ts"), 12_000L)
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setOverrideForType(audioSelection).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            }
        }
        try {
            ui.setContent { LivePlayerTools(banner, tracks.value, player, {}, true) {} }
            val button = ui.onNodeWithText("Video")
            button.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.onNodeWithText("Auto").assertIsFocused().assertIsSelected()
            ui.onNodeWithText("3840×2160", substring = true).assertDoesNotExist()
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            press(KeyEvent.KEYCODE_DPAD_DOWN)
            val hd = ui.onNodeWithText("1920×1080 · 60 fps · H.264", substring = true)
            hd.assertIsFocused()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            button.assertIsFocused()
            ui.runOnIdle {
                assertEquals(2, player.trackSelectionParameters.overrides[group]?.trackIndices?.single())
            }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            hd.assertIsFocused().assertIsSelected()
            press(KeyEvent.KEYCODE_DPAD_UP)
            press(KeyEvent.KEYCODE_DPAD_UP)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            button.assertIsFocused()
            ui.runOnIdle {
                val params = player.trackSelectionParameters
                assertEquals(mapOf(audio to audioSelection), params.overrides)
                assertTrue(C.TRACK_TYPE_TEXT in params.disabledTrackTypes)
                assertFalse(C.TRACK_TYPE_VIDEO in params.disabledTrackTypes)
                assertFalse(player.playWhenReady)
                assertEquals(12_000L, player.currentPosition)
            }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.onNodeWithText("Auto").assertIsFocused().assertIsSelected()
            ui.runOnIdle {
                val single = Tracks.Group(TrackGroup(video(1280, 720)), false,
                    intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true))
                tracks.value = LiveTracks(Tracks(listOf(single)))
            }
            button.assertDoesNotExist()
            ui.onNodeWithText("Settings").assertIsFocused()
        } finally {
            ui.runOnIdle { player.release() }
        }
    }
}
