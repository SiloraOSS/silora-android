package org.siloserver.silo.tv.ui.screens.livetv

import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LiveStorageUse
import org.siloserver.silo.common.livetv.LiveVolume
import org.siloserver.silo.common.livetv.liveVolumes
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.screens.settings.LocalBackupFile
import org.siloserver.silo.tv.ui.screens.settings.isBackupName

// Some Google TV images resolve document picker intents to a stub that only
// shows an error. It has no bearing on the in-app browser.
internal fun Context.hasLivePicker(intent: Intent) =
    intent.resolveActivity(packageManager)?.packageName
        ?.let { it != "com.android.tv.frameworkpackagestubs" } == true

internal fun Context.hasLiveFolderPicker() = hasLivePicker(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE))

// This is an Android app-wide grant. Never store a copy in profile or DVR settings.
private fun allFilesAccess(): Boolean? {
    if (!BuildConfig.ALL_FILES_ACCESS_SUPPORTED || Build.VERSION.SDK_INT < 30) return null
    return runCatching { Environment.isExternalStorageManager() }.getOrNull()
}

private fun Context.openAllFilesSettings(): Boolean {
    if (!BuildConfig.ALL_FILES_ACCESS_SUPPORTED || Build.VERSION.SDK_INT < 30) return false
    // Some TVs only provide the per-app screen, others only the list of apps.
    val target = Uri.fromParts("package", packageName, null)
    for (intent in listOf(
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, target),
        Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
    )) {
        try {
            startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try the next settings screen.
        } catch (_: SecurityException) {
            // The firmware can reserve a screen for system apps.
        }
    }
    return false
}

@Composable
internal fun LiveFolder.label(): String {
    val drive = stringResource(if (primary) R.string.dvr_internal else R.string.live_storage_usb)
    if (this == LiveFolder.Internal) return drive
    return stringResource(R.string.live_tv_rewind_folder_label, drive,
        if (default) stringResource(R.string.live_storage_default) else path.compactPath())
}

// Keep the selected leaf visible even when a deep path would push it off screen.
internal fun String.compactPath(): String = if (length <= 64) this else "…" + takeLast(63)

private enum class StorageMode(val title: Int) {
    Recordings(R.string.live_storage_recordings),
    Timeshift(R.string.live_storage_timeshift),
    Save(R.string.live_tv_backup_location),
    Restore(R.string.live_tv_restore_file),
    ;

    val backup get() = this == Save || this == Restore
}

private data class StoragePage(val drive: String? = null, val path: String? = null, val returnTo: String? = null) {
    fun parent(mode: StorageMode): StoragePage? = when {
        drive == null -> null
        path == null || mode.backup && path.isEmpty() -> StoragePage(returnTo = "drive/$drive")
        path.isEmpty() -> StoragePage(drive, returnTo = "browse")
        else -> StoragePage(drive, path.substringBeforeLast('/', ""), "folder/${path.substringAfterLast('/')}")
    }
}

private class StorageListing(
    val drives: List<LiveVolume>,
    val drive: LiveVolume?,
    val contents: LiveVolume.Contents?,
    val available: Map<String, Long?>,
)

private fun StoragePage.load(context: Context, mode: StorageMode): StorageListing {
    val mounted = try {
        liveVolumes(context, includeReadOnly = mode == StorageMode.Restore)
    } catch (_: Exception) {
        emptyList()
    }
    val drives = when {
        mode.backup -> mounted.filter { it.canBrowse }
        mounted.any { it.primary } -> mounted
        else -> listOf(LiveVolume.Internal) + mounted
    }
    val selected = drives.singleOrNull { it.id == drive }
    val children = if (path == null) null else try {
        selected?.contents(path, if (mode == StorageMode.Restore) ::isBackupName else null)
    } catch (_: Exception) {
        null
    }
    val available = if (path != null) emptyMap() else drives.associate { device ->
        val bytes = runCatching {
            if (device.primary) StatFs(context.noBackupFilesDir.absolutePath).availableBytes else device.availableBytes()
        }.getOrNull()
        device.id to bytes
    }
    return StorageListing(drives, selected, children, available)
}

