package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.GuideLineup
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideTitleSnapshot
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistCatalog
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.REFRESH_SECONDS
import org.siloserver.silo.common.livetv.ScheduleEntry
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.PlaylistLayout
import org.siloserver.silo.tv.ui.shell.TvAccountState
import org.siloserver.silo.tv.ui.theme.SiloTvTheme
import kotlin.test.assertTrue
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LiveTvCacheReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun sportsGuideOpensOnlyTheChosenFeedAndReturnsToTheSameEvent() {
        val streams = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange ->
            exchange.use {
                streams.incrementAndGet()
                it.sendResponseHeaders(403, -1)
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("sports-guide", 0), context.filesDir,
                "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
            val login = ProviderLogin("http://127.0.0.1:${server.address.port}", "viewer", "example")
            runBlocking {
                store.savePlaylists(emptyList(), listOf(LivePlaylist(login, "Field Sports")))
                store.dismissGuideHelp()
            }
            val first = "Colts vs Titans"
            val second = "Giants vs Patriots"
            val channel = "NFL B 06: 13:00 $second"
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url
                val body = when (url.queryParameter("action")) {
                    "get_live_categories" -> "[]"
                    "get_live_streams" -> """[
                        {"stream_id":5,"name":"NFL B 05: 13:00 $first"},
                        {"stream_id":6,"name":"$channel"}]"""
                    "get_simple_data_table" -> """{"epg_listings":[]}"""
                    else -> if (url.encodedPath == "/xmltv.php") "<tv/>" else """{"user_info":{"auth":1}}"""
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            }.build()
            val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
            fun visit() = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
            val entry = mutableStateOf<ViewModelStoreOwner?>(visit())
            ui.setContent {
                entry.value?.let { owner ->
                    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                        TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = { entry.value = null }) {
                            XtreamProvider(it.address, it.username, it.password, http)
                        }
                    }
                }
            }
            fun reopenSports() {
                awaitText(channel)
                press(Key.DirectionLeft)
                press(Key.DirectionLeft)
                awaitText("Sports Guide")
                ui.onNodeWithText("Sports Guide").performSemanticsAction(SemanticsActions.OnClick)
                awaitText(first)
            }
            awaitText(channel)
            press(Key.DirectionLeft)
            press(Key.DirectionLeft)
            press(Key.DirectionDown)
            ui.onNodeWithText("Sports Guide").assertIsFocused()
            press(Key.DirectionCenter)
            awaitText(first)
            ui.onNodeWithText(first).assertIsFocused()
            press(Key.DirectionDown)
            ui.onNodeWithText(second).assertIsFocused()
            press(Key.DirectionCenter)
            awaitText("Choose a channel")
            assertEquals(0, streams.get())
            ui.onNodeWithText(channel).assertIsFocused().performKeyInput { pressKey(Key.Back) }
            ui.onNodeWithText(second).assertIsFocused()
            press(Key.DirectionCenter)
            ui.onNodeWithText(channel).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            awaitText(context.getString(R.string.live_tv_unavailable))
            assertEquals(1, streams.get())
            press(Key.Back) // Hide the offline player banner.
            press(Key.Back)
            awaitText(second)
            ui.onNodeWithText(second).assertIsFocused()
            ui.onNodeWithText("All leagues").performSemanticsAction(SemanticsActions.OnClick)
            ui.onNode(hasText("NFL") and isNotSelected()).performSemanticsAction(SemanticsActions.OnClick)
            ui.onNodeWithText("All leagues").assertDoesNotExist()
            press(Key.Back)
            ui.onNodeWithText("Sports Guide").assertDoesNotExist()
            reopenSports()
            ui.onNode(hasContentDescription("League") and hasText("NFL")).assertIsDisplayed()
            ui.onNodeWithText("All leagues").assertDoesNotExist()
            ui.onNodeWithText("Choose a channel").assertDoesNotExist()
            assertEquals(1, streams.get())

            // Playlists recreates the browser but stays inside Live TV.
            press(Key.Back)
            awaitText(channel)
            press(Key.DirectionLeft)
            awaitText("Playlists")
            ui.onNodeWithText("Playlists").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Add playlist")
            ui.runOnIdle {
                val dialog = ShadowDialog.getShownDialogs().last { it.isShowing }
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            }
            reopenSports()
            ui.onNode(hasContentDescription("League") and hasText("NFL")).assertIsDisplayed()

            // A Settings round trip returns to the same navigation entry.
            val current = ui.runOnIdle { entry.value.also { entry.value = null } }
            ui.waitForIdle()
            ui.runOnIdle { entry.value = current }
            reopenSports()
            ui.onNode(hasContentDescription("League") and hasText("NFL")).assertIsDisplayed()

            ui.runOnIdle { entry.value = null }
            ui.waitForIdle()
            ui.runOnIdle { entry.value = visit() }
            reopenSports()
            ui.onNodeWithText("All leagues").assertIsDisplayed()
        } finally {
            server.stop(0)
        }
    }

    @Test fun sportsGuideGroupKeepsAnInGroupTune() {
        checkSportsGroupReturn(sameGroup = true)
    }

    @Test fun sportsGuideGroupFollowsTheChosenFeedAcrossGroups() {
        checkSportsGroupReturn()
    }

    @Test fun sportsGuideGroupTakesPrecedenceOverAllChannels() {
        checkSportsGroupReturn(fromAll = true)
    }

    @Test fun sportsGuideGroupFollowsAFeedRecalledAcrossPlaylistsWithTheSameStreamId() {
        checkSportsGroupReturn(recall = true)
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    private fun checkSportsGroupReturn(sameGroup: Boolean = false, fromAll: Boolean = false, recall: Boolean = false) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange -> exchange.use { it.sendResponseHeaders(403, -1) } }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("sports-return", 0), context.filesDir,
                "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
            val address = "http://127.0.0.1:${server.address.port}"
            val east = LivePlaylist(ProviderLogin(address, "east", "example"), "East")
            val west = LivePlaylist(ProviderLogin(address, "west", "example"), "West")
            val nfl = LiveGroup("10", "US NFL")
            val feeds = LiveGroup("20", "NFL Game Pass")
            val destination = if (sameGroup) nfl else feeds
            val first = LiveChannel(1, "NFL Network", groupId = nfl.id)
            val event = "Giants vs Patriots"
            val target = LiveChannel(3, "NFL B 06: 13:00 $event", groupId = destination.id)
            val start = if (recall) east else west
            val channels = listOf(first, LiveChannel(2, "Pregame", groupId = feeds.id), target)
            runBlocking {
                store.savePlaylists(emptyList(), listOf(east, west))
                store.dismissGuideHelp()
                val duplicate = LiveChannel(target.id, "Other station", groupId = nfl.id)
                store.saveCatalog(east, PlaylistCatalog(listOf(nfl),
                    GuideLineup(emptyMap(), emptyMap(), listOf(first, duplicate))))
                store.saveCatalog(west, PlaylistCatalog(listOf(nfl, feeds), GuideLineup(emptyMap(), emptyMap(), channels)))
                store.saveGuideCategory(if (fromAll) "${start.key}:all" else "${start.key}:group-${nfl.id}")
                // The offline player has no first frame, so supply the previously watched feed.
                if (recall) store.recordChannel(west.channel(target))
            }
            val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
            val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
            ui.setContent {
                TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = !recall), onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            val unavailable = context.getString(R.string.live_tv_unavailable)
            awaitHeading(nfl.name, start.name)
            ui.onNode(hasContentDescription("${first.name},", substring = true)).assertIsFocused()
            press(Key.DirectionCenter)
            awaitText(unavailable)
            if (recall) {
                press(Key.DirectionCenter)
                press(Key.DirectionDown)
                ui.onNodeWithText("${target.name} · West").assertIsFocused()
                press(Key.DirectionCenter)
            } else {
                press(Key.Back)
                press(Key.Back)
                awaitHeading(nfl.name, start.name)
                press(Key.DirectionLeft)
                press(Key.DirectionLeft)
                awaitText("Sports Guide")
                ui.onNodeWithText("Sports Guide").performSemanticsAction(SemanticsActions.OnClick)
                awaitText(event)
                ui.onNodeWithText(event).performSemanticsAction(SemanticsActions.OnClick)
                awaitText("Choose a channel")
                ui.onNodeWithText(target.name).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
            }
            awaitText(unavailable)
            if (fromAll) {
                // Channel up wraps inside the feed's group, even before returning to the EPG.
                press(Key.ChannelUp)
                awaitText("Pregame · West")
                awaitText(unavailable)
                press(Key.ChannelDown)
                awaitText(unavailable)
            }
            press(Key.Back)
            press(Key.Back)
            if (!recall) {
                awaitText(event)
                ui.onNodeWithText(event).assertIsFocused()
                press(Key.Back)
            }
            awaitText(target.name)
            ui.onNode(guideHeading(destination.name, "West")).assertIsDisplayed()
            ui.onNode(hasContentDescription("${target.name},", substring = true)).assertIsFocused()
            ui.waitUntil(5_000) { runBlocking { store.guideCategory() == "${west.key}:group-${destination.id}" } }
        } finally {
            server.stop(0)
        }
    }

    @Test fun playerToolsReturnToFullscreenFromSearchAndSettingsWithPreviewOff() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange ->
            exchange.use {
                requests.incrementAndGet()
                it.sendResponseHeaders(403, -1)
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("player-tools", 0), context.filesDir,
                "server", "tools", "profile", DefaultIdentityTransitionBarrier(), 0)
            val login = ProviderLogin("http://127.0.0.1:${server.address.port}", "viewer", "example")
            runBlocking {
                store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
                store.dismissGuideHelp()
            }
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                val url = chain.request().url
                val body = when (url.queryParameter("action")) {
                    "get_live_categories" -> "[]"
                    "get_live_streams" -> """[{"stream_id":1,"name":"Test station"}]"""
                    "get_simple_data_table" -> """{"epg_listings":[]}"""
                    else -> if (url.encodedPath == "/xmltv.php") "<tv/>" else """{"user_info":{"auth":1}}"""
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            }.build()
            val settingsOpen = mutableStateOf(false)
            val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, { settingsOpen.value = true }, {})
            ui.setContent {
                if (settingsOpen.value) androidx.tv.material3.Text("Settings destination")
                else TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            val unavailable = context.getString(R.string.live_tv_unavailable)
            fun openTools() {
                awaitText(unavailable)
                press(Key.DirectionCenter)
                press(Key.DirectionDown)
                ui.onNodeWithText("Settings").assertIsFocused()
            }
            awaitText("Test station")
            press(Key.DirectionCenter)
            openTools()
            press(Key.DirectionRight)
            ui.onNodeWithText("Search").assertIsFocused()
            press(Key.DirectionCenter)
            awaitText("Live TV Search")
            press(Key.Back)
            ui.onNodeWithText("Live TV Search").assertDoesNotExist()
            assertEquals(1, requests.get())

            openTools()
            press(Key.DirectionCenter)
            awaitText("Settings destination")
            ui.runOnIdle { settingsOpen.value = false }
            awaitText(unavailable)
            ui.onNodeWithText("All Channels").assertDoesNotExist()
            assertEquals(2, requests.get())
        } finally {
            server.stop(0)
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun assigningSportsListingsToAFavoriteChangesOnlyItsGuideAndCanBeReset() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("epg-test", 0), context.filesDir,
            "server", "epg", "profile", DefaultIdentityTransitionBarrier(), 0)
        val provider = LivePlaylist(ProviderLogin("https://sports.invalid", "viewer", "example"))
        val target = LiveChannel(21, "US ESPN (4K/UHD)", playlist = provider.key)
        runBlocking {
            store.savePlaylists(emptyList(), listOf(provider))
            store.dismissGuideHelp()
            store.toggle(target)
        }
        val now = clockSeconds()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val title = if (url.queryParameter("stream_id") == "30") "SportsCenter" else "Wrong listing"
            val body = when (url.queryParameter("action")) {
                "get_live_categories" -> """[{"category_id":"1","category_name":"US Sports"}]"""
                "get_live_streams" -> """[
                    {"stream_id":21,"name":"US ESPN (4K/UHD)","epg_channel_id":"wrong"},
                    {"stream_id":30,"name":"US ESPN","category_id":1,"epg_channel_id":"ESPN.us"}]"""
                "get_simple_data_table" -> """{"epg_listings":[{
                    "start_timestamp":${now - 600},"stop_timestamp":${now + 600},"title":"$title"}]}"""
                else -> if (url.encodedPath == "/xmltv.php") "<tv/>" else """{"user_info":{"auth":1}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        fun choose(label: String) {
            awaitText(label)
            ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        }
        awaitText("Wrong listing")
        hold(Key.DirectionCenter)
        choose("Assign EPG")
        awaitText("US Sports  ·  ESPN.us")
        choose("US ESPN")
        awaitText("SportsCenter")
        ui.onNode(hasContentDescription("${target.name}, SportsCenter", substring = true)).assertIsFocused()
        assertEquals(EpgAssignment(30, "ESPN.us", "US ESPN"), runBlocking { store.epgAssignments(provider.key)[target.id] })
        hold(Key.DirectionCenter)
        choose("Assign EPG")
        awaitText("Use default")
        ui.onNodeWithText("ESPN").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        ui.onNode(hasContentDescription("Clear search")).assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        ui.onNodeWithText("Use default").assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        awaitText("Wrong listing")
        ui.onNode(hasContentDescription("${target.name}, Wrong listing", substring = true)).assertIsFocused()
        assertTrue(runBlocking { store.epgAssignments(provider.key).isEmpty() })
    }

    @Test fun playlistManagerSwitchesTheGuideAndCanRecoverWhenAllAreDisabled() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("playlist-test", 0)
        val store = LiveTvStore(prefs, context.filesDir, "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val first = LivePlaylist(ProviderLogin("https://first.invalid", "viewer", "example"), "First")
        val second = LivePlaylist(ProviderLogin("https://second.invalid", "viewer", "example"), "Second")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(first, second))
            store.saveEpgSources(second, store.epgSources(second), listOf(EpgSource.PROVIDER.copy(enabled = false)))
            store.cacheGroups(first.login, listOf(LiveGroup("1", "First group")))
            store.cacheGroups(second.login, listOf(LiveGroup("1", "Second group")))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(playlistLayout = PlaylistLayout.Stacked), onExit = {}) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        fun click(label: String) {
            awaitText(label)
            ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.OnClick)
        }
        fun closeManager() {
            // The most recently created dialog may be the already dismissed transport picker.
            ui.runOnIdle { ShadowDialog.getShownDialogs().last { it.isShowing }.onBackPressed() }
            ui.waitForIdle()
        }
        awaitText("All Channels")
        press(Key.DirectionLeft)
        awaitText("First group")
        // Holding OK on a playlist is independent of the active group and its expansion.
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        ui.onNodeWithText("First").assertIsFocused()
        hold(Key.DirectionCenter)
        awaitText("Update playlist now")
        ui.onNodeWithText("Update playlist now").assertIsFocused()
        ui.onNodeWithText("Update EPG now").assertIsDisplayed()
        closeManager()
        ui.onNodeWithText("First").assertIsFocused()
        ui.onNodeWithText("First group").assertIsDisplayed()
        press(Key.DirectionCenter)
        ui.onNodeWithText("First group").assertDoesNotExist()
        press(Key.DirectionDown)
        ui.onNodeWithText("Second").assertIsFocused()
        hold(Key.DirectionCenter)
        awaitText("No enabled sources")
        ui.onNodeWithText("Update EPG now").assertIsNotEnabled()
        closeManager()
        ui.onNodeWithText("Second").assertIsFocused()
        ui.onNodeWithText("Second group").assertDoesNotExist()
        click("Playlists")
        click("Second")
        awaitText("Not checked yet")
        ui.onNodeWithText("Edit playlist").assertIsFocused()
        click("Transport method")
        click("HLS (experimental)")
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("Transport method") and hasText("HLS (experimental)")).fetchSemanticsNodes().size == 1
        }
        click("Edit playlist")
        click("Save")
        awaitText("Add playlist")
        click("Second")
        click("Move up")
        awaitText("Add playlist")
        ui.onNodeWithText("Second").assertIsFocused()
        closeManager()
        awaitText("All Channels")
        press(Key.DirectionLeft)
        awaitText("Second group")
        click("Playlists")
        click("First")
        awaitText("MPEG-TS")
        click("Enabled in Silora")
        awaitText("Enable this playlist to view subscription details.")
        assertTrue(ui.onAllNodes(hasText("Update playlist now")).fetchSemanticsNodes().isEmpty())
        assertTrue(ui.onAllNodes(hasText("Update EPG now")).fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("EPG sources").assertDoesNotExist()
        closeManager()
        ui.onNodeWithText("First").assertIsFocused()
        click("Second")
        click("Enabled in Silora")
        awaitText("Enable this playlist to view subscription details.")
        closeManager()
        awaitText("Add playlist")
        closeManager()
        awaitText("Enable a playlist to open the guide.")
        click("Playlists")
        click("First")
        click("Enabled in Silora")
        awaitText("Update playlist now")
        awaitText("Update EPG now")
        closeManager()
        awaitText("Add playlist")
        closeManager()
        awaitText("All Channels")
        press(Key.DirectionLeft)
        awaitText("First group")
        assertEquals(listOf(second.copy(enabled = false, transport = LiveTransport.Hls), first),
            runBlocking { store.playlists() })
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun playlistAndGuideSchedulesCanBeChangedIndependently() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("playlist-updates", 0), context.filesDir,
            "server", "updates", "profile", DefaultIdentityTransitionBarrier(), 0)
        val item = LivePlaylist(ProviderLogin("https://first.invalid", "viewer", "example"), "First")
        runBlocking { store.savePlaylists(emptyList(), listOf(item)) }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        ui.setContent {
            PlaylistManager(store, { XtreamProvider(it.address, it.username, it.password, http) }) {}
        }
        awaitText("First")
        ui.onNodeWithText("First").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("24 hours")
        assertEquals(2, ui.onAllNodes(hasText("24 hours")).fetchSemanticsNodes().size)
        assertEquals(2, ui.onAllNodes(hasText("Update on start") and isOff()).fetchSemanticsNodes().size)

        ui.onNodeWithText("Edit playlist").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        ui.onNodeWithText("Update playlist now").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNode(hasText("Update interval") and isFocused()).performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Playlist update interval")
        awaitText("16 hours")
        ui.onNodeWithText("48 hours").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("Playlist update interval")).fetchSemanticsNodes().isEmpty() }
        awaitText("48 hours")
        ui.onAllNodes(hasText("Update interval"))[1].performSemanticsAction(SemanticsActions.OnClick)
        awaitText("EPG update interval")
        ui.onNodeWithText("16 hours").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("EPG update interval")).fetchSemanticsNodes().isEmpty() }
        awaitText("16 hours")
        ui.onNodeWithText("All available").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("3 days")
        ui.onNodeWithText("3 days").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("7 days")).fetchSemanticsNodes().isEmpty() }
        awaitText("3 days")

        ui.onAllNodes(hasText("Update on start"))[1].performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(5_000) {
            ui.onAllNodes(hasText("Update on start") and isOn()).fetchSemanticsNodes().size == 1
        }
        assertEquals(PlaylistUpdatePolicy(channelsHours = 48, guideHours = 16, guideOnStart = true, guideDays = 3),
            runBlocking { store.updatePolicy(item) })
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun playlistSourcesPersistInPriorityOrderWithoutShowingAddresses() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("playlist-sources", 0), context.filesDir,
            "server", "sources", "profile", DefaultIdentityTransitionBarrier(), 0)
        val item = LivePlaylist(ProviderLogin("https://first.invalid", "viewer", "example"), "First")
        val other = LivePlaylist(ProviderLogin("https://second.invalid", "viewer", "example"), "Second")
        runBlocking { store.savePlaylists(emptyList(), listOf(item, other)) }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        ui.setContent {
            PlaylistManager(store, { XtreamProvider(it.address, it.username, it.password, http) }) {}
        }
        fun click(label: String) {
            val row = hasText(label) and hasClickAction() and isEnabled()
            ui.waitUntil(5_000) { ui.onAllNodes(row).fetchSemanticsNodes().size == 1 }
            ui.onNode(row).performSemanticsAction(SemanticsActions.OnClick)
        }
        fun sources() = runBlocking { store.epgSources(item) }
        click("First")
        awaitText("24 hours")
        ui.onNodeWithText("Edit playlist").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Enabled in Silora").assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        val colors = hasText("Genre colors")
        ui.onNode(colors and isOff()).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.waitUntil(5_000) { ui.onAllNodes(colors and isOn()).fetchSemanticsNodes().size == 1 }
        ui.onNode(colors).assertIsFocused()
        assertEquals(listOf(item.copy(genreColors = true), other), runBlocking { store.playlists() })
        assertEquals(listOf(EpgSource.PROVIDER), sources())
        click("EPG sources")
        awaitText("1. Provider guide")
        ui.onNodeWithText("1. Provider guide").assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithText("Add EPG source").assertIsFocused()
        click("Add EPG source")
        ui.onNode(hasContentDescription("Source name")).performTextReplacement("Sports")
        val address = ui.onNode(hasContentDescription("XMLTV URL (http or https)"))
        address.performTextReplacement("invalid")
        click("Save")
        awaitText("Enter a name and a valid HTTP or HTTPS address.")
        val url = "https://guide.invalid/sport.xml.gz?key=example"
        address.performTextReplacement(url)
        click("Save")
        awaitText("2. Sports")
        ui.onNodeWithText("2. Sports").assertIsFocused()
        ui.onNode(hasText("key=example", substring = true)).assertDoesNotExist()
        click("2. Sports")
        click("Move up")
        awaitText("1. Sports")
        assertEquals(url, sources().first().url)
        click("2. Provider guide")
        ui.onNodeWithText("Remove source").assertDoesNotExist()
        click("Use this source")
        awaitText("2. Provider guide")
        assertEquals(EpgSource.PROVIDER.copy(enabled = false), sources().last())
        click("1. Sports")
        click("Remove source")
        ui.onNodeWithText("Cancel").assertIsFocused()
        click("Cancel")
        assertEquals(2, sources().size)
        click("Remove source")
        click("Remove source")
        awaitText("1. Provider guide")
        assertEquals(listOf(EpgSource.PROVIDER.copy(enabled = false)), sources())
        ui.runOnIdle { ShadowDialog.getLatestDialog().onBackPressed() }
        awaitText("No enabled sources")
        ui.onNode(colors and isOn()).assertExists()
        click("Genre colors")
        ui.waitUntil(5_000) { ui.onAllNodes(colors and isOff()).fetchSemanticsNodes().size == 1 }
        assertEquals(listOf(item, other), runBlocking { store.playlists() })
    }

    @Test fun sameStreamNumberUsesTheSelectedPlaylistWhileBrowsingKeepsThePreview() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("two-playlists", 0), context.filesDir,
            "server", "two", "profile", DefaultIdentityTransitionBarrier(), 0)
        val a = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        val b = LivePlaylist(ProviderLogin("https://west.invalid", "viewer", "example"), "West")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(a, b))
            store.dismissGuideHelp()
            for (item in listOf(a, b)) store.toggle(LiveChannel(7, "News", playlist = item.key))
        }
        val now = clockSeconds()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val east = url.host == "east.invalid"
            val region = if (east) "Eastern" else "Western"
            val body = when {
                url.encodedPath == "/xmltv.php" -> "<tv/>"
                url.queryParameter("action") == "get_live_categories" ->
                    """[{"category_id":"1","category_name":"$region stations"}]"""
                url.queryParameter("action") == "get_live_streams" ->
                    """[{"stream_id":7,"name":"News","category_id":"1","tv_archive":1,"tv_archive_duration":${if (east) 3 else 0}}]"""
                url.queryParameter("action") == "get_simple_data_table" ->
                    """{"epg_listings":[
                        {"start_timestamp":${now - 12600},"stop_timestamp":${now - 9000},"title":"$region oldest"},
                        {"start_timestamp":${now - 9000},"stop_timestamp":${now - 5400},"title":"$region older"},
                        {"start_timestamp":${now - 5400},"stop_timestamp":${now - 1800},"title":"$region earlier",
                         "start":"2026-12-12 08:30:00","has_archive":1},
                        {"start_timestamp":${now - 1800},"stop_timestamp":${now + 1800},"title":"$region news"},
                        {"start_timestamp":${now + 10800},"stop_timestamp":${now + 14400},"title":"$region later"}
                    ]}"""
                else -> """{"user_info":{"auth":1}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        val options = mutableStateOf(LiveGuideOptions(playlistLayout = PlaylistLayout.Stacked))
        ui.setContent {
            TvLiveScreen(store, navigation, options.value, onExit = {}) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        fun click(label: String) {
            awaitText(label)
            ui.onAllNodes(hasText(label))[0].performSemanticsAction(SemanticsActions.OnClick)
        }
        awaitText("Eastern news")
        press(Key.DirectionLeft)
        awaitText("Eastern stations")
        ui.onNode(hasText("Favorites") and hasContentDescription("Favorites · East")).assertIsDisplayed()
        // Stacked includes the collapsed playlist at the bottom.
        press(Key.DirectionUp)
        ui.onNodeWithText("West").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNodeWithText("All Favorites").assertIsFocused()
        click("East")
        ui.onNodeWithText("Eastern stations").assertDoesNotExist()
        click("West")
        awaitText("Western stations")
        ui.onNode(hasText("Favorites") and hasContentDescription("Favorites · West")).assertIsDisplayed()
        openGroup(hasText("All Favorites"))
        awaitHeading("Eastern stations", "East · All playlists")
        ui.onNode(hasContentDescription("Favorite")).assertIsDisplayed()
        awaitText("Eastern news")
        awaitText("Western news")
        val clock = hasContentDescription("Channel supports catch-up")
        ui.waitUntil(5_000) { ui.onAllNodes(clock).fetchSemanticsNodes().size == 1 }
        press(Key.DirectionDown)
        awaitHeading("Western stations", "West · All playlists")
        ui.onNode(hasContentDescription("News, Western news", substring = true)).assertIsFocused()
        ui.onNodeWithText("News  ·").assertIsDisplayed()
        ui.onNodeWithText("News · West  ·").assertDoesNotExist()
        ui.onNode(hasText("News · East", substring = true)).assertIsDisplayed()
        // A tap stays on the browsed row. Expanding the preview and returning follows the tune.
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("News, Western later", substring = true)).assertIsFocused()
        press(Key.Back)
        ui.onNode(hasContentDescription("News, Western news", substring = true)).assertIsFocused()
        press(Key.DirectionRight)
        hold(Key.Back)
        awaitText(context.getString(R.string.live_tv_unavailable))
        press(Key.Back)
        press(Key.Back)
        awaitText("Eastern news")
        ui.onNode(hasContentDescription("News, Eastern news", substring = true)).assertIsFocused()
        val earlier = ui.onNode(hasContentDescription("News, Eastern earlier", substring = true))
        val left = KeyEvent.KEYCODE_DPAD_LEFT
        fun dispatchLeft(action: Int, down: Long, elapsed: Long, repeats: Int) {
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(down, down + elapsed, action, left, repeats))
            }
        }
        val down = SystemClock.uptimeMillis()
        dispatchLeft(KeyEvent.ACTION_DOWN, down, 0, 0)
        dispatchLeft(KeyEvent.ACTION_DOWN, down, 800, 1)
        earlier.assertIsFocused()
        dispatchLeft(KeyEvent.ACTION_DOWN, down, 900, 2)
        dispatchLeft(KeyEvent.ACTION_DOWN, down, 1000, 3)
        dispatchLeft(KeyEvent.ACTION_UP, down, 1100, 0)
        earlier.assertIsFocused()

        val nextDown = down + 1200
        dispatchLeft(KeyEvent.ACTION_DOWN, nextDown, 0, 0)
        ui.onNode(hasContentDescription("News, Eastern older", substring = true)).assertIsFocused()
        dispatchLeft(KeyEvent.ACTION_DOWN, nextDown, 800, 1)
        dispatchLeft(KeyEvent.ACTION_UP, nextDown, 900, 0)
        ui.onNode(hasContentDescription("News, Eastern oldest", substring = true)).assertIsFocused()

        // Reopening after a past selection restores that time until the next press of Back.
        press(Key.Back)
        hold(Key.DirectionLeft)
        earlier.assertIsFocused()
        press(Key.DirectionCenter)
        awaitText(context.getString(R.string.live_tv_no_replay))
        press(Key.Back)
        press(Key.Back)
        awaitHeading("Eastern stations", "East · All playlists")
        earlier.assertIsFocused()
        press(Key.Back)
        ui.onNode(hasContentDescription("News, Eastern news", substring = true)).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        awaitHeading("Western stations", "West · All playlists")
        ui.onNode(hasText("News · East", substring = true)).assertDoesNotExist()
        // Switching playlists is local to the sidebar until a group is selected.
        ui.runOnIdle { options.value = options.value.copy(playlistLayout = PlaylistLayout.OneAtATime) }
        press(Key.DirectionLeft)
        ui.onNodeWithText("All Favorites").assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionRight)
        ui.onNodeWithText("East").assertIsFocused()
        ui.onNodeWithText("Western stations").assertDoesNotExist()
        press(Key.DirectionRight)
        ui.onNodeWithText("West").assertIsFocused()
        ui.onNodeWithText("Eastern stations").assertDoesNotExist()
        hold(Key.DirectionLeft)
        ui.onNodeWithText("Live TV").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("West").assertIsFocused()
        press(Key.DirectionUp)
        ui.onNodeWithText("Playlists").assertIsFocused()
        ui.runOnIdle { options.value = options.value.copy(loopChannels = false) }
        press(Key.DirectionDown)
        ui.onNodeWithText("Playlists").assertIsFocused()
        ui.runOnIdle { options.value = options.value.copy(loopChannels = true) }
        press(Key.DirectionDown)
        ui.onNodeWithText("West").assertIsFocused()
        press(Key.DirectionDown)
        ui.onNode(hasContentDescription("Favorites · West")).assertIsFocused()
        // A previously focused row must not intercept the wrap after switching back.
        press(Key.DirectionUp)
        press(Key.DirectionLeft)
        press(Key.DirectionRight)
        press(Key.DirectionUp)
        ui.onNodeWithText("Playlists").assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        ui.onNode(hasContentDescription("Favorites · West")).assertIsFocused()
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("News, Western news", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("All Favorites").assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionLeft)
        ui.onNodeWithText("West").assertIsFocused()
        ui.runOnIdle { options.value = options.value.copy(changeGroupsOnFocus = true) }
        ui.mainClock.advanceTimeBy(500)
        awaitText("Eastern news") // A playlist header never selects a group.
        press(Key.DirectionDown)
        ui.mainClock.advanceTimeBy(500)
        ui.onNode(hasContentDescription("Favorites · West")).assertIsFocused().assertIsSelected()
        awaitText("Western news")
        ui.onNodeWithText("Eastern news").assertDoesNotExist()
        ui.onNode(hasText("News · West", substring = true)).assertIsDisplayed()
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("News, Western news", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNode(hasContentDescription("Favorites · West")).assertIsFocused().assertIsSelected()
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        ui.onNodeWithText("Western stations").assertIsFocused()
        press(Key.DirectionCenter)
        ui.onNodeWithText("Western stations").assertIsFocused().assertIsSelected()
        press(Key.DirectionCenter)
        awaitHeading("Western stations", "West")
        ui.onNode(clock).assertDoesNotExist()
        ui.onNode(hasText("News · West", substring = true)).assertIsDisplayed()
        press(Key.DirectionLeft)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.DirectionCenter)
        ui.onNode(hasContentDescription("Favorites · West")).assertIsFocused().assertIsSelected()
        press(Key.DirectionRight)
        awaitHeading("Western stations", "West")
        ui.onNodeWithText("Eastern news").assertDoesNotExist()
        ui.onNodeWithText("News").assertIsDisplayed()
        ui.runOnIdle {
            options.value = options.value.copy(playlistLayout = PlaylistLayout.Stacked, changeGroupsOnFocus = false)
        }
        press(Key.DirectionLeft)
        openGroup(hasContentDescription("All Channels · All playlists"))
        awaitHeading("Eastern stations", "East · All playlists")
        ui.waitUntil(5_000) { runBlocking { store.guideCategory() == "global:all" } }
        ui.onNodeWithText("News  ·").assertIsDisplayed()
        ui.onNode(hasText("News · East  ·") or hasText("News · West  ·")).assertDoesNotExist()
    }

    @Test fun unavailablePlaylistDoesNotBlockOtherChannelsAndDisabledPlaylistIsSkipped() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("outage", 0), context.filesDir,
            "server", "outage", "profile", DefaultIdentityTransitionBarrier(), 0)
        val offline = LivePlaylist(ProviderLogin("https://offline.invalid", "viewer", "example"), "Offline")
        val ready = LivePlaylist(ProviderLogin("https://ready.invalid", "viewer", "example"), "Healthy")
        val disabled = LivePlaylist(ProviderLogin("https://off.invalid", "viewer", "example"), "Hidden", false)
        runBlocking {
            store.savePlaylists(emptyList(), listOf(offline, ready, disabled))
            store.dismissGuideHelp()
        }
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.host == "offline.invalid") throw IOException("Offline")
            val body = when {
                url.encodedPath == "/xmltv.php" -> "<tv/>"
                url.queryParameter("action") == "get_live_streams" -> """[{"stream_id":2,"name":"Weather"}]"""
                url.queryParameter("action") == null -> """{"user_info":{"auth":1}}"""
                else -> "[]"
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                check(it != disabled.login)
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        awaitText("Weather")
        awaitText(context.getString(R.string.live_tv_partial_lineup))
        ui.onNode(hasContentDescription("Weather,", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        ui.onNodeWithText("All playlists").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Offline").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNode(hasText("Healthy") and hasClickAction()).assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("All playlists").assertIsFocused()
        ui.onNodeWithText("Hidden").assertDoesNotExist()
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("Weather,", substring = true)).assertIsFocused()
    }

    @Test fun justEndedShowRechecksOnlyTheSelectedChannelAndUpdatesOpenDetails() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("guide-archive-device", 0)
        prefs.edit().putBoolean("live_tv_guide_catch_up", false).apply()
        val options = LiveTvExperiment(prefs).guide.value.copy(showPreview = false)
        val store = LiveTvStore(context.getSharedPreferences("guide-archive", 0), context.filesDir,
            "server", "archive", "profile", DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://test.invalid", "viewer", "example"))
        val channels = (1L..2L).map { LiveChannel(it, "Station $it", archiveDays = 3, playlist = playlist.key) }
        val now = clockSeconds()
        val ended = now - 120
        runBlocking {
            store.savePlaylists(emptyList(), listOf(playlist))
            store.dismissGuideHelp()
            store.saveCatalog(playlist, PlaylistCatalog(emptyList(), GuideLineup(emptyMap(), emptyMap(), channels)))
            for (channel in channels) {
                store.cacheSchedule(channel.key, ScheduleEntry(listOf(
                    GuideProgram(ended - 3600, ended, "Earlier ${channel.id}", ""),
                    GuideProgram(ended, now + 1800, "Current ${channel.id}", ""),
                ), refreshed = ended - 60))
            }
        }
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            if (url.queryParameter("action") != "get_simple_data_table") throw IOException("Offline")
            requests.incrementAndGet()
            if (url.queryParameter("stream_id") != "1" || !release.await(10, TimeUnit.SECONDS)) {
                throw IOException("Unexpected request")
            }
            val body = """{"epg_listings":[
                {"start_timestamp":${ended - 3600},"stop_timestamp":$ended,"title":"Earlier 1",
                 "start":"2026-12-17 20:35:00","has_archive":0},
                {"start_timestamp":$ended,"stop_timestamp":${now + 1800},"title":"Current 1"}
            ]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        val catchUpIndicator = hasContentDescription(context.getString(R.string.live_tv_search_replay))
        try {
            ui.setContent {
                TvLiveScreen(store, navigation, options, onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            awaitText("Current 1")
            awaitText("Current 2")
            ui.onAllNodes(hasContentDescription("Channel supports catch-up"))[0].assertIsDisplayed()
            assertEquals(0, requests.get())
            hold(Key.DirectionLeft)
            press(Key.DirectionCenter)
            awaitText(context.getString(R.string.live_tv_no_replay))
            ui.onNode(catchUpIndicator).assertDoesNotExist()
            ui.mainClock.advanceTimeBy(500)
            ui.waitUntil(3_000) { requests.get() > 0 }
            release.countDown()
            awaitText(context.getString(R.string.live_tv_play_catch_up))
            ui.onNodeWithText(context.getString(R.string.live_tv_no_replay)).assertDoesNotExist()
            ui.waitUntil(5_000) { ui.onAllNodes(catchUpIndicator).fetchSemanticsNodes().isNotEmpty() }
            assertEquals(1, requests.get())
            ui.onNodeWithText(context.getString(R.string.live_tv_guide_close))
                .performSemanticsAction(SemanticsActions.OnClick)
            ui.onNodeWithText(context.getString(R.string.live_tv_play_catch_up)).assertDoesNotExist()
            ui.onNode(catchUpIndicator).assertIsDisplayed()
            assertEquals(2, ui.onAllNodes(hasText("Earlier 1")).fetchSemanticsNodes().size)
            ui.onNodeWithText(context.getString(R.string.live_tv_replay_channel, "Earlier 1")).assertDoesNotExist()
            ui.onAllNodes(hasContentDescription("Channel supports catch-up"))[0].assertIsDisplayed()
        } finally {
            release.countDown()
        }
    }

    @Test fun remotePagesByVisibleRowsWithoutChangingThePreviewOrTheBrowsedTime() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("guide-pages", 0), context.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://test.invalid", "viewer", "example"))
        val stations = (1L..18L).map { LiveChannel(it, "Station ${it.toString().padStart(2, '0')}", playlist = playlist.key) }
        val now = clockSeconds()
        runBlocking {
            store.savePlaylists(emptyList(), listOf(playlist))
            store.dismissGuideHelp()
            store.cacheAllChannels(playlist.login, stations)
            store.recordChannel(stations.first())
            for (channel in stations) {
                store.cacheSchedule(channel.key, ScheduleEntry(listOf(
                    GuideProgram(now - 900, now + 900, "Current", ""),
                    GuideProgram(now + 900, now + 4500, "Later", ""),
                ), now))
            }
        }
        val options = mutableStateOf(LiveGuideOptions())
        val focused = mutableStateOf(true)
        val window = object : WindowInfo { override val isWindowFocused get() = focused.value }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                TvLiveScreen(store, navigation, options.value, onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
        }
        fun send(code: Int, action: Int, repeat: Int = 0) {
            val time = SystemClock.uptimeMillis()
            ui.activity.dispatchKeyEvent(KeyEvent(time, time, action, code, repeat))
        }
        fun later(number: Int) = hasContentDescription("${stations[number - 1].name}, Later,", substring = true)
        fun page(code: Int, expected: Int) {
            ui.runOnIdle {
                send(code, KeyEvent.ACTION_DOWN)
                send(code, KeyEvent.ACTION_UP)
            }
            val listing = later(expected)
            ui.waitUntil(5_000) { ui.onAllNodes(listing).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(listing).assertIsFocused()
        }
        val stationName = stations.map { hasText(it.name) }.reduce { a, b -> a or b }
        fun rows() = ui.onAllNodes(stationName).fetchSemanticsNodes().size
        awaitText("Current")
        press(Key.DirectionRight)
        val rw = KeyEvent.KEYCODE_MEDIA_REWIND
        val ff = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        val standard = rows()
        assertTrue(standard > 2)
        ui.mainClock.autoAdvance = false
        try {
            // Native repeats must not add steps or reset the 400 ms timer.
            ui.runOnUiThread { send(ff, KeyEvent.ACTION_DOWN) }
            ui.mainClock.advanceTimeBy(80)
            ui.onNode(later(1 + standard)).assertIsFocused()
            ui.runOnUiThread { send(ff, KeyEvent.ACTION_DOWN, repeat = 1) }
            ui.mainClock.advanceTimeBy(288)
            ui.onNode(later(1 + standard)).assertIsFocused()
            ui.mainClock.advanceTimeBy(96)
            val second = (1 + 2 * standard).coerceAtMost(stations.size)
            ui.onNode(later(second)).assertIsFocused()
            ui.mainClock.advanceTimeBy(400)
            val third = (second + standard).coerceAtMost(stations.size)
            ui.onNode(later(third)).assertIsFocused()
            ui.runOnUiThread { send(ff, KeyEvent.ACTION_UP) }
            ui.mainClock.advanceTimeBy(800)
            ui.onNode(later(third)).assertIsFocused()

            // Android may send the release to another window if focus changes mid-hold.
            ui.runOnUiThread { send(rw, KeyEvent.ACTION_DOWN) }
            ui.mainClock.advanceTimeBy(464)
            ui.onNode(later(third - 2 * standard)).assertIsFocused()
            ui.runOnUiThread { focused.value = false }
            ui.mainClock.advanceTimeBy(480)
            ui.runOnUiThread { focused.value = true }
            ui.mainClock.advanceTimeBy(480)
            ui.onNode(later(third - 2 * standard)).assertIsFocused()
            ui.runOnUiThread { send(rw, KeyEvent.ACTION_UP) }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        page(rw, 1)
        page(ff, 1 + standard)
        ui.onNode(hasText(stations.first().name, substring = true)).assertIsDisplayed()
        page(rw, 1)
        page(rw, 18)
        page(ff, 1)
        ui.runOnIdle { options.value = options.value.copy(reverseGuidePaging = true) }
        ui.waitForIdle()
        page(rw, 1 + standard)
        page(ff, 1)
        ui.runOnIdle { options.value = LiveGuideOptions(twoLineNames = true, loopChannels = false) }
        ui.waitForIdle()
        page(rw, 1)
        page(ff, 1 + rows())
        page(rw, 1)
        ui.runOnIdle { options.value = options.value.copy(twoLineNames = false, showPreview = false) }
        val expanded = rows()
        assertTrue(expanded > standard)
        page(ff, 1 + expanded)
        page(rw, 1)
        ui.runOnIdle { options.value = options.value.copy(loopChannels = true) }
        ui.waitForIdle()
        page(rw, 18)
        press(Key.DirectionUp)
        page(ff, 18)
        ui.runOnIdle { options.value = options.value.copy(loopChannels = false) }
        ui.waitForIdle()
        page(ff, 18)
        press(Key.Back)
        ui.onNodeWithText("Leave Live TV?").assertDoesNotExist()
        ui.onNode(hasContentDescription("Station 18, Current,", substring = true)).assertIsFocused()
        press(Key.Back)
        ui.onNodeWithText("Channel groups").assertIsDisplayed()
        ui.onNodeWithText("Leave Live TV?").assertDoesNotExist()
        press(Key.Back)
        ui.onNodeWithText("Stay").assertIsFocused()
        ui.onNodeWithText("Stay").performSemanticsAction(SemanticsActions.OnClick)
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("Station 18, Current,", substring = true)).assertIsFocused()
    }

    @Test fun allChannelsWrapsAtTenThousandWithoutTruncatingTheProviderCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("limit-test", 0)
        val store = LiveTvStore(prefs, context.filesDir, "server", "large", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
            store.cacheAllChannels(login, (1L..10_001L).map { LiveChannel(it, "Station $it") })
            store.toggle(LiveChannel(1, "Station 1", playlist = login.lineupKey()))
            store.saveGuideCategory("global:all")
            store.dismissGuideHelp()
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        lateinit var measurer: TextMeasurer
        ui.setContent {
            SiloTvTheme {
                measurer = rememberTextMeasurer()
                TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
        }
        fun numberLayout(text: String): TextLayoutResult {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(text).assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single()
        }
        awaitText("Station 1")
        val first = numberLayout("1")
        assertEquals(TextAlign.Center, first.layoutInput.style.textAlign)
        assertEquals(measurer.measure("888", first.layoutInput.style).size.width, first.size.width)
        val numberCenter = ui.onNodeWithText("1").fetchSemanticsNode().boundsInRoot.center.x
        val nameStart = ui.onNodeWithText("Station 1").fetchSemanticsNode().boundsInRoot.left
        press(Key.DirectionUp)
        awaitText("Station 10000")
        val last = numberLayout("10000")
        assertEquals(first.size.width, last.size.width)
        assertEquals(1, last.lineCount)
        assertTrue(!last.hasVisualOverflow)
        ui.onNode(hasContentDescription("10000 Station 10000,", substring = true)).assertIsFocused()
        assertEquals(10_001, runBlocking { store.cachedChannels(login)?.size })

        // A one-channel group must keep the same column positions as All Channels.
        press(Key.DirectionLeft)
        openGroup(hasText("All Favorites"))
        awaitText("Station 1")
        ui.onNodeWithText("2").assertDoesNotExist()
        assertEquals(numberCenter, ui.onNodeWithText("1").fetchSemanticsNode().boundsInRoot.center.x)
        assertEquals(nameStart, ui.onNodeWithText("Station 1").fetchSemanticsNode().boundsInRoot.left)
    }

    @Test fun guideOpensOnLastWatchedChannelFromTheRightPlaylistEvenWhenAnotherFeedHasTheSameId() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("resume-guide", 0), context.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val east = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        val west = LivePlaylist(ProviderLogin("https://west.invalid", "viewer", "example"), "West")
        val disabled = LivePlaylist(ProviderLogin("https://off.invalid", "viewer", "example"), "Off", false)
        val last = LiveChannel(42, "West news", playlist = west.key)
        val group = LiveGroup("7", "Local stations")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(east, west, disabled))
            store.dismissGuideHelp()
            store.toggle(LiveChannel(42, "East news", playlist = east.key))
            store.cacheAllChannels(west.login, listOf(LiveChannel(1, "First"), last))
            store.cacheGroups(west.login, listOf(group))
            store.cacheChannels(west.login, group, (1L..20L).map {
                if (it == 12L) last else LiveChannel(it, "Station $it")
            })
            val now = clockSeconds()
            store.cacheSchedule(last.key, ScheduleEntry(listOf(GuideProgram(now - 900, now + 900, "Bulletin", "")), now))
            store.recordChannel(last)
            store.recordChannel(LiveChannel(42, "Disabled news", playlist = disabled.key))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        val options = mutableStateOf(LiveGuideOptions())
        ui.setContent {
            TvLiveScreen(store, navigation, options.value, onExit = {}) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        awaitText("First")
        awaitHeading("West")
        ui.onNode(hasContentDescription("Favorite")).assertDoesNotExist()
        ui.onNode(hasContentDescription("West news,", substring = true)).assertIsFocused()
        ui.onNode(hasText("West news · West", substring = true)).assertIsDisplayed()
        // A short group keeps its natural order with either loop setting.
        val restoredTop = ui.onNodeWithText("West news").fetchSemanticsNode().boundsInRoot.top
        assertTrue(restoredTop > ui.onNodeWithText("First").fetchSemanticsNode().boundsInRoot.top)
        ui.runOnIdle { options.value = options.value.copy(loopChannels = false) }
        ui.onNodeWithText("First").assertIsDisplayed()
        assertEquals(restoredTop, ui.onNodeWithText("West news").fetchSemanticsNode().boundsInRoot.top)
        // By default moving focus leaves the selected group and guide cursor where they are.
        press(Key.Back)
        awaitText("Local stations")
        press(Key.DirectionDown)
        ui.mainClock.advanceTimeBy(500)
        ui.onNodeWithText("Local stations").assertIsFocused()
        ui.onNode(hasContentDescription("All Channels · West")).assertIsSelected()
        ui.onNodeWithText("First").assertIsDisplayed()
        ui.onNodeWithText("Station 1").assertDoesNotExist()
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("West news,", substring = true)).assertIsFocused()
        // A quick pass through a group must not change the selection after leaving the sidebar.
        ui.runOnIdle { options.value = options.value.copy(changeGroupsOnFocus = true) }
        press(Key.DirectionLeft)
        ui.mainClock.autoAdvance = false
        try {
            press(Key.DirectionDown)
            ui.mainClock.advanceTimeBy(144)
            ui.onNode(hasText("Local stations") and isNotSelected()).assertIsFocused()
            press(Key.DirectionRight)
            ui.mainClock.advanceTimeBy(500)
        } finally {
            ui.mainClock.autoAdvance = true
        }
        assertEquals(null, runBlocking { store.guideCategory() })
        ui.onNodeWithText("Station 1").assertDoesNotExist()
        ui.onNode(hasContentDescription("West news,", substring = true)).assertIsFocused()
        press(Key.DirectionUp)
        ui.onNode(hasContentDescription("First,", substring = true)).assertIsFocused()
        ui.onNodeWithText("Channel groups").assertDoesNotExist()

        fun switchGroup(direction: Key, name: String, first: String, enter: Key) {
            press(Key.DirectionLeft)
            press(direction)
            ui.mainClock.advanceTimeBy(500)
            awaitText(first)
            ui.onNode(hasText(name) and isFocused()).assertIsSelected()
            val key = if (direction == Key.DirectionDown) "group-7" else "all"
            ui.waitUntil(5_000) { runBlocking { store.guideCategory() == "${west.key}:$key" } }
            if (enter == Key.DirectionCenter) {
                press(Key.DirectionCenter)
                ui.onNode(hasText(name) and isFocused()).assertIsSelected()
            }
            press(enter)
            if (key == "all") awaitHeading("West") else awaitHeading(name, "West")
            ui.onNode(hasContentDescription("$first,", substring = true)).assertIsFocused()
            ui.onNode(hasText("West news · West", substring = true)).assertIsDisplayed()
        }
        // West news is row 12 of 20. Even switching back starts at the top without retuning.
        switchGroup(Key.DirectionDown, "Local stations", "Station 1", Key.DirectionRight)
        switchGroup(Key.DirectionUp, "All Channels", "First", Key.DirectionRight)
        switchGroup(Key.DirectionDown, "Local stations", "Station 1", Key.DirectionCenter)

        hold(Key.Back)
        awaitText(context.getString(R.string.live_tv_unavailable))
        press(Key.Back) // Dismiss the offline player controls.
        press(Key.Back)
        awaitHeading("Local stations", "West")
        val bulletin = ui.onNode(hasContentDescription("West news, Bulletin,", substring = true))
        bulletin.assertIsFocused()
        ui.onNodeWithText("Station 1").assertDoesNotExist()
        press(Key.DirectionLeft)
        press(Key.DirectionCenter)
        ui.onNode(hasText("Local stations") and isFocused()).assertIsSelected()
        // Returning from the side nav starts a new pair of OK presses.
        press(Key.DirectionLeft)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.onNode(hasText("Local stations") and isFocused()).assertIsSelected()
        press(Key.DirectionCenter)
        bulletin.assertIsFocused()
        assertEquals(listOf(last), runBlocking { store.recentChannels(setOf(east.key, west.key)) })
    }

    @Test fun returningToARecalledFavoriteUsesItsOwnPlaylistFavorites() {
        checkRecalledChannelReturn(favorite = true, expectedGroup = "Favorites")
    }

    @Test fun favoriteWithSameStreamIdOnAnotherPlaylistDoesNotChangeAllChannelsFallback() {
        checkRecalledChannelReturn(favorite = false, expectedGroup = "All Channels")
    }

    private fun checkRecalledChannelReturn(favorite: Boolean, expectedGroup: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("return-group", 0), context.filesDir,
            "server", "viewer", "profile", DefaultIdentityTransitionBarrier(), 0)
        val east = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        val west = LivePlaylist(ProviderLogin("https://west.invalid", "viewer", "example"), "West")
        val last = LiveChannel(7, "East news", playlist = east.key)
        runBlocking {
            store.savePlaylists(emptyList(), listOf(east, west))
            store.dismissGuideHelp()
            store.toggle(LiveChannel(7, "West news", playlist = west.key))
            if (favorite) store.toggle(last)
            store.recordChannel(last)
            store.saveGuideCategory("${west.key}:favorites")
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, onExit = {}) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        awaitHeading("West")
        ui.onNode(hasContentDescription("West news,", substring = true)).assertIsFocused()
        ui.onNode(hasText("East news · East", substring = true)).assertIsDisplayed()
        hold(Key.Back)
        awaitText(context.getString(R.string.live_tv_unavailable))
        press(Key.Back) // Dismiss the offline player controls.
        press(Key.Back)
        awaitHeading("East")
        ui.onNode(hasContentDescription("East news,", substring = true)).assertIsFocused()
        press(Key.Back)
        ui.onNode(hasContentDescription("$expectedGroup · East")).assertIsSelected()
    }

    @Test fun fullScreenStartupUsesTheRightPlaylistAndKeepsPreviewOnBack() {
        checkFullScreenStartup(preview = true, savedGroup = "favorites")
    }

    @Test fun fullScreenStartupKeepsPlaylistAllEvenForAFavoriteWithPreviewOff() {
        checkFullScreenStartup(preview = false, savedGroup = "all")
    }

    @Test fun fullScreenStartupDiscardsAnUnrelatedBrowsedGroupAndSurfsFavorites() {
        checkFullScreenStartup(preview = false, savedGroup = "other")
    }

    private fun checkFullScreenStartup(preview: Boolean, savedGroup: String) {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                requests.add(it.requestURI.path)
                it.sendResponseHeaders(403, -1)
            }
        }
        server.start()
        try {
            val context = ui.activity
            val store = LiveTvStore(context.getSharedPreferences("startup-tv", 0), context.filesDir,
                "server", "startup", "profile", DefaultIdentityTransitionBarrier(), 0)
            val address = "http://127.0.0.1:${server.address.port}"
            val west = LivePlaylist(ProviderLogin(address, "west", "example"), "West")
            val east = LivePlaylist(ProviderLogin(address, "east", "example"), "East")
            val first = LiveChannel(1, "First station")
            val news = LiveChannel(7, "News", archiveDays = 5)
            val sports = LiveChannel(9, "Sports")
            val heading = if (savedGroup == "all") "All Channels" else "Favorites"
            runBlocking {
                store.savePlaylists(emptyList(), listOf(west, east))
                store.dismissGuideHelp()
                store.saveCatalog(west, PlaylistCatalog(emptyList(),
                    GuideLineup(emptyMap(), emptyMap(), listOf(news.copy(name = "Wrong station")))))
                store.saveCatalog(east, PlaylistCatalog(emptyList(),
                    GuideLineup(emptyMap(), emptyMap(), listOf(first, news, sports))))
                store.toggle(east.channel(news))
                store.toggle(east.channel(sports))
                store.recordChannel(east.channel(news.copy(name = "Old name")))
                store.saveGuideCategory(if (savedGroup == "other") "${west.key}:all" else "${east.key}:$savedGroup")
            }
            val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
            val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
            ui.setContent {
                TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = preview, showCombinedGroups = false),
                    onExit = {}, startFullscreen = true) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            // No EPG and a rejected stream. There must be exactly one live request,
            // no first-row preview, archive restore or launch loop after the error.
            val unavailable = context.getString(R.string.live_tv_unavailable)
            awaitText(unavailable)
            ui.onNode(guideHeading("East")).assertDoesNotExist()
            assertEquals(listOf("/live/east/example/7.ts"), requests.toList())
            if (savedGroup == "other") {
                press(Key.ChannelUp)
                awaitText(unavailable)
                assertEquals("/live/east/example/9.ts", requests.last())
            }
            press(Key.Back)
            press(Key.Back)
            awaitHeading("East")
            val focused = if (savedGroup == "other") "Sports" else "News"
            ui.onNode(hasContentDescription("$focused,", substring = true)).assertIsFocused()
            val caption = ui.onNode(hasText("$focused · East", substring = true))
            if (preview) caption.assertIsDisplayed() else caption.assertDoesNotExist()
            assertEquals(if (savedGroup == "other") 2 else 1, requests.size)
            press(Key.Back)
            ui.onNode(hasContentDescription("$heading · East")).assertIsSelected()
        } finally {
            server.stop(0)
        }
    }

    @Test fun fullScreenStartupWithRemovedChannelOpensTheGuideInsteadOfGuessing() {
        checkStartupWithoutHistory(removed = true)
    }

    @Test fun fullScreenStartupWaitsForItsCatalogAndNeverPlaysBehindAProfilePrompt() {
        val store = LiveTvStore(ui.activity.getSharedPreferences("pending-startup", 0), ui.activity.filesDir,
            "server", "startup", "profile", DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(playlist))
            store.recordChannel(playlist.channel(LiveChannel(7, "News")))
        }
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val body = when (url.queryParameter("action")) {
                "get_live_categories" -> "[]"
                "get_live_streams" -> {
                    opened.countDown()
                    if (!release.await(10, TimeUnit.SECONDS)) throw IOException("Request timed out")
                    """[{"stream_id":1,"name":"First station"},{"stream_id":7,"name":"News"}]"""
                }
                else -> if (url.encodedPath == "/xmltv.php") "<tv/>" else """{"user_info":{"auth":1}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val selecting = kotlinx.coroutines.flow.MutableStateFlow(false)
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {}, selecting)
        val exited = mutableStateOf(false)
        try {
            ui.setContent {
                if (!exited.value) TvLiveScreen(store, navigation, onExit = { exited.value = true }, startFullscreen = true) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            ui.waitUntil(5_000) { opened.count == 0L }
            ui.onNodeWithText("All Channels").assertDoesNotExist()
            ui.onNode(hasText("News", substring = true)).assertDoesNotExist()
            selecting.value = true
            release.countDown()
            ui.waitUntil(5_000) { exited.value }
        } finally {
            release.countDown()
        }
    }

    @Test fun fullScreenStartupWithNoHistoryOpensTheGuideInsteadOfGuessing() {
        checkStartupWithoutHistory(removed = false)
    }

    private fun checkStartupWithoutHistory(removed: Boolean) {
        val store = LiveTvStore(ui.activity.getSharedPreferences("empty-startup", 0), ui.activity.filesDir,
            "server", "startup", "profile", DefaultIdentityTransitionBarrier(), 0)
        val source = LivePlaylist(ProviderLogin("https://east.invalid", "east", "example"), "East")
        val disabled = LivePlaylist(ProviderLogin("https://west.invalid", "west", "example"), "West", enabled = false)
        runBlocking {
            store.savePlaylists(emptyList(), listOf(source, disabled))
            store.dismissGuideHelp()
            store.saveCatalog(source, PlaylistCatalog(emptyList(),
                GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, "First station")))))
            if (removed) store.recordChannel(source.channel(LiveChannel(7, "Removed")))
            else store.recordChannel(disabled.channel(LiveChannel(1, "Disabled station")))
            store.saveGuideCategory("${source.key}:all")
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}, startFullscreen = true) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        awaitText("First station")
        ui.onNode(hasContentDescription("First station,", substring = true)).assertIsFocused()
        ui.onNodeWithText("Removed").assertDoesNotExist()
    }

    @Test fun holdingBackBeforeRestartRestoresPlaylistFavorites() {
        checkPlaylistGroupAfterFullscreenRestart(fromAllChannels = false)
    }

    @Test fun holdingBackBeforeRestartRestoresPlaylistAllChannelsEvenForAFavorite() {
        checkPlaylistGroupAfterFullscreenRestart(fromAllChannels = true)
    }

    private fun checkPlaylistGroupAfterFullscreenRestart(fromAllChannels: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("fullscreen-restart", 0), context.filesDir,
            "server", "viewer", "profile", DefaultIdentityTransitionBarrier(), 0)
        val east = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        val west = LivePlaylist(ProviderLogin("https://west.invalid", "viewer", "example"), "West")
        val headlines = LiveChannel(8, "Headlines", playlist = east.key)
        val news = LiveChannel(7, "East news", playlist = east.key)
        val sports = LiveGroup("10", "Sports")
        val match = LiveChannel(9, "Match", groupId = sports.id)
        val origin = if (fromAllChannels) "${east.key}:all" else "${east.key}:favorites"
        runBlocking {
            store.savePlaylists(emptyList(), listOf(east, west))
            store.dismissGuideHelp()
            store.toggle(headlines)
            // A known All Channels origin should win over the Favorites fallback.
            store.toggle(news)
            store.toggle(LiveChannel(7, "West news", playlist = west.key))
            store.recordChannel(news)
            store.saveGuideCategory(origin)
            store.cacheGroups(east.login, listOf(sports))
            store.cacheAllChannels(east.login, listOf(headlines, news, match))
            store.cacheChannels(east.login, sports, listOf(match))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        fun visit() = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val entry = mutableStateOf<ViewModelStoreOwner?>(visit())
        ui.setContent {
            entry.value?.let { owner ->
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                    val options = LiveGuideOptions(showCombinedGroups = false, changeGroupsOnFocus = fromAllChannels)
                    TvLiveScreen(store, navigation, options, onExit = {}) {
                        XtreamProvider(it.address, it.username, it.password, http)
                    }
                }
            }
        }
        awaitHeading("East")
        awaitText("Headlines")
        ui.onNode(hasContentDescription("East news,", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        awaitText("Sports")
        openGroup(hasText("Sports"))
        awaitHeading("Sports", "East")
        ui.onNode(hasContentDescription("Match,", substring = true)).assertIsFocused()
        ui.onNode(hasText("East news · East", substring = true)).assertIsDisplayed()
        ui.waitUntil(5_000) { runBlocking { store.guideCategory() == "${east.key}:group-10" } }

        if (fromAllChannels) {
            press(Key.Back)
            press(Key.DirectionUp)
            ui.mainClock.advanceTimeBy(500)
            ui.onNode(hasText("All Channels") and isFocused()).assertIsSelected()
            awaitText("Headlines")
            ui.waitUntil(5_000) { runBlocking { store.guideCategory() == origin } }
            press(Key.DirectionDown)
            ui.mainClock.advanceTimeBy(500)
            ui.onNode(hasText("Sports") and isFocused()).assertIsSelected()
            ui.waitUntil(5_000) { runBlocking { store.guideCategory() == "${east.key}:group-10" } }
        }
        hold(Key.Back)
        ui.onNode(guideHeading("Sports", "East")).assertDoesNotExist()
        ui.waitUntil(5_000) { runBlocking { store.guideCategory() == origin } }
        // Dispose the visit from full screen without giving the guide a chance to reopen.
        ui.runOnIdle { entry.value = null }
        ui.waitForIdle()
        ui.runOnIdle { entry.value = visit() }
        awaitHeading("East")
        awaitText("Headlines")
        ui.onNode(hasContentDescription("East news,", substring = true)).assertIsFocused()
        press(Key.DirectionUp) // Keep the preview label distinct from the guide header.
        ui.onNode(hasText("East news · East", substring = true)).assertIsDisplayed()
    }

    @Test fun backOpensGroupsBeforeExitAndNewVisitsRestoreTheChosenGroupIndependentlyOfThePreview() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("saved-category", 0), context.filesDir,
            "server", "viewer", "profile", DefaultIdentityTransitionBarrier(), 0)
        val east = LivePlaylist(ProviderLogin("https://east.invalid", "viewer", "example"), "East")
        val west = LivePlaylist(ProviderLogin("https://west.invalid", "viewer", "example"), "West")
        val news = LiveChannel(7, "News", playlist = east.key)
        val group = LiveGroup("10", "Sports")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(east, west))
            store.dismissGuideHelp()
            store.toggle(LiveChannel(8, "Headlines", playlist = east.key))
            store.toggle(news)
            store.recordChannel(news)
            store.cacheGroups(east.login, listOf(group))
            store.cacheChannels(east.login, group, listOf(LiveChannel(9, "Match")))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        fun visit() = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val entry = mutableStateOf<ViewModelStoreOwner?>(visit())
        val options = mutableStateOf(LiveGuideOptions(playlistLayout = PlaylistLayout.Stacked))
        ui.setContent {
            entry.value?.let { owner ->
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                    TvLiveScreen(store, navigation, options.value, onExit = { entry.value = null }) {
                        XtreamProvider(it.address, it.username, it.password, http)
                    }
                }
            }
        }
        fun reopen() {
            press(Key.Back)
            ui.onNodeWithText("Channel groups").assertIsDisplayed()
            press(Key.Back)
            ui.onNodeWithText("Stay").assertIsFocused()
            ui.onNodeWithText("Leave").performSemanticsAction(SemanticsActions.OnClick)
            ui.runOnIdle {
                assertEquals(null, entry.value)
                entry.value = visit()
            }
        }
        awaitHeading("East", "All playlists")
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("All Favorites").assertIsFocused()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Stay").assertIsFocused()
        ui.runOnIdle {
            val dialog = ShadowDialog.getLatestDialog()
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
            dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
        }
        ui.onNodeWithText("Leave Live TV?").assertDoesNotExist()
        ui.onNodeWithText("All Favorites").assertIsFocused()
        press(Key.DirectionRight)
        ui.runOnIdle { options.value = options.value.copy(showCombinedGroups = false) }
        awaitHeading("East")
        press(Key.DirectionLeft)
        awaitText("Playlists")
        ui.onNodeWithText("All Favorites").assertDoesNotExist()
        ui.onNode(hasContentDescription("All Channels · All playlists")).assertDoesNotExist()
        ui.onNode(hasContentDescription("All Channels · East")).assertIsDisplayed()
        ui.onNode(hasContentDescription("Favorites · East")).assertIsFocused()
        press(Key.DirectionRight)
        reopen()
        awaitHeading("East")
        ui.runOnIdle { options.value = options.value.copy(showCombinedGroups = true) }
        reopen()
        awaitHeading("East", "All playlists")
        press(Key.DirectionLeft)
        ui.onNodeWithText("All Favorites").assertIsFocused()
        ui.onNode(hasContentDescription("All Channels · All playlists")).assertIsDisplayed()
        openGroup(hasContentDescription("Favorites · East"))
        awaitHeading("East")
        ui.onNode(hasContentDescription("Headlines,", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("Headlines,", substring = true)).assertIsFocused()
        reopen()
        awaitHeading("East")
        ui.onNode(hasContentDescription("News,", substring = true)).assertIsFocused()
        press(Key.DirectionLeft)
        awaitText("Sports")
        openGroup(hasText("Sports"))
        awaitHeading("Sports", "East")
        reopen()
        awaitHeading("Sports", "East")
        ui.onNode(hasContentDescription("Match,", substring = true)).assertIsFocused()
        ui.onNode(hasText("News · East", substring = true)).assertIsDisplayed()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Sports").assertIsFocused()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Stay").assertIsFocused()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Leave Live TV?").assertDoesNotExist()
        ui.onNodeWithText("Sports").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNode(hasContentDescription("Match,", substring = true)).assertIsFocused()
        ui.runOnIdle { options.value = options.value.copy(confirmExit = false) }
        press(Key.Back)
        ui.onNodeWithText("Sports").assertIsFocused()
        press(Key.Back)
        ui.runOnIdle { assertEquals(null, entry.value) }
    }

    @Test fun startupTitlesCoverUnvisitedRowsWhileTheProviderIsOffline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("guide-titles", 0), context.filesDir,
            "server", "titles", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        val channels = (1L..40L).map { LiveChannel(it, "Station $it", playlist = login.lineupKey()) }
        val now = clockSeconds()
        val titles = GuideTitleSnapshot.Builder(now)
        val ids = channels.associate { it.id to "guide-${it.id}" }
        for ((id, name) in ids) titles.add(name, now - 1800, now + 3600, "Bulletin $id")
        runBlocking {
            store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
            store.dismissGuideHelp()
            store.cacheAllChannels(login, channels)
            store.cacheGuideTitles(login.lineupKey(), titles.encode(ids))
            store.assignEpg(channels[24].key, EpgAssignment(37, "guide-37", "Station 37"))
        }
        val http = OkHttpClient.Builder().addInterceptor { throw IOException("Offline") }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(store, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        awaitText("Bulletin 1")
        repeat(24) { press(Key.DirectionDown) }
        ui.onNode(hasContentDescription("Station 25, Bulletin 37,", substring = true)).assertIsFocused()
        press(Key.DirectionUp)
        ui.onNode(hasContentDescription("Station 24, Bulletin 24,", substring = true)).assertIsFocused()
        assertEquals(null, runBlocking { store.cachedSchedule(channels[23].key) })
    }

    @Test fun coldStartScrollsThroughSavedFavoritesWithoutRequestingFreshRowsAgain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("guide-restart", 0)
        fun store() = LiveTvStore(prefs, context.filesDir, "server", "viewer", "profile",
            DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://test.invalid", "viewer", "example"))
        val channels = (1L..30L).map { LiveChannel(it, "Station $it", playlist = playlist.key) }
        val now = clockSeconds()
        runBlocking {
            val first = store()
            first.savePlaylists(emptyList(), listOf(playlist))
            first.dismissGuideHelp()
            first.saveFavorites(GuideEditor.Favorites(channels, 0, emptySet()).apply { horizontal(true) })
            first.recordChannel(channels[12])
            for (channel in channels) {
                val show = GuideProgram(now - 1200, now + 3600, "Show ${channel.id}", "")
                first.cacheSchedule(channel.key, ScheduleEntry(listOf(show), now))
            }
        }
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            if (chain.request().url.queryParameter("action") == "get_simple_data_table") requests.incrementAndGet()
            throw IOException("Offline")
        }.build()
        val reopened = store()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.setContent {
            TvLiveScreen(reopened, navigation, LiveGuideOptions(showPreview = false), onExit = {}) {
                XtreamProvider(it.address, it.username, it.password, http)
            }
        }
        awaitText("Show 13")
        ui.onNode(hasContentDescription("Station 13, Show 13,", substring = true)).assertIsFocused()
        fun stationTop(number: Int) = ui.onNodeWithText("Station $number").fetchSemanticsNode().boundsInRoot.top
        ui.onNodeWithText("Station 10").assertDoesNotExist()
        val top = stationTop(11)
        val third = stationTop(13)
        assertTrue(top < stationTop(12) && stationTop(12) < third)
        press(Key.DirectionDown)
        assertEquals(top, stationTop(12))
        assertEquals(third, stationTop(14))
        repeat(11) { press(Key.DirectionDown) }
        awaitText("Show 25")
        ui.onNode(hasContentDescription("Station 25, Show 25,", substring = true)).assertIsFocused()
        press(Key.DirectionCenter)
        awaitText(context.getString(R.string.live_tv_unavailable))
        press(Key.Back)
        press(Key.Back)
        awaitText("Station 25")
        assertEquals(top, stationTop(23))
        assertEquals(third, stationTop(25))
        assertEquals(0, requests.get())
    }

    @Test fun guideEntrySkipsTheGroupButtonButLeftStillOpensGroupsOnASlowLoad() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("guide-entry", 0), context.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        runBlocking { store.savePlaylists(emptyList(), listOf(LivePlaylist(login))) }
        val pending = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            if (it.request().url.queryParameter("action") == "get_live_streams") pending.countDown()
            release.await(10, TimeUnit.SECONDS)
            throw IOException("Test provider offline")
        }.build()
        val navigation = LiveNavigation(emptyList(), TvAccountState(), false, {}, {}, {})
        ui.mainClock.autoAdvance = false
        try {
            ui.setContent {
                TvLiveScreen(store, navigation, onExit = {}) {
                    XtreamProvider(it.address, it.username, it.password, http)
                }
            }
            ui.waitUntil(5_000) {
                ui.mainClock.advanceTimeByFrame()
                pending.count == 0L
            }
            ui.onNodeWithText("Channel groups").assertDoesNotExist()
            ui.onNodeWithText("Loading…").assertDoesNotExist()
            ui.mainClock.advanceTimeBy(700)
            ui.mainClock.autoAdvance = true
            ui.onNodeWithText("Channel groups").assertDoesNotExist()
            press(Key.DirectionLeft)
            ui.onNodeWithText("Playlists").assertIsDisplayed()
            press(Key.DirectionRight)
            press(Key.DirectionCenter)
            ui.onNodeWithText("Playlists").assertIsDisplayed()
        } finally {
            ui.mainClock.autoAdvance = true
            release.countDown()
        }
    }

    @Test fun returnOpensGroupsAndFavoritesWhileProviderIsBlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // A television qualifier alone doesn't enable Compose's TV focus scrolling.
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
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
            store().toggle(LiveChannel(11, "Favorite channel", playlist = login.lineupKey()))
            store().toggle(LiveChannel(13, "Second favorite", playlist = login.lineupKey()))
            // Expired for refresh, but still covers the grid during a slow cold start.
            val now = clockSeconds()
            store().cacheSchedule(ChannelKey(login.lineupKey(), 11), ScheduleEntry(
                listOf(GuideProgram(now - 1800, now + 3600, "Saved broadcast", "")),
                now - REFRESH_SECONDS - 1,
            ))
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
        val guide = mutableStateOf(LiveGuideOptions(playlistLayout = PlaylistLayout.Stacked, showChannelNumbers = false))
        ui.setContent {
            TvLiveScreen(reopened, navigation, guide.value, onExit = {}) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        try {
            awaitText("Favorite channel")
            assertTrue(pending.await(3, TimeUnit.SECONDS))
            awaitText("Navigation Help")
            ui.onNodeWithText("RW / FF").assertIsDisplayed()
            ui.onNodeWithText("Page up / page down").assertIsDisplayed()
            press(Key.DirectionCenter)
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            awaitText("Saved broadcast")
            ui.waitUntil(5_000) { runBlocking { store().guideHelpDismissed() } }
            ui.onNodeWithText("1").assertDoesNotExist()
            ui.runOnIdle { guide.value = guide.value.copy(showChannelNumbers = true) }
            ui.onNode(hasContentDescription("1 Favorite channel,", substring = true)).assertIsFocused()
            ui.onNodeWithText("2").assertIsDisplayed()
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Reorder Channels").performSemanticsAction(SemanticsActions.OnClick)
            press(Key.DirectionCenter)
            press(Key.DirectionDown)
            ui.onNode(hasContentDescription("2 Favorite channel,", substring = true)).assertIsFocused()
            press(Key.DirectionUp)
            press(Key.DirectionCenter)
            press(Key.Back)
            ui.onNode(hasContentDescription("1 Favorite channel,", substring = true)).assertIsFocused()
            press(Key.DirectionLeft)
            openGroup(hasText("Sports"))
            awaitText("Match channel")
            ui.onNode(hasContentDescription("1 Match channel,", substring = true)).assertIsFocused()
            ui.onNodeWithText("2").assertDoesNotExist()
            ui.runOnIdle { guide.value = guide.value.copy(showChannelNumbers = false) }
            ui.onNodeWithText("1").assertDoesNotExist()
            release.countDown()
            awaitText("Showing the saved lineup. The provider could not refresh it.")
            ui.onNodeWithText("Match channel").assertIsDisplayed()
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            ui.runOnIdle { guide.value = guide.value.copy(reverseGuidePaging = true) }
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Navigation Help").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("OK · Got it")
            ui.onNodeWithText("Page down / page up").assertIsDisplayed()
            press(Key.Back)
            ui.onNodeWithText("Navigation Help").assertDoesNotExist()
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            press(Key.DirectionLeft)
            ui.onAllNodes(hasText("All Channels"))[0].assertIsDisplayed()
            press(Key.DirectionUp)
            ui.onNode(hasText("All Channels") and isFocused()).assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("All Channels").assertDoesNotExist()
            ui.onNodeWithText("Match channel").assertIsDisplayed()
            press(Key.DirectionLeft)
            press(Key.DirectionUp)
            press(Key.DirectionCenter)
            awaitText("News channel")
            ui.onNode(hasText("All Channels") and isFocused()).assertIsSelected()
            press(Key.DirectionRight)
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
            val highlighted = ui.onNodeWithText("Extra 11")
            val top = highlighted.assertIsFocused().fetchSemanticsNode().boundsInRoot.top
            // Returning to the same group must also leave it in the same screen row.
            for (returnKey in listOf(Key.DirectionRight, Key.Back, Key.DirectionRight)) {
                press(Key.DirectionLeft)
                ui.onNodeWithText("Live TV").assertIsFocused()
                press(returnKey)
                assertEquals(top, highlighted.assertIsFocused().fetchSemanticsNode().boundsInRoot.top)
            }
            press(Key.DirectionDown)
            ui.onNodeWithText("Extra 12").assertIsFocused()
            press(Key.DirectionUp)
            highlighted.assertIsFocused()
            press(Key.DirectionRight)
            ui.onNodeWithText("Channel groups").assertDoesNotExist()
            news.assertIsFocused()
            press(Key.DirectionLeft)
            press(Key.DirectionUp)
            press(Key.DirectionCenter)
            press(Key.DirectionRight)
            awaitText("Favorite channel")
            ui.onNodeWithText("News channel").assertDoesNotExist()
            press(Key.DirectionLeft)
            press(Key.DirectionDown)
            press(Key.DirectionDown)
            press(Key.DirectionCenter)
            press(Key.DirectionRight)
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
            // Channel changes follow the tuned Favorites lineup, even after browsing Sports.
            press(Key.DirectionUp)
            ui.onNode(hasText("Second favorite", substring = true)).assertIsDisplayed()
            preview.assertDoesNotExist()
            press(Key.Back)
            press(Key.DirectionDown)
            preview.assertIsDisplayed()
            awaitText(context.getString(R.string.live_tv_unavailable))
            press(Key.Back)
            preview.assertDoesNotExist()
            for (key in listOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionCenter)) {
                press(key)
                preview.assertIsDisplayed()
                press(Key.Back)
                preview.assertDoesNotExist()
                ui.onNodeWithText("Sports").assertDoesNotExist()
            }
            press(Key.Back)
            awaitHeading("test.invalid", "All playlists")
            awaitText("Favorite channel")
            ui.onNode(hasContentDescription("Favorite channel,", substring = true)).assertIsFocused()
            // Explicitly return to Sports for the channel-menu checks.
            press(Key.DirectionLeft)
            openGroup(hasText("Sports"))
            awaitText("Sports")
            awaitText("Match channel")
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            preview.assertIsDisplayed()
            ui.onNode(hasContentDescription("Favorite")).assertDoesNotExist()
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
            ui.waitUntil(5_000) { runBlocking { ChannelKey(login.lineupKey(), channel.id) in reopened.favorites(setOf(login.lineupKey())) } }
            ui.onNode(hasContentDescription("Favorite")).assertIsDisplayed()
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Remove from Favorites").assertIsDisplayed()
            ui.onNodeWithText("Jump to Now").assertDoesNotExist()
            ui.onNodeWithText("Hide Channel").assertIsDisplayed()
            ui.onNodeWithText("Manage Visibility").performSemanticsAction(SemanticsActions.OnClick)
            awaitText(context.getString(R.string.live_tv_channels_controls))
            press(Key.DirectionCenter)
            press(Key.Back)
            ui.onNodeWithText("Save changes to channel visibility?").assertIsDisplayed()
            ui.onNodeWithText("Discard").performSemanticsAction(SemanticsActions.OnClick)
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
            preview.assertIsDisplayed()
            // OK shares an earlier downTime with the still-held arrow. Its own
            // down and up timestamps describe a quick tap, even with a late release.
            val start = SystemClock.uptimeMillis()
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0))
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 900, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0))
            }
            ui.mainClock.advanceTimeBy(900)
            ui.onNodeWithText("Hide Channel").assertDoesNotExist()
            ui.runOnUiThread {
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 960, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER, 0))
                ui.activity.dispatchKeyEvent(KeyEvent(start, start + 980, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN, 0))
            }
            ui.onNodeWithText("Hide Channel").assertDoesNotExist()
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
            hold(Key.DirectionCenter)
            ui.onNodeWithText("Remove from Favorites").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitUntil(5_000) { ui.onAllNodes(hasContentDescription("Favorite")).fetchSemanticsNodes().isEmpty() }
            ui.onNode(hasContentDescription("Match channel,", substring = true)).assertIsFocused()
        } finally {
            release.countDown()
        }
    }

    private fun openGroup(label: SemanticsMatcher) {
        val row = ui.onNode(label and hasClickAction())
        row.performSemanticsAction(SemanticsActions.OnClick)
        row.performSemanticsAction(SemanticsActions.OnClick)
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

    private fun guideHeading(primary: String, secondary: String? = null): SemanticsMatcher {
        val labels = listOfNotNull(primary, secondary?.let { " · $it" }).map { AnnotatedString(it) }
        return SemanticsMatcher.expectValue(SemanticsProperties.Text, labels)
    }

    private fun awaitHeading(primary: String, secondary: String? = null) {
        val heading = guideHeading(primary, secondary)
        ui.waitUntil(10_000) { ui.onAllNodes(heading).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(heading).assertIsDisplayed()
    }

    private fun awaitText(text: String) {
        // Offline playback now exhausts a 15.5-second retry schedule before showing this message.
        val waitingForFailure = text == ui.activity.getString(R.string.live_tv_unavailable)
        ui.waitUntil(10_000) {
            if (waitingForFailure) ui.mainClock.advanceTimeBy(250)
            ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onAllNodes(hasText(text))[0].assertIsDisplayed()
    }
}
