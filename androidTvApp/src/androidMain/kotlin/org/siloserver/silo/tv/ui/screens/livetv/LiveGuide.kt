package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType

/** One action per physical press, even when focus changes before the key is released. */
internal class GuidePress {
    var code: Int? = null
        private set
    private var startedAt = 0L
    private val holdMillis = ViewConfiguration.getLongPressTimeout().toLong()

    fun cancel() {
        code = null
    }

    fun handle(key: KeyEvent, tap: () -> Unit, hold: () -> Unit) {
        // Android can carry downTime over from another button that is still down.
        // Use this key's events so delayed delivery alone can't trigger a hold.
        if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
            code = key.keyCode
            startedAt = key.eventTime
            return
        }
        if (key.keyCode != code) return
        // Some remotes flag the first repeat without advancing eventTime.
        val longRepeat = key.action == KeyEvent.ACTION_DOWN && key.repeatCount > 0 && key.isLongPress
        val held = longRepeat || key.eventTime - startedAt >= holdMillis
        if (key.action != KeyEvent.ACTION_UP && !(key.action == KeyEvent.ACTION_DOWN && held)) return
        cancel()
        if (key.isCanceled) return
        if (held) hold() else tap()
    }
}

@Composable
internal fun LiveGuide(
    header: Modifier,
    options: LiveGuideOptions,
    category: String,
    global: Boolean,
    helpOpen: Boolean,
    openHelp: () -> Unit,
    editor: GuideEditor?,
    updating: Boolean,
    startEdit: (GuideEditor) -> Unit,
    channels: List<LiveChannel>,
    sources: Map<String, PlaylistGuide>,
    favorites: Map<ChannelKey, String>,
    cursor: MutableState<GuidePosition>,
    panel: GuidePanel,
    openCategories: () -> Unit,
    tune: (index: Int, expand: Boolean, replay: GuideProgram?) -> Unit,
    toggle: (LiveChannel) -> Unit,
) {
    var position by cursor
    val categoriesOpen = panel != GuidePanel.Grid
    val grid = remember { FocusRequester() }
    var wrapCount by remember { mutableIntStateOf(0) }
    var gridFocused by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(clockSeconds()) }
    // Only visible rows keep a refresh timer. Nearby rows share two background requests.
    val prefetchSlots = remember { Semaphore(2) }
    val rows = remember(sources) { mutableStateMapOf<ChannelKey, GuideSchedules.Entry>() }
    val xmlRows = remember(sources) { mutableStateMapOf<ChannelKey, List<GuideProgram>>() }
    val index = editor?.index ?: remember(channels, position.channelKey, position.topRow) {
        channels.indexOfFirst { it.key == position.channelKey }.takeIf { it >= 0 }
            ?: position.topRow.coerceIn(channels.indices)
    }
    val channel = channels[index]
    val moving = editor is GuideEditor.Reorder && editor.moving
    val source = sources.getValue(channel.playlist)
    val categoryTitle = when {
        sources.size == 1 -> category
        global -> "$category · ${stringResource(R.string.live_tv_all_playlists)}"
        else -> "$category · ${source.playlist.name}"
    }
    val channelLabel = if (global && sources.size > 1) "${channel.name} · ${source.playlist.name}" else channel.name
    val schedule = rows[channel.key] ?: source.schedules.cached(channel)
    val selectedPrograms = combinedPrograms(xmlRows[channel.key], schedule)
    val program = selectedPrograms.firstOrNull { position.time >= it.start && position.time < it.end }
    // A lineup refresh can remove the highlighted channel while a dialog is open.
    var details by remember(channel.key) { mutableStateOf<GuideProgram?>(null) }
    var menuOpen by remember(channel.key) { mutableStateOf(false) }
    val history = source.days(channel)
    val press = remember { GuidePress() }
    fun handlePress(key: KeyEvent, tap: () -> Unit) {
        press.handle(key, tap) {
            if (key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                position = position.unpin(selectedPrograms, clockSeconds())
            } else {
                menuOpen = true
            }
        }
    }
    val context = LocalContext.current
    val timeFormat = remember(context, Locale.getDefault(), android.text.format.DateFormat.is24HourFormat(context)) {
        android.text.format.DateFormat.getTimeFormat(context)
    }
    val dateFormat = remember(Locale.getDefault()) { SimpleDateFormat("EEE, MMM d", Locale.getDefault()) }
    val date: (Long) -> String = { dateFormat.format(Date(it * 1000)) }
    val time: (Long) -> String = { timeFormat.format(Date(it * 1000)) }
    val empty = stringResource(R.string.live_tv_guide_gap)
    val loading = stringResource(R.string.live_tv_loading)
    val unavailable = stringResource(R.string.live_tv_guide_failed)
    val untitled = stringResource(R.string.live_tv_guide_untitled)
    val label = program?.title?.ifBlank { untitled } ?: when {
        schedule == null -> loading
        schedule.failed -> unavailable
        else -> empty
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = clockSeconds()
            if (position.followNow) position = position.at(now)
            delay((60 - now % 60) * 1000)
        }
    }
    LaunchedEffect(details, menuOpen, categoriesOpen, helpOpen) {
        if (details == null && !menuOpen && !categoriesOpen && !helpOpen) grid.requestFocus()
    }

    fun enter() {
        val instant = clockSeconds()
        when {
            program != null && program.start > instant -> details = program
            program != null && program.end <= instant -> {
                if (program.canReplay(history, instant)) tune(index, true, program) else details = program
            }
            program == null && position.freeScroll && position.time < instant -> Unit
            else -> tune(index, false, null)
        }
    }
    fun jumpNow() {
        now = clockSeconds()
        position = position.pinned(now)
        grid.requestFocus()
    }

    // Reserve the preview's height even before its first frame, so tuning never shifts the grid.
    val headerHeight = when {
        !options.showPreview -> 96.dp
        options.twoLineNames -> 162.dp
        else -> 184.dp
    }
    val editorHint = when {
        editor is GuideEditor.Favorites -> R.string.live_tv_favorites_controls
        moving -> R.string.live_tv_moving_controls
        editor is GuideEditor.Reorder -> R.string.live_tv_reorder_controls
        else -> null
    }
    val hintHeight = if (editorHint != null && options.showPreview) 20.dp else 0.dp
    val heading = when {
        program == null || program.end > now -> label
        program.canReplay(history, now) -> stringResource(R.string.live_tv_replay_channel, label)
        else -> stringResource(R.string.live_tv_not_recorded, label)
    }
    val range = program?.let { "${time(it.start)} – ${time(it.end)}" } ?: time(position.time)
    Column(header.fillMaxWidth().height(headerHeight - hintHeight)) {
        if (categoriesOpen && options.showPreview) {
            // With both sidebars open, the preview leaves only a narrow strip for the listing.
            Text(channelLabel, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(heading, Modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.titleMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(range, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            return@Column
        }
        LiveTitle(when (editor) {
            is GuideEditor.Favorites -> "${stringResource(R.string.live_tv_manage_favorites)} · $categoryTitle"
            is GuideEditor.Reorder -> "${stringResource(R.string.live_tv_reorder)} · $categoryTitle"
            null -> categoryTitle
        })
        Column(Modifier.fillMaxWidth().padding(top = if (options.showPreview) 10.dp else 6.dp)) {
            Text(heading, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$channelLabel   ·   ${date(position.time)}   ·   $range", style = MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(program?.description.orEmpty(),
            modifier = Modifier.fillMaxWidth().padding(top = if (options.showPreview) 8.dp else 0.dp),
            style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis)
    }
    val rail = (if (options.twoLineNames) 196.dp else 174.dp) + (if (editor != null) 33.dp else 0.dp)
    val window = animatedGuideWindow(position.window)
    val height = if (options.twoLineNames) 56.dp else 43.dp
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val visible = ((maxHeight - 32.dp) / height).toInt().coerceAtLeast(1)
            val top = position.topRow.coerceIn((index - visible + 1).coerceAtLeast(0), index)
                .coerceAtMost((channels.size - visible).coerceAtLeast(0))
            // Keep each job keyed as the row moves on screen. The visible
            // observer can then share an in-flight request or bypass the queue.
            val page = visible.coerceAtMost(channels.size)
            val nearbyRows = remember(top, page, channels.size, options.loopChannels) {
                buildSet {
                    addAll(top until top + page)
                    for (distance in 1..page) {
                        val below = top + page - 1 + distance
                        val above = top - distance
                        if (below < channels.size || options.loopChannels) add(below % channels.size)
                        if (above >= 0 || options.loopChannels) add(Math.floorMod(above, channels.size))
                    }
                }
            }
            for (row in nearbyRows) {
                val nearby = channels[row]
                key(nearby.key) {
                    LaunchedEffect(sources) {
                        if (row !in top until top + page) {
                            sources.getValue(nearby.playlist).schedules.prefetch(nearby, prefetchSlots)
                        }
                    }
                }
            }
            // Anchor to the provider ID before a cached lineup is replaced or reordered.
            LaunchedEffect(channels, visible) {
                val current = position
                val row = channels.indexOfFirst { it.key == current.channelKey }.takeIf { it >= 0 }
                    ?: current.topRow.coerceIn(channels.indices)
                position = current.row(row, channels, visible)
            }
            Column(Modifier.fillMaxSize().focusRequester(grid).onFocusChanged {
                gridFocused = it.isFocused
                if (!it.isFocused) press.cancel()
            }
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    if (updating) return@onPreviewKeyEvent true
                    if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP || key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (key.action == KeyEvent.ACTION_DOWN) {
                            press.cancel()
                            // A held arrow can deliver multiple events before Compose draws another frame.
                            val row = editor?.index ?: channels.indexOfFirst { it.key == position.channelKey }
                                .takeIf { it >= 0 } ?: index
                            val next = row + if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                            val target = when {
                                next in channels.indices -> next
                                !options.loopChannels || channels.size == 1 || editor is GuideEditor.Favorites ->
                                    return@onPreviewKeyEvent true
                                else -> {
                                    wrapCount++
                                    if (next < 0) channels.lastIndex else 0
                                }
                            }
                            editor?.moveTo(target)
                            position = position.row(target, channels, visible)
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (editor != null) {
                        if (key.action == KeyEvent.ACTION_DOWN) {
                            when (key.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                                    if (key.repeatCount == 0) editor.horizontal(key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                                KeyEvent.KEYCODE_BUTTON_A -> if (key.repeatCount == 0) editor.select()
                                else -> return@onPreviewKeyEvent false
                            }
                            position = position.row(editor.index, channels, visible)
                        }
                        return@onPreviewKeyEvent true
                    }
                    when (key.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                        KeyEvent.KEYCODE_BUTTON_A -> handlePress(key, ::enter)
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val right = key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            if (!right && press.code == key.keyCode) {
                                handlePress(key, openCategories)
                            } else if (key.action == KeyEvent.ACTION_DOWN) {
                                press.cancel()
                                val next = position.step(selectedPrograms, if (right) 1 else -1, clockSeconds())
                                if (!right && next == position && !position.freeScroll) {
                                    // Wait for release or hold only at Now. A held Left from a future
                                    // listing stops here until the user deliberately presses it again.
                                    if (key.repeatCount == 0) handlePress(key, openCategories)
                                } else {
                                    position = next
                                }
                            }
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }.semantics {
                    contentDescription = "${channel.name}, $label, ${date(position.time)}, ${time(position.time)}"
                    onClick {
                        if (!updating) {
                            if (editor == null) enter() else editor.select()
                        }
                        true
                    }
                    if (editor == null && !updating) onLongClick {
                        menuOpen = true
                        true
                    }
                }.focusable()) {
                GuideRuler(rail, window, date, time)
                // Skip the intervening rows for a jump to either end of a large lineup.
                val first = if (editor is GuideEditor.Reorder) top.toFloat()
                    else key(wrapCount) {
                        animateFloatAsState(top.toFloat(), tween(150), label = "guide rows").value
                    }
                BoxWithConstraints(Modifier.fillMaxWidth().height(height * visible).clipToBounds()) {
                    val start = floor(first).toInt().coerceIn(channels.indices)
                    val end = (ceil(first).toInt() + visible).coerceAtMost(channels.size)
                    for (row in start until end) {
                        val item = channels[row]
                        key(item.key) {
                            val owner = sources.getValue(item.playlist)
                            val schedules = owner.schedules
                            val guideIndex = schedules.index
                            DisposableEffect(item.key) {
                                onDispose {
                                    rows.remove(item.key)
                                    xmlRows.remove(item.key)
                                }
                            }
                            LaunchedEffect(guideIndex, item.key) {
                                if (guideIndex != null) xmlRows[item.key] = withContext(Dispatchers.IO) {
                                    guideIndex.programs(item.id)
                                }
                            }
                            LaunchedEffect(schedules, item.key) {
                                schedules.observe(item) { rows[item.key] = it }
                            }
                            val data = rows[item.key] ?: schedules.cached(item)
                            val days = owner.days(item)
                            val rowOffset = if (editor is GuideEditor.Reorder) {
                                animateFloatAsState((row - top).toFloat(), tween(130), label = "channel swap").value
                            } else row - first
                            val highlighted = editor != null && row == index
                            val colors = MaterialTheme.colorScheme
                            val shape = RoundedCornerShape(6.dp)
                            val outline = if (highlighted) {
                                Modifier.background(colors.secondary.copy(alpha = if (moving) .26f else .12f), shape)
                                    .border(5.dp, colors.secondary.copy(alpha = .32f), shape)
                                    .border(2.dp, colors.secondary, shape)
                            } else Modifier
                            Row(Modifier.offset(y = height * rowOffset).fillMaxWidth().height(height)
                                .then(outline), verticalAlignment = Alignment.CenterVertically) {
                                val picked = highlighted && moving
                                val railStyle = if (picked) Modifier.background(colors.secondary, shape) else Modifier
                                Row(Modifier.width(rail).fillMaxHeight().then(railStyle), verticalAlignment = Alignment.CenterVertically) {
                                    if (editor is GuideEditor.Favorites) {
                                        val checked = editor.checked(item.key)
                                        Icon(
                                            if (checked) Icons.Filled.CheckBox else Icons.Filled.CheckBoxOutlineBlank,
                                            stringResource(if (checked) R.string.live_tv_checked else R.string.live_tv_unchecked),
                                            tint = if (checked) colors.secondary else colors.onBackground,
                                            modifier = Modifier.padding(start = 7.dp, end = 5.dp).size(21.dp),
                                        )
                                    } else if (editor is GuideEditor.Reorder) {
                                        Box(Modifier.width(33.dp), contentAlignment = Alignment.Center) {
                                            if (picked) Icon(Icons.Filled.SwapVert, null, tint = colors.onSecondary)
                                        }
                                    }
                                    if (options.showLogos) Box(Modifier.size(36.dp, 28.dp), contentAlignment = Alignment.Center) {
                                        val logo = owner.logo(item)
                                        if (logo != null) LiveChannelLogo(logo, Modifier.fillMaxSize())
                                    }
                                    GuideChannelName(
                                        name = item.name,
                                        color = if (picked) colors.onSecondary else colors.onBackground,
                                        twoLines = options.twoLineNames,
                                        scroll = options.scrollNames && gridFocused && row == index &&
                                            !categoriesOpen && !menuOpen && details == null,
                                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                                    )
                                    if (options.showCatchUp && days > 0) {
                                        Icon(
                                            Icons.Filled.Schedule,
                                            contentDescription = stringResource(R.string.live_tv_channel_catch_up),
                                            tint = (if (picked) colors.onSecondary else colors.onBackground).copy(alpha = .82f),
                                            modifier = Modifier.padding(end = 7.dp).size(16.dp),
                                        )
                                    }
                                }
                                GuideTrack(combinedPrograms(xmlRows[item.key], data), window, now, days, options.showCatchUp,
                                    when {
                                        data == null -> loading
                                        data.failed -> unavailable
                                        else -> empty
                                    }, untitled)
                            }
                        }
                    }
                    if (editor == null && (gridFocused || categoriesOpen)) {
                        key(wrapCount) {
                            GuideFocus(selectedPrograms, position, index - top, maxWidth - rail, rail, height, categoriesOpen)
                        }
                    }
                }
            }
        }
        if (editorHint != null) {
            Text(stringResource(editorHint), style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
    }
    if (menuOpen) {
        // Keep the listing the viewer held OK on, even at a program boundary.
        val listing = remember { program }
        val restartable = listing != null && listing.end > now && listing.canReplay(history, now)
        GuideChannelMenu(
            channel = channelLabel,
            category = categoryTitle,
            favorite = channel.key in favorites,
            help = {
                menuOpen = false
                openHelp()
            },
            dismiss = { menuOpen = false },
            toggle = {
                menuOpen = false
                toggle(channel)
            },
            manage = {
                menuOpen = false
                startEdit(GuideEditor.Favorites(channels, index, favorites.keys))
            },
            reorder = {
                menuOpen = false
                startEdit(GuideEditor.Reorder(channels, index))
            },
            details = if (listing == null) null else ({
                menuOpen = false
                details = listing
            }),
            jump = {
                menuOpen = false
                jumpNow()
            },
            restart = if (!restartable) null else ({
                menuOpen = false
                val instant = clockSeconds()
                if (listing.end > instant && listing.canReplay(history, instant)) tune(index, true, listing)
            }),
        )
    }
    details?.let { listing ->
        GuideProgramDetails(
            channel = channel,
            logo = if (options.showLogos) source.logo(channel) else null,
            listing = listing,
            airtime = "${date(listing.start)}   ·   ${time(listing.start)} – ${time(listing.end)}",
            past = listing.end <= now,
            replayable = listing.canReplay(history, now),
            dismiss = { details = null },
            watch = { replay ->
                details = null
                if (replay == null || replay.canReplay(history, clockSeconds())) tune(index, true, replay)
            },
        )
    }
}

@Composable
private fun GuideProgramDetails(
    channel: LiveChannel,
    logo: ChannelLogo?,
    listing: GuideProgram,
    airtime: String,
    past: Boolean,
    replayable: Boolean,
    dismiss: () -> Unit,
    watch: (GuideProgram?) -> Unit,
) {
    val duration = stringResource(R.string.live_tv_duration_minutes, ((listing.end - listing.start + 59) / 60).coerceAtLeast(1L))
    val scroll = rememberScrollState()
    TvDialog(
        title = listing.title.ifBlank { stringResource(R.string.live_tv_guide_untitled) },
        width = 680.dp,
        modifier = Modifier.dismissGuideDialogOnBack(dismiss).onPreviewKeyEvent {
            val event = it.nativeKeyEvent
            val direction = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> -1
                KeyEvent.KEYCODE_DPAD_DOWN -> 1
                else -> return@onPreviewKeyEvent false
            }
            if (event.action == KeyEvent.ACTION_DOWN) scroll.dispatchRawDelta(direction * scroll.viewportSize * .75f)
            true
        },
        onDismissRequest = dismiss,
        actions = buildList {
            if (!past) {
                add(TvDialogAction(stringResource(R.string.live_tv_guide_watch), onClick = { watch(null) }))
            }
            if (replayable) {
                val action = if (past) R.string.live_tv_play_catch_up else R.string.live_tv_restart
                add(TvDialogAction(stringResource(action), onClick = { watch(listing) }))
            }
            add(TvDialogAction(stringResource(R.string.live_tv_guide_close), onClick = dismiss))
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (logo != null) LiveChannelLogo(logo, Modifier.size(62.dp, 46.dp))
            Column {
                Text(channel.name, style = TvPlayerType.Row, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$airtime   ·   $duration", style = TvPlayerType.RowDetail)
            }
        }
        if (listing.description.isNotBlank()) {
            Text(listing.description, style = TvPlayerType.Body,
                modifier = Modifier.heightIn(max = 154.dp).verticalScroll(scroll))
        }
        if (past && !replayable) Text(stringResource(R.string.live_tv_no_replay), style = TvPlayerType.RowDetail)
    }
}

// Handle Back inside the dialog window before the TV focus boundary can consume it.
internal fun Modifier.dismissGuideDialogOnBack(dismiss: () -> Unit) = onPreviewKeyEvent {
    val key = it.nativeKeyEvent
    if (key.keyCode != KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
    if (key.action == KeyEvent.ACTION_UP && !key.isCanceled) dismiss()
    true
}

@Composable
internal fun combinedPrograms(xml: List<GuideProgram>?, api: GuideSchedules.Entry?): List<GuideProgram> =
    remember(xml, api) {
        if (xml.isNullOrEmpty()) api?.programs.orEmpty()
        else {
            // XMLTV supplies richer text. Only Xtream can authorize replay for that start.
            val listings = api?.programs.orEmpty().associateBy { it.start }
            normalizedPrograms(xml.map { program ->
                val row = listings[program.start]
                if (row == null) program else program.copy(archiveStart = row.archiveStart, hasArchive = row.hasArchive)
            } + listings.values)
        }
    }

/** Offset from a session origin keeps sub-minute motion precise on the Unix time axis. */
@Composable
private fun animatedGuideWindow(target: Long): Long {
    val origin = remember { target }
    val offset = remember { Animatable(0f) }
    LaunchedEffect(target) {
        val next = (target - origin).toFloat()
        if (kotlin.math.abs(next - offset.value) > GUIDE_SPAN * 2) offset.snapTo(next)
        else offset.animateTo(next, tween(170))
    }
    return origin + offset.value.roundToLong()
}

@Composable
private fun GuideRuler(rail: Dp, window: Long, date: (Long) -> String, time: (Long) -> String) {
    Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(date(window), Modifier.width(rail), style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
            val slot = maxWidth / 4
            val first = guideTick(window)
            repeat(5) {
                val tick = first + it * GUIDE_TICK
                val label = if (date(tick) != date(tick - GUIDE_TICK)) "${date(tick)} · ${time(tick)}" else time(tick)
                Text(label, Modifier.offset(x = slot * ((tick - window).toFloat() / GUIDE_TICK)).width(slot),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1)
            }
        }
    }
}

/** One moving outline spans program cells of unequal widths and can reverse mid-flight. */
@Composable
private fun GuideFocus(programs: List<GuideProgram>, position: GuidePosition, row: Int, width: Dp, rail: Dp, height: Dp, categoriesOpen: Boolean) {
    val selected = programs.firstOrNull { position.time in it.start until it.end }
    val start = selected?.start ?: programs.lastOrNull { it.end <= position.time }?.end ?: position.window
    val end = selected?.end ?: programs.firstOrNull { it.start > position.time }?.start ?: position.window + GUIDE_SPAN
    fun fraction(t: Long) = ((t - position.window).toFloat() / GUIDE_SPAN).coerceIn(0f, 1f)
    val left by animateFloatAsState(fraction(start), tween(170), label = "focus start")
    val right by animateFloatAsState(fraction(end), tween(170), label = "focus end")
    val y by animateFloatAsState(row.toFloat(), tween(150), label = "focus channel")
    val shape = RoundedCornerShape(5.dp)
    val color = MaterialTheme.colorScheme.onBackground
    Box(Modifier.offset(x = rail + width * left, y = height * y)
        .size((width * (right - left) - 2.dp).coerceAtLeast(2.dp), height - 3.dp)
        .alpha(if (categoriesOpen) .52f else 1f)
        .background(color.copy(alpha = .12f), shape).border(2.dp, color, shape))
}

@Composable
private fun GuideChannelName(name: String, color: Color, twoLines: Boolean, scroll: Boolean, modifier: Modifier) {
    val style = MaterialTheme.typography.labelLarge.copy(color = color)
    if (!scroll) {
        Text(name, modifier, maxLines = if (twoLines) 2 else 1, overflow = TextOverflow.Ellipsis, style = style)
        return
    }

    // basicMarquee measures its child with unlimited width. Wrap first so the
    // first line stays put and short names keep their normal layout.
    val marquee = Modifier.basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200, velocity = 28.dp)
    if (!twoLines) {
        Text(name, modifier.then(marquee), maxLines = 1, style = style)
        return
    }
    BoxWithConstraints(modifier) {
        val layout = rememberTextMeasurer().measure(
            name, style, maxLines = 2, constraints = Constraints(maxWidth = constraints.maxWidth),
        )
        if (layout.hasVisualOverflow && layout.lineCount == 2) {
            val split = layout.getLineStart(1)
            Column {
                Text(name.substring(0, split).trimEnd(), maxLines = 1, style = style)
                Text(name.substring(split), marquee, maxLines = 1, style = style)
            }
        } else {
            Text(name, maxLines = 2, style = style)
        }
    }
}

@Composable
private fun GuideTrack(
    programs: List<GuideProgram>,
    window: Long,
    now: Long,
    days: Int,
    showCatchUp: Boolean,
    fallback: String,
    untitled: String,
) {
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = 3.dp).clip(RoundedCornerShape(5.dp))) {
        val width = maxWidth
        fun x(instant: Long): Dp = width * ((instant - window).toFloat() / GUIDE_SPAN)
        val nowX = x(now.coerceIn(window, window + GUIDE_SPAN))
        val end = window + GUIDE_SPAN
        var cursor = window
        for (p in programs) {
            if (p.end <= cursor) continue
            if (p.start >= end) break
            if (cursor < p.start) GuideCell(x(cursor), x(p.start), nowX, fallback, true)
            val start = maxOf(cursor, p.start)
            cursor = minOf(end, p.end)
            val title = p.title.ifBlank { untitled }
            val replayable = showCatchUp && p.end <= now && p.canReplay(days, now)
            GuideCell(x(start), x(cursor), nowX, if (replayable) "↶  $title" else title, false)
        }
        if (cursor < end) GuideCell(x(cursor), width, nowX, fallback, true)
        if (now in window until end) {
            Box(Modifier.offset(x = nowX).width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
        }
    }
}

@Composable
private fun GuideCell(left: Dp, right: Dp, nowX: Dp, title: String, gap: Boolean) {
    val colors = MaterialTheme.colorScheme
    val surface = colors.onBackground.copy(alpha = if (gap) .055f else .13f)
    val elapsed = Color.White.copy(alpha = if (colors.background.luminance() > .5f) .62f else .16f)
    Box(Modifier.offset(x = left).width((right - left - 2.dp).coerceAtLeast(0.dp)).fillMaxHeight()
        .clip(RoundedCornerShape(5.dp)).background(surface).drawBehind {
            val shaded = (nowX - left).toPx().coerceIn(0f, size.width)
            if (shaded > 0) drawRect(elapsed, size = Size(shaded, size.height))
        }.padding(horizontal = 8.dp), contentAlignment = Alignment.CenterStart) {
        Text(title, color = colors.onBackground, style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun LiveChannelLogo(logo: ChannelLogo, modifier: Modifier) {
    val context = LocalContext.current
    AsyncImage(
        model = remember(logo) {
            ImageRequest.Builder(context).data(logo.url)
                .diskCachePolicy(if (logo.reusable) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .build()
        }, contentDescription = null, contentScale = ContentScale.Fit,
        modifier = modifier,
    )
}
