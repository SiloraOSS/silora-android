package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction

@Composable
internal fun LiveGuide(
    channels: List<LiveChannel>,
    logos: Map<Long, ChannelLogo>,
    favorites: Map<Long, String>,
    schedules: GuideSchedules,
    cursor: MutableState<GuidePosition>,
    categoriesOpen: Boolean,
    openCategories: () -> Unit,
    tune: (index: Int, watchLive: Boolean) -> Unit,
    toggle: (LiveChannel) -> Unit,
) {
    var position by cursor
    val grid = remember { FocusRequester() }
    val nowButton = remember { FocusRequester() }
    var gridFocused by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(clockSeconds()) }
    // Only the visible rows have active fetches. The session retains recently visited schedules.
    val rows = remember(schedules) { mutableStateMapOf<Long, GuideSchedules.Entry>() }
    val xmlRows = remember(schedules) { mutableStateMapOf<Long, List<GuideProgram>>() }
    val guideIndex = schedules.index
    val index = remember(channels, position.channelId, position.topRow) {
        channels.indexOfFirst { it.id == position.channelId }.takeIf { it >= 0 }
            ?: position.topRow.coerceIn(channels.indices)
    }
    val channel = channels[index]
    val schedule = rows[channel.id] ?: schedules.cached(channel)
    val selectedPrograms = combinedPrograms(xmlRows[channel.id], schedule)
    val program = selectedPrograms.firstOrNull { position.time >= it.start && position.time < it.end }
    var details by remember { mutableStateOf<GuideProgram?>(null) }
    var menuChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var selectDown by remember { mutableStateOf<Long?>(null) }
    val holdMillis = ViewConfiguration.getLongPressTimeout().toLong()
    LaunchedEffect(selectDown) {
        val press = selectDown ?: return@LaunchedEffect
        delay(holdMillis)
        if (selectDown == press) {
            menuChannel = channel
            selectDown = null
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
    LaunchedEffect(details, menuChannel, categoriesOpen) {
        if (details == null && menuChannel == null && !categoriesOpen) grid.requestFocus()
    }

    fun enter() {
        if (program != null && program.start > clockSeconds()) details = program else tune(index, false)
    }
    fun jumpNow() {
        val instant = clockSeconds()
        now = instant
        position = position.copy(time = instant, window = guideTick(instant), followNow = true)
        grid.requestFocus()
    }

    Row(Modifier.fillMaxWidth().padding(end = GuidePreviewWidth + 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val range = program?.let { "${time(it.start)} – ${time(it.end)}" } ?: time(position.time)
            Text("${channel.name}   ·   ${date(position.time)}   ·   $range", style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.onPreviewKeyEvent {
            if (it.nativeKeyEvent.keyCode != KeyEvent.KEYCODE_DPAD_DOWN) false
            else {
                if (it.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) grid.requestFocus()
                true
            }
        }, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = { jumpNow() }, modifier = Modifier.focusRequester(nowButton)) {
                Text(stringResource(R.string.live_tv_guide_now))
            }
        }
    }
    Text(program?.description.orEmpty(), modifier = Modifier.fillMaxWidth().padding(end = GuidePreviewWidth + 12.dp).height(36.dp),
        style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val rail = 174.dp
    val window = animatedGuideWindow(position.window)
    val height = 43.dp
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val visible = ((maxHeight - 32.dp) / height).toInt().coerceAtLeast(1)
            val top = position.topRow.coerceIn((index - visible + 1).coerceAtLeast(0), index)
                .coerceAtMost((channels.size - visible).coerceAtLeast(0))
            // Anchor to the provider ID before a cached lineup is replaced or reordered.
            LaunchedEffect(channels, visible) {
                val current = position
                val row = channels.indexOfFirst { it.id == current.channelId }.takeIf { it >= 0 }
                    ?: current.topRow.coerceIn(channels.indices)
                position = current.row(row, channels, visible)
            }
            Column(Modifier.fillMaxSize().focusRequester(grid).onFocusChanged {
                gridFocused = it.isFocused
                if (!it.isFocused) selectDown = null
            }
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    when (key.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            // Only complete presses that started in this grid. A category button
                            // can hand focus back before the remote sends its final key-up.
                            if (key.action == KeyEvent.ACTION_DOWN && key.isLongPress && selectDown != null) {
                                // Injected remote events can signal a hold without advancing the up timestamp.
                                selectDown = null
                                menuChannel = channel
                            } else if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                                selectDown = key.downTime
                            } else if (key.action == KeyEvent.ACTION_UP && selectDown == key.downTime) {
                                selectDown = null
                                if (!key.isCanceled) {
                                    if (key.eventTime - key.downTime >= holdMillis) menuChannel = channel else enter()
                                }
                            }
                        }
                        KeyEvent.KEYCODE_MENU -> if (key.action == KeyEvent.ACTION_UP) menuChannel = channel
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (key.action == KeyEvent.ACTION_DOWN) {
                            // A held arrow can deliver multiple events before Compose draws another frame.
                            val row = channels.indexOfFirst { it.id == position.channelId }.takeIf { it >= 0 } ?: index
                            val next = row + if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                            if (next < 0) nowButton.requestFocus()
                            else if (next in channels.indices) position = position.row(next, channels, visible)
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (key.action == KeyEvent.ACTION_DOWN) {
                            val right = key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            val next = position.step(selectedPrograms, if (right) 1 else -1, clockSeconds())
                            if (!right && next == position) {
                                if (key.repeatCount == 0) openCategories()
                            } else {
                                position = next
                            }
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }.semantics {
                    contentDescription = "${channel.name}, $label, ${date(position.time)}, ${time(position.time)}"
                    onClick {
                        enter()
                        true
                    }
                    onLongClick {
                        menuChannel = channel
                        true
                    }
                }.focusable()) {
                GuideRuler(rail, window, date, time)
                val first by animateFloatAsState(top.toFloat(), tween(150), label = "guide rows")
                BoxWithConstraints(Modifier.fillMaxWidth().height(height * visible).clipToBounds()) {
                    val start = floor(first).toInt().coerceIn(channels.indices)
                    val end = (ceil(first).toInt() + visible).coerceAtMost(channels.size)
                    for (row in start until end) {
                        val item = channels[row]
                        key(item.id) {
                            DisposableEffect(item.id) {
                                onDispose {
                                    rows.remove(item.id)
                                    xmlRows.remove(item.id)
                                }
                            }
                            LaunchedEffect(guideIndex, item.id) {
                                if (guideIndex != null) xmlRows[item.id] = withContext(Dispatchers.IO) {
                                    guideIndex.programs(item.id)
                                }
                            }
                            LaunchedEffect(schedules, item.id) {
                                schedules.observe(item) { rows[item.id] = it }
                            }
                            val data = rows[item.id] ?: schedules.cached(item)
                            Row(Modifier.offset(y = height * (row - first)).fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
                                Row(Modifier.width(rail), verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(36.dp, 28.dp), contentAlignment = Alignment.Center) {
                                        val logo = item.logo ?: logos[item.id]
                                        if (logo != null) LiveChannelLogo(logo, Modifier.fillMaxSize())
                                    }
                                    Text(item.name, Modifier.padding(start = 6.dp, end = 8.dp), maxLines = 2,
                                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                                }
                                GuideTrack(combinedPrograms(xmlRows[item.id], data), window, now,
                                    when {
                                        data == null -> loading
                                        data.failed -> unavailable
                                        else -> empty
                                    }, untitled)
                            }
                        }
                    }
                    if (gridFocused) {
                        GuideFocus(selectedPrograms, position, index - top, maxWidth - rail, rail, height)
                    }
                }
            }
        }
        Text(stringResource(R.string.live_tv_guide_controls), style = MaterialTheme.typography.labelSmall)
    }
    menuChannel?.let { target ->
        val favoriteAction = if (target.id in favorites) R.string.live_tv_remove_favorite else R.string.live_tv_add_favorite
        TvDialog(
            title = target.name,
            modifier = Modifier.dismissGuideDialogOnBack { menuChannel = null },
            onDismissRequest = { menuChannel = null },
            actions = listOf(
                TvDialogAction(stringResource(favoriteAction), onClick = {
                    menuChannel = null
                    toggle(target)
                }),
                TvDialogAction(stringResource(R.string.live_tv_jump_now), onClick = {
                    menuChannel = null
                    jumpNow()
                }),
            ),
        )
    }
    details?.let { listing ->
        TvDialog(
            title = listing.title.ifBlank { untitled },
            modifier = Modifier.dismissGuideDialogOnBack { details = null },
            onDismissRequest = { details = null },
            message = "${channel.name}   ·   ${date(listing.start)}   ·   ${time(listing.start)} – ${time(listing.end)}",
            actions = listOf(
                TvDialogAction(stringResource(R.string.live_tv_guide_watch), onClick = {
                    details = null
                    tune(index, true)
                }),
                TvDialogAction(stringResource(R.string.live_tv_guide_close), onClick = { details = null }),
            ),
            content = {
                if (listing.description.isNotBlank()) Text(listing.description, maxLines = 7, overflow = TextOverflow.Ellipsis)
            },
        )
    }
}

// Handle Back inside the dialog window before the TV focus boundary can consume it.
private fun Modifier.dismissGuideDialogOnBack(dismiss: () -> Unit) = onPreviewKeyEvent {
    val key = it.nativeKeyEvent
    if (key.keyCode != KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
    if (key.action == KeyEvent.ACTION_UP && !key.isCanceled) dismiss()
    true
}

@Composable
internal fun combinedPrograms(xml: List<GuideProgram>?, api: GuideSchedules.Entry?): List<GuideProgram> =
    remember(xml, api) {
        if (xml.isNullOrEmpty()) api?.programs.orEmpty()
        else normalizedPrograms(xml + api?.programs.orEmpty())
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
private fun GuideFocus(programs: List<GuideProgram>, position: GuidePosition, row: Int, width: Dp, rail: Dp, height: Dp) {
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
        .background(color.copy(alpha = .12f), shape).border(2.dp, color, shape))
}

@Composable
private fun GuideTrack(programs: List<GuideProgram>, window: Long, now: Long, fallback: String, untitled: String) {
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
            GuideCell(x(start), x(cursor), nowX, p.title.ifBlank { untitled }, false)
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
