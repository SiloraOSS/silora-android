package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.media3.common.util.UnstableApi
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.ScheduleEntry
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class MultiviewPickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun send(label: String, key: Key) {
        ui.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
    }

    @Test fun idleWakesOnDirectionAndConsumesOnlyTheFirstOkOrBackPress() {
        val idle = MultiviewIdle()
        val watching = mutableStateOf(true)
        ui.setContent { idle.Track(watching.value) }
        fun press(code: Int, wakeOnly: Boolean) {
            ui.runOnIdle {
                assertTrue(idle.dimmed)
                assertEquals(wakeOnly, idle.consume(KeyEvent(KeyEvent.ACTION_DOWN, code)))
                assertFalse(idle.dimmed)
                assertEquals(wakeOnly, idle.consume(KeyEvent(0, 700, KeyEvent.ACTION_DOWN, code, 1)))
                assertEquals(wakeOnly, idle.consume(KeyEvent(KeyEvent.ACTION_UP, code)))
                assertFalse(idle.consume(KeyEvent(KeyEvent.ACTION_DOWN, code)))
                assertFalse(idle.consume(KeyEvent(KeyEvent.ACTION_UP, code)))
            }
            ui.waitForIdle()
        }
        ui.mainClock.advanceTimeBy(14_000)
        ui.runOnIdle {
            assertFalse(idle.dimmed)
            idle.consume(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
        }
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(14_000)
        ui.runOnIdle { assertFalse(idle.dimmed) }
        ui.mainClock.advanceTimeBy(2_000)
        press(KeyEvent.KEYCODE_DPAD_RIGHT, wakeOnly = false)
        ui.mainClock.advanceTimeBy(16_000)
        press(KeyEvent.KEYCODE_DPAD_CENTER, wakeOnly = true)
        ui.mainClock.advanceTimeBy(16_000)
        press(KeyEvent.KEYCODE_BACK, wakeOnly = true)
        ui.runOnIdle { watching.value = false }
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(16_000)
        ui.runOnIdle { assertFalse(idle.dimmed) }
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

    @Test fun currentTitlesKeepChannelFocusAndRespectScorePrivacy() {
        val store = LiveTvStore(ui.activity.getSharedPreferences("picker-guide", 0), ui.activity.filesDir,
            "server", "picker", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://guide.invalid", "viewer", "example")
        val playlist = LivePlaylist(login)
        val http = OkHttpClient.Builder().addInterceptor { error("Fresh listings must stay local") }.build()
        val guide = GuideSchedules(XtreamProvider(login.address, login.username, login.password, http), store)
        val channels = listOf("One", "Two", "Three", "Four").mapIndexed { index, name ->
            LiveChannel(index + 1L, name, playlist = playlist.key)
        }
        val now = clockSeconds()
        val news = GuideProgram(now - 600, now + 600, "Local news", "")
        val score = "East 3–2 West"
        val past = GuideProgram(now - 1800, now - 600, "Earlier", "")
        val next = GuideProgram(now + 600, now + 1800, "Later", "")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(playlist))
            store.cacheSchedule(channels[0].key, ScheduleEntry(listOf(past, news, next), now))
            store.cacheSchedule(channels[1].key, ScheduleEntry(listOf(news.copy(title = score)), now))
            store.cacheSchedule(channels[2].key, ScheduleEntry(listOf(past, next), now))
            store.cacheSchedule(channels[3].key, ScheduleEntry(listOf(news.copy(title = "   ")), now))
        }
        val schedules = mutableStateOf<GuideSchedules?>(null)
        val hideScores = mutableStateOf(false)
        var chosen: LiveChannel? = null
        ui.setContent {
            MultiviewPicker(channels, emptyList(), emptyList(), setOf(channels.first().key),
                false, null, { chosen = it }, {}, {}, hideScores = hideScores.value, schedules = schedules.value)
        }
        ui.onNodeWithText("Two").assertIsFocused()
        ui.runOnIdle { schedules.value = guide }
        ui.waitUntil(5_000) {
            ui.onAllNodesWithText(score).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodesWithText(news.title).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("One").assertIsNotEnabled().assertTextEquals("One", news.title, "Playing")
        ui.onNodeWithText("Two").assertIsFocused().assertTextEquals("Two", score)
        ui.runOnIdle { hideScores.value = true }
        ui.onNodeWithText(score).assertDoesNotExist()
        send("Two", Key.DirectionDown)
        ui.waitUntil(5_000) { ui.runOnIdle { guide.cached(channels[2]) != null } }
        ui.onNodeWithText("Three").assertIsFocused().assertTextEquals("Three")
        send("Three", Key.DirectionDown)
        ui.waitUntil(5_000) { ui.runOnIdle { guide.cached(channels[3]) != null } }
        ui.onNodeWithText("Four").assertIsFocused().assertTextEquals("Four")
        send("Four", Key.DirectionUp)
        send("Three", Key.DirectionUp)
        send("Two", Key.DirectionUp)
        send("Current group", Key.DirectionDown)
        ui.runOnIdle { assertNull(chosen) }
        send("Two", Key.DirectionCenter)
        ui.runOnIdle { assertEquals(channels[1], chosen) }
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

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun groupChoicesFollowPlaylistAndGroupIdsUntilThePickerSessionEnds() {
        val store = LiveTvStore(ui.activity.getSharedPreferences("picker-groups", 0), ui.activity.filesDir,
            "server", "picker", "profile", DefaultIdentityTransitionBarrier(), 0)
        val http = OkHttpClient.Builder().addInterceptor { error("Unexpected provider request") }.build()
        val categories = listOf(LiveGroup("1", "Sports"), LiveGroup("2", "Movies"))
        fun guide(name: String): PlaylistGuide {
            val login = ProviderLogin("https://guide.invalid", name, "example")
            val provider = XtreamProvider(login.address, login.username, login.password, http)
            return PlaylistGuide(LivePlaylist(login, name), provider, store, categories).apply {
                catalog = categories.map { LiveChannel(it.id.toLong(), "$name ${it.name}", groupId = it.id) }
            }
        }
        val east = guide("East")
        val west = guide("West")
        val sources = MultiviewSources(listOf(east, west).associateBy { it.key }, store::saveConnectionLimit,
            emptyList(), emptyMap(), emptyList())
        val primary = LiveChannel(1, "East Sports", playlist = east.key)
        val controls = MultiviewControls(LiveMultiview())
        ui.setContent { controls.Panels(primary, sources) { error("Unexpected tune") } }
        fun choose(label: String) {
            ui.onNodeWithText("All Channels").performSemanticsAction(SemanticsActions.OnClick)
            ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
            send(label, Key.DirectionUp)
        }
        ui.runOnIdle { controls.open() }
        choose("Sports")
        send("East", Key.DirectionRight)
        choose("Movies")
        ui.runOnIdle { east.groups = listOf(categories.last(), LiveGroup("1", "Athletics")) }
        send("West", Key.DirectionLeft)
        ui.onNodeWithText("Athletics").assertExists()
        send("East", Key.DirectionRight)
        ui.onNodeWithText("Movies").assertExists()
        send("West", Key.Back)
        ui.onNodeWithText("West").assertDoesNotExist()
        ui.runOnIdle { controls.open() }
        ui.onNodeWithText("All Channels").assertExists()
    }

    @Test fun changeGroupRestoresTabAndOnlySelectingAChannelReplacesTheTile() {
        val names = listOf("All Channels", "Current group") + List(18) { "Division $it" }
        val index = mutableIntStateOf(11)
        val playing = LiveChannel(1, "One", playlist = "local")
        val next = LiveChannel(2, "Two", playlist = "local")
        var chosen: LiveChannel? = null
        ui.setContent {
            MultiviewPicker(
                if (index.intValue == 11) listOf(playing) else listOf(playing, next),
                emptyList(), emptyList(), setOf(playing.key), true, null,
                onSelect = { error("Lost selected lineup") }, onLimit = {}, onDismiss = { error("Closed picker") },
                groups = MultiviewGroups(
                    options = names, selectedIndex = index.intValue, onSelect = { index.intValue = it },
                    failed = false, onRetry = {}, onSelectChannel = { chosen = it },
                ),
            )
        }
        send("Division 9", Key.DirectionCenter)
        send("Division 9", Key.DirectionDown)
        send("Division 10", Key.Back)
        ui.onNodeWithText("One").assertIsNotEnabled()
        send("Division 9", Key.DirectionCenter)
        send("Division 9", Key.DirectionDown)
        send("Division 10", Key.DirectionCenter)
        send("Division 10", Key.DirectionDown)
        ui.runOnIdle {
            assertEquals(12, index.intValue)
            assertNull(chosen)
        }
        send("Two", Key.DirectionCenter)
        ui.runOnIdle { assertEquals(next, chosen) }
    }

    @Test fun retryUnavailableGroupAndStillSelectAFavorite() {
        val attempt = mutableIntStateOf(0)
        val favorite = LiveChannel(3, "Three", playlist = "local")
        var chosen: LiveChannel? = null
        ui.setContent {
            MultiviewPicker(
                emptyList(), listOf(favorite), emptyList(), emptySet(), false, null,
                onSelect = { chosen = it }, onLimit = {}, onDismiss = {}, loading = attempt.intValue == 1,
                groups = MultiviewGroups(
                    options = listOf("All Channels"), selectedIndex = 0, onSelect = {},
                    failed = attempt.intValue == 0, onRetry = { attempt.intValue++ },
                    onSelectChannel = { error("Favorite is outside this group") },
                ),
            )
        }
        send("All Channels", Key.DirectionDown)
        send("Try again", Key.DirectionCenter)
        send("All Channels", Key.DirectionRight)
        send("Favorites", Key.DirectionDown)
        send("Three", Key.DirectionCenter)
        ui.runOnIdle {
            assertEquals(1, attempt.intValue)
            assertEquals(favorite, chosen)
        }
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
