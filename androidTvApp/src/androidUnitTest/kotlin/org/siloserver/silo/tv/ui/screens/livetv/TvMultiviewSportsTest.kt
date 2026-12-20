package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.core.view.allViews
import androidx.media3.ui.PlayerView
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.MultiviewAccount
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsChannelSort
import org.siloserver.silo.common.livetv.SportsChoice
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.hideSportsScores

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TvMultiviewSportsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun previewSurvivesOpeningSportsAndChangingDelayedProtection() {
        val primary = LiveChannel(1, "East", playlist = "local")
        val sources = MultiviewSources(emptyMap(), { _, _ -> }, emptyList(), emptyMap(), emptyList())
        val opened = mutableStateOf(false)
        val delayed = mutableStateOf(false)
        fun picture() = ui.activity.window.decorView.allViews.filterIsInstance<PlayerView>().single()
        ui.setContent {
            val protect = sources.hideSportsScores(active = opened.value, delayed = delayed.value)
            LivePictures(null, if (protect) primary.copy(name = "Channel") else primary, null, sources)
        }
        val original = ui.runOnIdle { picture() }
        for ((active, behind) in listOf(true to false, true to true, true to false, false to false)) {
            ui.runOnIdle {
                opened.value = active
                delayed.value = behind
            }
            ui.runOnIdle { assertSame(original, picture()) }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Test fun primaryViewSurvivesAddingAndRejectingASecondPicture() {
        val scope = MainScope()
        val counts = CompletableDeferred<XtreamConnections>()
        val primary = LiveChannel(1, "East", playlist = "local")
        val other = LiveChannel(2, "West", playlist = "local")
        val controls = MultiviewControls(LiveMultiview())
        val sources = MultiviewSources(emptyMap(), { _, _ -> }, emptyList(), emptyMap(), emptyList())
        fun pictures() = ui.activity.window.decorView.allViews.filterIsInstance<PlayerView>().toList()
        try {
            controls.session.begin(primary.key, scope, { true }, {
                MultiviewAccount("local", null, null) { counts.await() }
            }) { _, _ -> error("Full account must not open a stream") }
            ui.setContent { LivePictures(null, primary, controls, sources) }
            val original = ui.runOnIdle { pictures().single() }
            ui.runOnIdle { controls.session.add(other) }
            ui.runOnIdle {
                val both = pictures()
                assertEquals(2, both.size)
                assertSame(original, both.first())
                counts.complete(XtreamConnections(limit = 2, active = 2))
            }
            ui.runOnIdle {
                assertEquals(MultiviewProblem.Full, controls.session.problem)
                assertSame(original, pictures().single())
            }
        } finally {
            ui.runOnIdle { controls.session.close() }
            scope.cancel()
        }
    }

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
            participants = emptyList(), favorite = false, score = "East 3–2 West", groupedAffiliates = 1)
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
        ui.onNodeWithText("Sort").assertDoesNotExist()
        ui.onNodeWithText("Already playing", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Multiview requires MPEG-TS", substring = true).assertIsDisplayed()
        ui.onNodeWithText("One").assertIsNotEnabled()
        ui.onNodeWithText("Two").assertIsNotEnabled()
        press("One")
        press("One", Key.DirectionDown)
        press("Two")
        press("Two", Key.DirectionDown)
        ui.onNodeWithText("Three").assertDoesNotExist()
        press("Local affiliates (1)")
        press("Local affiliates (1)")
        ui.onNodeWithText("Three").assertDoesNotExist()
        press("Local affiliates (1)")
        press("Local affiliates (1)", Key.DirectionDown)
        assertNull(chosen)
        press("Three")
        assertEquals(feeds.last(), chosen)
    }

    @Test fun sortingAndCollapsingNeverTuneOrUndimAnUnavailableFeed() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val first = SportsChoice(LiveChannel(1, "NFL 08", playlist = "a"), "NFL 08", "Alpha",
            "Event channel", null, groupName = "Football")
        val second = SportsChoice(LiveChannel(1, "FOX East", playlist = "b"), "FOX East", "Bravo",
            "Guide listing", null, groupName = "National")
        val card = SportsCard("one", "East vs West", "NFL", "NFL", "Live now", "Live", "1 PM",
            live = true, upcoming = false, count = "2 channels", feeds = listOf(first, second), bouts = emptyList(),
            participants = emptyList(), favorite = false, score = null, playlistOrder = listOf("b", "a"))
        val sort = mutableStateOf(SportsChannelSort.Default)
        var chosen: SportsChoice? = null
        ui.setContent {
            SportsChannels(card, checking = false, sources = emptyMap(), showLogos = false, hideScores = true,
                onBack = {}, favorite = {}, unavailable = {
                    if (it.key == second.channel.key) MultiviewProblem.Duplicate.sportsHint() else null
                }, sort = sort.value, onSort = { sort.value = it }) { chosen = it }
        }
        ui.onNodeWithText("Football", substring = true).assertIsDisplayed()
        press("NFL 08", Key.DirectionUp)
        press("Sort")
        ui.onNodeWithText("Default").assertIsSelected()
        press("Default", Key.DirectionDown)
        press("By playlist")
        press("Bravo (1)")
        ui.onNodeWithText("FOX East").assertDoesNotExist()
        press("Bravo (1)")
        press("Bravo (1)", Key.DirectionDown)
        ui.onNodeWithText("Already playing", substring = true).assertIsDisplayed()
        ui.onNodeWithText("National", substring = true).assertIsDisplayed()
        press("FOX East")
        press("FOX East", Key.DirectionDown)
        press("Alpha (1)", Key.DirectionDown)
        assertNull(chosen)
        press("NFL 08")
        assertEquals(first, chosen)
    }

    @Test fun completingTheScanKeepsTheFocusedFeedWhenEarlierChannelsAreInserted() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val feeds = (1L..20L).map { id ->
            val name = "Feed $id"
            SportsChoice(LiveChannel(id, name, playlist = "local"), name, "Local", "Listed", null)
        }
        val listed = mutableStateOf(listOf(feeds.first(), feeds.last()))
        var chosen: SportsChoice? = null
        ui.setContent {
            val card = SportsCard("one", "East vs West", "NFL", "NFL", "Live now", "Live", "1 PM",
                live = true, upcoming = false, count = "Channels", feeds = listed.value, bouts = emptyList(),
                participants = emptyList(), favorite = false, score = null)
            SportsChannels(card, checking = false, sources = emptyMap(), showLogos = false, hideScores = true,
                onBack = {}, favorite = {}) { chosen = it }
        }
        press("Feed 1", Key.DirectionDown)
        ui.onNodeWithText("Feed 20").assertIsFocused()
        ui.runOnIdle { listed.value = feeds }
        ui.waitForIdle()
        ui.onNodeWithText("Feed 20").assertIsDisplayed()
        assertNull(chosen)
        press("Feed 20")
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
