package org.siloserver.silo.tv.ui.screens.settings

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import org.siloserver.silo.tv.startup.TvAutoLaunch
import org.siloserver.silo.tv.startup.TvLaunchTrigger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class TvAutoLaunchRowTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val option = TvLaunchTrigger.Boot
    private val access = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
        override val activityResultRegistry get() = this
        var grant = false
        var attempts = 0
        var missing = false

        override fun <I, O> onLaunch(
            requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
        ) {
            assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, (input as Intent).action)
            attempts++
            if (missing) throw ActivityNotFoundException()
            ShadowSettings.setCanDrawOverlays(grant)
            // Some launchers return CANCELED even when the grant changed.
            dispatchResult(requestCode, if (grant) Activity.RESULT_CANCELED else Activity.RESULT_OK, null)
        }
    }

    @Test fun wakeServiceFailureShowsRetryWithoutOpeningAndroidSettingsAgain() {
        ShadowSettings.setCanDrawOverlays(true)
        val automation = TvAutoLaunch(ui.activity)
        val wake = TvLaunchTrigger.Wake
        var caption: String? = null
        ui.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides access,
                LocalTvSettingsCaptionReporter provides { caption = it },
            ) {
                TvAutoLaunchRow(wake, automation)
            }
        }
        fun click() = ui.onNodeWithText("Auto-launch on wake").performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Auto-launch on wake").performSemanticsAction(SemanticsActions.RequestFocus)
        click()
        ui.runOnIdle {
            assertTrue(automation.enabled(wake))
            automation.onWakeListenerFailed()
        }
        ui.runOnIdle {
            assertTrue(caption.orEmpty().contains("Select to retry."))
            assertFalse(automation.enabled(wake))
        }
        click()
        ui.runOnIdle {
            assertTrue(automation.enabled(wake))
            assertFalse(automation.enabled(option))
            assertEquals(0, access.attempts)
        }
        click()
        ui.runOnIdle { assertFalse(automation.enabled(wake)) }
    }

    @Test fun explainFirstThenCheckTheGrantAndRestoreFocusEvenWithAMissingHandler() {
        Settings.Global.putInt(ui.activity.contentResolver, Settings.Global.BOOT_COUNT, 10)
        ShadowSettings.setCanDrawOverlays(false)
        val automation = TvAutoLaunch(ui.activity)
        ui.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides access) {
                TvAutoLaunchRow(option, automation)
            }
        }
        fun row() = ui.onNodeWithText("Auto-launch on boot")
        fun confirm() = ui.onNodeWithText("Open Android settings").performSemanticsAction(SemanticsActions.OnClick)
        row().performSemanticsAction(SemanticsActions.RequestFocus).performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertEquals(0, access.attempts)
        assertFalse(automation.enabled(option))

        access.missing = true
        row().performSemanticsAction(SemanticsActions.OnClick)
        confirm()
        ui.waitForIdle()
        assertFalse(automation.enabled(option))
        access.missing = false
        row().performSemanticsAction(SemanticsActions.OnClick)
        confirm()
        row().assertIsFocused()
        assertFalse(automation.enabled(option))

        access.grant = true
        row().performSemanticsAction(SemanticsActions.OnClick)
        confirm()
        row().assertIsFocused()
        assertTrue(automation.enabled(option))
        assertFalse(automation.enabled(TvLaunchTrigger.Wake))
        row().performSemanticsAction(SemanticsActions.OnClick)
        ui.waitForIdle()
        assertFalse(automation.enabled(option))
        assertEquals(3, access.attempts)
    }
}
