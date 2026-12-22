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

    private val input = mutableIntStateOf(0)
    private val playing = mutableStateOf(true)
    private val focused = mutableStateOf(true)
    private val timeout = mutableLongStateOf(1_000)
    private val previewEnabled = mutableStateOf(true)
    private var expansions = 0

    @Test fun interactionAndLossOfFocusRestartTheIdlePeriod() {
        startPreview()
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

    @Test fun offAndRemovalOfThePreviewPreventExpansion() {
        timeout.longValue = 0
        startPreview()
        ui.mainClock.advanceTimeBy(1_500)
        update {
            assertEquals(0, expansions)
            timeout.longValue = 1_000
        }
        ui.mainClock.advanceTimeBy(800)
        update { previewEnabled.value = false }
        ui.mainClock.advanceTimeBy(2_000)
        ui.runOnIdle { assertEquals(0, expansions) }
    }

    @Test fun bufferingDoesNotMoveTheDeadline() {
        startPreview()
        ui.mainClock.advanceTimeBy(400)
        update { playing.value = false }
        ui.mainClock.advanceTimeBy(400)
        update { playing.value = true }
        ui.runOnIdle { assertEquals(0, expansions) }
        ui.mainClock.advanceTimeBy(300)
        ui.runOnIdle { assertEquals(1, expansions) }
    }

    @Test fun reconnectPastTheDeadlineExpandsOnlyWhenPlaybackResumes() {
        startPreview()
        ui.mainClock.advanceTimeBy(800)
        update { playing.value = false }
        ui.mainClock.advanceTimeBy(2_000)
        update {
            assertEquals(0, expansions)
            playing.value = true
        }
        ui.runOnIdle { assertEquals(1, expansions) }
    }

    @Test fun inputWhileWaitingForRecoveryStartsANewIdlePeriod() {
        startPreview()
        update { playing.value = false }
        ui.mainClock.advanceTimeBy(1_100)
        update {
            input.intValue++
            playing.value = true
        }
        ui.mainClock.advanceTimeBy(800)
        ui.runOnIdle { assertEquals(0, expansions) }
        ui.mainClock.advanceTimeBy(300)
        ui.runOnIdle { assertEquals(1, expansions) }
    }

    private fun startPreview() {
        val window = object : WindowInfo { override val isWindowFocused get() = focused.value }
        ui.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                if (previewEnabled.value) {
                    GuideInactivityTimer(timeout.longValue, input) { expansions++ }.Countdown(playing.value)
                }
            }
        }
    }

    private fun update(block: () -> Unit) {
        ui.runOnIdle(block)
        ui.mainClock.advanceTimeByFrame()
        ui.waitForIdle()
    }
}
