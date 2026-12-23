package org.siloserver.silo.android.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Newspaper
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SentimentSatisfiedAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsBasketball
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.NumberFormat
import kotlinx.coroutines.flow.first
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SiloGroupedCell
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.UiWordmark
import org.siloserver.silo.common.ui.theme.palette

internal const val AllChannels = "all"
internal const val RecentChannels = "recent"
internal const val FavoriteChannels = "favorites"
internal val PhonePlaylistGroup.browseKey get() = "${playlist.key}:${group.id}"
internal val LiveHomeWidth = 800.dp

internal val liveAccent @Composable get() = LocalUiStyle.current.palette?.link ?: MaterialTheme.colorScheme.primary
internal val liveRule @Composable get() = LocalUiStyle.current.palette?.border?.copy(alpha = .56f)
    ?: MaterialTheme.colorScheme.outline
internal val liveProgress @Composable get() =
    LocalUiStyle.current.palette?.let { it.watchProgressFill ?: it.focusOutline } ?: MaterialTheme.colorScheme.primary

/** Keep the lazy state out of the saved instance bundle and outside each provider's payload. */
@Composable
internal fun rememberLiveList(
    index: Int,
    offset: Int,
    partial: Boolean,
    rows: List<LiveChannel>? = null,
    save: (Int, Int) -> Unit,
): LazyListState {
    // Each playlist arrives independently. A short first list can clamp a saved position
    // or put another playlist at that index. Keep it usable without saving that layout.
    val restoring = remember { partial && (index != 0 || offset != 0) }
    var scrolled by remember { mutableStateOf(false) }
    val restoreNow = restoring && !partial && !scrolled
    // A reordered channel list should stay at its saved position. Anchoring
    // the old top channel by ID can hide rows the viewer just moved above it.
    val list = remember(restoreNow, rows) { LazyListState(index, offset) }
    LaunchedEffect(list) {
        if (restoring && !restoreNow) {
            // An intentional scroll takes priority over a pending bookmark.
            snapshotFlow { list.isScrollInProgress }.first { it }
            scrolled = true
        }
        snapshotFlow {
            if (list.isScrollInProgress || list.layoutInfo.totalItemsCount == 0) null
            else list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }.collect { point -> if (point != null) save(point.first, point.second) }
    }
    return list
}

