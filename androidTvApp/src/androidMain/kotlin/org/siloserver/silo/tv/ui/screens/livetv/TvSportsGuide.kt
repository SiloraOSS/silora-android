package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.FilterAltOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SportsBaseball
import androidx.compose.material.icons.filled.SportsBasketball
import androidx.compose.material.icons.filled.SportsFootball
import androidx.compose.material.icons.filled.SportsHockey
import androidx.compose.material.icons.filled.SportsKabaddi
import androidx.compose.material.icons.filled.SportsMma
import androidx.compose.material.icons.filled.SportsMotorsports
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SportsBoard
import org.siloserver.silo.common.livetv.SportsCard
import org.siloserver.silo.common.livetv.SportsFavorite
import org.siloserver.silo.common.livetv.SportsFilter
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.SportsMenu
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.ui.theme.uiStyleButtonShape
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.theme.ChromeSelectedBorder
import org.siloserver.silo.tv.ui.theme.ChromeSelectedFill

/** Only the header narrows beside the live preview. Results span the whole screen below it. */
internal fun Modifier.liveGuideHeader(previewSpace: Dp) =
    fillMaxWidth().padding(end = previewSpace).heightIn(min = if (previewSpace > 0.dp) 179.dp else 0.dp)

@Composable
internal fun TvSportsGuide(
    state: SportsGuideState,
    sources: Map<String, PlaylistGuide>,
    showLogos: Boolean,
    onBack: () -> Unit,
    list: LazyListState = rememberLazyListState(),
    previewSpace: Dp = 0.dp,
    unavailable: ((LiveChannel) -> Int?)? = null,
    hiddenChannels: Set<ChannelKey> = emptySet(),
    play: (LiveChannel) -> Unit,
) {
    val board = state.observe(sources, hiddenChannels)
    val picking = unavailable != null
    val currentPlay by rememberUpdatedState(play)
    val colors = MaterialTheme.colorScheme
    val day = remember { FocusRequester() }
    val showAll = remember { FocusRequester() }
    val clearFavorites = remember { FocusRequester() }
    val hideScores = state.hideScores || state.scoresProtected
    var menu by remember { mutableStateOf<SportsMenu?>(null) }
    var settings by remember { mutableStateOf(false) }
    // Keep the same targets until the chooser closes, even when deselecting
    // the last favorite removes this event from the underlying filtered list.
    var choices by remember { mutableStateOf<List<SportsFavorite>?>(null) }
    var inResults by remember { mutableStateOf(true) }
    var request by remember { mutableStateOf<String?>(null) }
    val ids = remember(board.cards) { board.cards.map { it.id } }
    // Reuse the same LazyListState across playback. A refresh can promote the
    // selected fixture to another section or replace a local id with an enriched one.
    LaunchedEffect(ids, board.loading, board.details?.id, choices != null) {
        if (!inResults || board.details != null || board.loading || choices != null) return@LaunchedEffect
        if (ids.isEmpty()) {
            when {
                board.canShowAll -> showAll.requestFocus()
                state.favoritesOnly -> clearFavorites.requestFocus()
                else -> day.requestFocus()
            }
        } else {
            val index = state.anchor?.let { id ->
                ids.indexOf(id).takeIf { it >= 0 } ?: list.firstVisibleItemIndex.coerceIn(ids.indices)
            } ?: 0
            if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
            request = ids[index]
        }
    }
    LaunchedEffect(board.menus.map { it.current }, state.channelsOnly, state.query, state.favoritesOnly,
        state.includeHiddenChannels) {
        if (state.anchor == null) list.scrollToItem(0)
    }
    BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().background(if (picking) colors.background.copy(alpha = .94f) else colors.background)
            .background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = .11f), Color.Transparent)))
            .dismissGuideDialogOnBack(onBack).padding(horizontal = if (picking) 24.dp else 48.dp).padding(top = 20.dp),
    ) {
        SportsHeader(
            state, board, day, { menu = it }, { settings = true }, picking,
            Modifier.liveGuideHeader(previewSpace)
                .onFocusChanged {
                    if (it.hasFocus) {
                        inResults = false
                        request = null
                    }
                }.focusGroup(),
        )
        board.notice?.let { notice ->
            Text(notice, Modifier.padding(vertical = 4.dp),
                color = LocalUiStyle.current.palette?.mutedText ?: colors.onBackground.copy(alpha = .8f),
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (board.cards.isEmpty()) {
            Column(
                Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            ) {
                if (board.loading) CircularProgressIndicator(Modifier.size(30.dp), color = colors.primary)
                Text(board.empty, color = colors.onBackground, style = MaterialTheme.typography.titleSmall)
                if (!board.loading) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val action = Modifier.onFocusChanged { if (it.isFocused) inResults = true }
                        if (board.canShowAll) SportsButton(action.focusRequester(showAll), state::toggleChannels) { ink ->
                            Text(stringResource(CommonR.string.sports_show_all), style = ink.label)
                        }
                        if (state.favoritesOnly) {
                            SportsButton(action.focusRequester(clearFavorites), state::toggleFavoritesOnly) { ink ->
                                Text(stringResource(R.string.tv_sports_all_participants), style = ink.label)
                            }
                        }
                    }
                }
            }
        } else {
            val columns = rememberSportsColumns(board.cards)
            LazyColumn(
                Modifier.fillMaxWidth(), state = list,
                contentPadding = PaddingValues(bottom = 22.dp), verticalArrangement = Arrangement.spacedBy(LiveEventRowGap),
            ) {
                itemsIndexed(board.cards, key = { _, card -> card.id }) { index, card ->
                    val focusedRow = remember { FocusRequester() }
                    if (request == card.id) LaunchedEffect(Unit) {
                        focusedRow.requestFocus()
                        request = null
                    }
                    Column {
                        if (board.cards.getOrNull(index - 1)?.section != card.section) {
                            SportsSection(card.section, card.live)
                        }
                        SportsEventRow(
                            card, columns, hideScores, selected = board.details?.id == card.id,
                            modifier = Modifier.focusRequester(focusedRow).onFocusChanged {
                                if (it.isFocused) {
                                    state.anchor = card.id
                                    inResults = true
                                }
                            },
                        ) { state.open(card) }
                    }
                }
            }
        }
    }
    menu?.let { current ->
        SportsOptions(current, onBack = { menu = null }) { choice ->
            state.choose(current.filter, choice)
            menu = null
        }
    }
    board.details?.let { card ->
        SportsChannels(card, board.checking, sources, showLogos, hideScores, state::closeDetails,
            favorite = { choices = card.participants }, unavailable = unavailable,
            sort = state.channelSort, onSort = state::setChannelSort, hiddenChannels = hiddenChannels) { choice ->
            state.tune(choice) { currentPlay(it) }
        }
    }
    if (settings) SportsPreferencesDialog(state, { settings = false }, hiddenChannels.isNotEmpty()) {
        choices = state.favorites
    }
    choices?.let { people -> SportsFavoritesDialog(state, people) { choices = null } }
}

