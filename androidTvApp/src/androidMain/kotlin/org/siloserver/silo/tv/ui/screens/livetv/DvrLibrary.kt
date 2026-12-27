package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelLogo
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
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

internal enum class DvrSection(val title: Int, val empty: Int, val count: Int) {
    Recordings(R.string.dvr_recorded, R.string.dvr_empty_recordings, R.plurals.dvr_library_recordings),
    Scheduled(R.string.dvr_scheduled, R.string.dvr_empty_scheduled, R.plurals.dvr_library_scheduled),
    Series(R.string.dvr_series, R.string.dvr_empty_series, R.plurals.dvr_library_series),
    Repeating(R.string.dvr_repeating_times, R.string.dvr_empty_repeats, R.plurals.dvr_library_repeating),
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
    var lastId by mutableStateOf<String?>(null)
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
    previewSpace: Dp = 0.dp,
    storageSummary: String? = null,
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
    val tabs = remember { DvrSection.entries.associateWith { FocusRequester() } }
    val selectedTab = tabs.getValue(section)
    val add = remember { FocusRequester() }
    val filters = remember { FocusRequester() }
    val settings = remember { FocusRequester() }
    val focus = remember { FocusRequester() }
    var picker by remember { mutableStateOf(false) }
    val restoreOnOpen = remember { shelf.restoreList }
    var restore by remember { mutableStateOf(restoreOnOpen) }
    val target = remember(ids, restore) { shelf.nearest(ids) }
    val colors = MaterialTheme.colorScheme

    fun action(label: Int, requester: FocusRequester) = Modifier.focusRequester(requester)
        .focusProperties { down = selectedTab }
        .onFocusChanged {
            if (it.isFocused) {
                shelf.lastAction = label
                shelf.restoreList = false
            }
        }

