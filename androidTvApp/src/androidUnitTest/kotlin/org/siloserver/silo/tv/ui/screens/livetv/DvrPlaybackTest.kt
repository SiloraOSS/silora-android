package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.os.SystemClock
import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.DvrTotals
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class DvrPlaybackTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun press(code: Int, hold: Boolean = false) = ui.runOnIdle {
        val time = SystemClock.uptimeMillis()
        val release = if (hold) time + ViewConfiguration.getLongPressTimeout() + 1L else time
        ui.activity.dispatchKeyEvent(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0))
        ui.activity.dispatchKeyEvent(KeyEvent(time, release, KeyEvent.ACTION_UP, code, 0))
    }

    @Test fun compactDetailsAndTransportUseTheRecordingEvenWithoutAProvider() {
        val program = DvrProgram(DvrChannel("playlist", 1L, "Channel One", "Local source"),
            1_750_000_000L, 1_750_003_600L, "Evening news", "Saved program description")
        val airing = DvrAiring(program, DvrDestination(), program.start, status = DvrStatus.Completed)
        val media = DvrRecording(airing.id, summary = DvrTotals(5, 90_000, 128_000, false))
        val state = LiveBannerState().apply { hide() }
        val focused = object : WindowInfo { override val isWindowFocused = true }
        var position by mutableLongStateOf(15_000L)
        var toggles = 0
        val limit = media.durationMs - 1
        ui.setContent {
            CompositionLocalProvider(LocalWindowInfo provides focused) {
                val focus = remember { FocusRequester() }
                val scroll = rememberScrollState()
                val remote = Modifier.livePlayerRemote(
                    state, focus, scroll, autoHide = false, liveShortcutFor = { LiveTvShortcutAction.Default },
                    onPlaybackKey = { toggles++ }, position = { position }, seekLimit = { limit },
                    onSeek = { position = it }, hasTools = false, hasStatistics = true,
                )
                LaunchedEffect(state.panel) {
                    if (state.panel.passive || state.panel == LiveBanner.Seek) focus.requestFocus()
                }
                Box(Modifier.fillMaxSize().then(remote)) {
                    if (state.panel != LiveBanner.Hidden) ProvideTvPlayerChrome {
                        val actions = dvrPlaybackActions(position, limit, true, LiveForwardSkip.Sixty,
                            { toggles++ }, { position }, { position = it })
                        DvrPlaybackBanner(state, scroll, airing, media, true, position, limit, true, actions,
                            LiveForwardSkip.Sixty, false)
                    }
                }
            }
        }

        press(KeyEvent.KEYCODE_DPAD_LEFT, hold = true)
        ui.onNodeWithText("Saved program description").assertExists()
        ui.onNodeWithText("Partial · Channel One").assertExists()
        ui.onNodeWithText("Local source", substring = true).assertExists()
        val pause = ui.onNode(hasContentDescription(ui.activity.getString(R.string.live_tv_pause)))
        pause.assertDoesNotExist()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        pause.assertIsFocused()
        ui.onNodeWithText("00:15 / 01:30").assertExists()
        ui.onNodeWithText("Start from beginning").assertIsEnabled()
        for (label in listOf("Record", "Restart", "LIVE", "Go live")) ui.onNodeWithText(label).assertDoesNotExist()
        for (id in listOf(R.string.live_tv_previous_program, R.string.live_tv_next_program, R.string.live_tv_return_live)) {
            ui.onNode(hasContentDescription(ui.activity.getString(id))).assertIsNotEnabled()
        }
        assertEquals(0, toggles)
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.runOnIdle { assertEquals(1, toggles) }
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.runOnIdle {
            assertEquals(25_000L, state.seekTarget)
            assertEquals(15_000L, position)
        }
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        pause.assertIsFocused()
        ui.runOnIdle { assertEquals(25_000L, position) }
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        ui.runOnIdle { assertEquals(LiveBanner.Controls, state.panel) }
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        ui.onNode(hasContentDescription(ui.activity.getString(R.string.live_tv_forward, 60))).assertIsFocused()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        ui.runOnIdle { assertEquals(85_000L, position) }
    }

    @Test fun localSkipsStopAtTheCommittedEdgeAndUseTheLatestPlayhead() {
        var current = 1_000L
        fun actions(limit: Long) = dvrPlaybackActions(current, limit, true, LiveForwardSkip.Thirty,
            {}, { current }, { current = it })
        val controls = actions(45_999L)
        controls.forward!!.invoke()
        assertEquals(31_000L, current)
        controls.forward!!.invoke()
        assertEquals(45_999L, current)
        assertNull(actions(45_999L).forward)
        actions(60_999L).forward!!.invoke()
        assertEquals(60_999L, current)
        controls.restart!!.invoke()
        assertNull(actions(60_999L).rewind)
        assertEquals(0L, current)
        assertNull(actions(0L).restart)
    }
}
