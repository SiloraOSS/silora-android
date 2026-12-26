package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrLibrary
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.canArm
import org.siloserver.silo.tv.dvr.overlaps
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

internal enum class DvrSection(val title: Int, val empty: Int, val icon: ImageVector) {
    Recordings(R.string.dvr_recordings, R.string.dvr_empty_recordings, Icons.Filled.VideoLibrary),
    Scheduled(R.string.dvr_scheduled, R.string.dvr_empty_scheduled, Icons.Filled.DateRange),
    Series(R.string.dvr_series, R.string.dvr_empty_series, Icons.Filled.Movie),
    Repeating(R.string.dvr_repeating_times, R.string.dvr_empty_repeats, Icons.Filled.Repeat),
}

internal data class DvrFilter(
    val source: DvrChannel? = null,
    val channel: DvrChannel? = null,
    val date: LocalDate? = null,
    val status: DvrStatus? = null,
) {
    fun accepts(row: DvrAiring, zone: ZoneId) =
        (source == null || source.playlist == row.program.channel.playlist) &&
            (channel == null || channel.same(row.program.channel)) &&
            (date == null || date == dvrLocal(row.start, zone).toLocalDate()) &&
            (status == null || status == row.status)
}

internal fun List<DvrAiring>.visibleAirings(scheduled: Boolean): List<DvrAiring> =
    filter { !it.hidden && it.status != DvrStatus.Skipped && it.pending == scheduled }.let { rows ->
        if (scheduled) rows.sortedBy { it.start }
        else rows.sortedWith(compareByDescending<DvrAiring> { it.active }.thenByDescending { it.start })
    }

/** Use the padded windows from the current queue, including airings discovered after review. */
internal fun DvrLibrary.overlapsFor(
    row: DvrAiring,
    overlap: (DvrAiring, DvrAiring) -> Boolean,
): Sequence<DvrAiring> = if (!row.canArm) emptySequence() else airings.asSequence().filter {
    it.id != row.id && !it.hidden && (it.active || it.canArm) && row.overlaps(it) && overlap(row, it)
}

/** Kept above details and playback. Use the ID first, then the nearest index after a deletion. */
internal class DvrShelf {
    var section by mutableStateOf(DvrSection.Recordings)
    var filter by mutableStateOf(DvrFilter())
    var list = LazyListState()
    var lastId: String? = null
    var lastIndex = 0
    var lastAction: Int? = null
    var restoreList = false

    fun select(newSection: DvrSection, filters: DvrFilter = DvrFilter()) {
        if (newSection != section || filter != filters) {
            list = LazyListState()
            lastId = null
            lastIndex = 0
        }
        section = newSection
        filter = filters
    }

    fun nearest(ids: List<String>): Int =
        ids.indexOf(lastId).takeIf { it >= 0 } ?: lastIndex.coerceAtMost(ids.lastIndex)
}

