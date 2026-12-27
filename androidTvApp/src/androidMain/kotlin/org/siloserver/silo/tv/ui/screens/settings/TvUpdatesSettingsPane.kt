package org.siloserver.silo.tv.ui.screens.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.player.ActivePlayerHolder
import org.siloserver.silo.common.ui.formatReleaseHighlights
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.components.TvDialogActionStyle
import org.siloserver.silo.tv.ui.components.tvDialogScrollIndicators
import org.siloserver.silo.tv.ui.focus.claimFocusOrReport
import org.siloserver.silo.tv.ui.screens.player.ProvideTvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType
import org.siloserver.silo.tv.ui.theme.TvRailScrollSpec
import org.siloserver.silo.updates.InstallMethod
import org.siloserver.silo.updates.PlaybackWarning
import org.siloserver.silo.updates.ShizukuState
import org.siloserver.silo.updates.SiloraUpdates
import org.siloserver.silo.updates.UpdateCheckInterval
import org.siloserver.silo.updates.UpdatePrompt
import org.siloserver.silo.updates.UpdateSettings
import org.siloserver.silo.updates.UpdateState
import org.siloserver.silo.updates.UpdateStatus
import org.siloserver.silo.updates.deferralLimitLabel
import org.siloserver.silo.updates.formatUpdateCheckHour
import org.siloserver.silo.updates.openInstallPermissionSettings
import org.siloserver.silo.updates.openUpdateStorageSettings
import org.siloserver.silo.updates.playbackDeferralStatus
import org.siloserver.silo.updates.playbackLimitLabel
import org.siloserver.silo.updates.playbackWarningMessage
import org.siloserver.silo.updates.R as UpdatesR

