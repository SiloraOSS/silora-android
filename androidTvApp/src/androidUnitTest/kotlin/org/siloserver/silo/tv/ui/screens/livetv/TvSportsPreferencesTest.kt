package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import androidx.tv.material3.Text
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.LocalAffiliates
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TvSportsPreferencesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun multiSelectAndOffSeasonRemovalPreserveFocusAndDelayedViewingLocksScores() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val store = LiveTvStore(ui.activity.getSharedPreferences("sports-preferences", 0), ui.activity.filesDir,
            "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://sports.invalid", "viewer", "example")
        val http = OkHttpClient.Builder().addInterceptor { error("No provider request expected") }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, http)
        val source = PlaylistGuide(LivePlaylist(login), provider, store).apply { catalog = emptyList() }
        val sources = mapOf(source.key to source)
        val state = SportsGuideState()
        val first = SportsFavorite("fighter:10", "Henry Gray", "Boxing", true)
        val second = SportsFavorite("fighter:12", "Felix Reed", "Boxing", true)
        val fighters = listOf(first, second)
        val result = "Henry Gray won"
        val card = SportsCard(
            "bout", "Winter Championship", "Boxing", "BOXING", "Finished", "Final", "5 PM",
            live = false, upcoming = false, count = "No matching channels", feeds = emptyList(),
            bouts = listOf("Henry Gray vs Felix Reed"), participants = fighters, favorite = false, score = result,
        )
        var opened by mutableStateOf(false)
        var settings by mutableStateOf(false)
        var choices by mutableStateOf<List<SportsFavorite>?>(null)
        ui.setContent {
            // Bind the profile while showing a synthetic event. Its details do
            // not depend on the sports service returning an empty schedule.
            state.observe(sources)
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.15f)) {
                Box(Modifier.fillMaxSize()) {
                    SportsButton(Modifier, { opened = true }) { ink ->
                        Text("Select event", color = ink.text)
                    }
                    if (!opened) return@Box
                    if (settings) {
                        SportsPreferencesDialog(state, { settings = false }, hasHiddenChannels = true) { choices = state.favorites }
                    } else {
                        SportsChannels(card, false, sources, showLogos = false,
                            hideScores = state.hideScores || state.scoresProtected,
                            onBack = { settings = true }, favorite = { choices = fighters }) {
                            error("A favorite must not tune the player")
                        }
                    }
                    choices?.let { SportsFavoritesDialog(state, it) { choices = null } }
                }
            }
        }
        fun press(label: String, key: Key = Key.DirectionCenter) {
            ui.onNodeWithText(label).assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        fun reachFightCard() {
            // In a new dialog Robolectric may give the first button (Close)
            // focus before the requested tab. Either way use the real D-pad.
            val close = hasContentDescription("Close") and isFocused()
            if (ui.onAllNodes(close).fetchSemanticsNodes().isNotEmpty()) {
                ui.onNode(close).performKeyInput { pressKey(Key.DirectionDown) }
            }
        }
        // Enter the guide with a D-pad key before activating the event.
        ui.waitUntil(5_000) { !state.hideScores }
        ui.onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        press("Select event")
        reachFightCard()
        press("Fight card", Key.DirectionLeft)
        ui.onNodeWithText(result).assertIsDisplayed()
        press("Favorite fighters")
        press(first.name)
        ui.onNodeWithText(first.name).assertIsOn()
        press(first.name, Key.DirectionDown)
        press(second.name)
        assertEquals(fighters, state.favorites)
        press(second.name, Key.Back)
        press("Favorite fighters", Key.Back)
        ui.onNodeWithText("Hide scores").assertIsOff()
        press("Hide scores", Key.DirectionDown)
        ui.onNodeWithText("Show game clock").assertIsOff()
        press("Show game clock")
        ui.onNodeWithText("Show game clock").assertIsOn()
        press("Show game clock", Key.DirectionUp)
        press("Hide scores")
        ui.onNodeWithText("Hide scores").assertIsOn()
        ui.onNodeWithText("Show game clock").assertIsNotEnabled().assertIsOn()
        press("Hide scores")
        ui.onNodeWithText("Hide scores").assertIsOff()
        press("Hide scores", Key.DirectionDown)
        press("Show game clock", Key.DirectionDown)
        press("Manage favorites", Key.DirectionDown)
        ui.onNodeWithText("Include hidden channels").assertIsOff()
        press("Include hidden channels")
        ui.onNodeWithText("Include hidden channels").assertIsOn()
        ui.runOnIdle { state.clearFilters() }
        ui.onNodeWithText("Include hidden channels").assertIsOn()
        press("Include hidden channels", Key.DirectionDown)
        press("Local affiliates")
        ui.onNode(hasText("Collapsed") and isSelected()).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        press("Show at end")
        assertEquals(LocalAffiliates.ShowAtEnd, state.localAffiliates)
        press("Local affiliates", Key.Back)
        ui.onNodeWithText(result).assertIsDisplayed()
        ui.runOnIdle { state.protectScores(true) }
        ui.onNodeWithText(result).assertDoesNotExist()
        reachFightCard()
        press("Fight card", Key.Back)
        ui.onNodeWithText("Hide scores").assertIsNotEnabled().assertIsOn()
        ui.onNodeWithText("Show game clock").assertIsNotEnabled().assertIsOn()
        press("Manage favorites")
        press(first.name)
        ui.onNodeWithText(first.name).assertIsOff()
        assertEquals(listOf(second), state.favorites)
        assertFalse(state.hideScores)
    }
}
