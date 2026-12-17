package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome

private val feedQuality = Regex("""(?i)\b(?:4k|8k|uhd|fhd|hd|sd|2160p|1080[pi]|720p|hdr(?:10)?|hevc|60fps)\b""")
private val separators = Regex("""[\s|:()\[\]{}/_-]+""")
private val regionPrefix = Regex("""(?i)^(?:US|USA|UK|CA) """)

internal fun epgSearchName(name: String): String {
    val clean = separators.replace(feedQuality.replace(name, " "), " ").trim()
    return regionPrefix.replaceFirst(clean, "").ifBlank { name }
}

internal fun epgMatches(
    target: Long,
    query: String,
    channels: List<LiveChannel>,
    ids: Map<Long, String>,
): List<LiveChannel> {
    val term = query.trim()
    if (term.isEmpty()) return channels.filter { it.id != target }
    val tokens = term.split(Regex("""\s+"""))
    val exact = mutableListOf<LiveChannel>()
    val variants = mutableListOf<LiveChannel>()
    val other = mutableListOf<LiveChannel>()
    for (item in channels) {
        if (item.id == target) continue
        val id = ids[item.id]
        if (tokens.any { !item.name.contains(it, true) && id?.contains(it, true) != true }) continue
        when {
            item.name.equals(term, true) || id.equals(term, true) -> exact.add(item)
            epgSearchName(item.name).equals(term, true) -> variants.add(item)
            else -> other.add(item)
        }
    }
    return exact + variants + other
}

@Composable
internal fun AssignEpgDialog(channel: LiveChannel, source: PlaylistGuide, dismiss: () -> Unit) {
    val schedules = source.schedules
    val assigned = schedules.assignment(channel)
    val ids = schedules.guideIds
    val catalog = source.catalog
    val groups = remember(source.groups) { source.groups.orEmpty().associate { it.id to it.name } }
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(epgSearchName(channel.name)) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val search = remember { FocusRequester() }
    val clear = remember { FocusRequester() }
    val close = { if (!saving) dismiss() }
    fun save(item: LiveChannel?) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                schedules.assign(channel.key, item?.let { EpgAssignment(it.id, ids[it.id], it.name) })
                dismiss()
            } catch (_: LiveTvStorageFailure) {
                failed = true
                saving = false
            }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val type = MaterialTheme.typography
        val muted = TvPlayerChrome.Graphite
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(580.dp).height(432.dp).tvDialogSurface().dismissGuideDialogOnBack(close).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.live_tv_assign_epg), color = TvPlayerChrome.Paper, style = type.headlineSmall)
                    Text(channel.name + "  ·  " + source.playlist.name, color = muted, style = type.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    // With the keyboard closed the SHIELD can still send Right
                    // to the text cursor. Route it before the field consumes it.
                    Box(Modifier.weight(1f).onPreviewKeyEvent {
                        if (it.type != KeyEventType.KeyDown || it.key != Key.DirectionRight) return@onPreviewKeyEvent false
                        clear.requestFocus()
                        true
                    }) {
                        TvSelectToShowImeHost {
                            TvMarqueeField(
                                query, { query = it }, Icons.Filled.Search, stringResource(R.string.live_tv_epg_search),
                                focusRequester = search,
                                imeAction = ImeAction.Search,
                                onImeAction = {
                                    keyboard?.hide()
                                    focus.moveFocus(FocusDirection.Down)
                                },
                            )
                        }
                    }
                    EpgButton(Modifier.focusRequester(clear), onClick = {
                        search.requestFocus()
                        query = ""
                    }) { ink ->
                        Icon(Icons.Filled.Close, stringResource(R.string.live_tv_epg_clear), Modifier.size(19.dp), tint = ink)
                    }
                    if (assigned != null) {
                        EpgButton(onClick = { save(null) }) { ink ->
                            Text(stringResource(R.string.live_tv_epg_reset), style = type.labelLarge, color = ink)
                        }
                    }
                }
                val current = assigned?.name ?: stringResource(R.string.live_tv_epg_default)
                val id = assigned?.guideId ?: if (assigned == null) ids[channel.id] else null
                Text(stringResource(R.string.live_tv_epg_current, listOfNotNull(current, id).joinToString("  ·  ")),
                    color = muted, style = type.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                key(query) {
                    val matches by produceState<List<LiveChannel>?>(null, catalog, ids) {
                        if (catalog != null) value = withContext(Dispatchers.Default) {
                            epgMatches(channel.id, query, catalog, ids)
                        }
                    }
                    val results = matches
                    if (results.isNullOrEmpty()) {
                        val message = when {
                            source.catalogProblem != null -> R.string.live_tv_provider_error
                            results == null -> R.string.live_tv_loading
                            else -> R.string.live_tv_epg_empty
                        }
                        Text(stringResource(message), Modifier.weight(1f), color = muted, style = type.bodyMedium)
                    } else {
                        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            items(results, key = { it.id }) { item ->
                                val chosen = assigned?.streamId == item.id
                                val guideId = ids[item.id] ?: stringResource(R.string.live_tv_epg_stream, item.id)
                                EpgButton(Modifier.fillMaxWidth().semantics { selected = chosen }, { save(item) }) { ink ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(item.name, color = ink, style = type.titleMedium,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(listOfNotNull(groups[item.groupId], guideId).joinToString("  ·  "),
                                                color = ink.copy(alpha = .76f), style = type.bodyMedium,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (chosen) Icon(Icons.Filled.Check, null, tint = ink)
                                    }
                                }
                            }
                        }
                    }
                }
                Text(stringResource(if (failed) R.string.live_tv_storage_error else R.string.live_tv_epg_scope),
                    color = if (failed) TvPlayerChrome.StopText else muted, style = type.bodySmall)
            }
        }
        LaunchedEffect(Unit) { search.requestFocus() }
    }
}

@Composable
private fun EpgButton(modifier: Modifier = Modifier, onClick: () -> Unit, content: @Composable (Color) -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.background(if (focused) TvPlayerChrome.FocusFill else TvPlayerChrome.Selected, RoundedCornerShape(8.dp))
            .onFocusChanged { focused = it.isFocused }.clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        content(if (focused) TvPlayerChrome.Ink else TvPlayerChrome.Paper)
    }
}
