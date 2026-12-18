package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField

internal fun HouseTunerProblem.messageId() = when (this) {
    HouseTunerProblem.UNREACHABLE -> R.string.live_tv_ht_unreachable
    HouseTunerProblem.NOT_HOUSE_TUNER -> R.string.live_tv_ht_not_house_tuner
    HouseTunerProblem.CERTIFICATE_CHANGED -> R.string.live_tv_ht_certificate_changed
    HouseTunerProblem.UNPAIRED -> R.string.live_tv_ht_not_paired
    HouseTunerProblem.REVOKED -> R.string.live_tv_ht_revoked
    HouseTunerProblem.CLAIM_MISMATCH, HouseTunerProblem.SERVER -> R.string.live_tv_ht_server_error
}

/** The first source on this account: Xtream Codes or a House Tuner server. */
@Composable
internal fun FirstSource(
    store: LiveTvStore,
    onHouseTuner: () -> Unit,
    connectXtream: suspend (LivePlaylist) -> Unit,
) {
    var kind by remember { mutableStateOf<SourceKind?>(null) }
    when (kind) {
        null -> SourceKindChoice(R.string.live_tv_first_source) { kind = it }
        SourceKind.Xtream -> ProviderForm(null, connectXtream)
        SourceKind.HouseTuner -> Column(Modifier.width(468.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            HouseTunerAdd(store, emptyList(), onExisting = {}) { onHouseTuner() }
        }
    }
}

internal enum class SourceKind { Xtream, HouseTuner }

/** The protocol choice shown before adding a source. */
@Composable
internal fun SourceKindChoice(hint: Int, onChoose: (SourceKind) -> Unit) {
    val first = remember { FocusRequester() }
    Column(Modifier.width(468.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(hint), style = MaterialTheme.typography.bodyMedium)
        SetupButton(stringResource(R.string.live_tv_kind_xtream), first) { onChoose(SourceKind.Xtream) }
        SetupButton(stringResource(R.string.live_tv_kind_house_tuner)) { onChoose(SourceKind.HouseTuner) }
    }
    LaunchedEffect(Unit) { first.requestFocus() }
}

/**
 * Finds a House Tuner server, pairs this profile with it, and saves it as a new source.
 * A server that is already a source goes to [onExisting] with its index, so this profile
 * can pair with it there instead.
 */
@Composable
internal fun HouseTunerAdd(
    store: LiveTvStore,
    existing: List<LivePlaylist>,
    onExisting: (Int) -> Unit,
    onAdded: (List<LivePlaylist>) -> Unit,
) {
    var found by remember { mutableStateOf<FoundHouseTuner?>(null) }
    val server = found
    if (server == null) {
        HouseTunerFind { candidate ->
            val index = existing.indexOfFirst { it.key == LivePlaylist(candidate.login).key }
            if (index >= 0) onExisting(index) else found = candidate
        }
    } else {
        HouseTunerPair(store, server.login) { pairing ->
            onAdded(store.addHouseTuner(existing, LivePlaylist(server.login), pairing))
        }
    }
}

/** Lists the House Tuner servers on this network, or connects to a typed address. */
@Composable
private fun HouseTunerFind(onChoose: (FoundHouseTuner) -> Unit) {
    val finder = remember { HouseTunerFinder() }
    var scan by remember { mutableIntStateOf(0) }
    var servers by remember { mutableStateOf<List<FoundHouseTuner>?>(null) }
    var typing by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(scan) {
        servers = null
        servers = finder.scan()
    }
    val first = remember { FocusRequester() }
    Text(stringResource(R.string.live_tv_ht_setup), style = MaterialTheme.typography.bodyMedium)
    error?.let { Text(stringResource(it)) }
    if (typing) {
        val connect = remember { FocusRequester() }
        TvSelectToShowImeHost {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TvMarqueeField(address, { address = it }, Icons.Filled.Link, stringResource(R.string.live_tv_ht_address),
                    keyboardType = KeyboardType.Uri, focusRequester = first, enabled = !connecting,
                    imeAction = ImeAction.Done, onImeAction = { connect.requestFocus() })
                Button(
                    enabled = !connecting && normaliseHouseTunerAddress(address) != null,
                    modifier = Modifier.fillMaxWidth().focusRequester(connect),
                    onClick = {
                        connecting = true
                        error = null
                        scope.launch {
                            try {
                                onChoose(finder.probe(address))
                            } catch (failure: HouseTunerFailure) {
                                error = failure.problem.messageId()
                                connect.requestFocus()
                            } finally {
                                connecting = false
                            }
                        }
                    },
                ) { Text(stringResource(if (connecting) R.string.live_tv_loading else R.string.live_tv_connect)) }
            }
        }
    } else {
        val list = servers
        when {
            list == null -> Text(stringResource(R.string.live_tv_ht_finding))
            list.isEmpty() -> Text(stringResource(R.string.live_tv_ht_none))
            else -> list.forEachIndexed { index, server ->
                val host = server.login.server.toHttpUrl().host
                val label = if (server.standby) stringResource(R.string.live_tv_ht_backup, host) else host
                SetupButton(label, first.takeIf { index == 0 }) { onChoose(server) }
            }
        }
        if (list != null) SetupButton(stringResource(R.string.live_tv_ht_search_again)) { scan++ }
        SetupButton(stringResource(R.string.live_tv_ht_enter_address), first.takeIf { list.isNullOrEmpty() }) {
            error = null
            typing = true
        }
    }
    // [first] is always on screen: the address field, the first server, or Enter address.
    key(typing, servers?.size) {
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

/**
 * Registers this profile as a House Tuner device and waits for the admin to approve it,
 * showing the pairing code and the certificate's check code to compare.
 */
@Composable
internal fun HouseTunerPair(store: LiveTvStore, login: HouseTunerLogin, onPaired: suspend (HouseTunerPairing) -> Unit) {
    val client = remember(login) { HouseTunerClient(login) }
    var attempt by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(attempt) {
        code = null
        problem = null
        val model = listOfNotNull(Build.MODEL?.takeIf { it.isNotBlank() }, store.profileName?.takeIf { it.isNotBlank() })
            .joinToString(" · ").ifEmpty { "Silora TV" }
        try {
            val (deviceId, secret) = store.houseTunerDevice(login.lineupKey())
            while (true) {
                when (val reply = client.register(deviceId, secret, model)) {
                    is HouseTunerRegistration.Pending -> code = reply.pairingCode
                    is HouseTunerRegistration.Approved -> {
                        onPaired(HouseTunerPairing(deviceId, secret, reply.token, reply.name))
                        return@LaunchedEffect
                    }
                    HouseTunerRegistration.Revoked -> {
                        problem = R.string.live_tv_ht_revoked
                        return@LaunchedEffect
                    }
                }
                delay(3_000)
            }
        } catch (failure: HouseTunerFailure) {
            problem = failure.problem.messageId()
        } catch (_: LiveTvStorageFailure) {
            problem = R.string.live_tv_storage_error
        }
    }
    Text(stringResource(R.string.live_tv_ht_pair_steps), style = MaterialTheme.typography.bodyMedium)
    code?.let { Text(stringResource(R.string.live_tv_ht_pairing_code, it), style = MaterialTheme.typography.titleLarge) }
    Text(stringResource(R.string.live_tv_ht_check_code, login.checkCode), style = MaterialTheme.typography.titleMedium)
    val failed = problem
    if (failed == null) {
        Text(stringResource(if (code == null) R.string.live_tv_loading else R.string.live_tv_ht_waiting))
    } else {
        Text(stringResource(failed))
        val retry = remember { FocusRequester() }
        SetupButton(stringResource(R.string.live_tv_retry), retry) { attempt++ }
        LaunchedEffect(failed) { retry.requestFocus() }
    }
}

@Composable
private fun SetupButton(label: String, focus: FocusRequester? = null, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().then(focus?.let { Modifier.focusRequester(it) } ?: Modifier)) {
        Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