@Composable
internal fun TvUpdatesSettingsPane(
    listState: LazyListState,
    firstFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val windowInfo = LocalWindowInfo.current
    val updates = remember(context) { SiloraUpdates.get(context) }
    val state by updates.state.collectAsState()
    val manualActionPending by updates.manualActionPending.collectAsState()
    val shizuku by updates.shizukuState.collectAsState()
    var awaitingShizukuPermission by remember(state.settings.method) { mutableStateOf(false) }
    // Keep the focused row and status in place until the dialog returns focus to Silora.
    val displayedShizuku = if (shizuku.ready && awaitingShizukuPermission) ShizukuState.PERMISSION_REQUIRED else shizuku
    var picker by remember { mutableStateOf<UpdatePicker?>(null) }
    var showInstallPermission by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) updates.setNotifyOnAutomaticInstall(true)
        else Toast.makeText(context, UpdatesR.string.updates_notification_permission_help, Toast.LENGTH_LONG).show()
    }

    LaunchedEffect(awaitingShizukuPermission, shizuku, windowInfo) {
        if (!awaitingShizukuPermission || shizuku == ShizukuState.PERMISSION_REQUIRED) return@LaunchedEffect
        if (shizuku.ready) {
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
            if (awaitingShizukuPermission) {
                railFocusRequester.claimFocusOrReport(target = "settings_updates_category", action = "shizuku_authorized")
            }
        }
        awaitingShizukuPermission = false
    }

    TvSettingsPaneList(
        modifier = modifier.fillMaxSize(),
        state = listState,
        bottomPadding = 32.dp,
    ) {
        item { SettingsInfoRow(stringResource(R.string.updates_installed_version), state.currentVersion) }
        if (state.checkedAt > 0L) {
            item {
                SettingsInfoRow(
                    stringResource(R.string.updates_last_check),
                    DateUtils.getRelativeTimeSpanString(state.checkedAt).toString(),
                )
            }
        }
        item {
            SettingsActionRow(
                label = stringResource(R.string.updates_check_now),
                onClick = { updates.checkNow() },
                enabled = !state.busy && !manualActionPending,
                focusRequester = firstFocusRequester,
            )
        }
        item {
            SettingsInfoRow(
                stringResource(R.string.updates_status),
                if (manualActionPending && !state.busy) stringResource(UpdatesR.string.updates_action_queued)
                else state.statusText(),
                singleLine = false,
            )
        }
        if (state.status == UpdateStatus.NEEDS_STORAGE) {
            item(key = "updateStorageSettings") {
                SettingsActionRow(
                    label = stringResource(UpdatesR.string.updates_storage_settings),
                    onClick = {
                        if (!openUpdateStorageSettings(context)) {
                            Toast.makeText(context, UpdatesR.string.updates_storage_settings_help, Toast.LENGTH_LONG).show()
                        }
                    },
                )
            }
        }
        if (state.release != null) {
            item {
                SettingsActionRow(
                    label = stringResource(R.string.updates_install_update),
                    onClick = { updates.installNow(context, R.string.updates_permission) },
                    enabled = !state.busy && !manualActionPending,
                )
            }
        }
        item {
            SettingsValueRow(
                label = stringResource(R.string.updates_interval),
                value = intervalLabel(state.settings.interval),
                onClick = { picker = UpdatePicker.Interval },
            )
        }
        if (state.settings.interval == UpdateCheckInterval.CUSTOM) {
            item {
                SettingsValueRow(
                    label = stringResource(UpdatesR.string.updates_daily_check_time),
                    value = formatUpdateCheckHour(context, state.settings.checkHour),
                    onClick = { picker = UpdatePicker.Hour },
                )
            }
        }
        item(key = "installMethod") {
            SettingsValueRow(
                label = stringResource(R.string.updates_install_method),
                value = methodLabel(state.settings.method),
                onClick = { picker = UpdatePicker.Method },
            )
        }
        when (state.settings.method) {
            InstallMethod.STANDARD -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                item(key = "installPermissionSettings") {
                    SettingsActionRow(
                        label = stringResource(R.string.updates_install_permission_settings),
                        onClick = {
                            if (!openInstallPermissionSettings(context)) {
                                Toast.makeText(context, UpdatesR.string.updates_install_permission_help, Toast.LENGTH_LONG).show()
                            }
                        },
                    )
                }
            }
            InstallMethod.SHIZUKU -> {
                item(key = "shizukuStatus") { SettingsInfoRow("Shizuku", displayedShizuku.help, singleLine = false) }
                if (!displayedShizuku.ready) {
                    item(key = "authorizeShizuku") {
                        SettingsActionRow(
                            label = stringResource(R.string.updates_authorize_shizuku),
                            onClick = {
                                val error = updates.requestShizukuPermission()
                                awaitingShizukuPermission = error == null
                                error?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
                            },
                            modifier = Modifier.onFocusChanged {
                                if (!it.isFocused && windowInfo.isWindowFocused) awaitingShizukuPermission = false
                            },
                        )
                    }
                }
            }
        }
        item(key = "automaticInstall") {
            SettingsToggleRow(
                label = stringResource(R.string.updates_automatic),
                checked = state.settings.automatic,
                enabled = state.settings.interval.enabled,
                onCheckedChange = { automatic ->
                    val settings = state.settings
                    updates.setSettings(settings.copy(automatic = automatic))
                    showInstallPermission = automatic && settings.method == InstallMethod.STANDARD &&
                        !updates.canUseStandard()
                },
            )
        }
        item(key = "waitUntilPlaybackStops") {
            val automatic = state.settings.automatic
            Column {
                SettingsToggleRow(
                    label = stringResource(UpdatesR.string.updates_wait_until_playback_stops),
                    checked = state.settings.waitUntilPlaybackStops,
                    enabled = automatic,
                    modifier = Modifier
                        .alpha(if (automatic) 1f else 0.42f)
                        .focusProperties { canFocus = automatic },
                    onCheckedChange = updates::setWaitUntilPlaybackStops,
                )
                SettingsFooterText(text = stringResource(UpdatesR.string.updates_wait_until_playback_stops_description))
            }
        }
        if (state.settings.automatic && state.settings.waitUntilPlaybackStops) {
            item(key = "playbackLimitHours") {
                SettingsValueRow(
                    label = stringResource(UpdatesR.string.updates_playback_limit),
                    value = resources.playbackLimitLabel(state.settings.playbackLimitHours),
                    caption = stringResource(UpdatesR.string.updates_playback_limit_description),
                    onClick = { picker = UpdatePicker.PlaybackLimit },
                )
            }
            item(key = "maxPlaybackDeferrals") {
                SettingsValueRow(
                    label = stringResource(UpdatesR.string.updates_deferral_limit),
                    value = resources.deferralLimitLabel(state.settings.maxPlaybackDeferrals),
                    caption = stringResource(UpdatesR.string.updates_deferral_limit_description),
                    onClick = { picker = UpdatePicker.DeferralLimit },
                )
            }
        }
        item(key = "notifyAfterAutomaticInstall") {
            val automatic = state.settings.automatic
            SettingsToggleRow(
                label = stringResource(UpdatesR.string.updates_notify_on_automatic_install),
                checked = state.settings.notifyOnAutomaticInstall,
                enabled = automatic,
                modifier = Modifier
                    .alpha(if (automatic) 1f else 0.42f)
                    .focusProperties { canFocus = automatic },
                onCheckedChange = { enabled ->
                    if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        updates.setNotifyOnAutomaticInstall(enabled)
                    }
                },
            )
        }
        item(key = "showWhatChanged") {
            SettingsToggleRow(
                label = stringResource(UpdatesR.string.updates_show_what_changed),
                checked = state.settings.showWhatChanged,
                onCheckedChange = updates::setShowWhatChanged,
            )
        }
    }

    when (picker) {
        UpdatePicker.Interval -> TvSettingsPickerSheet(
            title = stringResource(R.string.updates_interval),
            options = UpdateCheckInterval.entries.map { PickerOption(it.name, intervalLabel(it)) },
            selectedId = state.settings.interval.name,
            onSelect = { id ->
                updates.setSettings(state.settings.copy(interval = UpdateCheckInterval.valueOf(id)))
                picker = null
            },
            onDismiss = { picker = null },
        )
        UpdatePicker.Hour -> TvSettingsPickerSheet(
            title = stringResource(UpdatesR.string.updates_daily_check_time),
            options = (0..23).map { PickerOption(it.toString(), formatUpdateCheckHour(context, it)) },
            selectedId = state.settings.checkHour.toString(),
            onSelect = { id ->
                updates.setSettings(state.settings.copy(checkHour = id.toInt()))
                picker = null
            },
            onDismiss = { picker = null },
        )
        UpdatePicker.Method -> TvSettingsPickerSheet(
            title = stringResource(R.string.updates_install_method),
            options = InstallMethod.entries.map { PickerOption(it.name, methodLabel(it)) },
            selectedId = state.settings.method.name,
            onSelect = { id ->
                updates.setSettings(state.settings.copy(method = InstallMethod.valueOf(id)))
                picker = null
            },
            onDismiss = { picker = null },
        )
        UpdatePicker.PlaybackLimit -> TvSettingsPickerSheet(
            title = stringResource(UpdatesR.string.updates_playback_limit),
            options = UpdateSettings.PLAYBACK_HOURS.map { PickerOption(it.toString(), resources.playbackLimitLabel(it)) },
            selectedId = state.settings.playbackLimitHours.toString(),
            onSelect = { id ->
                updates.setSettings(state.settings.copy(playbackLimitHours = id.toInt()))
                picker = null
            },
            onDismiss = { picker = null },
        )
        UpdatePicker.DeferralLimit -> TvSettingsPickerSheet(
            title = stringResource(UpdatesR.string.updates_deferral_limit),
            options = UpdateSettings.DEFERRAL_LIMITS.map { PickerOption(it.toString(), resources.deferralLimitLabel(it)) },
            selectedId = state.settings.maxPlaybackDeferrals.toString(),
            onSelect = { id ->
                updates.setSettings(state.settings.copy(maxPlaybackDeferrals = id.toInt()))
                picker = null
            },
            onDismiss = { picker = null },
        )
        null -> Unit
    }

    if (showInstallPermission) {
        TvDialog(
            title = stringResource(UpdatesR.string.updates_install_permission_title),
            message = stringResource(UpdatesR.string.updates_install_permission_message),
            actions = listOf(
                TvDialogAction(stringResource(R.string.updates_later), onClick = { showInstallPermission = false }),
                TvDialogAction(stringResource(UpdatesR.string.updates_open_settings), onClick = {
                    if (openInstallPermissionSettings(context)) showInstallPermission = false
                    else Toast.makeText(context, UpdatesR.string.updates_install_permission_help, Toast.LENGTH_LONG).show()
                }, style = TvDialogActionStyle.Primary),
            ),
            onDismissRequest = { showInstallPermission = false },
        )
    }
}

