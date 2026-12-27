package org.siloserver.silo.tv.ui.screens.settings

import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.common.livetv.LiveTvBackupPreview
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.NoLiveTvPlaylists
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.TvLiveTvBackupSettings
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutsStore
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.screens.livetv.LiveBackupStoragePicker
import org.siloserver.silo.tv.ui.screens.livetv.LiveTvAccount
import org.siloserver.silo.tv.ui.screens.livetv.dvrGuideChanged

@Composable
internal fun LiveTvBackupRows() {
    val documents = LocalBackupDocuments.current ?: return
    val registry = koinInject<ServerRegistry>()
    val away = koinInject<ProfileAwayTracker>()
    val selecting by away.selectionRequired.collectAsState()
    val active by registry.activeAccount.collectAsState()
    val account = active?.takeUnless { it.needsSignIn } ?: return
    val target = BackupTarget(account.serverId, account.localAccountId, account.profileId ?: return)
    var backingUp by remember(target, selecting) { mutableStateOf(false) }
    var browsing by remember(target, selecting) { mutableStateOf(false) }
    SettingsActionRow(stringResource(R.string.live_tv_backup), onClick = { backingUp = true })
    SettingsActionRow(stringResource(R.string.live_tv_restore), onClick = { browsing = true })
    if (Build.VERSION.SDK_INT >= 29) {
        SettingsActionRow(stringResource(R.string.live_tv_restore_downloads), { documents.downloads(target) })
    }
    if (selecting) return
    if (backingUp) {
        BackupForProfile(account, target, documents, file = null, dismiss = { backingUp = false })
    } else if (browsing) {
        val context = LocalContext.current
        val systemPicker = remember(context) { context.hasBackupPicker(save = false) }
        LiveBackupStoragePicker(
            onDismiss = { browsing = false },
            onSystemPicker = if (systemPicker) ({ documents.open(target) }) else null,
            onOpen = { file ->
                try {
                    withContext(Dispatchers.IO) { file.checkReadable(context) }
                    if (!away.selectionRequired.value && target.matches(registry.activeAccount.value)) {
                        documents.local(target, file)
                    }
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    R.string.live_tv_backup_read_error
                }
            },
        )
    }
}

// DocumentsUI may have caused a trip through Who's Watching. Only resume once the
// signed-in shell is visible again, never over the profile selector or another account.
@Composable
internal fun PendingLiveTvRestore(account: AccountEntry) {
    val documents = LocalBackupDocuments.current ?: return
    val request = documents.selected ?: return
    val target = request.target
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val selecting by koinInject<ProfileAwayTracker>().selectionRequired.collectAsState()
    if (state != Lifecycle.State.RESUMED || selecting || account.profileId == null) return
    if (!target.matches(account)) {
        LaunchedEffect(request) { documents.dismiss() }
        return
    }
    var file by remember(request) { mutableStateOf(request.source) }
    if (file == null) {
        if (Build.VERSION.SDK_INT >= 29) {
            DownloadsPrompt(request.missingPicker, documents.dismiss, onFound = { file = BackupDocument(it) })
        }
        return
    }
    BackupForProfile(account, target, documents, file, documents.dismiss)
}

@RequiresApi(29)
@Composable
internal fun DownloadsPrompt(missingPicker: Boolean, dismiss: () -> Unit, onFound: (Uri) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val cancel = remember { FocusRequester() }
    val message = when {
        failed -> R.string.live_tv_restore_missing
        missingPicker -> R.string.live_tv_restore_no_picker
        else -> R.string.live_tv_restore_lookup
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier.width(440.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                .verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(stringResource(R.string.live_tv_restore_downloads), style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface)
            BackupHint(stringResource(message, DEFAULT_BACKUP_NAME))
            SettingsActionRow(stringResource(R.string.live_tv_cancel), onClick = dismiss, focusRequester = cancel)
            val label = when {
                busy -> R.string.live_tv_backup_opening
                failed -> R.string.live_tv_restore_retry
                else -> R.string.live_tv_restore_continue
            }
            SettingsActionRow(stringResource(label), onClick = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        val uri = try {
                            withContext(Dispatchers.IO) {
                                resolver.defaultLiveTvBackup()?.also {
                                    resolver.openInputStream(it)?.close() ?: throw java.io.IOException()
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        busy = false
                        if (uri != null) onFound(uri) else failed = true
                    }
                }
            })
        }
        LaunchedEffect(failed) { cancel.requestFocus() }
    }
}

