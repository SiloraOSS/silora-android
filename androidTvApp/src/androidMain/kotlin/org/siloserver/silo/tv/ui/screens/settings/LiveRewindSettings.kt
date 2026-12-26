package org.siloserver.silo.tv.ui.screens.settings

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.common.livetv.INTERNAL_REWIND_FOLDER
import org.siloserver.silo.common.livetv.RewindHistoryMinutes
import org.siloserver.silo.common.livetv.validateRewindFolder
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrRuntime
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment

private enum class RewindMode(val label: Int, val detail: Int? = null) {
    Off(R.string.live_tv_rewind_off),
    Memory(R.string.live_tv_rewind_memory, R.string.live_tv_rewind_memory_detail),
    Storage(R.string.live_tv_rewind_storage, R.string.live_tv_rewind_storage_detail),
}

internal enum class RewindLocation { Internal, Folder }

private object LocalFolderPicker : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private const val FolderAccess = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

private fun Context.releaseFolder(folder: String) {
    if (folder == INTERNAL_REWIND_FOLDER) return
    // Persistable grants are app-wide. A recording or a timer can still use this exact tree.
    val runtime = DvrRuntime.current
    val resolver = contentResolver
    fun releaseRewindGrant() {
        runCatching { resolver.releasePersistableUriPermission(folder.toUri(), FolderAccess) }
    }
    if (runtime == null) releaseRewindGrant() else runtime.launch {
        withGrants { if (sessions.rewindFolder != folder && !retains(folder)) releaseRewindGrant() }
    }
}

private suspend fun saveRewindFolder(context: Context, liveTv: LiveTvExperiment, folder: String): Boolean {
    val previous = liveTv.guide.value.rewindFolder
    if (folder != INTERNAL_REWIND_FOLDER) {
        try {
            context.contentResolver.takePersistableUriPermission(folder.toUri(), FolderAccess)
        } catch (_: RuntimeException) {
            // Some TV pickers return a URI without a persistable read/write grant.
            return false
        }
    }
    try {
        if (!validateRewindFolder(context, folder)) return false
        liveTv.setGuide(liveTv.guide.value.copy(
            localTimeshift = true, storageRewind = true, rewindFolder = folder, rewindFolderNeedsSelection = false,
        ))
        return true
    } finally {
        // On a failed probe or cancellation keep the last working folder.
        if (previous != folder) {
            val unused = if (liveTv.guide.value.rewindFolder == folder) previous else folder
            if (unused != null) context.releaseFolder(unused)
        }
    }
}

internal val LocalRewindFolderPicker = compositionLocalOf<((RewindLocation) -> Unit)?> { null }