@Composable
internal fun DvrLibraryScreen(
    shelf: DvrShelf,
    library: DvrLibrary,
    overlap: (DvrAiring, DvrAiring) -> Boolean,
    onDetails: (String) -> Unit,
    onRule: (String) -> Unit,
    onAdd: () -> Unit,
    onSetup: () -> Unit,
) {
    val section = shelf.section
    val filter = shelf.filter
    val rulesTab = section == DvrSection.Series || section == DvrSection.Repeating
    val zone = ZoneId.systemDefault()
    val pending = section == DvrSection.Scheduled
    val all = remember(library.airings, pending) { library.airings.visibleAirings(pending) }
    val rows = remember(all, filter, zone) { all.filter { filter.accepts(it, zone) } }
    val rules = remember(library.rules, section) { library.rules.filter { it.series == (section == DvrSection.Series) } }
    val ids = if (rulesTab) rules.map { it.id } else rows.map { it.id }
    val initial = remember { FocusRequester() }
    val selectedTab = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    var picker by remember { mutableStateOf(false) }
    val restoreOnOpen = remember { shelf.restoreList && ids.isNotEmpty() }
    var restore by remember { mutableStateOf(restoreOnOpen) }

    fun modifier(index: Int, id: String) = Modifier.onFocusChanged {
        if (it.isFocused) {
            shelf.lastId = id
            shelf.lastIndex = index
            shelf.restoreList = true
            shelf.lastAction = null
        }
    }

    fun actionModifier(label: Int) = Modifier.onFocusChanged {
        if (it.isFocused) {
            shelf.lastAction = label
            shelf.restoreList = false
        }
    }

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        Column(
            Modifier.width(270.dp).fillMaxHeight().background(colors.surfaceVariant)
                .verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 15.dp, top = 28.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(stringResource(R.string.live_tv), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 16.dp, bottom = 8.dp))
            DvrSection.entries.forEach { tab ->
                val selected = tab == section
                DvrRow(stringResource(tab.title), Modifier.onFocusChanged {
                    if (it.isFocused) {
                        shelf.lastAction = null
                        shelf.restoreList = false
                    }
                }, icon = tab.icon, first = selectedTab.takeIf { selected }, selected = selected) {
                    shelf.select(tab, if (selected) filter else DvrFilter())
                    restore = true
                }
            }
            DvrRow(stringResource(R.string.dvr_add_schedule), actionModifier(R.string.dvr_add_schedule),
                icon = Icons.Filled.Add, first = initial.takeIf { shelf.lastAction == R.string.dvr_add_schedule },
                onClick = onAdd)
            if (!rulesTab) {
                DvrRow(stringResource(R.string.dvr_filters), icon = Icons.Filled.FilterList, selected = filter != DvrFilter()) {
                    picker = true
                }
            }
            DvrRow(stringResource(CommonR.string.nav_settings), actionModifier(R.string.dvr_setup), icon = Icons.Filled.Settings,
                first = initial.takeIf { shelf.lastAction == R.string.dvr_setup }, onClick = onSetup)
        }
        Column(Modifier.weight(1f).padding(top = 28.dp, end = 36.dp, bottom = 20.dp)) {
            Text(stringResource(section.title), color = colors.onBackground, style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.padding(start = TvNavigationGlowRadius, bottom = 10.dp))
            if (ids.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                    DvrHint(stringResource(if (filter != DvrFilter()) R.string.dvr_empty_filter else section.empty))
                }
            } else key(section, filter) {
                val target = remember(ids, restore) { shelf.nearest(ids) }
                val focus = remember { FocusRequester() }
                LazyColumn(state = shelf.list, contentPadding = PaddingValues(TvNavigationGlowRadius),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    itemsIndexed(ids, key = { _, id -> id }) { index, id ->
                        val item = modifier(index, id).then(if (index == target) Modifier.focusRequester(focus) else Modifier)
                        if (rulesTab) {
                            val rule = rules[index]
                            DvrRow(rule.program.title, item, icon = section.icon, detail = ruleSummary(rule, library)) {
                                onRule(id)
                            }
                        } else {
                            val row = rows[index]
                            DvrAiringCard(row, library.recordings[id], library.overlapsFor(row, overlap).any(), item) {
                                onDetails(id)
                            }
                        }
                    }
                }
                LaunchedEffect(restore, target) {
                    if (restore) {
                        if (shelf.list.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                            shelf.list.scrollToItem(target)
                            withFrameNanos { }
                        }
                        focus.requestFocus()
                        restore = false
                    }
                }
            }
        }
    }
    // Both effects may start in the same frame after returning from details. The list
    // consumes its restore request immediately, so the rail must use the original intent.
    LaunchedEffect(Unit) {
        if (!restoreOnOpen) {
            if (shelf.lastAction != null) initial.requestFocus() else selectedTab.requestFocus()
        }
    }
    if (picker) {
        DvrFilters(filter, all, zone, onClose = { picker = false }, apply = {
            picker = false
            shelf.select(section, it)
            restore = true
        })
    }
}

@Composable
internal fun ruleSummary(rule: DvrRule, library: DvrLibrary): String {
    val rows = library.airings.filter { rule.id in it.ruleIds && !it.hidden && it.status != DvrStatus.Skipped }
    val summary = when {
        rule.suspended -> stringResource(R.string.dvr_suspended)
        rule.issue != DvrIssue.None -> stringResource(R.string.dvr_attention)
        else -> stringResource(R.string.dvr_saved_count, rows.count { it.finished && library.recordings[it.id]?.playable == true },
            rows.count { it.pending })
    }
    return stringResource(R.string.dvr_item_details, rule.program.channel.name, rule.program.channel.source, summary)
}

