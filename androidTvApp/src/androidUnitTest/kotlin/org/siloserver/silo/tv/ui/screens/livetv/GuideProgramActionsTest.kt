package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.siloserver.silo.common.settings.UiStyle
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogCard
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideProgramActionsTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun themedFutureProgramActionsFit() = checkActions(UiStyle.MidnightCinema)
    @Test fun defaultFutureProgramActionsFit() = checkActions(UiStyle.Default)

    private fun checkActions(style: UiStyle) {
        val remote = object : InputModeManager {
            override val inputMode = InputMode.Keyboard
            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Keyboard
        }
        val labels = listOf(
            R.string.live_tv_guide_watch, R.string.dvr_record_airing,
            R.string.dvr_record_series, R.string.live_tv_guide_close,
        ).map { ui.activity.getString(it) }
        var clicked: String? = null
        ui.setContent {
            CompositionLocalProvider(
                LocalInputModeManager provides remote,
                LocalDensity provides Density(LocalDensity.current.density, 1.3f),
            ) {
                SiloTvTheme(style) {
                    TvDialogCard(
                        title = "Evening news", width = 820.dp, reserveActionSpace = true, useNavigationActions = true,
                        actions = labels.map { label -> TvDialogAction(label, onClick = { clicked = label }) },
                    )
                }
            }
        }

        // Check the full row before any D-pad input could scroll the last action into view.
        val top = ui.onNodeWithText(labels.first()).assertIsFocused().fetchSemanticsNode().boundsInRoot.top
        for (label in labels) {
            val button = ui.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode()
            assertEquals(top, button.boundsInRoot.top, 1f, label)
            assertEquals(button.size.width.toFloat(), button.boundsInRoot.width, 1f, label)
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { check(it(layouts)) }
            assertFalse(layouts.single().hasVisualOverflow, label)
        }
        for (label in labels.dropLast(1)) {
            ui.onNodeWithText(label).assertIsFocused().performKeyInput { pressKey(Key.DirectionRight) }
        }
        ui.onNodeWithText(labels.last()).assertIsFocused().performKeyInput { pressKey(Key.DirectionCenter) }
        ui.runOnIdle { assertEquals(labels.last(), clicked) }
    }
}