@Composable
internal fun PhoneLiveHome(
    catalog: PhoneLiveCatalog,
    browse: PhoneBrowse,
    onSettings: () -> Unit,
    onManage: () -> Unit,
) {
    val selected = browse.playlist
    val enabled = catalog.playlists.filter { it.enabled }
    val sources = if (selected == null) catalog.guides.values else listOfNotNull(catalog.guides[selected])
    val loading = sources.any { it.catalog == null && it.catalogProblem == null }
    val failed = sources.any { it.catalogProblem != null } ||
        enabled.any { (selected == null || it.key == selected) && it.key !in catalog.guides }
    val channels = catalog.channels(selected)
    val groups = catalog.channelGroups
    var groupAction by remember(groups.sections.keys) { mutableStateOf<PhoneGroupAction?>(null) }
    fun manageGroups() {
        // The combined layout only owns its two shortcuts. Start with the first
        // provider when managing a list of channels from multiple playlists.
        val owner = selected?.takeIf { it in catalog.readers } ?: catalog.readers.keys.firstOrNull()
        groupAction = PhoneGroupAction.Manage(owner)
    }
    groupAction?.let { action ->
        PhoneGroupManagement(catalog, action, onAction = { groupAction = it })
    }
    Column(Modifier.widthIn(max = LiveHomeWidth).fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 5.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            UiWordmark(R.drawable.silo_wordmark, Modifier.size(144.dp, 48.dp), useHeaderArtwork = true)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = browse::search, enabled = channels.isNotEmpty()) {
                Icon(Icons.Rounded.Search, stringResource(R.string.phone_live_search))
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Rounded.Settings, stringResource(R.string.phone_live_settings))
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 19.dp, end = 16.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(stringResource(R.string.phone_live_title), Modifier.weight(1f), fontSize = 30.sp,
                lineHeight = 35.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.8).sp)
            if (enabled.isNotEmpty()) PlaylistPicker(enabled, selected, browse::select, onManage,
                onGroups = if (catalog.readers.isEmpty()) null else ::manageGroups)
        }
        if (enabled.isEmpty()) {
            val first = catalog.playlists.isEmpty()
            PhoneLiveMessage(
                if (first) R.string.phone_live_welcome else R.string.phone_live_no_enabled,
                if (first) R.string.phone_live_welcome_detail else R.string.phone_live_no_enabled_detail,
                if (first) R.string.phone_live_playlist_add else R.string.phone_live_manage,
                onManage,
            )
            return@Column
        }
        if (loading && channels.isEmpty()) {
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
            Text(stringResource(R.string.phone_live_get_channels), Modifier.padding(20.dp))
            return@Column
        }
        if (failed) {
            TextButton(onClick = onManage, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.phone_live_catalog_unavailable), color = liveAccent)
            }
        }
        key(selected) {
            val mark = browse.position
            val rows = groups.rows(selected)
            // Keep leading shortcuts in the original card. A shortcut moved below
            // a provider group follows that group in the ordered list instead.
            val shortcuts = remember(rows) { rows.takeWhile { it.entry == null } }
            val remaining = remember(rows) { rows.drop(shortcuts.size) }
            val list = rememberLiveList(
                mark.homeIndex, mark.homeOffset,
                partial = sources.any { it.catalog == null },
            ) { index, offset ->
                browse.update(browse.position.copy(homeIndex = index, homeOffset = offset))
            }
            val recent = catalog.recentChannels(selected)
            val favorites = catalog.favoriteChannels(selected)
            val multiple = selected == null && enabled.size > 1
            @Composable
            fun ChannelGroupRow(row: PhoneGroup, first: Boolean) {
                val entry = row.entry
                GroupRow(
                    row.title(), entry?.channels?.size ?: if (row.key == AllChannels) channels.size else favorites.size,
                    row.icon(), current = mark.group == row.browseKey, first = first,
                    detail = entry?.playlist?.name?.takeIf { multiple },
                    onHold = { groupAction = PhoneGroupAction.Menu(row) },
                ) { browse.open(row.browseKey) }
            }
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), state = list) {
                item("shortcuts") {
                    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(SiloGroupedCell)) {
                        shortcuts.firstOrNull()?.let { ChannelGroupRow(it, first = true) }
                        GroupRow(stringResource(R.string.phone_live_recent), recent.size, Icons.Rounded.History,
                            current = mark.group == RecentChannels, first = shortcuts.isEmpty()) {
                            browse.open(RecentChannels)
                        }
                        shortcuts.getOrNull(1)?.let { ChannelGroupRow(it, first = false) }
                        GroupRow(stringResource(CommonR.string.sports_guide), null, Icons.Rounded.EmojiEvents,
                            current = false, onClick = browse::openSports)
                    }
                }
                if (catalog.readers.isNotEmpty()) {
                    item("section") {
                        Row(Modifier.fillMaxWidth().padding(start = 3.dp, top = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.phone_live_group_title), Modifier.weight(1f),
                                fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = (-.3).sp)
                            TextButton(onClick = ::manageGroups) {
                                Text(stringResource(R.string.phone_live_groups_manage_short), color = liveAccent)
                            }
                        }
                        if (remaining.isEmpty() && groups.hasHiddenGroups(selected)) {
                            Text(stringResource(R.string.phone_live_groups_hidden), Modifier.padding(4.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    itemsIndexed(remaining, key = { _, row -> row.browseKey }) { index, row ->
                        val top = if (index == 0) 16.dp else 0.dp
                        val bottom = if (index == remaining.lastIndex) 16.dp else 0.dp
                        Column(Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)).background(SiloGroupedCell)) {
                            ChannelGroupRow(row, first = index == 0)
                        }
                    }
                }
                item("end") { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
internal fun favoritesLabel(playlist: String?) =
    stringResource(if (playlist == null) R.string.phone_live_all_favorites else R.string.phone_live_favorites)

@Composable
internal fun PlaylistPicker(
    enabled: List<LivePlaylist>,
    selection: String?,
    select: (String?) -> Unit,
    onManage: (() -> Unit)? = null,
    onGroups: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.widthIn(max = 178.dp)) {
        Box(Modifier.clip(CircleShape).clickable { open = true }.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
            Row(
                Modifier.background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(enabled.find { it.key == selection }?.name ?: stringResource(R.string.phone_live_all_playlists),
                    Modifier.weight(1f, fill = false), color = liveAccent, fontSize = 14.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.KeyboardArrowDown, stringResource(R.string.phone_live_pick_playlist), Modifier.size(18.dp), liveAccent)
            }
        }
        DropdownMenu(open, { open = false }) {
            for (entry in listOf(null) + enabled) {
                DropdownMenuItem(
                    text = { Text(entry?.name ?: stringResource(R.string.phone_live_all_playlists), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    onClick = { open = false; select(entry?.key) },
                    trailingIcon = { if (entry?.key == selection) Icon(Icons.Rounded.Check, null) },
                )
            }
            if (onManage != null) {
                HorizontalDivider(color = liveRule)
                if (onGroups != null) DropdownMenuItem(
                    text = { Text(stringResource(R.string.phone_live_groups_manage)) },
                    onClick = { open = false; onGroups() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.phone_live_manage)) },
                    onClick = { open = false; onManage() },
                )
            }
        }
    }
}

@Composable
private fun GroupRow(
    name: String,
    count: Int?,
    icon: ImageVector,
    current: Boolean,
    first: Boolean = false,
    detail: String? = null,
    onHold: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    if (!first) HorizontalDivider(Modifier.padding(start = 51.dp), color = liveRule)
    Row(
        Modifier.fillMaxWidth().semantics { selected = current }
            .combinedClickable(onClick = onClick, onLongClick = onHold,
                onLongClickLabel = if (onHold != null) stringResource(R.string.phone_live_groups_manage) else null)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(21.dp), MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(horizontal = 13.dp).weight(1f)) {
            Text(name, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (count != null) Text(NumberFormat.getIntegerInstance().format(count),
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.padding(start = 6.dp).size(17.dp),
            tint = if (current) liveAccent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun PhonePlaylistGroup.title(): String = liveNamesFor(playlist.key).groups["group-${group.id}"] ?: group.name

@Composable
internal fun PhoneGroup.title(): String = liveNamesFor(playlist).groups[key] ?: defaultTitle()

@Composable
internal fun PhoneGroup.defaultTitle(): String = entry?.group?.name ?: if (key == FavoriteChannels) favoritesLabel(playlist)
    else stringResource(R.string.phone_live_all)

internal fun PhoneGroup.icon(): ImageVector {
    val name = entry?.group?.name ?: return if (key == FavoriteChannels) Icons.Rounded.Favorite else Icons.Rounded.LiveTv
    val label = name.lowercase()
    return when {
        "sport" in label -> Icons.Rounded.SportsBasketball
        "local" in label -> Icons.Rounded.WifiTethering
        "kids" in label -> Icons.Rounded.SentimentSatisfiedAlt
        "news" in label -> Icons.Rounded.Newspaper
        "movie" in label -> Icons.Rounded.Movie
        "entertainment" in label -> Icons.Rounded.Videocam
        "music" in label -> Icons.Rounded.MusicNote
        else -> Icons.Rounded.Tv
    }
}

@Composable
internal fun PhoneLiveMessage(
    @StringRes title: Int,
    @StringRes detail: Int? = null,
    @StringRes action: Int? = null,
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 28.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.LiveTv, null, Modifier.size(44.dp), liveAccent)
        Text(stringResource(title), textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
        if (detail != null) Text(stringResource(detail), color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, lineHeight = 22.sp)
        if (action != null) Button(onClick = onAction) { Text(stringResource(action)) }
    }
}
