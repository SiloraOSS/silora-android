package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveChannel

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class MultiviewPickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun send(label: String, key: Key) {
        ui.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
    }

    @Test fun skipPlayingRowsAndReachFiltersAndLimitWithoutTuning() {
        val a = LiveChannel(1, "One", playlist = "local")
        val b = LiveChannel(2, "Two", playlist = "local")
        val c = LiveChannel(3, "Three", playlist = "local")
        var chosen: LiveChannel? = null
        var opened = 0
        ui.setContent {
            MultiviewPicker(listOf(a, b, c), emptyList(), listOf(c), setOf(a.key),
                false, null, { chosen = it }, { opened++ }, {})
        }
        ui.onNodeWithText("One").assertIsNotEnabled()
        send("Two", Key.DirectionUp)
        send("Current group", Key.DirectionRight)
        send("Favorites", Key.DirectionRight)
        send("Recents", Key.DirectionUp)
        send("Limit · Auto", Key.DirectionCenter)
        ui.runOnIdle {
            assertEquals(1, opened)
            assertNull(chosen)
        }
        send("Limit · Auto", Key.DirectionDown)
        send("Recents", Key.DirectionDown)
        send("Three", Key.DirectionCenter)
        ui.runOnIdle { assertEquals(c, chosen) }
    }

    @Test fun switchPlaylistsWithoutTuningAndAllowSameIdOnAnotherSubscription() {
        val playing = LiveChannel(1, "One", playlist = "a")
        val other = LiveChannel(1, "Two", playlist = "b")
        val source = mutableIntStateOf(0)
        var chosen: LiveChannel? = null
        ui.setContent {
            MultiviewPicker(
                listOf(if (source.intValue == 0) playing else other), emptyList(), emptyList(),
                setOf(playing.key), false, null, { chosen = it }, {}, {},
                playlists = listOf("East", "West"), playlistIndex = source.intValue,
                onPlaylist = { source.intValue = it }, allChannels = source.intValue == 1,
            )
        }
        ui.onNodeWithText("One").assertIsNotEnabled()
        send("Current group", Key.DirectionUp)
        send("East", Key.DirectionUp)
        send("Limit · Auto", Key.DirectionDown)
        send("East", Key.DirectionRight)
        send("West", Key.DirectionDown)
        send("All Channels", Key.DirectionDown)
        ui.runOnIdle { assertNull(chosen) }
        send("Two", Key.DirectionCenter)
        ui.runOnIdle { assertEquals(other, chosen) }
    }

    @Test fun swapOmitsSelectedTileAndReturnsTheOriginalTargetIndex() {
        val channels = listOf("One", "Two", "Three").mapIndexed { index, name ->
            LiveChannel(index.toLong(), name, playlist = "a")
        }
        var target: Int? = null
        ui.setContent { MultiviewSwap(channels, 1, { target = it }, {}) }
        send("One", Key.DirectionDown)
        send("Three", Key.DirectionCenter)
        ui.runOnIdle { assertEquals(2, target) }
    }
}
