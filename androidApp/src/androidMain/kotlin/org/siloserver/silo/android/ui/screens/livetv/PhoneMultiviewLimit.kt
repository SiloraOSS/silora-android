package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewSources

@Composable
internal fun PhoneMultiviewLimit(
    sources: MultiviewSources,
    playlist: String,
    playing: List<LiveChannel>,
    onDismiss: () -> Unit,
) {
    if (playlist !in sources.keys) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val changes = rememberPlaylistChanges()
    val verified = sources.guide(playlist).verifiedConnections
    // Missing usage on a third or fourth add can also open this dialog.
    // A confirmed limit must still cover the channels playing on aliases.
    val minimum = sources.occupiedChannels(playlist, playing).size.coerceAtLeast(1)
    var count by remember(playlist, verified, minimum) { mutableIntStateOf(maxOf(verified ?: 1, minimum)) }
    val label = stringResource(R.string.phone_live_playlist_connection_limit)
    val cancel = { if (!changes.busy) onDismiss() }
    fun save(limit: Int?) = changes.run {
        sources.saveLimit(playlist, limit)
        onDismiss()
    }
    MultiviewDialog(
        onDismissRequest = cancel,
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(sources.name(playlist), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.phone_mv_picker_limit_help))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (count > minimum) count-- }, enabled = count > minimum && !changes.busy) {
                        Icon(Icons.Rounded.Remove, stringResource(CommonR.string.player_menu_decrease, label))
                    }
                    Text(pluralStringResource(R.plurals.phone_mv_picker_connections, count, count),
                        Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { if (count < Int.MAX_VALUE) count++ }, enabled = count < Int.MAX_VALUE && !changes.busy) {
                        Icon(Icons.Rounded.Add, stringResource(CommonR.string.player_menu_increase, label))
                    }
                }
                changes.error?.let { error ->
                    Text(stringResource(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(count) }, enabled = !changes.busy) {
                Text(stringResource(R.string.phone_mv_picker_confirm))
            }
        },
        dismissButton = {
            Row {
                if (verified != null && minimum == 1) TextButton(onClick = { save(null) }, enabled = !changes.busy) {
                    Text(stringResource(R.string.phone_mv_picker_reset))
                }
                TextButton(onClick = cancel, enabled = !changes.busy) { Text(stringResource(CommonR.string.common_cancel)) }
            }
        },
    )
}
