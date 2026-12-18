package org.siloserver.silo.tv.ui.screens.settings

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.tv.R

internal data class BackupTarget(val server: String, val account: String, val profile: String) {
    fun matches(active: AccountEntry?): Boolean =
        active != null && !active.needsSignIn && active.serverId == server &&
            active.localAccountId == account && active.profileId == profile
}

internal class BackupDocuments(
    val save: (ByteArray) -> Unit,
    val open: (BackupTarget) -> Unit,
    val selected: Pair<BackupTarget, Uri>?,
    val dismiss: () -> Unit,
)

internal val LocalBackupDocuments = compositionLocalOf<BackupDocuments?> { null }

private fun backupName(): String {
    val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT))
    return "Silora-Live-TV-$time.silora"
}

internal fun ContentResolver.readLiveTvBackup(uri: Uri): ByteArray {
    val input = openInputStream(uri) ?: throw IOException()
    return input.use(LiveTvBackupFile::read)
}

private fun ContentResolver.writeBackup(uri: Uri, encrypted: ByteArray) {
    val output = openOutputStream(uri, "wt") ?: throw IOException()
    output.use { it.write(encrypted) }
}

// Some TV document pickers cannot reach Save with the D-pad. Publish a new file in
// Downloads without broad storage permission, and never overwrite an older backup.
@RequiresApi(29)
internal suspend fun ContentResolver.saveLiveTvDownload(encrypted: ByteArray) {
    val entry = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, backupName())
        put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, entry) ?: throw IOException()
    try {
        writeBackup(uri, encrypted)
        // Cancel or an account change can dismiss the dialog while the provider is writing.
        currentCoroutineContext().ensureActive()
        val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        if (update(uri, publish, null, null) != 1) throw IOException()
    } catch (failure: Exception) {
        runCatching { delete(uri, null, null) }
        throw failure
    }
}

// The Android picker can send us back to Who's Watching. Only the encrypted file or
// a profile-scoped document reference may outlive the settings screen.
@Composable
internal fun ProvideLiveTvBackupPicker(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var outgoing by remember { mutableStateOf<ByteArray?>(null) }
    var opening by remember { mutableStateOf<BackupTarget?>(null) }
    var selected by remember { mutableStateOf<Pair<BackupTarget, Uri>?>(null) }
    fun notify(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = outgoing
        outgoing = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (bytes == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            notify(R.string.live_tv_backup_write_error)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.writeBackup(uri, bytes)
                }
                notify(R.string.live_tv_backup_saved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify(R.string.live_tv_backup_write_error)
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = opening
        opening = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (owner == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            notify(R.string.live_tv_backup_read_error)
        } else {
            selected = owner to uri
        }
    }
    val documents = BackupDocuments(
        save = { bytes ->
            outgoing = bytes
            try {
                save.launch(backupName())
            } catch (_: RuntimeException) {
                outgoing = null
                notify(R.string.live_tv_backup_picker_error)
            }
        },
        open = { owner ->
            opening = owner
            try {
                open.launch(arrayOf("*/*"))
            } catch (_: RuntimeException) {
                opening = null
                notify(R.string.live_tv_backup_picker_error)
            }
        },
        selected = selected,
        dismiss = { selected = null },
    )
    CompositionLocalProvider(LocalBackupDocuments provides documents, content = content)
}
