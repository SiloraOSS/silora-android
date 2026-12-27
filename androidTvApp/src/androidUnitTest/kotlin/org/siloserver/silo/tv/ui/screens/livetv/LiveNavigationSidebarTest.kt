package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.settings.UiStyle
import org.siloserver.silo.tv.ui.shell.TvAccountState
import org.siloserver.silo.tv.ui.shell.TvLibraryTabType
import org.siloserver.silo.tv.ui.shell.TvRootDestination
import org.siloserver.silo.tv.ui.theme.SiloTvTheme
import kotlin.test.assertEquals

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LiveNavigationSidebarTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val shortcuts = listOf(
        "Search", "Live TV", "Sports Guide", "Recordings", "Home", "Movies", "Series", "For You", "Calendar",
        "Settings", "Profile",
    )

    private fun openSidebar(style: UiStyle, recordings: Boolean = true) {
        val roots = buildList {
            add(TvRootDestination.Home)
            TvLibraryTabType.entries.forEach { add(TvRootDestination.LibraryType(it)) }
            add(TvRootDestination.ForYou)
            add(TvRootDestination.Calendar)
        }
        val navigation = LiveNavigation(roots, TvAccountState(), false, {}, {}, {})
        val expanded = mutableStateOf(false)
        val remote = object : InputModeManager {
            override val inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
        }
        ui.setContent {
            CompositionLocalProvider(LocalInputModeManager provides remote) {
                SiloTvTheme(style) {
                    LiveNavigationSidebar(
                        navigation = navigation,
                        width = { if (expanded.value) LiveNavigationWidth else LiveIconWidth },
                        expanded = expanded.value,
                        onCategories = { expanded.value = false },
                        onFocused = {},
                        onGuide = {},
                        onSearch = {},
                        onSports = {},
                        onRecordings = if (recordings) ({}) else null,
                    )
                }
            }
        }

        ui.onNodeWithContentDescription("Profile").assertHeightIsAtLeast(36.dp)
        ui.runOnIdle { expanded.value = true }
        ui.onNodeWithContentDescription("Live TV").assertIsFocused()
    }

    @Test fun recordingsOffMovesDirectlyBetweenSportsGuideAndHome() {
        openSidebar(UiStyle.Default, recordings = false)
        ui.onNodeWithContentDescription("Recordings").assertDoesNotExist()
        ui.onNodeWithContentDescription("Live TV").performKeyInput { pressKey(Key.DirectionDown) }
        val sports = ui.onNodeWithContentDescription("Sports Guide")
        sports.assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        ui.onNodeWithContentDescription("Home").assertIsFocused().performKeyInput { pressKey(Key.DirectionUp) }
        sports.assertIsFocused()
    }

    @Test fun allShortcutsFitThroughProfileWithRecordingsAndBothVideoLibraries() {
        openSidebar(UiStyle.MidnightCinema)
        // Check all eleven bounds before a key press could scroll one into view.
        for (label in shortcuts) {
            val row = ui.onNodeWithContentDescription(label).assertIsDisplayed().assertHeightIsAtLeast(36.dp)
            val node = row.fetchSemanticsNode()
            assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, label)
        }
        ui.onNodeWithContentDescription("Live TV").performKeyInput { pressKey(Key.DirectionUp) }
        for (label in shortcuts.dropLast(1)) {
            ui.onNodeWithContentDescription(label).assertIsFocused().performKeyInput { pressKey(Key.DirectionDown) }
        }
        val profile = ui.onNodeWithContentDescription("Profile")
        profile.assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        profile.assertIsNotEnabled().assertIsDisplayed().assertHeightIsAtLeast(36.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h420dp-land-television-mdpi")
    fun shorterScreensKeepTheFooterVisibleAsTheDestinationsScroll() {
        openSidebar(UiStyle.Default)
        val profile = ui.onNodeWithContentDescription("Profile")
        val top = profile.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        for (label in shortcuts.drop(1).dropLast(1)) {
            ui.onNodeWithContentDescription(label).assertIsFocused().assertIsDisplayed()
                .performKeyInput { pressKey(Key.DirectionDown) }
        }
        assertEquals(top, profile.assertIsFocused().fetchSemanticsNode().boundsInRoot.top)
    }
}
