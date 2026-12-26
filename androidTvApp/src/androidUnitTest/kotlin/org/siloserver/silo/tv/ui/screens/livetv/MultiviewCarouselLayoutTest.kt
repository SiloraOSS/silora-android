package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.allViews
import androidx.media3.ui.PlayerView
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveChannel

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class MultiviewCarouselLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val channels = listOf("One", "Two", "East 3–2 West", "Four").mapIndexed { index, name ->
        LiveChannel(index + 1L, name, playlist = "local")
    }

    private fun pictures(count: Int, center: Int) = channels.take(count).mapIndexed { i, channel ->
        MultiviewPicture(null, channel, selected = i == center, loading = false, source = null)
    }

    private fun views() = ui.runOnIdle { ui.activity.window.decorView.allViews.filterIsInstance<PlayerView>().toList() }
    private fun label(name: String) = ui.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
    private fun arrow(key: String) = ui.onNodeWithContentDescription("Press $key to watch and listen")

    // With auto-advance off, post the state change before stepping the first
    // frame, and allow Android to measure the native views between frames.
    private fun sampleTwo(frames: Int, change: () -> Unit): List<Float> {
        ui.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        return List(frames) {
            ui.mainClock.advanceTimeByFrame()
            label("Two").top
        }
    }

    @Test fun rotatingAndReturningToStandardKeepTheViewsAndProtectTheSpokenName() {
        val count = mutableIntStateOf(3)
        val center = mutableIntStateOf(0)
        val carousel = mutableStateOf(false)
        ui.setContent {
            MultiviewLayout(pictures(count.intValue, center.intValue), pip = false,
                carousel = carousel.value, hideScores = true, idle = false)
        }
        val three = views()
        assertEquals(3, three.size)
        ui.runOnIdle { carousel.value = true }
        assertEquals(three, views())
        assertTrue(label("One").top < label("Two").top)
        assertTrue(label("Live channel").left < label("Two").left)
        arrow("Left").assertIsDisplayed()
        arrow("Right").assertIsDisplayed()
        arrow("Down").assertDoesNotExist()

        ui.runOnIdle { count.intValue = 4 }
        val four = views()
        assertEquals(4, four.size)
        assertEquals(three, four.take(3))
        assertTrue(label("Four").left < label("Live channel").left)
        assertTrue(label("Live channel").left < label("Two").left)
        arrow("Down").assertIsDisplayed()
        ui.runOnIdle { center.intValue = 2 }
        assertTrue(label("Live channel").top < label("One").top)
        assertTrue(label("Two").left < label("One").left)
        assertTrue(label("One").left < label("Four").left)
        ui.onNodeWithContentDescription("Live channel, center picture, 3 of 4, sound on").assertExists()
        ui.onNodeWithText(channels[2].name).assertDoesNotExist()
        assertEquals(four, views())
        ui.runOnIdle { carousel.value = false }
        assertEquals(four, views())
        arrow("Down").assertDoesNotExist()
        assertTrue(label("One").top < label("Live channel").top)
    }

    @Test fun reversingAnInFlightMoveReturnsTheSameViewsToTheirPhysicalPositionsInRtl() {
        val center = mutableIntStateOf(0)
        ui.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MultiviewLayout(pictures(4, center.intValue), pip = false, carousel = true,
                    hideScores = true, idle = false)
            }
        }
        val initial = views()
        val start = label("Two")
        val top = label("One").top
        assertTrue(label("Four").left < start.left)
        ui.mainClock.autoAdvance = false
        try {
            val moving = sampleTwo(6) { center.intValue = 1 }
            assertTrue(moving.last() > top && moving.last() < start.top,
                "Expected an in-flight move from ${start.top} to $top after 96 ms, sampled $moving")
            val reversing = sampleTwo(16) { center.intValue = 0 }
            assertEquals(start, label("Two"), "After reversing at $moving, sampled $reversing")
            assertEquals(initial, views())
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun reducedMotionPlacesTheNewCenterOnTheFirstFrame() {
        val resolver = ui.activity.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = Settings.Global.getString(resolver, key)
        try {
            Settings.Global.putFloat(resolver, key, 0f)
            val center = mutableIntStateOf(0)
            ui.setContent {
                MultiviewLayout(pictures(3, center.intValue), pip = false, carousel = true,
                    hideScores = true, idle = false)
            }
            val top = label("One").top
            val bottom = label("Two").top
            assertTrue(top < bottom)
            ui.mainClock.autoAdvance = false
            val instant = sampleTwo(4) { center.intValue = 1 }
            assertTrue(instant.all { it == top },
                "Expected an instant move from $bottom to $top with reduced motion, sampled $instant")
            assertEquals(bottom, label("One").top, "The former center should move to the lower row")
        } finally {
            ui.mainClock.autoAdvance = true
            Settings.Global.putString(resolver, key, previous)
        }
    }

    @Test fun losingTheFirstLowerPictureKeepsTheCenterSteadyAtItsNewIndex() {
        val four = pictures(4, 1)
        val lineup = mutableStateOf(four)
        ui.setContent {
            MultiviewLayout(lineup.value, pip = false, carousel = true, hideScores = true, idle = false)
        }
        val initial = views()
        val top = label("Two").top
        ui.mainClock.autoAdvance = false
        try {
            val fewer = sampleTwo(6) { lineup.value = four.drop(1) }
            assertTrue(fewer.all { it == top }, "Center moved from $top during removal, sampled $fewer")
            assertEquals(initial.drop(1), views())
            val restored = sampleTwo(6) { lineup.value = four }
            assertTrue(restored.all { it == top }, "Center moved from $top during reflow, sampled $restored")
            assertTrue(views().containsAll(initial.drop(1)))
        } finally {
            ui.mainClock.autoAdvance = true
        }
    }

    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    @Test fun carouselSitsAboveSwapAndOffersStandardInItsPlace() {
        val carousel = mutableStateOf(false)
        ui.setContent {
            MultiviewActions(channels.first(), onExpand = {}, onChange = {}, onRemove = {}, onDismiss = {},
                onAdd = {}, carousel = carousel.value, onToggleCarousel = { carousel.value = true }, onSwap = {})
        }
        fun press(label: String, key: Key) {
            ui.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(key) }
        }
        press("Full screen", Key.DirectionDown)
        press("Change channel", Key.DirectionDown)
        press("Remove channel", Key.DirectionDown)
        press("Add channel", Key.DirectionDown)
        press("Carousel mode", Key.DirectionDown)
        press("Swap positions", Key.DirectionUp)
        press("Carousel mode", Key.DirectionCenter)
        ui.onNodeWithText("Standard layout").assertIsDisplayed()
        ui.onNodeWithText("Carousel mode").assertDoesNotExist()
        ui.onNodeWithText("Swap positions").assertDoesNotExist()
    }
}
