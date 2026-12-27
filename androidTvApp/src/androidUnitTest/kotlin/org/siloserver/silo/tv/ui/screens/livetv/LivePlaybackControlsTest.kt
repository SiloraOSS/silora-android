package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
@androidx.annotation.OptIn(UnstableApi::class)
class LivePlaybackControlsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun press(code: Int) = ui.runOnIdle {
        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun checkLabel(label: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
        assertFalse(layouts.single().hasVisualOverflow, "Viewer controls clipped the label $label")
    }

    @Test fun recordAndGoLiveJoinTheDpadPathOnlyWhileAvailable() {
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        var configured by mutableStateOf(false)
        var behind by mutableStateOf(false)
        var restartable by mutableStateOf(true)
        var reconnect by mutableStateOf(false)
        var recordings = 0
        var restarts = 0
        ui.setContent {
            SiloTvTheme {
                ProvideTvPlayerChrome {
                    PlaybackBanner(
                        state = banner, detailScroll = rememberScrollState(), channelLabel = "One", title = "News",
                        metadata = null, description = null, infoOnly = false, info = null,
                        videoFormat = null, audioFormat = null, estimatedFps = -1f, showAudioCodec = false,
                        timeline = PlaybackTimeline("1 PM – 3 PM", "45 min left", 4_500_000, 7_200_000, 4_500_000, null),
                        playing = true, forwardSkip = LiveForwardSkip.Thirty,
                        reconnect = reconnect,
                        actions = PlaybackActions(
                            playPause = {}, rewind = null, forward = null,
                            restart = if (restartable) ({ restarts++ }) else null,
                            record = if (configured) ({ recordings++ }) else null,
                            live = if (behind) ({ behind = false }) else null,
                        ),
                    )
                }
            }
        }
        val pause = ui.onNodeWithContentDescription("Pause")
        val record = ui.onNodeWithContentDescription("Record")
        val restart = ui.onNodeWithContentDescription("Restart")
        val goLive = ui.onNodeWithContentDescription("Go live")
        val right = KeyEvent.KEYCODE_DPAD_RIGHT
        val left = KeyEvent.KEYCODE_DPAD_LEFT
        val ok = KeyEvent.KEYCODE_DPAD_CENTER

        val center = pause.assertIsFocused().fetchSemanticsNode().boundsInRoot.center.x
        record.assertDoesNotExist()
        press(right)
        restart.assertIsFocused()
        press(right)
        restart.assertIsFocused()
        press(ok)
        ui.runOnIdle {
            assertEquals(1, restarts)
            configured = true
        }
        for (label in listOf("Record", "Restart", "LIVE")) checkLabel(label)
        press(left)
        record.assertIsFocused()
        press(ok)
        ui.runOnIdle {
            assertEquals(1, recordings)
            configured = false
        }
        record.assertDoesNotExist()
        pause.assertIsFocused()
        ui.runOnIdle {
            configured = true
            restartable = false
            behind = true
        }
        assertEquals(center, pause.assertIsFocused().fetchSemanticsNode().boundsInRoot.center.x, 1f)
        restart.assertIsNotEnabled()
        checkLabel("Go live")
        val labelCenter = ui.onNodeWithText("Go live", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.center.x
        assertEquals(goLive.fetchSemanticsNode().boundsInRoot.center.x, labelCenter, 1f)
        press(right)
        record.assertIsFocused()
        press(right)
        goLive.assertIsFocused()
        press(ok)
        goLive.assertDoesNotExist()
        ui.onNodeWithText("LIVE").assertIsDisplayed()
        pause.assertIsFocused()
        ui.runOnIdle {
            behind = true
            restartable = true
            reconnect = true
        }
        ui.onNodeWithContentDescription("Reconnect").assertIsFocused()
        for (label in listOf("Record", "Reconnect", "Go live")) checkLabel(label)
        assertEquals(center, pause.fetchSemanticsNode().boundsInRoot.center.x, 1f)
    }
}
