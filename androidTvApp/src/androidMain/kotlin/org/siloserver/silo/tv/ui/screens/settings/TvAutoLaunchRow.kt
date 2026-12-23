package org.siloserver.silo.tv.ui.screens.settings

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import org.koin.compose.koinInject
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.startup.LaunchStatus
import org.siloserver.silo.tv.startup.TvAutoLaunch
import org.siloserver.silo.tv.startup.TvLaunchTrigger

// Mount each row only alongside its working trigger. Never open special
// access Settings from a background event or on an ordinary resume.
@Composable
internal fun TvAutoLaunchRow(trigger: TvLaunchTrigger, automation: TvAutoLaunch = koinInject()) {
    val focus = remember { FocusRequester() }
    var status by remember(automation.settingsRevision) { mutableStateOf(automation.status(trigger)) }
    var explain by rememberSaveable { mutableStateOf(false) }
    var awaitingResult by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    fun update(enabled: Boolean) {
        error = when {
            automation.setEnabled(trigger, enabled) -> null
            !automation.hasAccess() -> R.string.tv_launch_denied
            trigger == TvLaunchTrigger.Wake -> R.string.tv_launch_wake_unavailable
            else -> R.string.tv_launch_boot_unavailable
        }
        status = automation.status(trigger)
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // The result code is unreliable on TV. Check the actual grant.
        if (awaitingResult) {
            awaitingResult = false
            update(true)
            focus.requestFocus()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        status = automation.status(trigger)
    }
    val label = stringResource(if (trigger == TvLaunchTrigger.Boot) R.string.tv_launch_boot else R.string.tv_launch_wake)
    val hint = error ?: when (status) {
        LaunchStatus.ServiceUnavailable -> R.string.tv_launch_wake_unavailable
        LaunchStatus.AccessLost -> R.string.tv_launch_revoked
        LaunchStatus.Unconfirmed -> R.string.tv_launch_unconfirmed
        else -> if (trigger == TvLaunchTrigger.Boot) R.string.tv_launch_boot_hint else R.string.tv_launch_wake_hint
    }
    SettingsToggleRow(
        label = label,
        caption = stringResource(hint),
        focusRequester = focus,
        checked = status == LaunchStatus.On || status == LaunchStatus.Unconfirmed,
        onCheckedChange = { enable ->
            if (enable && !automation.hasAccess()) explain = true else update(enable)
        },
    )
    if (explain) {
        TvSettingsConfirmDialog(
            title = label,
            message = stringResource(R.string.tv_launch_explain),
            confirmLabel = stringResource(R.string.tv_launch_settings),
            destructive = false,
            onDismiss = { explain = false },
            onConfirm = {
                explain = false
                awaitingResult = true
                try {
                    settings.launch(automation.permissionIntent())
                } catch (_: ActivityNotFoundException) {
                    awaitingResult = false
                    error = R.string.tv_launch_unsupported
                } catch (_: SecurityException) {
                    awaitingResult = false
                    error = R.string.tv_launch_unsupported
                }
            },
        )
    }
}