private class StorageAction(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val detail: String? = null,
    val selected: Boolean = false,
    val click: () -> Unit,
)

/** Recording and Timeshift destinations must pass their own writer checks. */
@Composable
internal fun LiveStoragePicker(
    use: LiveStorageUse,
    current: LiveFolder?,
    systemSelected: Boolean,
    onSystemPicker: (() -> Unit)?,
    onDismiss: () -> Unit,
    onChoose: suspend (LiveFolder) -> Int?,
) {
    val mode = when (use) {
        LiveStorageUse.Recordings -> StorageMode.Recordings
        LiveStorageUse.Timeshift -> StorageMode.Timeshift
    }
    StorageBrowser(mode, current, systemSelected, onSystemPicker, onDismiss) { folder, _ -> onChoose(folder) }
}

/** Portable backups use shared storage. An empty path here is the drive
 * root for reading a file, never a private default destination. */
@Composable
internal fun LiveBackupStoragePicker(
    onDismiss: () -> Unit,
    onSystemPicker: (() -> Unit)?,
    onSave: (suspend (LiveFolder) -> Int?)? = null,
    onOpen: (suspend (LocalBackupFile) -> Int?)? = null,
) {
    require((onSave == null) != (onOpen == null))
    val mode = if (onOpen == null) StorageMode.Save else StorageMode.Restore
    StorageBrowser(mode, null, false, onSystemPicker, onDismiss) { folder, name ->
        if (onOpen != null) onOpen(LocalBackupFile(folder.volume, folder.path, checkNotNull(name)))
        else checkNotNull(onSave)(folder)
    }
}

@Composable
private fun StorageBrowser(
    mode: StorageMode,
    current: LiveFolder?,
    systemSelected: Boolean,
    onSystemPicker: (() -> Unit)?,
    onDismiss: () -> Unit,
    onChoose: suspend (LiveFolder, String?) -> Int?,
) {
    val context = LocalContext.current
    var page by remember { mutableStateOf(StoragePage()) }
    var revision by remember { mutableIntStateOf(0) }
    var access by remember { mutableStateOf(allFilesAccess()) }
    var explainAccess by remember { mutableStateOf(false) }
    // A settings result code cannot tell us whether the switch actually changed.
    // Refresh the listing on a change and let the viewer explicitly retry the folder.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { access = allFilesAccess() }
    var error by remember(page.drive, page.path, access, revision) { mutableStateOf<Int?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision++ }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    var probe by remember { mutableStateOf<Job?>(null) }
    fun back() {
        val parent = page.parent(mode)
        if (parent == null || probe != null) {
            probe?.cancel()
            onDismiss()
        } else page = parent
    }
    if (explainAccess) {
        fun close() {
            page = page.copy(returnTo = "access")
            explainAccess = false
        }
        val accessLabel = stringResource(R.string.live_storage_access)
        val message = stringResource(if (mode.backup) R.string.live_tv_backup_access_explain
            else R.string.live_storage_access_explain)
        @Composable fun buttons(first: FocusRequester) {
            DvrRow(stringResource(R.string.dvr_cancel), first = first, onClick = ::close)
            DvrRow(stringResource(R.string.tv_launch_settings), icon = Icons.Filled.Settings) {
                close()
                if (!context.openAllFilesSettings()) error = if (mode.backup) R.string.live_tv_backup_access_unavailable
                    else R.string.live_storage_access_unavailable
            }
        }
        if (LocalDvrEditorFlow.current) {
            DvrEditorDialog(accessLabel, ::close, summary = { DvrHint(message, maxLines = 8) },
                footer = { buttons(it) }) {}
        } else DvrDialog(accessLabel, ::close) { first ->
            DvrHint(message, maxLines = 8)
            buttons(first)
        }
        return
    }
    TvNavigationDialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val scope = rememberCoroutineScope()
        fun choose(folder: LiveFolder, name: String?) {
            if (probe != null) return
            error = null
            probe = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    error = onChoose(folder, name)
                    if (error == null) onDismiss()
                } finally {
                    probe = null
                }
            }
            probe?.start()
        }
        val title = stringResource(mode.title)
        @Composable fun locations() {
            key(page, revision, access) {
                var listing by remember { mutableStateOf<StorageListing?>(null) }
                LaunchedEffect(Unit) {
                    val request = page
                    listing = withContext(Dispatchers.IO) { request.load(context, mode) }
                }
                val loaded = listing
                if (loaded == null || probe != null) DvrHint(stringResource(when {
                    mode == StorageMode.Save && probe != null -> R.string.live_tv_backup_saving
                    mode == StorageMode.Restore && probe != null -> R.string.live_tv_backup_opening
                    else -> R.string.dvr_checking
                }))
                error?.let { DvrNotice(stringResource(it)) }
                if (loaded != null) {
                    StorageActions(page, loaded, current, systemSelected, mode,
                        onSystemPicker = onSystemPicker?.let { { onDismiss(); it() } },
                        access = access, denied = error == R.string.live_storage_denied || mode.backup && error != null,
                        onAccess = { explainAccess = true },
                        onNavigate = { page = it }, onChoose = ::choose, onDismiss = onDismiss, busy = probe != null)
                }
            }
        }
        if (LocalDvrEditorFlow.current) {
            // StorageActions restores the previous drive or folder once the listing arrives.
            DvrPanel(title, title, scroll = false, requestInitialFocus = false, summary = {
                DvrHint(stringResource(R.string.dvr_local_hint))
            }) { locations() }
        } else {
            Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
                Column(Modifier.width(492.dp).heightIn(max = 464.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                    .padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.titleLarge)
                    locations()
                }
            }
        }
    }
}

