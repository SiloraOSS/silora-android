package org.siloserver.silo.tv.ui.screens.settings

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.livetv.hasLivePicker

private const val BACKUP_MIME = "application/octet-stream"

internal fun Context.hasBackupPicker(save: Boolean): Boolean = hasLivePicker(
    if (save) ActivityResultContracts.CreateDocument(BACKUP_MIME).createIntent(this, DEFAULT_BACKUP_NAME)
    else ActivityResultContracts.OpenDocument().createIntent(this, arrayOf("*/*")),
)

internal data class BackupTarget(val server: String, val account: String, val profile: String) {
    fun matches(active: AccountEntry?): Boolean =
        active != null && !active.needsSignIn && active.serverId == server &&
            active.localAccountId == account && active.profileId == profile
}

internal sealed interface BackupSource {
    fun read(context: Context): ByteArray
}

internal data class BackupDocument(val uri: Uri) : BackupSource {
    override fun read(context: Context) = context.contentResolver.readLiveTvBackup(uri)
}

// A null source means the viewer must confirm a lookup in Downloads.
internal data class BackupRequest(val target: BackupTarget, val source: BackupSource?, val missingPicker: Boolean = false) {
    constructor(target: BackupTarget, uri: Uri) : this(target, BackupDocument(uri))
}

internal fun Context.grantedBackupUri(intent: Intent): Uri? {
    if (intent.action != Intent.ACTION_VIEW || intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null
    val uri = intent.data ?: return null
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrBlank()) return null
    // An explicit launch must not turn Silora's existing storage access into a grant.
    return uri.takeIf {
        checkUriPermission(it, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED
    }
}

internal class BackupDocuments(
    val save: (ByteArray) -> Unit,
    val open: (BackupTarget) -> Unit,
    val local: (BackupTarget, LocalBackupFile) -> Unit,
    val downloads: (BackupTarget) -> Unit,
    val selected: BackupRequest?,
    val dismiss: () -> Unit,
)

internal val LocalBackupDocuments = compositionLocalOf<BackupDocuments?> { null }

internal fun ContentResolver.readLiveTvBackup(uri: Uri): ByteArray {
    val input = openInputStream(uri) ?: throw IOException()
    return input.use(LiveTvBackupFile::read)
}

internal fun ContentResolver.writeBackup(uri: Uri, encrypted: ByteArray) {
    val output = openOutputStream(uri, "wt") ?: throw IOException()
    output.use { it.write(encrypted) }
}

// The Android picker can send us back to Who's Watching. Only the encrypted file or
// a profile-scoped document reference may outlive the settings screen.
@Composable
internal fun ProvideLiveTvBackupPicker(
    incoming: BackupRequest? = null,
    consume: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var outgoing by remember { mutableStateOf<ByteArray?>(null) }
    var opening by remember { mutableStateOf<BackupTarget?>(null) }
    var selected by remember { mutableStateOf<BackupRequest?>(null) }
    fun notify(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    LaunchedEffect(incoming) {
        val uri = (incoming?.source as? BackupDocument)?.uri ?: return@LaunchedEffect
        try {
            val name = withContext(Dispatchers.IO) { context.contentResolver.backupDisplayName(uri) }
            if (isBackupName(name) && selected == null && opening == null) {
                selected = incoming
            } else {
                notify(R.string.live_tv_backup_read_error)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            notify(R.string.live_tv_backup_read_error)
        }
        consume()
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(BACKUP_MIME)) { uri ->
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
            selected = BackupRequest(owner, uri)
        }
    }
    val documents = BackupDocuments(
        save = { bytes ->
            outgoing = bytes
            try {
                save.launch(datedBackupName())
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
                if (Build.VERSION.SDK_INT >= 29) selected = BackupRequest(owner, null, missingPicker = true)
                else notify(R.string.live_tv_backup_picker_error)
            }
        },
        local = { owner, file ->
            if (opening == null && selected == null) selected = BackupRequest(owner, file)
        },
        downloads = { owner -> selected = BackupRequest(owner, null) },
        selected = selected,
        dismiss = { selected = null },
    )
    CompositionLocalProvider(LocalBackupDocuments provides documents, content = content)
}
