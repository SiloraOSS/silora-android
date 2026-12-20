package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsChoice

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TvMultiviewSportsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun press(label: String, key: Key = Key.DirectionCenter) {
        ui.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    @Test fun eventsAreReachableInBothPickersAndReturnFocusWithoutTuning() {
        val playing = LiveChannel(1, "East 3–2 West", playlist = "local")
        val other = LiveChannel(2, "Arena", playlist = "local")
        val replacement = mutableStateOf(false)
        var browsed = 0
        ui.setContent {
            androidx.compose.runtime.key(replacement.value) {
                MultiviewPicker(
                    listOf(playing, other), emptyList(), emptyList(), setOf(playing.key),
                    replacing = replacement.value, verified = null,
                    onSelect = { error("Browsing must not tune") }, onDismiss = {}, onLimit = {},
                    onLiveEvents = { browsed++ }, restoreEvents = replacement.value, hideScores = true,
                )
            }
        }
        ui.onNodeWithText(playing.name).assertDoesNotExist()
        ui.onNodeWithText("Live channel").assertIsNotEnabled()
        press("Arena", Key.DirectionUp)
        press("Current group", Key.DirectionUp)
        press("Live events", Key.DirectionRight)
        press("Limit · Auto", Key.DirectionLeft)
        press("Live events")
        ui.runOnIdle { replacement.value = true }
        ui.onNodeWithText("Limit · Auto").assertDoesNotExist()
        press("Live events", Key.DirectionDown)
        press("Current group", Key.DirectionUp)
        press("Live events")
        assertEquals(2, browsed)
    }

    @Test fun unavailableFeedsStayReadableWithoutOpeningAnotherStream() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val feeds = listOf("One", "Two", "Three").mapIndexed { index, name ->
            SportsChoice(LiveChannel(index + 1L, name, playlist = "local"), name, "Local", "Listed", null)
        }
        val card = SportsCard("one", "East vs West", "NFL", "NFL", "Live now", "Live", "1 PM",
            live = true, upcoming = false, count = "3 channels", feeds = feeds, bouts = emptyList(),
            participants = emptyList(), favorite = false, score = "East 3–2 West")
        var chosen: SportsChoice? = null
        ui.setContent {
            SportsChannels(card, checking = false, sources = emptyMap(), showLogos = false, hideScores = true,
                onBack = {}, favorite = {}, unavailable = { channel ->
                    when (channel.id) {
                        1L -> MultiviewProblem.Duplicate.sportsHint()
                        2L -> MultiviewProblem.OtherPlaylist.sportsHint()
                        else -> null
                    }
                }) { chosen = it }
        }
        ui.onNodeWithText("East 3–2 West").assertDoesNotExist()
        ui.onNodeWithText("Already playing", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Multiview requires MPEG-TS", substring = true).assertIsDisplayed()
        ui.onNodeWithText("One").assertIsNotEnabled()
        ui.onNodeWithText("Two").assertIsNotEnabled()
        press("One")
        press("One", Key.DirectionDown)
        press("Two")
        press("Two", Key.DirectionDown)
        assertNull(chosen)
        press("Three")
        assertEquals(feeds.last(), chosen)
    }

    @Test fun tileLabelsRespectScorePrivacyWithoutChangingTheSource() {
        val channel = LiveChannel(42, "A wins by TKO", playlist = "local")
        val hidden = mutableStateOf(true)
        ui.setContent { MultiviewTileLabel(channel, selected = true, hideScores = hidden.value) }
        ui.onNodeWithText(channel.name).assertDoesNotExist()
        ui.onNodeWithText("Live channel").assertIsDisplayed()
        ui.runOnIdle { hidden.value = false }
        ui.onNodeWithText(channel.name).assertIsDisplayed()
    }
}