@Composable
private fun StorageActions(
    page: StoragePage,
    listing: StorageListing,
    current: LiveFolder?,
    systemSelected: Boolean,
    mode: StorageMode,
    onSystemPicker: (() -> Unit)?,
    access: Boolean?,
    denied: Boolean,
    onAccess: () -> Unit,
    onNavigate: (StoragePage) -> Unit,
    onChoose: (LiveFolder, String?) -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean,
) {
    val actions = mutableListOf<StorageAction>()
    val drive = listing.drive
    val path = page.path
    val settings = access?.let { granted ->
        StorageAction("access", stringResource(R.string.live_storage_access), Icons.Filled.Settings,
            stringResource(if (granted) R.string.live_storage_access_on else R.string.live_storage_access_off),
            click = onAccess)
    }
    @Composable fun driveName(volume: LiveVolume) = when {
        volume.primary -> stringResource(R.string.dvr_internal)
        listing.drives.count { !it.primary } == 1 -> stringResource(R.string.live_storage_usb)
        else -> stringResource(R.string.live_storage_drive_name, volume.description, volume.id.uppercase())
    }
    @Composable fun space(volume: LiveVolume) = listing.available[volume.id]?.let {
        stringResource(R.string.dvr_available, dvrBytes(it))
    }
    val back = Icons.AutoMirrored.Filled.ArrowBack
    when {
        page.drive == null -> {
            if (listing.drives.isEmpty()) {
                DvrNotice(stringResource(R.string.live_storage_unavailable))
            } else if (current != null && listing.drives.none { it.id == current.volume }) {
                DvrNotice(stringResource(R.string.live_storage_drive_missing))
            } else DvrHint(stringResource(R.string.live_storage_choose))
            for (volume in listing.drives) {
                actions += StorageAction("drive/${volume.id}", driveName(volume),
                    if (volume.primary) Icons.Filled.Storage else Icons.Filled.Usb,
                    detail = space(volume), selected = volume.id == current?.volume) {
                    // A backup must survive uninstall, so skip the app-folder page.
                    onNavigate(StoragePage(volume.id, if (mode.backup) "" else null))
                }
            }
            if (onSystemPicker != null) actions += StorageAction("system",
                stringResource(if (mode.backup) R.string.live_tv_backup_android else R.string.live_storage_android),
                Icons.Filled.FolderOpen, stringResource(when (mode) {
                    StorageMode.Recordings -> R.string.dvr_choose_usb
                    StorageMode.Timeshift -> R.string.live_storage_system_detail
                    else -> R.string.live_tv_backup_android_detail
                }), systemSelected, onSystemPicker)
            if (settings != null) actions += settings
        }
        drive == null -> DvrNotice(stringResource(R.string.live_storage_drive_missing))
        path == null -> {
            DvrHint(space(drive)?.let { stringResource(R.string.live_storage_drive_name, driveName(drive), it) }
                ?: driveName(drive))
            if (drive.hasDefault) actions += StorageAction("default", stringResource(R.string.live_storage_default),
                Icons.Filled.Folder, stringResource(if (mode == StorageMode.Timeshift && drive.primary) R.string.live_tv_rewind_internal_detail
                    else R.string.live_storage_default_detail), selected = current == LiveFolder(drive.id)) {
                onChoose(LiveFolder(drive.id), null)
            }
            if (drive.canBrowse) actions += StorageAction("browse", stringResource(R.string.live_storage_browse),
                Icons.Filled.FolderOpen, stringResource(R.string.live_storage_browse_detail),
                selected = current?.volume == drive.id && !current.default) {
                onNavigate(StoragePage(drive.id, ""))
            }
            if (actions.isEmpty()) DvrNotice(stringResource(R.string.live_storage_unavailable))
        }
        else -> {
            Text(listOfNotNull(drive.rootPath, path.takeIf { it.isNotEmpty() }).joinToString("/").compactPath(),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val contents = listing.contents
            if (contents == null) {
                DvrNotice(stringResource(R.string.live_storage_unavailable))
                if (access == false && settings != null) actions += settings
            } else {
                if (mode == StorageMode.Restore) {
                    if (contents.files.isEmpty()) DvrHint(stringResource(R.string.live_tv_restore_no_files))
                    for (name in contents.files) {
                        actions += StorageAction("file/$name", name, Icons.Filled.Description) {
                            onChoose(LiveFolder(drive.id, path), name)
                        }
                    }
                } else {
                    if (path.isEmpty()) DvrHint(stringResource(R.string.live_storage_open))
                    else actions += StorageAction("use", stringResource(R.string.live_storage_use), Icons.Filled.Check,
                        detail = if (mode == StorageMode.Save) stringResource(R.string.live_tv_backup_new_copy) else null,
                        selected = current == LiveFolder(drive.id, path)) { onChoose(LiveFolder(drive.id, path), null) }
                    if (contents.folders.isEmpty()) DvrHint(stringResource(R.string.live_storage_empty))
                }
                if (denied && access == false && settings != null) actions += settings
                for (folder in contents.folders) {
                    val next = if (path.isEmpty()) folder else "$path/$folder"
                    actions += StorageAction("folder/$folder", folder, Icons.Filled.Folder,
                        selected = current?.volume == drive.id && current.path == next) {
                        onNavigate(StoragePage(drive.id, next))
                    }
                }
                // Android may hide another installation's backups even in a non-empty folder.
                if (mode == StorageMode.Restore && !denied && access == false && settings != null) actions += settings
            }
        }
    }
    val parent = page.parent(mode)
    if (parent != null) actions += StorageAction("up", stringResource(R.string.live_storage_up), back) {
        onNavigate(parent)
    }
    actions += StorageAction("cancel", stringResource(R.string.dvr_cancel), Icons.Filled.Close, click = onDismiss)
    val index = actions.indexOfFirst { it.id == page.returnTo }.takeIf { it >= 0 }
        ?: actions.indexOfFirst { it.selected }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = index)
    val focus = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LazyColumn(state = list, contentPadding = PaddingValues(TvNavigationGlowRadius),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(actions, key = { _, item -> item.id }) { position, item ->
            val initial = position == index
            DvrRow(item.label, icon = item.icon, detail = item.detail, selected = item.selected,
                first = focus.takeIf { initial },
                modifier = if (initial) Modifier.onFocusChanged { focused = it.isFocused } else Modifier) {
                if (!busy) item.click()
            }
        }
    }
    LaunchedEffect(focus) {
        requestFocusUntilObserved(TvContentInitialFocusMaxAttempts, { withFrameNanos { } }, focus::requestFocus, { focused })
    }
}
