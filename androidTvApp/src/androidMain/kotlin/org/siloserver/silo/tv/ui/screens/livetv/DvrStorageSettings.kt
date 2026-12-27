package org.siloserver.silo.tv.ui.screens.livetv

import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LiveStorageUse
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrDestination
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPadding
import org.siloserver.silo.tv.dvr.DvrReviewToken
import org.siloserver.silo.tv.dvr.DvrSettings
import org.siloserver.silo.tv.dvr.DvrSpace
import org.siloserver.silo.tv.ui.components.TvTextInputDialog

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
) {
    val initial = remember { settings }
    var destination by remember { mutableStateOf(initial.destination ?: DvrDestination()) }
    var draft by remember { mutableStateOf(initial.padding) }
    val pinProtected = controls.pinProtected
    var lockedChoice by remember(pinProtected) { mutableStateOf<Boolean?>(null) }
    val recordWhileLocked = pinProtected && (lockedChoice ?: settings.recordWhileLocked)
    var attempt by remember { mutableIntStateOf(0) }
    var space by remember { mutableStateOf<DvrSpace?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    var pickerAvailable by remember { mutableStateOf(controls.pickerAvailable) }
    val choice = remember(controls) { DvrFolderChoice(controls) }
    DisposableEffect(choice) { onDispose { choice.close() } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            operation.run(onSuccess = {
                destination = DvrDestination(uri.toString())
                space = null
                attempt++
            }) { choice.select(uri) }
        }
    }
    LaunchedEffect(destination, attempt) {
        if (space == null) space = controls.space(destination)
    }
    val target = settings.copy(destination = destination, padding = draft, recordWhileLocked = recordWhileLocked)
    fun save(token: DvrReviewToken? = null) = operation.run(onSuccess = {
        choice.saved()
        onSaved()
    }) { controls.settings(target, token) }

    LaunchedEffect(operation.rejected) {
        // A first-use save may have raced a settings change while checking storage.
        if (operation.issue == DvrIssue.ReviewChanged) reviewing = true
    }

    if (reviewing) {
        DvrReviewPanel(controls, operation, target,
            onCancel = { reviewing = false }, onConfirm = { _, token -> save(token) })
        return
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
                        destination = next
                        space = checked
                        operation.issue = DvrIssue.None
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

    DvrPanel(stringResource(R.string.dvr_destination), stringResource(R.string.dvr_setup), operation, summary = {
        DvrHint(stringResource(R.string.dvr_local_hint))
        DvrHint(stringResource(when {
            destination.folder == null -> R.string.dvr_internal_hint
            destination.local?.default == true -> R.string.live_storage_usb_default_hint
            destination.usb -> R.string.dvr_usb_hint
            else -> R.string.live_storage_shared_hint
        }))
        val result = space
        when {
            result == null -> DvrHint(stringResource(R.string.dvr_checking))
            result.issue != DvrIssue.None -> DvrNotice(dvrIssueText(result.issue))
            else -> {
                DvrHint(stringResource(R.string.dvr_ready))
                DvrHint(result.available?.let { stringResource(R.string.dvr_available, dvrBytes(it)) }
                    ?: stringResource(R.string.dvr_unknown_space))
            }
        }
        if (pinProtected) DvrHint(stringResource(R.string.dvr_profile_privacy))
    }) { first ->
        DvrRow(stringResource(R.string.live_storage_change), icon = if (destination.usb) Icons.Filled.Usb else Icons.Filled.Storage,
            detail = destination.label(), first = first) {
            choosing = true
        }
        DvrRow(stringResource(R.string.dvr_check), icon = Icons.Filled.SdStorage, onClick = ::recheck)
        DvrPaddingRows(draft, onChange = { draft = it })
        if (pinProtected) {
            DvrRow(stringResource(R.string.dvr_record_while_locked), icon = Icons.Filled.Lock,
                selected = recordWhileLocked, detail = dvrLockedProfileDetail(recordWhileLocked)) {
                lockedChoice = !recordWhileLocked
            }
        }
        DvrRow(stringResource(R.string.dvr_save), icon = Icons.Filled.Check) {
            val current = controls.library.value.settings
            when {
                target.onlyRevokesPermission(current) -> reviewing = true
                space?.issue != DvrIssue.None -> recheck()
                pinProtected && current.recordWhileLocked != recordWhileLocked -> reviewing = true
                current.destination != null && current != target -> reviewing = true
                else -> save()
            }
        }
        DvrRow(stringResource(R.string.dvr_cancel), onClick = onCancel)
    }
}

@Composable
internal fun dvrLockedProfileDetail(enabled: Boolean) =
    stringResource(if (enabled) R.string.dvr_record_while_locked_on else R.string.dvr_record_while_locked_off)

@Composable
internal fun DvrPaddingRows(padding: DvrPadding, onChange: (DvrPadding) -> Unit) {
    DvrOffset(stringResource(R.string.dvr_early), padding.early, listOf(0, 1, 3, 5)) {
        onChange(padding.copy(early = it))
    }
    DvrOffset(stringResource(R.string.dvr_late_minutes), padding.late, listOf(0, 1, 3, 5, 10, 30)) {
        onChange(padding.copy(late = it))
    }
}

@Composable
private fun DvrOffset(title: String, value: Int, choices: List<Int>, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var custom by remember { mutableStateOf(false) }
    @Composable fun label(minutes: Int) = if (minutes == 0) stringResource(R.string.dvr_on_time)
        else stringResource(R.string.live_tv_duration_minutes, minutes)
    DvrRow(title, detail = label(value)) { open = true }
    if (open) DvrDialog(title, { open = false }) { first ->
        for (minutes in choices) {
            DvrRow(label(minutes), first = first.takeIf { minutes == value }, selected = minutes == value) {
                open = false
                onChange(minutes)
            }
        }
        DvrRow(stringResource(R.string.dvr_custom_minutes), first = first.takeIf { value !in choices },
            selected = value !in choices) {
            open = false
            custom = true
        }
    }
    if (custom) {
        var invalid by remember { mutableStateOf(false) }
        TvTextInputDialog(title, stringResource(R.string.dvr_custom_minutes), stringResource(R.string.dvr_save),
            initialValue = value.toString(), keyboardType = KeyboardType.Number,
            errorMessage = if (invalid) stringResource(R.string.dvr_minute_range) else null,
            onDismiss = { custom = false }, onConfirm = { text ->
                val number = text.toIntOrNull()
                if (number == null || number !in 0..1440) invalid = true else {
                    custom = false
                    onChange(number)
                }
            })
    }
}