@Composable
private fun SportsHeader(
    state: SportsGuideState,
    board: SportsBoard,
    day: FocusRequester,
    select: (SportsMenu) -> Unit,
    settings: () -> Unit,
    picking: Boolean,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val keyboard = LocalSoftwareKeyboardController.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Filled.EmojiEvents, null, Modifier.size(29.dp), tint = colors.primary)
            Text(stringResource(if (picking) CommonR.string.sports_live_events else CommonR.string.sports_guide),
                Modifier.weight(1f), color = colors.onBackground,
                style = type.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SportsButton(
                Modifier.semantics { toggleableState = ToggleableState(state.favoritesOnly) },
                state::toggleFavoritesOnly, role = Role.Checkbox, selected = state.favoritesOnly,
            ) { ink ->
                Icon(if (state.favoritesOnly) Icons.Filled.Star else Icons.Filled.StarBorder,
                    null, Modifier.size(18.dp), tint = if (state.favoritesOnly) ink.accent else ink.text)
                Text(stringResource(R.string.tv_sports_favorites), style = ink.label,
                    fontSize = 14.sp, maxLines = 1)
            }
            SportsIconButton(Icons.Filled.FilterAltOff, stringResource(CommonR.string.sports_reset), state::clearFilters)
            SportsIconButton(Icons.Filled.Refresh, stringResource(CommonR.string.sports_refresh), state::refresh)
            SportsIconButton(Icons.Filled.MoreVert, stringResource(R.string.tv_sports_options), settings)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.weight(1.16f)) {
                TvSelectToShowImeHost {
                    TvMarqueeField(
                        state.query, state::search, Icons.Filled.Search, stringResource(CommonR.string.sports_search),
                        navigationStyle = true,
                        imeAction = ImeAction.Search,
                        onImeAction = {
                            keyboard?.hide()
                            day.requestFocus()
                        },
                    )
                }
            }
            SportsButton(
                Modifier.weight(1f).heightIn(min = 42.dp).semantics { selected = state.channelsOnly },
                state::toggleChannels, selected = state.channelsOnly,
            ) { ink ->
                Icon(if (state.channelsOnly) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    null, Modifier.size(18.dp), tint = if (state.channelsOnly) ink.accent else ink.text)
                Text(stringResource(CommonR.string.sports_channels_only), style = ink.label,
                    fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            board.menus.forEach { menu ->
                val target = if (menu.filter == SportsFilter.DAY) Modifier.focusRequester(day) else Modifier
                SportsButton(target.weight(1f), { select(menu) }, selected = true) { ink ->
                    Text(menu.current.label, Modifier.weight(1f), style = ink.label,
                        fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Icon(Icons.Filled.ArrowDropDown, menu.title, Modifier.size(16.dp), tint = ink.text)
                }
            }
        }
    }
}

