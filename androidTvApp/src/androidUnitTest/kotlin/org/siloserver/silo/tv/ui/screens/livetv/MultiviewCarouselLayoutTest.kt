package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.graphics.Rect
import android.provider.Settings
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.view.allViews
import androidx.media3.ui.PlayerView
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.InsetCorner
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

    // The label alone cannot tell us whether a native surface has moved
    // or whether the decoder has a real, attached view for its first frame.
    private fun View.windowBounds(): Rect {
        val location = IntArray(2)
        getLocationInWindow(location)
        return Rect(location[0], location[1], location[0] + width, location[1] + height)
    }

    private fun playerBounds() = ui.runOnIdle {
        ui.activity.window.decorView.allViews.filterIsInstance<PlayerView>().associateWith { view ->
            val bounds = view.windowBounds()
            assertTrue(view.isAttachedToWindow && !bounds.isEmpty, "Expected an attached player at $bounds")
            bounds
        }
    }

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

    @Test fun expandedCarouselCenterKeepsItsSurfaceAcrossBothImmediateAndTimedOutReturns() {
        checkFullScreenReturn(pictures(4, 1).reversed(), inset = null)
    }

    @Test fun expandedSwappedInsetKeepsItsSurfaceAcrossBothImmediateAndTimedOutReturns() {
        checkFullScreenReturn(pictures(2, 0).reversed(), inset = InsetCorner.BottomLeft)
    }

    private fun checkFullScreenReturn(original: List<MultiviewPicture>, inset: InsetCorner?) {
        val lineup = mutableStateOf(original)
        val expanded = mutableStateOf(false)
        ui.setContent {
            MultiviewLayout(lineup.value, inset = inset?.takeIf { lineup.value.size == 2 },
                carousel = inset == null, hideScores = false, idle = false, expanded = expanded.value)
        }
        val before = playerBounds()
        assertEquals(original.size, before.size)
        val selected = original.single { it.selected }
        val watched = if (inset == null) before.maxBy { it.value.width() }.key
            else before.minBy { it.value.width() }.key
        val surface = ui.runOnIdle { checkNotNull(watched.videoSurfaceView) }
        val screen = ui.runOnIdle { checkNotNull(ui.activity.findViewById<View>(android.R.id.content)).windowBounds() }
        val labels = original.map { label(it.channel.name) }

        fun checkExpanded(expected: Set<PlayerView>) {
            val zoom = playerBounds()
            assertEquals(expected, zoom.keys)
            assertEquals(screen, zoom.getValue(watched))
            zoom.filterKeys { it !== watched }.values.forEach { assertTrue(it.right <= screen.left) }
            original.forEach { ui.onNodeWithText(it.channel.name).assertDoesNotExist() }
            arrow("Down").assertDoesNotExist()
            ui.runOnIdle {
                assertSame(surface, watched.videoSurfaceView)
                assertTrue(surface.isAttachedToWindow)
            }
        }

        ui.runOnIdle { expanded.value = true }
        checkExpanded(before.keys)
        ui.runOnIdle { expanded.value = false }
        assertEquals(before, playerBounds())
        assertEquals(labels, original.map { label(it.channel.name) })

        // At timeout the selected player becomes the sole primary. Back restores
        // every physical position before the returning channels have a frame.
        ui.runOnIdle { expanded.value = true }
        checkExpanded(before.keys)
        ui.runOnIdle { lineup.value = listOf(selected) }
        checkExpanded(setOf(watched))
        ui.runOnIdle {
            lineup.value = original.map { if (it.selected) it else it.copy(loading = true) }
            expanded.value = false
        }
        val loading = playerBounds()
        assertEquals(before.getValue(watched), loading.getValue(watched))
        assertEquals(before.values.toSet(), loading.values.toSet())
        ui.onAllNodesWithText("Tuning…").assertCountEquals(original.size - 1)
        ui.runOnIdle { lineup.value = original }
        assertEquals(loading, playerBounds())
        assertEquals(labels, original.map { label(it.channel.name) })
        ui.runOnIdle { assertSame(surface, watched.videoSurfaceView) }
    }

    @Test fun movingTheInsetKeepsBothViewsAndClearsTheMainLabelAtEveryPhysicalCornerInRtl() {
        val inset = mutableStateOf(InsetCorner.TopRight)
        ui.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MultiviewLayout(pictures(2, 0), inset = inset.value, carousel = false, hideScores = true, idle = false)
            }
        }
        val initial = playerBounds()
        assertEquals(2, initial.size)
        val large = initial.keys.maxBy { initial.getValue(it).width() }
        val small = initial.keys.single { it !== large }
        val screen = initial.getValue(large)
        val original = initial.getValue(small)
        for (corner in InsetCorner.entries) {
            ui.runOnIdle { inset.value = corner }
            val bounds = playerBounds()
            assertEquals(initial.keys, bounds.keys)
            assertEquals(screen, bounds.getValue(large))
            val box = bounds.getValue(small)
            assertEquals(original.width(), box.width())
            assertEquals(original.height(), box.height())
            assertTrue(screen.contains(box), "Expected $corner inside $screen, got $box")
            val left = corner == InsetCorner.TopLeft || corner == InsetCorner.BottomLeft
            val top = corner == InsetCorner.TopLeft || corner == InsetCorner.TopRight
            assertTrue(if (left) box.right < screen.centerX() else box.left > screen.centerX(), "$corner at $box")
            assertTrue(if (top) box.bottom < screen.centerY() else box.top > screen.centerY(), "$corner at $box")
            val mainLabel = label("One")
            assertTrue(if (top) mainLabel.top > box.bottom - screen.top else mainLabel.bottom < box.top - screen.top,
                "Main channel label $mainLabel must stay clear of $corner at $box")
        }
    }

    @Test fun rotatingAndReturningToStandardKeepTheViewsAndProtectTheSpokenName() {
        val count = mutableIntStateOf(3)
        val center = mutableIntStateOf(0)
        val carousel = mutableStateOf(false)
        ui.setContent {
            MultiviewLayout(pictures(count.intValue, center.intValue), inset = null,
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
                MultiviewLayout(pictures(4, center.intValue), inset = null, carousel = true,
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
                MultiviewLayout(pictures(3, center.intValue), inset = null, carousel = true,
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
            MultiviewLayout(lineup.value, inset = null, carousel = true, hideScores = true, idle = false)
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

    @Test fun aSlowThirdPictureStaysAtBottomRightUntilSelected() = checkDelayedAddition(3)

    @Test fun aSlowFourthPictureStartsAtBottomCenterUntilItsFirstFrame() = checkDelayedAddition(4)

    private fun checkDelayedAddition(count: Int) {
        val original = pictures(count - 1, center = 1)
        val lineup = mutableStateOf(original)
        ui.setContent {
            MultiviewLayout(lineup.value, inset = null, carousel = lineup.value.size >= 3,
                hideScores = false, idle = false)
        }
        val before = playerBounds()
        val screen = ui.runOnIdle { checkNotNull(ui.activity.findViewById<View>(android.R.id.content)).windowBounds() }
        val next = pictures(count, center = count - 1)
        ui.runOnIdle { lineup.value = original + next.last().copy(selected = false, loading = true) }
        val loading = playerBounds()
        assertEquals(count, loading.size)
        assertTrue(loading.keys.containsAll(before.keys), "An original view was replaced, $before became $loading")
        val added = loading.keys.single { it !in before }
        val center = loading.getValue(before.keys.elementAt(1))
        val lower = loading.getValue(added)
        assertTrue(center.width() > screen.width() / 2, "Expected Two in the large cell, got $loading")
        assertTrue(screen.contains(lower) && lower.top >= center.bottom &&
            lower.width() > screen.width() / 4 && lower.height() > screen.height() / 4,
            "Expected a full lower cell in $screen, got $loading")
        if (count == 3) assertTrue(lower.left >= center.centerX(), "Expected $lower to the right of $center")
        else assertEquals(center.centerX(), lower.centerX(), "Expected $lower below $center")

        ui.mainClock.autoAdvance = false
        try {
            ui.mainClock.advanceTimeBy(500)
            assertEquals(loading, playerBounds(), "A slow channel moved before its first frame")
            ui.onNodeWithContentDescription("Two, center picture, 2 of $count, sound on").assertExists()
            if (count == 3) {
                sampleTwo(6) { lineup.value = pictures(count, center = 1) }
                assertEquals(loading, playerBounds(), "A third picture moved the selected channel on its first frame")
            }
            val glide = sampleTwo(6) { lineup.value = next }
            val moving = playerBounds().getValue(added)
            assertTrue(moving.top > center.top && moving.top < lower.top, "Expected $lower moving up, got $moving")
            ui.mainClock.advanceTimeBy(204)
            val ready = playerBounds()
            assertEquals(loading.keys, ready.keys, "First frame replaced a player view")
            assertEquals(center, ready.getValue(added), "Expected the new picture in the large cell after $glide")
            val name = next.last().channel.name
            ui.onNodeWithContentDescription("$name, center picture, $count of $count, sound on").assertExists()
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
