package org.siloserver.silo.tv.ui.screens.livetv

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.MaterialTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LiveStorageUse
import org.siloserver.silo.common.livetv.liveVolumes
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrReviewToken
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.DvrSpace
import org.siloserver.silo.tv.ui.components.TvTextInputDialog
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import org.siloserver.silo.tv.ui.screens.settings.DvrSettingsRows
import org.siloserver.silo.tv.ui.screens.settings.PickerOption
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow
import org.siloserver.silo.tv.ui.screens.settings.TvSettingsPickerSheet

// Some TV pickers open a tree grant without the "Use this folder" action.
// Supply the folder's document URI as the starting location, never as the grant.
internal fun dvrPickerStart(tree: Uri?): Uri? {
    if (tree == null || tree.scheme != "content") return null
    val authority = tree.authority?.takeIf { it.isNotBlank() } ?: return null
    return try {
        val id = DocumentsContract.getTreeDocumentId(tree)
        if (id.isBlank()) null else DocumentsContract.buildDocumentUri(authority, id)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** The system picker can outlive this screen. Keep a grant only when
 * this draft still exists and has accepted the completed write probe. */
internal class DvrFolderChoice(private val controls: DvrControls) {
    private var closed = false
    private var selected: Uri? = null

    suspend fun select(uri: Uri): DvrIssue {
        if (closed) return DvrIssue.Authorization
        try {
            val issue = controls.persist(uri)
            if (closed) return DvrIssue.Authorization
            if (issue == DvrIssue.None && selected != uri) {
                discard()
                selected = uri
            }
            return issue
        } finally {
            // A cancellation can race a successful blocking provider call.
            if (uri != selected) controls.abandon(uri)
        }
    }

    fun saved() { selected = null }
    fun discard() {
        selected?.let(controls::abandon)
        selected = null
    }
    fun close() {
        closed = true
        discard()
    }
}

@Composable
internal fun DvrSettingsScreen(
    controls: DvrControls,
    settings: DvrSettings,
    operation: DvrOperation,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
    inline: Boolean = false,
) {
    val initial = remember { settings }
    var folderDraft by remember { mutableStateOf(initial.destination ?: DvrDestination()) }
    val destination = if (inline) settings.destination ?: DvrDestination() else folderDraft
    var draft by remember { mutableStateOf(initial.padding) }
    val pinProtected = controls.pinProtected
    var lockedChoice by remember(pinProtected) { mutableStateOf<Boolean?>(null) }
    val recordWhileLocked = pinProtected && (lockedChoice ?: settings.recordWhileLocked)
    var attempt by remember { mutableIntStateOf(0) }
    var space by remember(destination) { mutableStateOf<DvrSpace?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DvrSettings?>(null) }
    var pickerAvailable by remember { mutableStateOf(controls.pickerAvailable) }
    val choice = remember(controls) { DvrFolderChoice(controls) }
    DisposableEffect(choice) { onDispose { choice.close() } }
    // Inline rows always show committed values. Keep the proposal separate so
    // cancelling a review also discards its pending folder grant.
    val target = if (inline) settings
        else settings.copy(destination = destination, padding = draft, recordWhileLocked = recordWhileLocked)
    fun saved() {
        choice.saved()
        pending = null
        if (!inline) onSaved()
    }
    fun save(proposal: DvrSettings, token: DvrReviewToken? = null) {
        operation.run(onSuccess = ::saved) { controls.settings(proposal, token) }
    }
    fun applySelection(next: DvrSettings) {
        operation.issue = DvrIssue.None
        if (next == settings) {
            choice.discard()
            return
        }
        if (next.recordWhileLocked != settings.recordWhileLocked) {
            pending = next
            return
        }
        operation.run {
            // The token binds this check to the serialized write. A new timer
            // appearing during storage I/O must never be moved silently.
            if (controls.library.value.settings != settings) return@run DvrIssue.ReviewChanged
            val preview = controls.review(next)
            if (preview.changed > 0) {
                pending = next
                return@run DvrIssue.None
            }
            if (preview.issue != DvrIssue.None) return@run preview.issue
            val token = preview.token ?: return@run DvrIssue.ReviewChanged
            if (controls.library.value.settings != settings) return@run DvrIssue.ReviewChanged
            val result = controls.settings(next, token)
            if (result == DvrIssue.None) choice.saved()
            result
        }
    }
    fun selectFolder(next: DvrDestination) {
        if (inline) applySelection(target.copy(destination = next)) else folderDraft = next
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            operation.run(onSuccess = { selectFolder(DvrDestination(uri.toString())) }) { choice.select(uri) }
        }
    }
    LaunchedEffect(destination, attempt) {
        space = controls.space(destination)
    }
    LaunchedEffect(operation.rejected) {
        if (pending == null) {
            if (inline) choice.discard()
            else if (operation.issue == DvrIssue.ReviewChanged) pending = target
        }
    }

    val proposal = pending
    if (proposal != null) {
        val cancelReview = {
            if (!operation.busy) {
                if (inline) choice.discard()
                operation.issue = DvrIssue.None
                pending = null
            }
        }
        @Composable fun Review() {
            DvrReviewPanel(controls, operation, proposal,
                onCancel = cancelReview, onConfirm = { _, token -> save(proposal, token) })
        }
        if (!inline) {
            Review()
            return
        }
        // Leave the edited row mounted underneath so it regains focus on either outcome.
        TvNavigationDialog(cancelReview, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
                .onPreviewKeyEvent { operation.busy }.dismissGuideDialogOnBack(cancelReview)) {
                Review()
            }
        }
    }

    if (choosing) {
        LiveStoragePicker(
            use = LiveStorageUse.Recordings,
            current = if (destination.folder == null) LiveFolder.Internal else destination.local,
            systemSelected = destination.tree != null,
            onSystemPicker = if (!pickerAvailable) null else ({
                try {
                    picker.launch(dvrPickerStart(destination.tree?.let(Uri::parse)))
                } catch (_: ActivityNotFoundException) {
                    pickerAvailable = false
                    operation.issue = DvrIssue.Drive
                } catch (_: SecurityException) {
                    operation.issue = DvrIssue.Drive
                }
            }),
            onDismiss = { choosing = false },
            onChoose = { folder ->
                val next = DvrDestination(folder.takeUnless { it == LiveFolder.Internal }?.key)
                val checked = controls.space(next)
                when (checked.issue) {
                    DvrIssue.None -> {
                        choice.discard()
                        operation.issue = DvrIssue.None
                        selectFolder(next)
                        if (next == destination) space = checked
                        null
                    }
                    DvrIssue.NoSpace -> R.string.dvr_no_space
                    DvrIssue.Authorization -> R.string.dvr_unauthorized
                    else -> if (folder.default) R.string.live_storage_unavailable else R.string.live_storage_denied
                }
            },
        )
    }
    fun recheck() {
        operation.issue = DvrIssue.None
        space = null
        attempt++
    }
    fun submit() {
        val current = controls.library.value.settings
        when {
            target.onlyRevokesPermission(current) -> pending = target
            space?.issue != DvrIssue.None -> recheck()
            pinProtected && current.recordWhileLocked != recordWhileLocked -> pending = target
            current.destination != null && current != target -> pending = target
            else -> save(target)
        }
    }
    if (inline) {
        // A probe of the suggested internal folder does not select a destination.
        DvrSettingsRows(settings, space, pinProtected, enabled = true,
            onChoose = { choosing = true }, onCheck = ::recheck,
            onPadding = { applySelection(target.copy(padding = it)) },
            onLocked = { applySelection(target.copy(recordWhileLocked = it)) })
        return
    }

    DvrPanel(stringResource(R.string.dvr_destination), stringResource(R.string.dvr_setup), operation, summary = {
        DvrHint(stringResource(R.string.dvr_local_hint))
        DvrHint(destination.storageHint())
        val result = space
        when {
            result == null -> DvrHint(stringResource(R.string.dvr_checking))
            result.issue != DvrIssue.None -> DvrNotice(dvrIssueText(result.issue))
            else -> {
                DvrHint(stringResource(R.string.dvr_ready))
                DvrHint(result.availableLabel())
            }
        }
        if (pinProtected) DvrHint(stringResource(R.string.dvr_profile_privacy))
    }, footer = { DvrSaveCancel(onCancel) { submit() } }) { first ->
        DvrRow(stringResource(R.string.live_storage_change), icon = if (destination.usb) Icons.Filled.Usb else Icons.Filled.Storage,
            detail = destination.label(), first = first, opens = true) {
            choosing = true
        }
        DvrRow(stringResource(R.string.dvr_check), icon = Icons.Filled.SdStorage, onClick = ::recheck)
        DvrDivider()
        DvrPaddingRows(draft, onChange = { draft = it })
        if (pinProtected) {
            DvrRow(stringResource(R.string.dvr_record_while_locked), icon = Icons.Filled.Lock,
                selected = recordWhileLocked, detail = dvrLockedProfileDetail(recordWhileLocked)) {
                lockedChoice = !recordWhileLocked
            }
        }
    }
}

