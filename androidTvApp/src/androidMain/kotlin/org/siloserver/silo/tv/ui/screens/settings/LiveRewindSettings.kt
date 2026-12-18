package org.siloserver.silo.tv.ui.screens.settings

import android.content.ActivityNotFoundException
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
import org.siloserver.silo.common.livetv.RewindHistoryMinutes
import org.siloserver.silo.common.livetv.validateRewindFolder
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment

private enum class RewindMode(val label: Int, val detail: Int? = null) {
    Off(R.string.live_tv_rewind_off),
    Memory(R.string.live_tv_rewind_memory, R.string.live_tv_rewind_memory_detail),
    Storage(R.string.live_tv_rewind_storage, R.string.live_tv_rewind_storage_detail),
}

private object LocalFolderPicker : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private const val FolderAccess = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

private fun Context.releaseFolder(folder: String) {
    // Permission can already have been revoked in Android settings.
    runCatching { contentResolver.releasePersistableUriPermission(folder.toUri(), FolderAccess) }
}

private suspend fun saveRewindFolder(context: Context, liveTv: LiveTvExperiment, uri: Uri): Boolean {
    val folder = uri.toString()
    val previous = liveTv.guide.value.rewindFolder
    try {
        context.contentResolver.takePersistableUriPermission(uri, FolderAccess)
    } catch (_: RuntimeException) {
        // Some TV pickers return a URI without a persistable read/write grant.
        return false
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

internal val LocalRewindFolderPicker = compositionLocalOf<(() -> Unit)?> { null }

// Returning from DocumentsUI can replace the settings route with profile
// selection. The device-local folder grant must finish independently of it.
@Composable
internal fun ProvideRewindFolderPicker(content: @Composable () -> Unit) {
    val liveTv = koinInject<LiveTvExperiment>()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(LocalFolderPicker) { uri ->
        if (uri != null) scope.launch {
            checking = true
            try {
                val message = if (saveRewindFolder(context, liveTv, uri)) {
                    R.string.live_tv_rewind_folder_saved
                } else R.string.live_tv_rewind_folder_error
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } finally {
                checking = false
            }
        }
    }
    val launch: () -> Unit = {
        try {
            picker.launch(null)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.live_tv_rewind_picker_missing, Toast.LENGTH_LONG).show()
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.live_tv_rewind_picker_missing, Toast.LENGTH_LONG).show()
        }
    }
    CompositionLocalProvider(LocalRewindFolderPicker provides launch.takeUnless { checking }, content = content)
}

@Composable
private fun rewindFolderLabel(folder: String?): String {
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
    chooseFolder: (() -> Unit)?,
) {
    val context = LocalContext.current
    val modeFocus = remember { FocusRequester() }
    val mode = when {
        !guide.localTimeshift -> RewindMode.Off
        guide.storageRewind -> RewindMode.Storage
        else -> RewindMode.Memory
    }
    var choosingMode by remember { mutableStateOf(false) }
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
                    chooseFolder?.invoke()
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
            onClick = { chooseFolder?.invoke() },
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
