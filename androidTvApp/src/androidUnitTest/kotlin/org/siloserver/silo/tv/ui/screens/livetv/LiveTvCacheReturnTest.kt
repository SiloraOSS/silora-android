package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.ui.shell.TvAccountState
import kotlin.test.assertTrue
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LiveTvCacheReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun playlistManagerSwitchesTheGuideAndCanRecoverWhenAllAreDisabled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("playlist-test", 0)
        val store = LiveTvStore(prefs, context.filesDir, "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val first = LivePlaylist(ProviderLogin("https://first.invalid", "viewer", "example"), "First")
        val second = LivePlaylist(ProviderLogin("https://second.invalid", "viewer", "example"), "Second")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(first, second))
            store.cacheGroups(first.login, listOf(LiveGroup("1", "First group")))
            store.cacheGroups(second.login, listOf(LiveGroup("1", "Second group")))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        fun click(label: String) {
            awaitText(label)
            ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        }
        fun closeManager() {
            ui.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
            ui.waitForIdle()
        }
        awaitText("First group")
        click("Playlists")
        click("Second")
        click("Edit playlist")
        click("Save")
        awaitText("Active")
        click("Second")
        click("Move up")
        awaitText("Active")
        ui.onNodeWithText("Second").assertIsFocused()
        closeManager()
        awaitText("Second group")
        click("Playlists")
        click("First")
        click("Disable playlist")
        click("Second")
        click("Disable playlist")
        awaitText("Add playlist")
        closeManager()
        awaitText("Enable a playlist to open the guide.")
        click("Playlists")
        click("First")
        click("Enable playlist")
        awaitText("Active")
        closeManager()
        awaitText("First group")
        assertEquals(listOf(second.copy(enabled = false), first), runBlocking { store.playlists() })
    }

    @Test fun allChannelsWrapsAtTenThousandWithoutTruncatingTheProviderCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("limit-test", 0)
        val store = LiveTvStore(prefs, context.filesDir, "server", "large", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
            store.cacheAllChannels(login, (1L..10_001L).map { LiveChannel(it, "Station $it") })
            store.dismissGuideHelp()
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false)) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        awaitText("All Channels")
        ui.onNodeWithText("All Channels").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Station 1")
        press(Key.DirectionUp)
        awaitText("Station 10000")
        ui.onNode(hasContentDescription("Station 10000,", substring = true)).assertIsFocused()
        assertEquals(10_001, runBlocking { store.cachedChannels(login)?.size })
    }

    @Test fun returnOpensGroupsAndFavoritesWhileProviderIsBlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("lineup-test", 0)
        val transitions = DefaultIdentityTransitionBarrier()
        fun store() = LiveTvStore(prefs, context.filesDir, "server", "account", "profile", transitions, 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        val group = LiveGroup("7", "Sports")
        val channel = LiveChannel(42, "Match channel")
        runBlocking {
            store().savePlaylists(emptyList(), listOf(LivePlaylist(login)))
            store().cacheGroups(login, listOf(group) + (1..20).map { LiveGroup("extra-$it", "Extra $it") })
            store().cacheChannels(login, group, listOf(channel))
            store().cacheAllChannels(login, listOf(channel, LiveChannel(12, "News channel")))
            store().toggle(login, LiveChannel(11, "Favorite channel"))
        }
        val pending = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            pending.countDown()
            release.await(45, TimeUnit.SECONDS)
            throw IOException("Test provider offline")
        }.build()
        val reopened = store()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        val guide = mutableStateOf(LiveGuideOptions())
        ui.setContent {
            TvLiveScreen(reopened, navigation, guide.value) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        try {
            awaitText("Sports")
            assertTrue(pending.await(3, TimeUnit.SECONDS))
            ui.onNodeWithText("Favorites").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Favorite channel")
            awaitText("Navigation Help")
            press(Key.DirectionCenter)
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            ui.waitUntil(5_000) { runBlocking { store().guideHelpDismissed() } }
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Sports").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Match channel")
            release.countDown()
            awaitText("Showing the saved lineup. The provider could not refresh it.")
            ui.onNodeWithText("Match channel").assertIsDisplayed()
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Navigation Help").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("OK · Got it")
            press(Key.Back)
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            press(Key.DirectionLeft)
            ui.onNodeWithText("All Channels").assertIsDisplayed()
            press(Key.DirectionUp)
            ui.onNodeWithText("All Channels").assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("All Channels").assertDoesNotExist()
            ui.onNodeWithText("Match channel").assertIsDisplayed()
            press(Key.DirectionLeft)
            press(Key.DirectionUp)
            press(Key.DirectionCenter)
            awaitText("News channel")
            val news = ui.onNode(hasContentDescription("News channel,", substring = true))
            press(Key.DirectionUp)
            news.assertIsFocused()
            press(Key.DirectionDown)
            val match = ui.onNode(hasContentDescription("Match channel,", substring = true))
            match.assertIsFocused()
            ui.runOnIdle { guide.value = guide.value.copy(loopChannels = false) }
            press(Key.DirectionUp)
            match.assertIsFocused()
            press(Key.DirectionDown)
            news.assertIsFocused()
            press(Key.DirectionDown)
            news.assertIsFocused()
            press(Key.DirectionLeft)
            repeat(12) { press(Key.DirectionDown) }
            ui.onNodeWithText("Extra 11").assertIsFocused()
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Channel groups").assertDoesNotExist()
            news.assertIsFocused()
            press(Key.DirectionLeft)
            press(Key.DirectionUp)
            press(Key.DirectionCenter)
            awaitText("Favorite channel")
            ui.onNodeWithText("News channel").assertDoesNotExist()
            press(Key.DirectionLeft)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            press(Key.DirectionCenter)
            awaitText("Match channel")
            ui.onNodeWithText("News channel").assertDoesNotExist()

            // Switching categories leaves the original channel playing, even if it
            // isn't in the new lineup. Only a deliberate OK can retune the preview.
            val preview = ui.onNode(hasText("Favorite channel", substring = true))
            preview.assertIsDisplayed()
            hold(Key.Back)
            ui.onNodeWithText("Sports").assertDoesNotExist()
            preview.assertIsDisplayed()
            // This stream is intentionally offline. Its error opens the banner, so let
            // that happen before checking that each Back press hides the controls.
            awaitText(context.getString(R.string.live_tv_unavailable))
            press(Key.Back)
            preview.assertDoesNotExist()
            for (key in listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter)) {
                press(key)
                preview.assertIsDisplayed()
                press(Key.Back)
                preview.assertDoesNotExist()
                ui.onNodeWithText("Sports").assertDoesNotExist()
            }
            press(Key.Back)
            awaitText("Sports")
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            preview.assertIsDisplayed()
            ui.onNodeWithText("Add to Favorites").assertDoesNotExist()
            // The first repeat opens a new window. The remote is still held while
            // focus moves to its first action, which must wait for another press.
            val down = SystemClock.uptimeMillis()
            val ok = KeyEvent.KEYCODE_DPAD_CENTER
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(down, down, KeyEvent.ACTION_DOWN, ok, 0))
                ui.activity.dispatchKeyEvent(KeyEvent(down, down + 800, KeyEvent.ACTION_DOWN, ok, 1))
            }
            awaitText("Add to Favorites")
            val menu = ui.runOnIdle { ShadowDialog.getLatestDialog() }
            ui.runOnUiThread {
                for (repeat in 2..12) {
                    menu.dispatchKeyEvent(KeyEvent(down, down + 800 + repeat * 80, KeyEvent.ACTION_DOWN, ok, repeat))
                }
                menu.dispatchKeyEvent(KeyEvent(down, down + 1800, KeyEvent.ACTION_UP, ok, 0))
            }
            ui.onNodeWithText("Add to Favorites").assertIsFocused()
            ui.runOnUiThread {
                menu.dispatchKeyEvent(KeyEvent(down + 1900, down + 1900, KeyEvent.ACTION_DOWN, ok, 0))
                menu.dispatchKeyEvent(KeyEvent(down + 1900, down + 1960, KeyEvent.ACTION_UP, ok, 0))
            }
            ui.waitUntil(5_000) { runBlocking { channel.id in reopened.favorites(login) } }
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Remove from Favorites").assertIsDisplayed()
            ui.onNodeWithText("Jump to Now").performSemanticsAction(SemanticsActions.OnClick)
            preview.assertIsDisplayed()
            // OK shares an earlier downTime with the still-held arrow. Its own
            // down and up timestamps describe a quick tap, even with a late release.
            val start = SystemClock.uptimeMillis()
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0))
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 900, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            }
            ui.mainClock.advanceTimeBy(900)
            ui.onNodeWithText("Jump to Now").assertDoesNotExist()
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 960, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 980, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN, 0))
            }
            ui.onNodeWithText("Jump to Now").assertDoesNotExist()
            preview.assertDoesNotExist()
            ui.onNodeWithText("Match channel").assertIsDisplayed()
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText("Sports").assertDoesNotExist()
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Sports").assertDoesNotExist()
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            awaitText("Sports")
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
        } finally {
            release.countDown()
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun press(key: Key) {
        ui.onRoot().performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun hold(key: Key) {
        ui.onRoot().performKeyInput {
            keyDown(key)
            advanceEventTime(800)
            keyUp(key)
        }
        ui.waitForIdle()
    }

    private fun awaitText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(text).assertIsDisplayed()
    }
}