@Composable
internal fun DvrDestination.storageHint() = stringResource(when {
    folder == null -> R.string.dvr_internal_hint
    local?.default == true -> R.string.live_storage_usb_default_hint
    usb -> R.string.dvr_usb_hint
    else -> R.string.live_storage_shared_hint
})

@Composable
internal fun DvrSpace.availableLabel() = available?.let { stringResource(R.string.dvr_available, dvrBytes(it)) }
    ?: stringResource(R.string.dvr_unknown_space)

/** Browsing must not run the Settings write test or substitute internal space for a missing drive. */
@Composable
internal fun dvrStorageSummary(destination: DvrDestination?): String? {
    if (destination == null) return null
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val volume = destination.volume
    var space by remember(volume) { mutableStateOf<DvrSpace?>(null) }
    LaunchedEffect(lifecycle, context, volume) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val bytes = withContext(Dispatchers.IO) {
                    runCatching {
                        if (volume == LiveFolder.PRIMARY) StatFs(context.noBackupFilesDir.absolutePath).availableBytes
                        else liveVolumes(context).singleOrNull { it.id == volume }?.availableBytes()
                    }.getOrNull()
                }
                space = DvrSpace(bytes)
                delay(60_000)
            }
        }
    }
    val name = stringResource(if (volume == LiveFolder.PRIMARY) R.string.dvr_internal else R.string.live_storage_usb)
    return space?.let { stringResource(R.string.dvr_source, name, it.availableLabel()) } ?: name
}

