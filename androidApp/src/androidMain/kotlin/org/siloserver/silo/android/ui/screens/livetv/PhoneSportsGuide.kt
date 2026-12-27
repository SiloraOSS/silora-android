package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.theme.SiloGroupedCell
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SportsBoard
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsChoice
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsFilter
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.SportsMenu

/** Each visit belongs to the browser or one Multiview player, never the saved instance bundle. */
internal class PhoneSportsVisit {
    val guide = SportsGuideState()
    val list = LazyListState()
    val filters = ScrollState(0)
    var searching by mutableStateOf(false)

    fun edit(text: String) {
        guide.search(text)
        list.requestScrollToItem(0)
    }

    fun toggleChannels() {
        guide.toggleChannels()
        list.requestScrollToItem(0)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneSportsGuide(
    visit: PhoneSportsVisit,
    sources: Map<String, PlaylistGuide>,
    onBack: () -> Unit,
    feedProblem: ((LiveChannel) -> Int?)? = null,
    play: (LiveChannel) -> Unit,
) {
    val guide = visit.guide
    val board = guide.observe(sources)
    val picking = feedProblem != null
    val latestPlay by rememberUpdatedState(play)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = LocalFocusManager.current
    val hideScores = guide.hideScores || guide.scoresProtected
    // Keep a snapshot of the choices even if removing the last favorite
    // filters out the event underneath. A second tap can undo the change.
    var choices by remember(visit) { mutableStateOf<List<SportsFavorite>?>(null) }
    fun favorites(people: List<SportsFavorite>) {
        focus.clearFocus()
        choices = people.distinctBy { it.key }
    }
    fun back() {
        focus.clearFocus()
        when {
            board.checking || (picking && board.details != null) -> guide.closeDetails()
            visit.searching -> {
                visit.searching = false
                visit.edit("")
            }
            else -> onBack()
        }
    }
    fun watch(card: SportsCard, feed: SportsChoice, sheet: SheetState? = null) {
        if (board.checking) return
        focus.clearFocus()
        if (board.details == null) guide.open(card)
        guide.tune(feed) { channel ->
            // The local feed recheck can finish while Home is pausing this
            // route or before the closing sheet delivers onDismissRequest.
            // Multiview already gates its own sheet, lifecycle and PiP state.
            if (picking || (lifecycle.currentState == Lifecycle.State.RESUMED && sheet?.targetValue != SheetValue.Hidden)) {
                latestPlay(channel)
            }
        }
    }
    BackHandler(onBack = ::back)
    // Preserve the exact scroll offset on return unless a schedule refresh
    // moved the selected event out of the viewport while its player was open.
    var returning by remember(visit) { mutableStateOf(guide.anchor != null) }
    LaunchedEffect(board.loading) {
        if (returning && !board.loading) {
            val index = board.cards.indexOfFirst { it.id == guide.anchor }
            if (index >= 0 && visit.list.layoutInfo.visibleItemsInfo.none { it.key == guide.anchor }) {
                visit.list.requestScrollToItem(index + 1) // channels-only switch above the event list
            }
            returning = false
        }
    }

    // The Multiview menu has already been placed on one side of the fold.
    val fold = if (picking) null else rememberMultiviewFold()
    val density = LocalDensity.current
    var origin by remember { mutableStateOf(IntOffset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding().onGloballyPositioned { origin = it.positionInWindow().round() }) {
        // Reuse the player's measured hinge geometry for book and tabletop postures.
        val panes = fold?.let {
            phoneMultiviewBounds(2, constraints.maxWidth, constraints.maxHeight, 0, it,
                foldGuardPx = with(density) { 8.dp.roundToPx() }, origin = origin)
        }
        fun pane(rect: IntRect) = with(density) {
            Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { rect.topLeft }
                .size(rect.width.toDp(), rect.height.toDp())
        }
        val split = !picking && (panes != null || maxWidth >= 600.dp || (maxWidth >= 540.dp && maxWidth > maxHeight))
        val selected = board.details ?: board.cards.find { it.id == guide.anchor }
        val highlighted = selected ?: board.cards.firstOrNull()
        val featured = if (split && board.details == null) {
            remember(highlighted?.id, board.detailsFor) { highlighted?.let { board.detailsFor(it.id) } }
        } else highlighted
        // The sheet and the inline pane display the same event during a resize.
        val detail = remember(visit, featured?.id, guide.localAffiliates, guide.channelMatching, guide.channelSort) {
            PhoneSportsDetailState(guide.channelSort, guide::setChannelSort)
        }
        val left = when {
            panes != null -> pane(panes.first())
            split -> Modifier.fillMaxWidth(.48f).fillMaxHeight()
            else -> Modifier.fillMaxSize()
        }
        // Stay inside the existing player sheet or side panel. A second
        // bottom sheet would cover both the picture and a separating hinge.
        val choice = board.details
        if (picking && choice != null) {
            Column(left) {
                Row(Modifier.heightIn(min = 48.dp).padding(start = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::back) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
                    }
                    Text(stringResource(CommonR.string.sports_live_events), Modifier.semantics { heading() },
                        fontSize = 18.sp, fontWeight = FontWeight.Bold)
                }
                PhoneSportsDetails(choice, sources, board.checking, hideScores, ::favorites,
                    inline = false, detail = detail, feedProblem = feedProblem) { watch(choice, it) }
            }
            return@BoxWithConstraints
        }
        Column(left) {
            SportsToolbar(visit, board, picking, ::back) { favorites(guide.favorites) }
            Row(Modifier.fillMaxWidth().horizontalScroll(visit.filters).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                board.menus.forEach { menu ->
                    SportsMenuButton(menu) { id ->
                        focus.clearFocus()
                        guide.choose(menu.filter, id)
                        visit.list.requestScrollToItem(0)
                    }
                    if (menu.filter == SportsFilter.DAY) SportsFavoritesFilter(guide.favoritesOnly) {
                        focus.clearFocus()
                        guide.toggleFavoritesOnly()
                        visit.list.requestScrollToItem(0)
                    }
                }
            }
            PhoneSportsEvents(visit, board, if (split) featured?.id else selected?.id) {
                focus.clearFocus()
                guide.open(it)
            }
        }
        if (split) {
            if (featured != null) {
                val right = panes?.let { pane(it.last()) }
                    ?: Modifier.align(Alignment.CenterEnd).fillMaxWidth(.52f).fillMaxHeight()
                Box(right.padding(10.dp).clip(RoundedCornerShape(20.dp)).background(SiloGroupedCell)) {
                    key(featured.id) {
                        PhoneSportsDetails(featured, sources, board.checking, hideScores, ::favorites,
                            inline = true, detail = detail) {
                            watch(featured, it)
                        }
                    }
                }
            }
        } else board.details?.let { card ->
            val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = guide::closeDetails,
                sheetState = sheet,
                containerColor = MaterialTheme.colorScheme.surface,
            ) {
                PhoneSportsDetails(card, sources, board.checking, hideScores, ::favorites,
                    inline = false, detail = detail) {
                    watch(card, it, sheet)
                }
            }
        }
    }
    choices?.let { people -> SportsFavoritePicker(guide, people) { choices = null } }
}

@Composable
private fun SportsToolbar(
    visit: PhoneSportsVisit,
    board: SportsBoard,
    picking: Boolean,
    onBack: () -> Unit,
    manageFavorites: () -> Unit,
) {
    val search = stringResource(CommonR.string.sports_search)
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    var focusSearch by remember { mutableStateOf(false) }
    val day = board.menus.first { it.filter == SportsFilter.DAY }.current.id
    var refreshTap by remember(visit, day) { mutableIntStateOf(0) }
    val updating by rememberUpdatedState(board.updating)
    if (refreshTap != 0) {
        // Give quick replies time to be read. A slower request or local scan can outlast it.
        LaunchedEffect(refreshTap) {
            delay(1_000)
            snapshotFlow { updating }.first { !it }
            refreshTap = 0
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
        }
        if (visit.searching) {
            OutlinedTextField(
                visit.guide.query, visit::edit, Modifier.weight(1f).padding(end = 8.dp, top = 5.dp, bottom = 5.dp)
                    .focusRequester(field),
                shape = RoundedCornerShape(16.dp), singleLine = true,
                placeholder = { Text(search, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                trailingIcon = {
                    if (visit.guide.query.isNotEmpty()) IconButton(onClick = { visit.edit(""); field.requestFocus() }) {
                        Icon(Icons.Rounded.Close, stringResource(CommonR.string.search_clear))
                    }
                },
            )
            LaunchedEffect(focusSearch) {
                if (focusSearch) field.requestFocus()
                focusSearch = false
            }
        } else {
            val title = when {
                refreshTap != 0 -> R.string.sports_mobile_refreshing
                picking -> CommonR.string.sports_live_events
                else -> CommonR.string.sports_guide
            }
            Text(stringResource(title),
                Modifier.weight(1f).semantics {
                    heading()
                    if (refreshTap != 0) liveRegion = LiveRegionMode.Polite
                },
                fontSize = 21.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.4).sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = { visit.searching = true; focusSearch = true }) {
                Icon(Icons.Rounded.Search, search)
            }
            SportsOptionsMenu(visit.guide, onRefresh = {
                refreshTap++
                visit.guide.refresh()
            }, manageFavorites = manageFavorites)
        }
    }
}

@Composable
private fun SportsMenuButton(menu: SportsMenu, choose: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val active = menu.filter == SportsFilter.DAY || menu.current.id.isNotEmpty()
    val ink = if (active) liveAccent else MaterialTheme.colorScheme.onSurface
    Box {
        Box(Modifier.clip(CircleShape).clickable(role = Role.Button) { expanded = true }.heightIn(min = 48.dp),
            contentAlignment = Alignment.Center) {
            Row(
                Modifier.widthIn(max = 228.dp).background(if (active) MaterialTheme.colorScheme.primaryContainer
                    else SiloGroupedCell, CircleShape).padding(start = 14.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (menu.filter == SportsFilter.DAY) Icon(Icons.Rounded.CalendarToday, null, Modifier.size(16.dp), ink)
                Text(menu.current.label, Modifier.weight(1f, fill = false), color = ink, fontSize = 14.sp,
                    fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.KeyboardArrowDown, menu.title, Modifier.size(18.dp), ink)
            }
        }
        DropdownMenu(expanded, { expanded = false }) {
            menu.options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.semantics { selected = option == menu.current },
                    trailingIcon = { if (option == menu.current) Icon(Icons.Rounded.Check, null, tint = liveAccent) },
                    onClick = { expanded = false; choose(option.id) },
                )
            }
        }
    }
}