private enum class UpdatePicker { Interval, Hour, Method, PlaybackLimit, DeferralLimit }

@Composable
internal fun TvUpdateDialogs(updates: SiloraUpdates, ready: Boolean, launch: Int) {
    val context = LocalContext.current
    val playerHolder = koinInject<ActivePlayerHolder>()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by updates.state.collectAsState()
    val release = state.releaseForPrompt
    val noticePending = state.standaloneUpdaterNoticePending
    val whatChanged = state.whatChanged
    var prompt by remember { mutableStateOf<UpdatePrompt?>(null) }
    var warningHostActive by remember { mutableStateOf(false) }

    if (ready && LocalActivity.current?.isInPictureInPictureMode == false) {
        LifecycleResumeEffect(updates) {
            val host = updates.attachPlaybackWarningHost()
            warningHostActive = true
            onPauseOrDispose {
                warningHostActive = false
                host.close()
            }
        }
    }

    LaunchedEffect(updates, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            updates.confirmation.collect { confirmation ->
                if (confirmation != null) updates.takeConfirmation()?.let { pending ->
                    runCatching { context.startActivity(pending.intent) }
                        .onSuccess { updates.confirmationOpened(pending) }
                        .onFailure { updates.unavailableConfirmation(pending) }
                }
            }
        }
    }
    LaunchedEffect(updates, lifecycle, ready, launch, release, noticePending, whatChanged,
        state.canShowForegroundPrompt, state.settings.interval) {
        prompt = null
        if (!ready || !state.canShowForegroundPrompt ||
            (release == null && !noticePending && whatChanged == null)
        ) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                while (true) {
                    prompt = updates.foregroundPrompt(prompt, playerHolder.player.value)
                    delay(if (prompt == UpdatePrompt.UPDATE_AVAILABLE) 1_000L else 5_000L)
                }
            } finally {
                prompt = null
            }
        }
    }

    val warning = state.playbackWarning
    if (ready && warningHostActive && warning != null) {
        TvPlaybackUpdateWarning(
            warning = warning,
            onKeepWatching = { updates.respondToPlaybackWarning(warning.id, defer = true) },
            onInstall = { updates.respondToPlaybackWarning(warning.id, defer = false) },
        )
    } else if (ready && prompt == UpdatePrompt.UPDATE_AVAILABLE && release != null && !state.busy) {
        val dismiss = {
            updates.dismissUpdateOffer(release.versionCode)
            prompt = null
        }
        TvUpdateOfferDialog(
            version = release.versionName,
            onLater = {
                updates.later(release.versionCode)
                prompt = null
            },
            onInstall = {
                if (updates.installNow(context, R.string.updates_permission)) dismiss()
            },
            onDismissRequest = dismiss,
        )
    } else if (ready && prompt == UpdatePrompt.STANDALONE_UPDATER && noticePending && !state.busy) {
        val dismiss = {
            updates.dismissStandaloneUpdaterNotice()
            prompt = null
        }
        TvDialog(
            title = stringResource(UpdatesR.string.updates_standalone_notice_title),
            message = stringResource(UpdatesR.string.updates_standalone_notice_message),
            actions = listOf(TvDialogAction(stringResource(UpdatesR.string.updates_got_it), dismiss)),
            onDismissRequest = dismiss,
        )
    } else if (ready && prompt == UpdatePrompt.WHAT_CHANGED && whatChanged != null && state.canShowForegroundPrompt) {
        TvWhatChangedDialog(state.currentVersion, whatChanged) {
            updates.dismissWhatChanged()
            prompt = null
        }
    }
}

