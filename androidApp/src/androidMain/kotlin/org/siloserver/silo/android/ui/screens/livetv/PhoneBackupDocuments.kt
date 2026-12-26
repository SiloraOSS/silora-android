package org.siloserver.silo.android.ui.screens.livetv

import android.content.ContentResolver
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.navigation.Route
import org.siloserver.silo.android.ui.navigation.Tab
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.ServerRegistry

internal data class PhoneBackupTarget(val server: String, val account: String, val profile: String) {
    fun matches(active: AccountEntry?) = active != null && !active.needsSignIn &&
        active.serverId == server && active.localAccountId == account && active.profileId == profile

    fun matches(store: LiveTvStore) = store.matchesOwner(server, account, profile)
}

internal class PhoneRestoreRequest(val target: PhoneBackupTarget, val file: Uri)

internal class PhoneBackupDocuments(
    val save: (ByteArray) -> Unit,
    val open: (PhoneBackupTarget) -> Unit,
    val selected: PhoneRestoreRequest?,
    val consume: () -> Unit,
)

// A file picker can replace Live TV with profile selection. Keep only ciphertext or
// a scoped document reference above navigation, never the password or unlocked data.
@Composable
internal fun rememberPhoneBackupDocuments(
    registry: ServerRegistry,
    tracker: ProfileAwayTracker,
    enabled: Boolean,
    route: String?,
    openLiveTv: () -> Unit,
): PhoneBackupDocuments {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var outgoing by remember { mutableStateOf<ByteArray?>(null) }
    var opening by remember { mutableStateOf<PhoneBackupTarget?>(null) }
    var pending by remember { mutableStateOf<PhoneRestoreRequest?>(null) }
    fun notify(message: Int) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = outgoing
        outgoing = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (bytes == null || uri.scheme != ContentResolver.SCHEME_CONTENT) {
            notify(R.string.phone_backup_write_error)
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    stream.use { it.write(bytes) }
                }
                notify(R.string.phone_backup_saved)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notify(R.string.phone_backup_write_error)
            }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val owner = opening
        opening = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (owner == null || uri.scheme != ContentResolver.SCHEME_CONTENT) notify(R.string.phone_backup_read_error)
        else pending = PhoneRestoreRequest(owner, uri)
    }
    val request = pending
    var selected: PhoneRestoreRequest? = null
    if (request != null) {
        val active by registry.activeAccount.collectAsState()
        val selecting by tracker.selectionRequired.collectAsState()
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        if (!enabled || active?.needsSignIn != false) {
            LaunchedEffect(request) { pending = null }
        } else if (!selecting && lifecycle == Lifecycle.State.RESUMED &&
            (route == Route.LiveTv.route || Tab.entries.any { it.route == route })) {
            when {
                !request.target.matches(active) -> LaunchedEffect(request) { pending = null }
                route != Route.LiveTv.route -> LaunchedEffect(request) { openLiveTv() }
                else -> selected = request
            }
        }
    }
    return PhoneBackupDocuments(
        save = { bytes ->
            outgoing = bytes
            try {
                val time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss", Locale.ROOT))
                save.launch("Silora-Live-TV-$time.silora")
            } catch (_: RuntimeException) {
                outgoing = null
                notify(R.string.phone_backup_picker_error)
            }
        },
        open = { target ->
            opening = target
            try {
                open.launch(arrayOf("*/*"))
            } catch (_: RuntimeException) {
                opening = null
                notify(R.string.phone_backup_picker_error)
            }
        },
        selected = selected,
        consume = { pending = null },
    )
}
