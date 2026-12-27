package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.SportsFilter
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w840dp-h720dp-land-mdpi")
class PhoneSportsGuideTest {
    @get:Rule val ui = createComposeRule()

    @Test fun channelSheetBecomesInlineWithoutTuningAndBackKeepsTheGameAndSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LiveTvStore(context.getSharedPreferences("sports-guide", 0), context.filesDir,
            "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://sports.invalid", "viewer", "example")
        val playlist = LivePlaylist(login, "Field Sports")
        runBlocking { store.savePlaylists(emptyList(), listOf(playlist)) }
        val http = OkHttpClient.Builder().addInterceptor { error("Sports browsing must not probe streams") }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, http)
        val source = PlaylistGuide(playlist, provider, store)
        val first = "Colts vs Titans"
        val second = "Giants vs Patriots"
        val feed = "NFL B 06: 13:00 $second"
        val channels = listOf(LiveChannel(5, "NFL B 05: 13:00 $first"), LiveChannel(6, feed))
        val reads = AtomicInteger()
        source.catalog = object : List<LiveChannel> by channels {
            override fun iterator(): Iterator<LiveChannel> {
                reads.incrementAndGet()
                return channels.iterator()
            }
        }
        val guides = mapOf(source.key to source)
        var browse by mutableStateOf(PhoneBrowse(GuideBrowseState()))
        browse.openSports()
        val visit = assertNotNull(browse.sports)
        var wide by mutableStateOf(false)
        ui.setContent {
            Box(Modifier.width(if (wide) 840.dp else 390.dp).fillMaxHeight()) {
                if (browse.selection == null) browse.sports?.let {
                    PhoneSportsGuide(it, guides, onBack = browse::back) { channel -> browse.watch(channel) }
                }
            }
        }
        fun await(label: String) {
            ui.waitUntil(10_000) { ui.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(label).assertIsDisplayed()
        }
        await(first)
        ui.onNodeWithContentDescription(context.getString(CommonR.string.sports_search)).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Giants")
        ui.onNodeWithText(first).assertDoesNotExist()
        // A wide layout highlights the first visible row before any tap.
        // Show its actual feeds without opening a sheet, selecting or tuning.
        ui.runOnIdle { wide = true }
        await(feed)
        ui.runOnIdle {
            assertNull(browse.selection)
            assertNull(visit.guide.anchor)
            wide = false
        }
        ui.onNodeWithText(feed).assertDoesNotExist()
        ui.onNodeWithText(second).performClick()
        await(feed)
        ui.runOnIdle { wide = true }
        await(feed)
        val event = ui.runOnIdle {
            assertNull(browse.selection)
            assertNotNull(visit.guide.anchor)
        }
        ui.onNodeWithText(feed).performClick()
        ui.waitUntil(10_000) { browse.selection != null }
        ui.runOnIdle {
            val choice = assertNotNull(browse.selection)
            assertEquals(6L, choice.channel.id)
            assertEquals(source.key, choice.channel.playlist)
            assertNull(choice.recording)
            wide = false
            browse.back()
        }
        await(second)
        ui.onNodeWithText(first).assertDoesNotExist()
        ui.runOnIdle { wide = true }
        await(feed)
        ui.runOnIdle { wide = false }
        await(second)
        ui.runOnIdle {
            assertSame(visit, browse.sports)
            assertEquals(event, visit.guide.anchor)
            assertEquals("Giants", visit.guide.query)
        }
        val back = context.getString(CommonR.string.common_navigateBack)
        ui.onNodeWithContentDescription(back).performClick()
        await(first)
        ui.runOnIdle {
            visit.guide.choose(SportsFilter.SPORT, CommonR.string.sports_football.toString())
            visit.guide.choose(SportsFilter.LEAGUE, "NFL")
            visit.guide.choose(SportsFilter.PLAYLIST, source.key)
        }
        ui.onNodeWithContentDescription(back).performClick()
        ui.runOnIdle { assertNull(browse.sports) }
        val beforeReopen = reads.get()
        assertTrue(beforeReopen > 0)
        ui.runOnIdle { browse.openSports() }
        await(first)
        // Pass the 100 ms reader restoration delay. Seeing the old cards
        // alone would not rule out a second full scan in the background.
        ui.mainClock.advanceTimeBy(300)
        ui.runOnIdle { assertSame(visit, browse.sports) }
        assertEquals(beforeReopen, reads.get())
        ui.onNodeWithText("Football").assertIsDisplayed()
        ui.onNodeWithText("All leagues").assertDoesNotExist()
        ui.onNodeWithText("All playlists").assertDoesNotExist()
        ui.onNodeWithText("Refreshing...").assertDoesNotExist()
        ui.onNodeWithContentDescription("Sports Guide options").performClick()
        ui.onNodeWithText("Refresh").performClick()
        ui.onNodeWithText("Refreshing...").assertIsDisplayed()
        ui.onNodeWithText(first).assertIsDisplayed()
        ui.waitUntil(5_000) {
            ui.waitForIdle()
            reads.get() > beforeReopen
        }
        await(first)
        ui.mainClock.advanceTimeBy(1_100)
        await("Sports Guide")
        ui.onNodeWithText("Refreshing...").assertDoesNotExist()
        ui.runOnIdle { browse = PhoneBrowse(GuideBrowseState()).apply { openSports() } }
        await(first)
        ui.onNodeWithText("All sports").assertIsDisplayed()
        ui.onNodeWithText("All leagues").assertExists()
        ui.onNodeWithText("All playlists").assertExists()

        ui.onNodeWithContentDescription("Sports Guide options").performClick()
        val clock = ui.onNodeWithText("Show game clock")
        clock.assertIsDisplayed().assertIsOff().performClick()
        clock.assertIsOn()
        ui.onNodeWithText("Hide scores").performClick()
        clock.assertIsNotEnabled().assertIsOn()
        ui.onNodeWithText("Hide scores").performClick()
        clock.performClick().assertIsOff()
    }
}