@Composable
private fun TvPlaybackUpdateWarning(
    warning: PlaybackWarning,
    onKeepWatching: () -> Unit,
    onInstall: () -> Unit,
) {
    ProvideTvPlayerChrome {
        TvDialog(
            title = stringResource(UpdatesR.string.updates_warning_title),
            message = LocalResources.current.playbackWarningMessage(warning),
            width = 690.dp,
            initialFocusIndex = 0,
            useNavigationActions = true,
            actions = buildList {
                if (warning.deferralsRemaining != 0) {
                    add(TvDialogAction(stringResource(UpdatesR.string.updates_keep_watching), onKeepWatching))
                }
                add(TvDialogAction(stringResource(R.string.updates_install_now), onInstall))
            },
            // Back leaves the countdown running. Only an explicit choice can spend a deferral.
            onDismissRequest = {},
        )
    }
}

@Composable
internal fun TvUpdateOfferDialog(
    version: String,
    onLater: () -> Unit,
    onInstall: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    ProvideTvPlayerChrome {
        TvDialog(
            title = stringResource(R.string.updates_offer_title),
            message = stringResource(R.string.updates_offer_message, version),
            actions = listOf(
                TvDialogAction(stringResource(R.string.updates_later), onLater),
                TvDialogAction(stringResource(R.string.updates_install_now), onInstall, style = TvDialogActionStyle.Primary),
            ),
            onDismissRequest = onDismissRequest,
        )
    }
}

