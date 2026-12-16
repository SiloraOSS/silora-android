package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction

/** What the player says when a source refused or ended a stream. */
@Composable
internal fun LiveRefusal.text(): String = when (this) {
    is LiveRefusal.Full -> stringResource(R.string.live_tv_stream_full, provider)
    is LiveRefusal.LowerPriority -> stringResource(R.string.live_tv_stream_priority, device)
    is LiveRefusal.ProviderDown -> stringResource(R.string.live_tv_stream_provider_down, provider)
    LiveRefusal.ServerBusy -> stringResource(R.string.live_tv_stream_server_busy)
    LiveRefusal.Unreachable -> stringResource(R.string.live_tv_ht_unreachable)
    LiveRefusal.Unpaired -> stringResource(R.string.live_tv_ht_pair_in_settings)
    LiveRefusal.CertificateChanged -> stringResource(R.string.live_tv_ht_certificate_changed)
    is LiveRefusal.TakenOver -> stringResource(R.string.live_tv_stream_taken_over, device)
    is LiveRefusal.Stopped -> listOfNotNull(stringResource(R.string.live_tv_stream_stopped, device), message)
        .joinToString(" ")
    is LiveRefusal.NoReplay -> message ?: stringResource(R.string.live_tv_no_replay)
    LiveRefusal.Failed -> stringResource(R.string.live_tv_unavailable)
}

@Composable
internal fun LiveNotice.text(): String = when (this) {
    is LiveNotice.TookOver -> stringResource(R.string.live_tv_stream_took_over, device)
    is LiveNotice.Fallback -> stringResource(
        if (down) R.string.live_tv_stream_fallback_down else R.string.live_tv_stream_fallback_full,
        channel, provider, from,
    )
}

/**
 * A full provider: who is using it, and a way to take over a stream this TV may take.
 * [takeOver] gets the chosen stream's lease.
 */
@Composable
internal fun LiveTakeoverDialog(
    full: LiveRefusal.Full,
    takeOver: (String) -> Unit,
    dismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val watching = full.inUse.map { stringResource(R.string.live_tv_stream_in_use, it.device, it.channel) }
    TvDialog(
        title = stringResource(R.string.live_tv_stream_full, full.provider),
        message = (watching + stringResource(R.string.live_tv_stream_take_over_hint)).joinToString("\n"),
        onDismissRequest = dismiss,
        modifier = modifier,
        actions = full.inUse.filter { it.canTakeOver }.map { use ->
            TvDialogAction(stringResource(R.string.live_tv_stream_take_over, use.device), onClick = { takeOver(use.leaseId) })
        } + TvDialogAction(stringResource(R.string.live_tv_stream_dont_take_over), onClick = dismiss),
    )
}
