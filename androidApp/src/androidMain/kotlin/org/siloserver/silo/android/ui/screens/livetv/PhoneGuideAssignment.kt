package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.epgMatches
import org.siloserver.silo.common.livetv.epgSearchName
import org.siloserver.silo.common.livetv.liveNamesFor

@Composable
internal fun PhoneGuideAssignment(
    catalog: PhoneLiveCatalog,
    guide: PlaylistGuide,
    channel: LiveChannel,
    onDismiss: () -> Unit,
) {
    val assigned = guide.schedules.assignment(channel)
    val ids = guide.schedules.guideIds
    val channels = guide.catalog
    val names = liveNamesFor(guide.key)
    val groups = remember(guide.groups, names.groups) {
        guide.groups.orEmpty().associate { it.id to (names.groups["group-${it.id}"] ?: it.name) }
    }
    var selected by remember(assigned) { mutableStateOf(assigned) }
    var query by remember { mutableStateOf(epgSearchName(channel.name)) }
    val current = selected
    ChannelEditorDialog(
        R.string.phone_live_assign_epg, (names.channels[channel.id] ?: channel.name) + " · " + guide.playlist.name,
        changed = current != assigned,
        onDismiss = onDismiss,
        onSave = { catalog.assignGuide(channel, current) },
    ) { enabled ->
        val focus = LocalFocusManager.current
        OutlinedTextField(
            query, { query = it }, singleLine = true, enabled = enabled,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            label = { Text(stringResource(R.string.phone_live_epg_search)) },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }, enabled = enabled) {
                    Icon(Icons.Rounded.Close, stringResource(R.string.phone_live_epg_clear))
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        )
        val sourceName = current?.let {
            names.channels[it.streamId] ?: guide.playlist.channelNames.display(it.name)
        } ?: names.channels[channel.id] ?: channel.name
        val sourceId = if (current != null) current.guideId else ids[channel.id]
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.phone_live_epg_current, listOfNotNull(sourceName, sourceId).joinToString(" · ")),
                modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = liveAccent)
            if (current != null) TextButton(enabled = enabled, onClick = { selected = null }) {
                Text(stringResource(R.string.phone_live_epg_default))
            }
        }
        HorizontalDivider(color = liveRule)
        key(query, channels, ids) {
            val matches by produceState<List<LiveChannel>?>(null) {
                if (channels != null) {
                    delay(150)
                    value = withContext(Dispatchers.Default) { epgMatches(channel.id, query, channels, ids, names.channels) }
                }
            }
            val results = matches
            LazyColumn(Modifier.weight(1f)) {
                item {
                    Text(stringResource(R.string.phone_live_epg_scope),
                        Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when {
                    results == null && guide.catalogProblem == null -> item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    results.isNullOrEmpty() -> item {
                        Text(stringResource(if (channels == null) R.string.phone_live_group_unavailable
                            else R.string.phone_live_empty_search), Modifier.padding(16.dp))
                    }
                    else -> items(results, key = { it.id }) { item ->
                        val chosen = item.id == current?.streamId
                        val id = ids[item.id]
                        Row(Modifier.fillMaxWidth().selectable(chosen, enabled, Role.RadioButton) {
                            focus.clearFocus()
                            selected = EpgAssignment(item.id, id, item.providerName)
                        }.padding(horizontal = 16.dp).heightIn(min = 64.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            RadioButton(chosen, onClick = null, enabled = enabled)
                            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                                Text(names.channels[item.id] ?: item.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge)
                                val stream = id ?: stringResource(R.string.phone_live_epg_stream, item.id)
                                Text(listOfNotNull(groups[item.groupId], stream).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        HorizontalDivider(color = liveRule)
                    }
                }
            }
        }
    }
}