    Column(
        Modifier.fillMaxSize().background(colors.background)
            .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = .11f), Color.Transparent)))
            .padding(horizontal = 48.dp).padding(top = 20.dp),
    ) {
        Column(
            Modifier.liveGuideHeader(previewSpace).padding(bottom = if (previewSpace > 0.dp) 20.dp else 0.dp),
            verticalArrangement = if (previewSpace > 0.dp) Arrangement.SpaceBetween else Arrangement.spacedBy(14.dp),
        ) {
            DvrLibraryActions {
                LibraryButton(stringResource(R.string.dvr_add_schedule), action(R.string.dvr_add_schedule, add),
                    icon = Icons.Filled.Add, onClick = onAdd)
                if (!rulesTab) {
                    LibraryButton(stringResource(R.string.dvr_filters), action(R.string.dvr_filters, filters),
                        icon = Icons.Filled.FilterList, selected = filter != DvrFilter()) { picker = true }
                }
                LibraryButton(stringResource(CommonR.string.nav_settings), action(R.string.dvr_setup, settings),
                    icon = Icons.Outlined.Settings, onClick = onSetup)
            }
            if (!storageSummary.isNullOrBlank()) {
                val ink = LocalUiStyle.current.palette?.mutedText ?: colors.onBackground.copy(alpha = .76f)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Storage, null, Modifier.size(20.dp), tint = ink)
                    Text(storageSummary, style = MaterialTheme.typography.bodyMedium, color = ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DvrSection.entries.forEach { tab ->
                    val selected = tab == section
                    val above = when {
                        tab == DvrSection.Repeating -> settings
                        tab == DvrSection.Series && !rulesTab -> filters
                        else -> add
                    }
                    LibraryButton(
                        stringResource(tab.title),
                        Modifier.weight(if (tab == DvrSection.Repeating) 1.35f else 1f)
                            .focusRequester(tabs.getValue(tab))
                            .focusProperties { up = above }
                            .onFocusChanged {
                                if (it.isFocused) {
                                    shelf.lastAction = null
                                    shelf.restoreList = false
                                }
                            },
                        selected = selected,
                    ) {
                        shelf.select(tab, if (selected) filter else DvrFilter())
                        restore = true
                    }
                }
            }
        }
        SportsSection(pluralStringResource(section.count, ids.size, ids.size), live = false)
        if (ids.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
                DvrHint(stringResource(if (filter != DvrFilter()) R.string.dvr_empty_filter else section.empty))
            }
        } else key(section, filter) {
            LazyColumn(
                state = shelf.list,
                contentPadding = PaddingValues(top = TvNavigationGlowRadius, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(LiveEventRowGap),
            ) {
                itemsIndexed(ids, key = { _, id -> id }) { index, id ->
                    val selected = shelf.lastId == id
                    val item = Modifier.then(if (index == target) Modifier.focusRequester(focus) else Modifier)
                        .focusProperties {
                            canFocus = true
                            if (index == 0) up = selectedTab
                        }
                        .semantics { this.selected = selected }
                        .onFocusChanged {
                            if (it.isFocused) {
                                shelf.lastId = id
                                shelf.lastIndex = index
                                shelf.restoreList = true
                                shelf.lastAction = null
                            }
                        }
                    if (rulesTab) {
                        val rule = rules[index]
                        LiveEventRow(rule.program.title, ruleSummary(rule, library), selected, item,
                            onClick = { onRule(id) },
                            icon = { ink ->
                                DvrLogo(rule.program.channel, if (rule.series) Icons.Filled.Movie else Icons.Filled.Repeat, ink)
                            },
                        ) {}
                    } else {
                        val row = rows[index]
                        DvrAiringCard(row, library.recordings[id], library.overlapsFor(row, overlap).any(),
                            selected, item) { onDetails(id) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        if (!restoreOnOpen) {
            when (shelf.lastAction) {
                R.string.dvr_add_schedule -> add
                R.string.dvr_setup -> settings
                R.string.dvr_filters -> filters
                else -> selectedTab
            }.requestFocus()
        }
    }
    // Restore the previous card on return. If the focused airing leaves this tab
    // while browsing, keep the nearest card, or return to its tab when empty.
    LaunchedEffect(ids, restore, picker) {
        if (picker || !restore && (!shelf.restoreList || shelf.lastId in ids)) return@LaunchedEffect
        if (ids.isEmpty()) {
            selectedTab.requestFocus()
        } else {
            if (shelf.list.layoutInfo.visibleItemsInfo.none { it.index == target }) {
                shelf.list.scrollToItem(target)
                withFrameNanos { }
            }
            focus.requestFocus()
        }
        restore = false
    }
    if (picker) {
        DvrFilters(filter, all, zone, onClose = { picker = false }, apply = {
            picker = false
            shelf.select(section, it)
            restore = true
        })
    }
}

/** Move the complete action group below the heading when larger type needs the space. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DvrLibraryActions(actions: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.heightIn(min = 39.dp).padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.VideoLibrary, null, Modifier.size(24.dp), tint = colors.primary)
            Text(stringResource(R.string.dvr_recordings), color = colors.onBackground,
                style = MaterialTheme.typography.headlineMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { actions() }
    }
}

@Composable
private fun LibraryButton(
    label: String,
    modifier: Modifier,
    icon: ImageVector? = null,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val tab = icon == null
    SportsButton(
        modifier.focusProperties { canFocus = true }.semantics { if (selected != null) this.selected = selected },
        onClick, role = if (tab) Role.Tab else Role.Button, selected = selected == true,
        horizontalPadding = if (tab) 8.dp else 13.dp, outlined = true,
    ) { ink ->
        if (icon != null) Icon(icon, null, Modifier.size(18.dp), tint = ink.primary)
        else if (selected == true) Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = ink.accent)
        Text(label, color = ink.primary, style = ink.label, textAlign = TextAlign.Center)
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

/** Resolve artwork in this visit's enabled playlist. A recording never stores a provider URL. */
internal val LocalDvrLogo = staticCompositionLocalOf<(DvrChannel) -> ChannelLogo?> { { null } }

@Composable
internal fun DvrChannel.logo(): ChannelLogo? = LocalDvrLogo.current(this)

@Composable
private fun DvrLogo(channel: DvrChannel, fallback: ImageVector, ink: SportsInk) {
    val logo = channel.logo()
    var failed by remember(logo) { mutableStateOf(false) }
    if (logo != null && !failed) {
        LiveChannelLogo(logo, Modifier.size(34.dp)) { failed = true }
    } else {
        Icon(fallback, null, Modifier.size(23.dp), tint = ink.accent)
    }
}

@Composable
private fun DvrAiringCard(
    row: DvrAiring,
    recording: DvrRecording?,
    overlap: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val channel = row.program.channel
    val start = recording?.firstWrite ?: row.start
    val subtitle = if (row.pending) stringResource(R.string.dvr_source, channel.name, channel.source) else channel.name
    val time = if (row.pending) dvrWindow(row.start, row.end) else dvrWhen(start)
    val fallback = when {
        row.active -> Icons.Filled.FiberManualRecord
        row.issue != DvrIssue.None || overlap || row.status == DvrStatus.Missed -> Icons.Filled.Warning
        row.pending -> Icons.Filled.Schedule
        else -> Icons.Filled.PlayCircleOutline
    }
    LiveEventRow(row.program.title, subtitle, selected, modifier, onClick,
        icon = { DvrLogo(channel, fallback, it) }, timeLabel = time) { ink ->
        if (overlap) Text(stringResource(R.string.dvr_possible_overlap), color = ink.primary,
            style = MaterialTheme.typography.labelMedium, maxLines = 1)
        val duration = if (recording?.playable == true) dvrDuration(recording.durationMs) else null
        LiveEventStatus(duration, row.status.label(), ink)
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
