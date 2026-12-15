package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class GuideInactivityTimerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun interactionAndLossOfFocusRestartTheIdlePeriod() {
        val input = mutableIntStateOf(0)
        val focused = mutableStateOf(true)
        val window = object : WindowInfo { override val isWindowFocused get() = focused.value }
        var expansions = 0
        ui.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                GuideInactivityTimer(1_000, input) { expansions++ }.Countdown()
            }
        }
        ui.mainClock.advanceTimeBy(800)
        update { input.intValue++ }
        ui.mainClock.advanceTimeBy(800)
        update {
            assertEquals(0, expansions)
            focused.value = false
        }
        ui.mainClock.advanceTimeBy(2_000)
        update {
            assertEquals(0, expansions)
            focused.value = true
        }
        ui.mainClock.advanceTimeBy(800)
        ui.runOnIdle { assertEquals(0, expansions) }
        ui.mainClock.advanceTimeBy(300)
        ui.runOnIdle { assertEquals(1, expansions) }
    }

    @Test fun offAndRemovalOfThePlayingPreviewPreventExpansion() {
        val input = mutableIntStateOf(0)
        val timeout = mutableLongStateOf(0)
        val playingPreview = mutableStateOf(true)
        val window = object : WindowInfo { override val isWindowFocused = true }
        var expansions = 0
        ui.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                if (playingPreview.value) GuideInactivityTimer(timeout.longValue, input) { expansions++ }.Countdown()
            }
        }
        ui.mainClock.advanceTimeBy(1_500)
        update {
            assertEquals(0, expansions)
            timeout.longValue = 1_000
        }
        ui.mainClock.advanceTimeBy(800)
        update { playingPreview.value = false }
        ui.mainClock.advanceTimeBy(2_000)
        ui.runOnIdle { assertEquals(0, expansions) }
    }

    private fun update(block: () -> Unit) {
        ui.runOnIdle(block)
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
    }
}