@Composable
private fun BackupForProfile(
    account: AccountEntry,
    target: BackupTarget,
    documents: BackupDocuments,
    file: BackupSource?,
    dismiss: () -> Unit,
) {
    LiveTvAccount(onExit = dismiss) { store ->
        // Opening the store is asynchronous. A different account can have the same profile ID.
        if (!store.matchesOwner(target.server, target.account, target.profile)) {
            LaunchedEffect(store) { dismiss() }
            return@LiveTvAccount
        }
        key(store, file) {
            val live = koinInject<LiveTvExperiment>()
            val shortcuts = koinInject<TvRemoteShortcutsStore>()
            val device = remember(live, shortcuts, account) { TvLiveTvBackupSettings(live, shortcuts, account) }
            LiveTvBackupDialog(store, account, device, file, documents.save, dismiss)
        }
    }
}

private class PendingReplacement(val encrypted: ByteArray, val previous: Uri)

@Composable
internal fun LiveTvBackupDialog(
    store: LiveTvStore,
    account: AccountEntry,
    device: TvLiveTvBackupSettings,
    file: BackupSource?,
    save: (ByteArray) -> Unit,
    dismiss: () -> Unit,
) {
    val context = LocalContext.current
    val strings = LocalResources.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val exporting = file == null
    var selecting by remember { mutableStateOf(false) }
    // Never rememberSaveable. The password, unwrapped playlists and preview die with the account sheet.
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<LiveTvBackupPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    val action = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    val review = preview
    val minimum = LiveTvBackupFile.MIN_PASSWORD_LENGTH

    var conflict by remember { mutableStateOf<PendingReplacement?>(null) }
    var prepared by remember { mutableStateOf<ByteArray?>(null) }
    val canDownload = exporting && Build.VERSION.SDK_INT >= 29

    val backup = prepared
    if (backup != null) {
        val systemPicker = remember(context) { context.hasBackupPicker(save = true) }
        LiveBackupStoragePicker(
            onDismiss = dismiss,
            onSystemPicker = if (systemPicker) ({ if (store.identityCurrent) save(backup) }) else null,
            onSave = { folder ->
                try {
                    check(store.identityCurrent)
                    val name = saveLocalBackup(context, folder, backup)
                    Toast.makeText(context, strings.getString(R.string.live_tv_backup_local_saved, name), Toast.LENGTH_LONG).show()
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    R.string.live_tv_backup_write_error
                }
            },
        )
        return
    }

    @RequiresApi(29)
    suspend fun download(encrypted: ByteArray, dated: Boolean, previous: Uri? = null) {
        val result = withContext(Dispatchers.IO) {
            context.contentResolver.saveLiveTvDownload(encrypted, dated, previous)
        }
        when (result) {
            is DownloadResult.Exists -> conflict = PendingReplacement(encrypted, result.previous)
            is DownloadResult.Saved -> {
                val message = if (!dated && result.name != DEFAULT_BACKUP_NAME) {
                    R.string.live_tv_backup_renamed
                } else R.string.live_tv_backup_downloaded
                Toast.makeText(context, strings.getString(message, result.name), Toast.LENGTH_LONG).show()
                dismiss()
            }
        }
    }

    fun finishReplacement(dated: Boolean) {
        val pending = conflict ?: return
        if (busy || Build.VERSION.SDK_INT < 29) return
        busy = true
        scope.launch {
            try {
                download(pending.encrypted, dated, if (dated) null else pending.previous)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                conflict = null
                problem = R.string.live_tv_backup_write_error
            } finally {
                busy = false
            }
        }
    }

    fun select(category: LiveTvBackupCategory) {
        val current = preview ?: return
        if (busy || selecting) return
        selecting = true
        scope.launch {
            try {
                val selected = current.selected
                preview = store.selectBackup(current, if (category in selected) selected - category else selected + category)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.live_tv_restore_failed, Toast.LENGTH_LONG).show()
                dismiss()
            } finally {
                selecting = false
            }
        }
    }

    fun confirm() {
        val changes = preview ?: return
        if (busy || selecting || !changes.canRestore) return
        busy = true
        scope.launch {
            try {
                store.restoreBackup(changes)
                // Only the EPG inputs and preferences were restored. Timers remain local.
                org.siloserver.silo.tv.dvr.DvrRuntime.current?.launch refreshGuide@{
                    if (!recordingsEnabled.value) return@refreshGuide
                    store.playlists().forEach { store.dvrGuideChanged(it) }
                }
                Toast.makeText(context, R.string.live_tv_restore_done, Toast.LENGTH_LONG).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.live_tv_restore_failed, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
                dismiss()
            }
        }
    }

    fun submit(toDownloads: Boolean, dated: Boolean = false) {
        if (busy || preview != null) return
        problem = when {
            password.length < minimum || password.isBlank() -> R.string.live_tv_backup_short
            exporting && password != repeat -> R.string.live_tv_backup_mismatch
            else -> null
        }
        if (problem != null) return
        busy = true
        scope.launch {
            val secret = password.toCharArray()
            try {
                if (file == null) {
                    val encrypted = store.createBackup(secret, device)
                    if (toDownloads && Build.VERSION.SDK_INT >= 29) {
                        download(encrypted, dated)
                    } else {
                        prepared = encrypted
                    }
                } else {
                    preview = withContext(Dispatchers.IO) {
                        val encrypted = file.read(context)
                        store.previewBackup(encrypted, secret, device)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = when {
                    failure is NoLiveTvPlaylists -> R.string.live_tv_backup_empty
                    exporting -> R.string.live_tv_backup_write_error
                    failure is IllegalArgumentException -> R.string.live_tv_backup_invalid
                    else -> R.string.live_tv_backup_read_error
                }
            } finally {
                secret.fill('\u0000')
                password = ""
                repeat = ""
                busy = false
            }
        }
    }

    val title = if (exporting) R.string.live_tv_backup_title else R.string.live_tv_restore_title
    Dialog(
        onDismissRequest = { if (!busy || review == null) dismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(colors.background).padding(24.dp), contentAlignment = Alignment.Center) {
            if (conflict != null) {
                Column(
                    Modifier.width(470.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                        .verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(stringResource(R.string.live_tv_backup_exists), style = MaterialTheme.typography.titleLarge,
                        color = colors.onSurface)
                    BackupHint(stringResource(R.string.live_tv_backup_replace_info, DEFAULT_BACKUP_NAME))
                    SettingsActionRow(stringResource(R.string.live_tv_cancel), dismiss, focusRequester = cancel)
                    SettingsActionRow(stringResource(R.string.live_tv_backup_dated), { finishReplacement(true) })
                    SettingsActionRow(stringResource(R.string.live_tv_backup_replace), { finishReplacement(false) })
                    if (busy) BackupHint(stringResource(R.string.live_tv_backup_preparing))
                }
                LaunchedEffect(Unit) { cancel.requestFocus() }
                return@Box
            }
            if (review != null) {
                BackupReview(account, review, busy, cancel, ::select, ::confirm) { if (!busy) dismiss() }
                LaunchedEffect(Unit) { cancel.requestFocus() }
                return@Box
            }
            Column(
                Modifier.width(500.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                    .verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                BackupHint(stringResource(if (exporting) R.string.live_tv_backup_info else R.string.live_tv_restore_info))
                if (exporting) BackupHint(stringResource(R.string.live_tv_backup_protection, minimum))
                TvSelectToShowImeHost {
                    TvMarqueeField(password, { password = it; problem = null }, Icons.Filled.Lock,
                        stringResource(R.string.live_tv_backup_password), isSecure = true, enabled = !busy,
                        focusRequester = first, imeAction = if (exporting) ImeAction.Next else ImeAction.Done,
                        onImeAction = { (if (exporting) second else action).requestFocus() })
                    if (exporting) {
                        TvMarqueeField(repeat, { repeat = it; problem = null }, Icons.Filled.Lock,
                            stringResource(R.string.live_tv_backup_repeat), isSecure = true, enabled = !busy,
                            focusRequester = second, imeAction = ImeAction.Done, onImeAction = { action.requestFocus() })
                    }
                }
                problem?.let {
                    val message = if (it == R.string.live_tv_backup_short) stringResource(it, minimum) else stringResource(it)
                    Text(message, color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                }
                val label = when {
                    busy && exporting -> R.string.live_tv_backup_preparing
                    busy -> R.string.live_tv_backup_opening
                    !exporting -> R.string.live_tv_backup_unlock
                    else -> R.string.live_tv_backup_pick
                }
                SettingsActionRow(stringResource(label), { submit(toDownloads = false) }, focusRequester = action)
                if (canDownload) {
                    SettingsActionRow(stringResource(R.string.live_tv_backup_download), { submit(true) })
                    SettingsActionRow(stringResource(R.string.live_tv_backup_dated_download), { submit(true, dated = true) })
                }
                SettingsActionRow(stringResource(R.string.live_tv_cancel), onClick = dismiss)
            }
            LaunchedEffect(busy) { if (!busy) first.requestFocus() }
        }
    }
}

@Composable
private fun BackupReview(
    account: AccountEntry,
    preview: LiveTvBackupPreview,
    busy: Boolean,
    cancel: FocusRequester,
    select: (LiveTvBackupCategory) -> Unit,
    confirm: () -> Unit,
    dismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val current = stringResource(R.string.live_tv_restore_current)
    val profile = account.cachedProfiles.firstOrNull { it.id == account.profileId }?.name
    Row(
        Modifier.width(790.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette).padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            @Composable
            fun choice(category: LiveTvBackupCategory, label: Int) {
                if (category in preview.available) {
                    SettingsToggleRow(
                        stringResource(label), category in preview.selected, { select(category) },
                    )
                }
            }
            BackupHint(stringResource(R.string.live_tv_restore_shared))
            choice(LiveTvBackupCategory.Playlists, R.string.live_tv_restore_playlists)
            choice(LiveTvBackupCategory.Epg, R.string.live_tv_restore_epg)
            choice(LiveTvBackupCategory.Schedules, R.string.live_tv_restore_schedules)
            BackupHint(stringResource(R.string.live_tv_restore_profile))
            choice(LiveTvBackupCategory.Favorites, R.string.live_tv_restore_favorites)
            choice(LiveTvBackupCategory.ChannelOrder, R.string.live_tv_restore_order)
            choice(LiveTvBackupCategory.Groups, R.string.live_tv_restore_groups)
            choice(LiveTvBackupCategory.HiddenChannels, R.string.live_tv_restore_hidden_channels)
            choice(LiveTvBackupCategory.Names, R.string.live_tv_restore_names)
            choice(LiveTvBackupCategory.Shortcuts, R.string.live_tv_restore_shortcuts)
            if (LiveTvBackupCategory.Guide in preview.available) {
                BackupHint(stringResource(R.string.live_tv_restore_device))
                choice(LiveTvBackupCategory.Guide, R.string.live_tv_restore_guide)
                choice(LiveTvBackupCategory.Playback, R.string.live_tv_restore_playback)
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(3.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Text(stringResource(R.string.live_tv_restore_review), style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface)
            BackupHint(stringResource(R.string.live_tv_restore_target, account.username ?: current, profile ?: current))
            BackupPlaylists(preview)
            if (LiveTvBackupCategory.Favorites in preview.selected || LiveTvBackupCategory.ChannelOrder in preview.selected) {
                val counts = listOfNotNull(
                    if (LiveTvBackupCategory.Favorites in preview.selected)
                        stringResource(R.string.live_tv_restore_favorite_count, preview.favorites) else null,
                    if (LiveTvBackupCategory.ChannelOrder in preview.selected)
                        stringResource(R.string.live_tv_restore_order_count, preview.orders) else null,
                )
                BackupHint(counts.joinToString("  ·  "))
            }
            BackupHint(stringResource(when {
                !preview.canRestore -> R.string.live_tv_restore_nothing
                LiveTvBackupCategory.Epg !in preview.available -> R.string.live_tv_restore_legacy
                else -> R.string.live_tv_restore_impact
            }))
            if (preview.needsRewindFolder) BackupHint(stringResource(R.string.live_tv_restore_folder))
            if (preview.preloadsReplay) BackupHint(stringResource(R.string.live_tv_restore_preload))
            SettingsActionRow(
                stringResource(if (busy) R.string.live_tv_restore_busy else R.string.live_tv_restore),
                onClick = confirm, enabled = preview.canRestore,
            )
            SettingsActionRow(stringResource(R.string.live_tv_cancel), onClick = dismiss, focusRequester = cancel)
        }
    }
}

@Composable
private fun BackupPlaylists(preview: LiveTvBackupPreview) {
    // Keep long playlist lists reachable with the remote even when Cancel has initial focus.
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.heightIn(max = 116.dp)
            .then(if (focused) Modifier.border(1.dp, MaterialTheme.colorScheme.primary) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val direction = when (event.key) {
                    Key.DirectionUp -> if (scroll.canScrollBackward) -1 else 0
                    Key.DirectionDown -> if (scroll.canScrollForward) 1 else 0
                    else -> 0
                }
                if (direction == 0) return@onPreviewKeyEvent false
                scope.launch { scroll.scrollBy(direction * scroll.viewportSize * .75f) }
                true
            }
            .focusable(scroll.canScrollForward || scroll.canScrollBackward)
            .verticalScroll(scroll).padding(4.dp),
    ) {
        if (preview.newPlaylists > 0) {
            BackupHint(stringResource(R.string.live_tv_restore_add, preview.newPlaylists))
            Text(preview.newPlaylistNames.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurface)
        }
        if (preview.existingPlaylists > 0) {
            BackupHint(stringResource(R.string.live_tv_restore_match, preview.existingPlaylists))
            Text(preview.existingPlaylistNames.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurface)
        }
        if (preview.skippedPlaylistNames.isNotEmpty()) {
            BackupHint(stringResource(R.string.live_tv_restore_skip, preview.skippedPlaylistNames.size))
            Text(preview.skippedPlaylistNames.joinToString("  ·  "), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun BackupHint(message: String) {
    Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}