@Composable
private fun DvrAiringCard(
    row: DvrAiring,
    recording: DvrRecording?,
    overlap: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val program = row.program
    var focused by remember { mutableStateOf(false) }
    val symbol = when {
        row.active -> Icons.Filled.FiberManualRecord
        row.issue != DvrIssue.None || overlap -> Icons.Filled.Warning
        row.pending -> Icons.Filled.Schedule
        else -> Icons.Filled.PlayCircleOutline
    }
    TvNavigationSurface(selected = false, focused = focused, onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }.semantics { role = Role.Button }) {
        val ink = LocalContentColor.current
        Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(symbol, null, Modifier.size(22.dp), tint = ink)
            Column(Modifier.weight(1f)) {
                Text(program.title, color = ink, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.dvr_source, program.channel.name, program.channel.source),
                    color = ink, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (row.pending || row.active) dvrWindow(row.start, row.end) else dvrWhen(recording?.firstWrite ?: row.start),
                    color = ink, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(row.status.label(), color = ink, style = MaterialTheme.typography.labelLarge)
                if (overlap) Text(stringResource(R.string.dvr_possible_overlap), color = ink,
                    style = MaterialTheme.typography.bodySmall)
                if (recording?.playable == true) Text(dvrDuration(recording.durationMs), color = ink,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun DvrFilters(
    initial: DvrFilter,
    rows: List<DvrAiring>,
    zone: ZoneId,
    onClose: () -> Unit,
    apply: (DvrFilter) -> Unit,
) {
    var draft by remember { mutableStateOf(initial) }
    val channels = remember(rows) { rows.map { it.program.channel }.distinctBy { it.playlist to it.id } }
    val dates = remember(rows, zone) { rows.map { dvrLocal(it.start, zone).toLocalDate() }.distinct().sortedDescending() }
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    DvrDialog(stringResource(R.string.dvr_filters), onClose) { first ->
        FilterChoice(R.string.dvr_filter_playlist, draft.source, channels.distinctBy { it.playlist }, first, { it.source }) {
            draft = draft.copy(source = it, channel = null)
        }
        FilterChoice(R.string.dvr_filter_channel, draft.channel,
            channels.filter { draft.source == null || draft.source?.playlist == it.playlist },
            label = { stringResource(R.string.dvr_source, it.name, it.source) }) { draft = draft.copy(channel = it) }
        FilterChoice(R.string.dvr_date, draft.date, dates, label = { it.format(format) }) { draft = draft.copy(date = it) }
        FilterChoice(R.string.dvr_filter_outcome, draft.status, rows.map { it.status }.distinct(), label = { it.label() }) {
            draft = draft.copy(status = it)
        }
        DvrRow(stringResource(R.string.dvr_apply)) { apply(draft) }
        DvrRow(stringResource(R.string.dvr_clear_filter)) { apply(DvrFilter()) }
    }
}

@Composable
private fun <T> FilterChoice(
    title: Int,
    current: T?,
    options: List<T>,
    first: FocusRequester? = null,
    label: @Composable (T) -> String,
    choose: (T?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val all = stringResource(R.string.dvr_filter_all)
    DvrRow(stringResource(title), first = first, detail = current?.let { label(it) } ?: all) { expanded = true }
    if (expanded) TvNavigationDialog(onDismissRequest = { expanded = false }) {
        val focus = remember { FocusRequester() }
        LazyColumn(Modifier.width(420.dp).heightIn(max = 420.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette),
            contentPadding = PaddingValues(16.dp)) {
            item {
                DvrRow(all, first = focus, selected = current == null) {
                    expanded = false
                    choose(null)
                }
            }
            itemsIndexed(options) { _, value ->
                DvrRow(label(value), selected = value == current) {
                    expanded = false
                    choose(value)
                }
            }
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}