@Composable
internal fun SportsSection(label: String, live: Boolean) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalUiStyle.current.palette
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        if (live) Box(Modifier.size(8.dp).background(palette?.accent ?: colors.error, CircleShape))
        Text(label, color = colors.onBackground, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.weight(1f).height(1.dp)
            .background(palette?.border ?: colors.onBackground.copy(alpha = .14f)))
    }
}

private fun SportsCard.icon() = if (isMotorsport) Icons.Filled.SportsMotorsports else when (code) {
    "NFL", "NCAAF" -> Icons.Filled.SportsFootball
    "NBA", "NCAAB", "WNCAAB" -> Icons.Filled.SportsBasketball
    "MLB" -> Icons.Filled.SportsBaseball
    "NHL" -> Icons.Filled.SportsHockey
    "UFC", "BOXING" -> Icons.Filled.SportsMma
    "AEW" -> Icons.Filled.SportsKabaddi
    else -> Icons.Filled.SportsSoccer
}

private data class SportsColumns(val count: Dp, val score: Dp)

@Composable
private fun rememberSportsColumns(cards: List<SportsCard>): SportsColumns {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val countStyle = MaterialTheme.typography.labelSmall.copy(fontSize = 14.sp)
    val scoreStyle = MaterialTheme.typography.labelMedium
    return remember(cards, measurer, density, countStyle, scoreStyle) {
        // Measure each distinct badge once for the entire list, including offscreen games.
        val count = cards.asSequence().map { it.count }.distinct().maxOf {
            measurer.measure(it, countStyle).size.width
        }
        // Center short scores and period labels in the same space as a basketball score.
        val score = measurer.measure("888 – 888", scoreStyle).size.width
        with(density) { SportsColumns(count.toDp(), score.toDp().coerceAtMost(178.dp)) }
    }
}