// Returning from DocumentsUI can replace the settings route with profile
// selection. The device-local folder grant must finish independently of it.
@Composable
internal fun ProvideRewindFolderPicker(content: @Composable () -> Unit) {
    val liveTv = koinInject<LiveTvExperiment>()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    fun checkFolder(folder: String) {
        scope.launch {
            checking = true
            try {
                val message = when {
                    saveRewindFolder(context, liveTv, folder) -> R.string.live_tv_rewind_folder_saved
                    folder == INTERNAL_REWIND_FOLDER -> R.string.live_tv_rewind_internal_error
                    else -> R.string.live_tv_rewind_folder_error
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } finally {
                checking = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(LocalFolderPicker) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            checkFolder(uri.toString())
        } else {
            Toast.makeText(context, R.string.live_tv_rewind_folder_error, Toast.LENGTH_LONG).show()
        }
    }
    fun chooseFolder() {
        try {
            // The Google TV stub just posts an Android error and returns a cancellation.
            // Let Android launch real pickers even if package visibility hides the handler.
            val handler = LocalFolderPicker.createIntent(context, null).resolveActivity(context.packageManager)
            if (handler?.packageName != "com.android.tv.frameworkpackagestubs") {
                picker.launch(null)
                return
            }
        } catch (_: ActivityNotFoundException) {
            // No folder picker installed.
        } catch (_: SecurityException) {
            // The installed picker is inaccessible.
        }
        Toast.makeText(context, R.string.live_tv_rewind_picker_missing, Toast.LENGTH_LONG).show()
    }
    val launch: (RewindLocation) -> Unit = { location ->
        when (location) {
            RewindLocation.Internal -> checkFolder(INTERNAL_REWIND_FOLDER)
            RewindLocation.Folder -> chooseFolder()
        }
    }
    CompositionLocalProvider(LocalRewindFolderPicker provides launch.takeUnless { checking }, content = content)
}

@Composable
private fun rewindFolderLabel(folder: String?): String {
    if (folder == INTERNAL_REWIND_FOLDER) return stringResource(R.string.live_tv_rewind_internal)
    // Only Android's local external storage provider is accepted by the write probe.
    val id = remember(folder) {
        folder?.let { runCatching { DocumentsContract.getTreeDocumentId(it.toUri()) }.getOrNull() }
    } ?: return stringResource(R.string.live_tv_rewind_choose_folder)
    val storage = stringResource(
        if (id.startsWith("primary:")) R.string.live_tv_rewind_internal else R.string.live_tv_rewind_external,
    )
    val name = id.substringAfter(':', "").trimEnd('/').substringAfterLast('/')
    if (name.isBlank()) return storage
    val shortName = if (name.length > 20) name.take(19) + "…" else name
    return stringResource(R.string.live_tv_rewind_folder_label, storage, shortName)
}

@Composable
internal fun LiveRewindRows(
    guide: LiveGuideOptions,
    liveTv: LiveTvExperiment,
    chooseFolder: ((RewindLocation) -> Unit)?,
) {
    val context = LocalContext.current
    val modeFocus = remember { FocusRequester() }
    val mode = when {
        !guide.localTimeshift -> RewindMode.Off
        guide.storageRewind -> RewindMode.Storage
        else -> RewindMode.Memory
    }
    var choosingMode by remember { mutableStateOf(false) }
    var choosingLocation by remember { mutableStateOf(false) }
    var choosingHistory by remember { mutableStateOf(false) }
    if (choosingMode) {
        TvSettingsPickerSheet(
            title = stringResource(R.string.live_tv_timeshift),
            options = RewindMode.entries.map { option ->
                PickerOption(option.name, stringResource(option.label), option.detail?.let { stringResource(it) })
            },
            selectedId = mode.name,
            onSelect = {
                choosingMode = false
                val selected = RewindMode.valueOf(it)
                if (selected == RewindMode.Storage && (guide.rewindFolder == null || guide.rewindFolderNeedsSelection)) {
                    choosingLocation = true
                } else {
                    liveTv.setGuide(guide.copy(
                        localTimeshift = selected != RewindMode.Off,
                        storageRewind = selected == RewindMode.Storage,
                    ))
                }
            },
            onDismiss = { choosingMode = false },
        )
    }
    if (choosingLocation) {
        TvSettingsPickerSheet(
            title = stringResource(R.string.live_tv_rewind_location),
            options = listOf(
                PickerOption(
                    RewindLocation.Internal.name, stringResource(R.string.live_tv_rewind_internal),
                    stringResource(R.string.live_tv_rewind_internal_detail),
                ),
                PickerOption(
                    RewindLocation.Folder.name, stringResource(R.string.live_tv_rewind_choose_folder),
                    stringResource(R.string.live_tv_rewind_folder_detail),
                ),
            ),
            selectedId = when {
                guide.rewindFolderNeedsSelection || guide.rewindFolder == null -> ""
                guide.rewindFolder == INTERNAL_REWIND_FOLDER -> RewindLocation.Internal.name
                else -> RewindLocation.Folder.name
            },
            onSelect = {
                choosingLocation = false
                chooseFolder?.invoke(RewindLocation.valueOf(it))
            },
            onDismiss = { choosingLocation = false },
        )
    }
    if (choosingHistory) {
        TvSettingsPickerSheet(
            title = stringResource(R.string.live_tv_rewind_history),
            options = RewindHistoryMinutes.map {
                PickerOption(it.toString(), pluralStringResource(R.plurals.live_tv_rewind_minutes, it, it))
            },
            selectedId = guide.rewindMinutes.toString(),
            onSelect = {
                liveTv.setGuide(guide.copy(rewindMinutes = it.toInt()))
                choosingHistory = false
            },
            onDismiss = { choosingHistory = false },
        )
    }
    SettingsValueRow(
        label = stringResource(R.string.live_tv_timeshift),
        value = stringResource(if (chooseFolder == null) R.string.live_tv_rewind_checking else mode.label),
        onClick = { if (chooseFolder != null) choosingMode = true },
        focusRequester = modeFocus,
    )
    SettingsFooterText(stringResource(R.string.live_tv_timeshift_footer))
    if (mode == RewindMode.Storage) {
        SettingsValueRow(
            label = stringResource(R.string.live_tv_rewind_location),
            value = rewindFolderLabel(guide.rewindFolder),
            onClick = { if (chooseFolder != null) choosingLocation = true },
        )
        SettingsValueRow(
            label = stringResource(R.string.live_tv_rewind_history),
            value = pluralStringResource(R.plurals.live_tv_rewind_minutes, guide.rewindMinutes, guide.rewindMinutes),
            onClick = { choosingHistory = true },
        )
        SettingsFooterText(stringResource(R.string.live_tv_rewind_storage_footer))
    } else if (guide.rewindFolder != null) {
        SettingsActionRow(
            label = stringResource(R.string.live_tv_rewind_forget),
            onClick = {
                modeFocus.requestFocus()
                liveTv.setGuide(guide.copy(rewindFolder = null))
                context.releaseFolder(guide.rewindFolder)
            },
        )
    }
}