@Composable
internal fun TvWhatChangedDialog(version: String, whatChanged: String, onDismissRequest: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    TvDialog(
        title = stringResource(UpdatesR.string.updates_what_changed_title),
        width = 640.dp,
        reserveActionSpace = true,
        actions = listOf(TvDialogAction(stringResource(UpdatesR.string.updates_got_it), onDismissRequest)),
        onDismissRequest = onDismissRequest,
        modifier = Modifier.padding(vertical = 32.dp).onPreviewKeyEvent { event ->
            // Keep focus on Got it and overlap each page so readers can follow wrapped bullets.
            val direction = when (event.key) {
                Key.Back, Key.Escape -> {
                    if (event.type == KeyEventType.KeyUp && !event.nativeKeyEvent.isCanceled) onDismissRequest()
                    return@onPreviewKeyEvent true
                }
                Key.DirectionUp -> -1
                Key.DirectionDown -> 1
                else -> return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown && scroll.maxValue > 0 &&
                (event.nativeKeyEvent.repeatCount == 0 || !scroll.isScrollInProgress)
            ) {
                scope.launch { scroll.animateScrollBy(direction * scroll.viewportSize * 0.65f, TvRailScrollSpec) }
            }
            true
        },
    ) {
        if (version.isNotBlank()) {
            Text(
                text = stringResource(UpdatesR.string.updates_what_changed_version, version),
                style = TvPlayerType.RowDetail,
            )
        }
        Text(
            text = remember(whatChanged) { formatReleaseHighlights(whatChanged) },
            style = TvPlayerType.Body,
            modifier = Modifier.fillMaxWidth().tvDialogScrollIndicators(scroll).verticalScroll(scroll),
        )
    }
}

@Composable
private fun intervalLabel(interval: UpdateCheckInterval): String = when (interval) {
    UpdateCheckInterval.OFF -> stringResource(R.string.updates_interval_off)
    UpdateCheckInterval.ON_LAUNCH -> stringResource(UpdatesR.string.updates_interval_on_launch)
    UpdateCheckInterval.CUSTOM -> stringResource(UpdatesR.string.updates_interval_custom)
    else -> stringResource(R.string.updates_interval_hours, interval.hours)
}

@Composable
private fun methodLabel(method: InstallMethod): String =
    if (method == InstallMethod.STANDARD) stringResource(R.string.updates_standard) else "Shizuku"

@Composable
private fun UpdateState.statusText(): String = detail ?: when (status) {
    UpdateStatus.IDLE -> release?.let { stringResource(R.string.updates_available, it.versionName) }
        ?: stringResource(R.string.updates_idle)
    UpdateStatus.CHECKING -> stringResource(R.string.updates_checking)
    UpdateStatus.UP_TO_DATE -> stringResource(R.string.updates_up_to_date)
    UpdateStatus.AVAILABLE -> stringResource(R.string.updates_available, release?.versionName.orEmpty())
    UpdateStatus.DOWNLOADING -> stringResource(R.string.updates_downloading)
    UpdateStatus.INSTALLING -> stringResource(R.string.updates_installing)
    UpdateStatus.WAITING_FOR_PLAYBACK -> LocalResources.current.playbackDeferralStatus(this, R.string.updates_waiting)
    UpdateStatus.NEEDS_CONFIRMATION -> stringResource(R.string.updates_confirmation)
    UpdateStatus.NEEDS_INSTALL_PERMISSION -> stringResource(R.string.updates_permission)
    UpdateStatus.NEEDS_STORAGE -> stringResource(UpdatesR.string.updates_needs_storage)
    UpdateStatus.INSTALLED -> stringResource(R.string.updates_installed)
    UpdateStatus.ERROR -> stringResource(R.string.updates_error)
}