@Composable
private fun SportsEventRow(
    card: SportsCard,
    columns: SportsColumns,
    hideScores: Boolean,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val type = MaterialTheme.typography
    LiveEventRow(
        title = card.title,
        subtitle = if (card.time == card.status) card.league else "${card.league}  ·  ${card.time}",
        selected = selected, modifier = modifier, onClick = onClick,
        icon = { ink -> Icon(card.icon(), null, Modifier.size(23.dp), tint = ink.accent) },
        titlePrefix = { ink ->
            if (card.favorite) Icon(Icons.Filled.Star, stringResource(R.string.tv_sports_includes_favorite),
                Modifier.size(18.dp), tint = ink.accent)
        },
    ) { ink ->
        if (!hideScores) card.score?.let { score ->
            Column(Modifier.widthIn(min = columns.score, max = 178.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(score, color = ink.primary, style = type.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                card.progress?.let {
                    Text(it, color = ink.secondary(.76f), style = type.bodySmall, fontSize = 14.sp, maxLines = 1)
                }
            }
        }
        LiveEventStatus(card.status, card.count, ink, if (card.hasChannels) ink.accent else ink.text, columns.count)
    }
}

internal val LiveEventRowGap = 6.dp

/** One layout for Sports Guide events and recordings, including the active TV style's focus and selection. */
@Composable
internal fun LiveEventRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    icon: @Composable (SportsInk) -> Unit,
    titlePrefix: @Composable (SportsInk) -> Unit = {},
    timeLabel: String? = null,
    trailing: @Composable (SportsInk) -> Unit,
) {
    val type = MaterialTheme.typography
    SportsButton(modifier.fillMaxWidth().heightIn(min = 62.dp), onClick,
        selected = selected, horizontalPadding = 20.dp) { ink ->
        Box(Modifier.size(40.dp).background(ink.accent.copy(alpha = .09f), CircleShape), contentAlignment = Alignment.Center) {
            icon(ink)
        }
        Column(Modifier.weight(1f).padding(horizontal = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                titlePrefix(ink)
                Text(title, color = ink.primary, style = type.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Reserve the time first. Provider channel names often include an entire
            // fixture title and would otherwise push the recording date off screen.
            Row {
                Text(subtitle, Modifier.weight(1f, fill = false), color = ink.secondary(.76f),
                    style = type.bodySmall, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (timeLabel != null) Text(" · $timeLabel", color = ink.secondary(.76f),
                    style = type.bodySmall, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        trailing(ink)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(21.dp), tint = ink.text)
    }
}

@Composable
internal fun LiveEventStatus(
    label: String?,
    badge: String,
    ink: SportsInk,
    badgeColor: Color = ink.accent,
    badgeWidth: Dp? = null,
) {
    val type = MaterialTheme.typography
    if (label != null) Text(label, color = ink.primary, style = type.labelMedium, maxLines = 1)
    Text(badge, Modifier.background(badgeColor.copy(alpha = .09f), uiStyleButtonShape(RoundedCornerShape(8.dp)))
        .padding(horizontal = 10.dp, vertical = 4.dp).then(if (badgeWidth != null) Modifier.width(badgeWidth) else Modifier),
        color = badgeColor, style = type.labelSmall, fontSize = 14.sp, textAlign = TextAlign.Center, maxLines = 1)
}

internal class SportsInk(val label: TextStyle, val primary: Color, val accent: Color, private val muted: Color?) {
    val text get() = label.color
    fun secondary(alpha: Float) = muted ?: text.copy(alpha = minOf(text.alpha, alpha))
}

@Composable
internal fun SportsIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SportsButton(modifier.size(40.dp), onClick, horizontalPadding = 10.dp) { ink ->
        Icon(icon, description, Modifier.size(20.dp), tint = ink.text)
    }
}

@Composable
internal fun SportsButton(
    modifier: Modifier,
    onClick: () -> Unit,
    role: Role = Role.Button,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    selected: Boolean = false,
    horizontalPadding: Dp = 16.dp,
    outlined: Boolean = false,
    content: @Composable RowScope.(SportsInk) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    // Keep unavailable feeds scrollable by D-pad, even when every choice is already playing.
    val input = if (readOnly) {
        Modifier.semantics(mergeDescendants = true) { disabled() }.focusable()
    } else {
        Modifier.clickable(enabled = enabled, role = role, interactionSource = null, indication = null, onClick = onClick)
    }
    // The DVR tabs and their actions stay visible at rest. Leave focus and selection
    // entirely to the navigation surface, including styles with a solid focus fill.
    val idleSurface = if (outlined && !focused && !selected) {
        val shape = uiStyleButtonShape(CircleShape)
        val fill = ChromeSelectedFill
        val border = ChromeSelectedBorder
        Modifier.background(fill.copy(alpha = fill.alpha * .65f), shape)
            .border(1.dp, border.copy(alpha = border.alpha * .8f), shape)
    } else Modifier
    TvNavigationSurface(
        selected = selected,
        focused = focused,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.then(input).then(idleSurface),
    ) {
        val style = LocalTextStyle.current
        val label = MaterialTheme.typography.labelMedium.copy(color = style.color, fontWeight = style.fontWeight)
        // Events and feeds carry information even when the viewer is navigating elsewhere.
        val primary = if (focused) style.color else MaterialTheme.colorScheme.onSurface
        // A bright focused surface can require dark text on icons, badges and scores too.
        val idle = LocalUiStyle.current.palette.takeUnless { focused }
        Row(
            Modifier.align(Alignment.Center).heightIn(min = 39.dp).padding(horizontal = horizontalPadding, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
        ) {
            content(SportsInk(label, primary, idle?.link ?: primary, idle?.mutedText))
        }
    }
}
