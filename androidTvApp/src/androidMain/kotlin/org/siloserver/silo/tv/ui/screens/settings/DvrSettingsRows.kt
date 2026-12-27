package org.siloserver.silo.tv.ui.screens.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.DvrSpace
import org.siloserver.silo.tv.ui.screens.livetv.DvrOperation
import org.siloserver.silo.tv.ui.screens.livetv.DvrPaddingRows
import org.siloserver.silo.tv.ui.screens.livetv.DvrSettingsScreen
import org.siloserver.silo.tv.ui.screens.livetv.availableLabel
import org.siloserver.silo.tv.ui.screens.livetv.compactPath
import org.siloserver.silo.tv.ui.screens.livetv.dvrIssueText
import org.siloserver.silo.tv.ui.screens.livetv.dvrLockedProfileDetail
import org.siloserver.silo.tv.ui.screens.livetv.label
import org.siloserver.silo.tv.ui.screens.livetv.rememberDvrController
import org.siloserver.silo.tv.ui.screens.livetv.rememberLiveTvStore
import org.siloserver.silo.tv.ui.screens.livetv.storageHint

@Composable
internal fun rememberRecordingSettingsController(onExit: () -> Unit): DvrControls? {
    // A folder picker or review dialog has its own window above the profile cover.
    val selecting by koinInject<ProfileAwayTracker>().selectionRequired.collectAsState()
    if (selecting) return null
    val store = rememberLiveTvStore(onExit) ?: return null
    val controls = rememberDvrController(store, onExit) ?: return null
    if (!controls.current) {
        LaunchedEffect(controls) { onExit() }
        return null
    }
    return controls
}

@Composable
internal fun RecordingSettingsPane(controls: DvrControls, first: FocusRequester, onExit: () -> Unit) {
    key(controls) {
        val enabled by controls.recordingsEnabled.collectAsStateWithLifecycle()
        val library by controls.library.collectAsStateWithLifecycle()
        val scope = rememberCoroutineScope()
        val operation = remember { DvrOperation(scope) }
        var confirmDisable by remember(enabled) { mutableStateOf(false) }
        BackHandler(enabled = operation.busy) { }
        Column(
            modifier = Modifier.onPreviewKeyEvent { operation.busy },
            verticalArrangement = Arrangement.spacedBy(SettingsGroupRowSpacing),
        ) {
            SettingsToggleRow(
                label = stringResource(R.string.dvr_enable_recordings),
                checked = enabled,
                onCheckedChange = { next ->
                    operation.run {
                        if (!next && controls.hasRecordingPlans()) {
                            confirmDisable = true
                            DvrIssue.None
                        } else controls.setRecordingsEnabled(next)
                    }
                },
                focusRequester = first,
            )
            SettingsFooterText(stringResource(R.string.dvr_enable_recordings_hint))
            when {
                operation.busy -> SettingsFooterText(stringResource(R.string.dvr_working))
                operation.issue != DvrIssue.None -> TvSettingsStatusBanner(dvrIssueText(operation.issue))
            }
            if (enabled) {
                DvrSettingsScreen(controls, library.settings, operation,
                    onSaved = onExit, onCancel = onExit, inline = true)
            } else {
                // Leave the folder picker and its automatic write probe unmounted.
                // Disabled TV surfaces still take focus unless explicitly skipped.
                Column(
                    modifier = Modifier.alpha(0.42f).focusProperties { canFocus = false },
                    verticalArrangement = Arrangement.spacedBy(SettingsGroupRowSpacing),
                ) {
                    DvrSettingsRows(library.settings, space = null, pinProtected = controls.pinProtected,
                        enabled = false, onChoose = {}, onCheck = {}, onPadding = {}, onLocked = {})
                }
            }
        }
        if (confirmDisable) {
            TvSettingsConfirmDialog(
                title = stringResource(R.string.dvr_disable_title),
                message = stringResource(R.string.dvr_disable_message),
                confirmLabel = stringResource(R.string.dvr_disable_confirm),
                onConfirm = {
                    confirmDisable = false
                    operation.run { controls.setRecordingsEnabled(false) }
                },
                onDismiss = { confirmDisable = false },
            )
        }
    }
}

@Composable
internal fun DvrSettingsRows(
    target: DvrSettings,
    space: DvrSpace?,
    pinProtected: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
    onCheck: () -> Unit,
    onPadding: (DvrPadding) -> Unit,
    onLocked: (Boolean) -> Unit,
) {
    val destination = target.destination
    val folder = destination?.local?.takeUnless { it.default }
    SettingsValueRow(
        label = stringResource(R.string.dvr_destination),
        value = when {
            destination == null -> stringResource(R.string.dvr_choose_folder)
            folder == null -> destination.label()
            else -> stringResource(if (folder.primary) R.string.dvr_internal else R.string.live_storage_usb)
        },
        supportingText = folder?.path?.compactPath(),
        onClick = onChoose,
        enabled = enabled,
    )
    if (destination != null) SettingsFooterText(destination.storageHint())
    SettingsActionRow(stringResource(R.string.dvr_check), onCheck, enabled = enabled)
    if (enabled) when {
        space == null -> SettingsFooterText(stringResource(R.string.dvr_checking))
        space.issue != DvrIssue.None -> TvSettingsStatusBanner(dvrIssueText(space.issue))
        else -> {
            val label = if (destination == null) R.string.dvr_internal else R.string.dvr_ready
            SettingsFooterText(stringResource(R.string.dvr_source, stringResource(label), space.availableLabel()))
        }
    }
    DvrPaddingRows(target.padding, inSettings = true, enabled = enabled, onChange = onPadding)
    SettingsFooterText(stringResource(R.string.dvr_local_hint))
    if (pinProtected) {
        SettingsToggleRow(stringResource(R.string.dvr_record_while_locked), target.recordWhileLocked, onLocked, enabled = enabled)
        SettingsFooterText(dvrLockedProfileDetail(target.recordWhileLocked))
        SettingsFooterText(stringResource(R.string.dvr_profile_privacy))
    }
}
