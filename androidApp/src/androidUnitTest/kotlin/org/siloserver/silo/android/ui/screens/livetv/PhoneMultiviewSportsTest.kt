package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.android.ui.screens.player.ProvidePlayerChrome
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w1060dp-h840dp-land-mdpi")
class PhoneMultiviewSportsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun addAndReplaceExplainUnavailableFeedsAndOnlySubmitAnExplicitSelection() {
        val context = ui.activity
        val store = LiveTvStore(context.getSharedPreferences("sports-mv", 0), context.filesDir,
            "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://sports.invalid", "viewer", "example")
        val first = LivePlaylist(login, "Field Sports", verifiedConnections = 1)
        val second = LivePlaylist(login.copy(username = "other"), "Local Sports", verifiedConnections = 2)
        val third = LivePlaylist(login.copy(username = "extra"), "Ice Sports", transport = LiveTransport.Hls)
        val requests = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            error("The picker must not check subscriptions or open video")
        }.build()
        val catalog = PhoneLiveCatalog(store, PlaylistRefreshes(), context.cacheDir, http)
        runBlocking {
            store.savePlaylists(emptyList(), listOf(first, second, third))
            catalog.reload()
        }
        val playing = first.channel(LiveChannel(5, "NFL B 05: 13:00 Colts vs Titans", groupId = "1"))
        val alternative = second.channel(LiveChannel(5, "NFL C 05: 13:00 Colts vs Titans", groupId = "1"))
        val replacement = first.channel(LiveChannel(6, "NFL B 06: 13:00 Giants vs Patriots"))
        val local = second.channel(LiveChannel(8, "Local Sports"))
        val unsupported = third.channel(LiveChannel(9, "NFL B 07: 13:00 Bears vs Packers"))
        catalog.guides.getValue(first.key).apply {
            groups = listOf(LiveGroup("1", "Football coverage"))
            this.catalog = listOf(playing, replacement)
        }
        catalog.guides.getValue(second.key).apply {
            groups = listOf(LiveGroup("1", "Game day"))
            this.catalog = listOf(local, alternative)
        }
        catalog.guides.getValue(third.key).catalog = listOf(unsupported)
        val sources = catalog.multiviewSources(listOf(playing, replacement))
        val visit = PhoneSportsVisit()
        var replacing by mutableStateOf<ChannelKey?>(null)
        var chosen by mutableStateOf<LiveChannel?>(null)
        ui.setContent {
            ProvidePlayerChrome {
                PhoneMultiviewPicker(
                    catalog, sources, first.key, listOf(playing, local), replacing, visit,
                    hideScores = true, delayed = false,
                    onSelect = { error("Unexpected regular channel selection") },
                    onEvent = { chosen = it }, onDismiss = { error("Back should return to the channel picker") },
                )
            }
        }
        fun await(label: String) {
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        fun back() {
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.waitForIdle()
        }
        await("Add channel")
        ui.onNodeWithText("Live events").performClick()
        await("Colts vs Titans")
        ui.onNodeWithText("Colts vs Titans").performClick()
        ui.onNodeWithText("Already playing").assertIsNotEnabled()
        ui.onNodeWithText("Football coverage", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Sort").performClick()
        ui.onNodeWithText("Default").assertIsSelected()
        ui.onNodeWithText("By playlist").performClick()
        val header = context.getString(CommonR.string.sports_playlist_count, first.name, 1)
        ui.onNodeWithText(header).performClick()
        ui.onNodeWithText(playing.name).assertDoesNotExist()
        ui.onNodeWithText("Game day", substring = true).assertIsDisplayed()
        ui.onNodeWithText(alternative.name).assertIsEnabled()
        ui.onNodeWithText(header).performClick()
        ui.onNodeWithText("Already playing").assertIsNotEnabled()
        back()
        ui.onNodeWithText("Bears vs Packers").performClick()
        ui.onNodeWithText("Sort").assertDoesNotExist()
        ui.onNodeWithText("Multiview requires MPEG-TS").assertIsNotEnabled()
        back()
        ui.onNodeWithText("Giants vs Patriots").performClick()
        ui.onNodeWithText("No free connections on this subscription").assertIsNotEnabled()
        back()
        back()
        await("Add channel")
        ui.runOnIdle {
            assertNull(chosen)
            assertEquals(0, requests.get())
            replacing = playing.key
        }
        await("Change channel")
        ui.onNodeWithText("Live events").performClick()
        await("Giants vs Patriots")
        ui.onNodeWithText("Giants vs Patriots").performClick()
        ui.onNodeWithText(replacement.name).assertIsEnabled().performClick()
        ui.waitUntil(10_000) { chosen != null }
        assertEquals(replacement.key, chosen?.key)
        assertEquals(0, requests.get())
    }
}