@Composable
internal fun dvrLockedProfileDetail(enabled: Boolean) =
    stringResource(if (enabled) R.string.dvr_record_while_locked_on else R.string.dvr_record_while_locked_off)

@Composable
internal fun DvrPaddingRows(
    padding: DvrPadding,
    inSettings: Boolean = false,
    enabled: Boolean = true,
    onChange: (DvrPadding) -> Unit,
) {
    DvrOffset(stringResource(R.string.dvr_early), padding.early, listOf(0, 1, 3, 5),
        inSettings, enabled, R.string.dvr_early_hint) {
        onChange(padding.copy(early = it))
    }
    DvrOffset(stringResource(R.string.dvr_late_minutes), padding.late, listOf(0, 1, 3, 5, 10, 30),
        inSettings, enabled, R.string.dvr_late_hint) {
        onChange(padding.copy(late = it))
    }
}

@Composable
private fun DvrOffset(
    title: String,
    value: Int,
    choices: List<Int>,
    inSettings: Boolean,
    enabled: Boolean,
    help: Int,
    onChange: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    @Composable fun label(minutes: Int) = if (minutes == 0) stringResource(R.string.dvr_on_time)
        else stringResource(R.string.live_tv_duration_minutes, minutes)
    fun select(minutes: Int?) {
        open = false
        if (minutes == null) custom = true else onChange(minutes)
    }
    if (inSettings) {
        SettingsValueRow(title, label(value), onClick = { open = true }, enabled = enabled)
        if (open) TvSettingsPickerSheet(
            title = title,
            options = choices.map { PickerOption(it.toString(), label(it)) } +
                PickerOption("custom", stringResource(R.string.dvr_custom_minutes)),
            selectedId = if (value in choices) value.toString() else "custom",
            onSelect = { select(it.toIntOrNull()) },
            onDismiss = { open = false },
        )
    } else DvrRow(title, detail = label(value), inline = true, help = stringResource(help)) { open = true }
    if (open && !inSettings) DvrEditorDialog(title, { open = false }, summary = { DvrHint(stringResource(help)) }) { first ->
        for (minutes in choices) {
            DvrRow(label(minutes), first = first.takeIf { minutes == value }, selected = minutes == value) {
                select(minutes)
            }
        }
        DvrRow(stringResource(R.string.dvr_custom_minutes), first = first.takeIf { value !in choices },
            selected = value !in choices) {
            select(null)
        }
    }
    if (custom) {
        var invalid by remember { mutableStateOf(false) }
        fun confirm(text: String) {
            val number = text.toIntOrNull()
            if (number == null || number !in 0..1440) invalid = true else {
                custom = false
                onChange(number)
            }
        }
        val error = if (invalid) stringResource(R.string.dvr_minute_range) else null
        if (inSettings) {
            TvTextInputDialog(title, stringResource(R.string.dvr_custom_minutes), stringResource(R.string.dvr_save),
                initialValue = value.toString(), keyboardType = KeyboardType.Number, errorMessage = error,
                onDismiss = { custom = false }, onConfirm = ::confirm)
        } else {
            DvrTextEditor(title, value.toString(), { custom = false }, KeyboardType.Number, error, ::confirm)
        }
    }
}
