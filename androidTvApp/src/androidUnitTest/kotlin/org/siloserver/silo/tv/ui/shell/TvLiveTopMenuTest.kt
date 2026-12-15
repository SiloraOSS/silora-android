package org.siloserver.silo.tv.ui.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.settings.UiStyle
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TvLiveTopMenuTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test fun liveTvOpensOnOkBetweenHomeAndMoviesOnlyWhenAvailable() {
        val enabled = mutableStateOf(false)
        var visits = 0
        val roots = buildList {
            add(TvRootDestination.Home)
            TvLibraryTabType.entries.forEach { add(TvRootDestination.LibraryType(it)) }
            add(TvRootDestination.ForYou)
            add(TvRootDestination.Calendar)
        }
        ui.setContent {
            // Use a bundled profile icon so the test needs no signed-in server.
            CompositionLocalProvider(LocalUiStyle provides UiStyle.Pokemon) {
                TvTopMenuBar(
                    selectedRoot = TvRootDestination.Home,
                    destinations = roots,
                    accountState = TvAccountState(),
                    onSelectRoot = {},
                    onSearchClick = {},
                    onLiveTvClick = if (enabled.value) ({ visits++ }) else null,
                    onProfileClick = {},
                    onProfileDwell = {},
                    onProfileBlur = {},
                    onEnterProfileMenu = {},
                    onMoveDown = {},
                    isMenuFocused = true,
                    onMenuFocusChange = { _, _ -> },
                    isFocusSuppressed = false,
                    focusRequest = 1,
                )
            }
        }
        fun press(key: Key) {
            ui.onRoot().performKeyInput { pressKey(key) }
            ui.waitForIdle()
        }
        ui.onNodeWithText("Home").assertIsFocused()
        ui.onNodeWithText("Live TV").assertDoesNotExist()
        press(Key.DirectionRight)
        ui.onNodeWithText("Movies").assertIsFocused()
        press(Key.DirectionLeft)
        ui.runOnIdle { enabled.value = true }
        ui.onNodeWithText("Home").assertIsFocused()
        press(Key.DirectionRight)
        ui.onNodeWithText("Live TV").assertIsFocused()
        ui.mainClock.advanceTimeBy(1000)
        assertEquals(0, visits)
        press(Key.DirectionCenter)
        assertEquals(1, visits)
        press(Key.DirectionRight)
        ui.onNodeWithText("Movies").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Live TV").assertIsFocused()
        press(Key.DirectionLeft)
        ui.onNodeWithText("Home").assertIsFocused()
        ui.onNodeWithText("Calendar").assertIsDisplayed()
        ui.onNodeWithContentDescription("Profile").assertIsDisplayed()
    }
}
