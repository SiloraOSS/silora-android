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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.tv.material3.ColorScheme
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.text.SimpleDateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import org.siloserver.silo.common.i18n.currentFormatLocale
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.GUIDE_LOG_TAG
import org.siloserver.silo.common.livetv.GuideGenre
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveNameTarget
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.liveNamesFor
import org.siloserver.silo.common.livetv.overlapsGuide
import org.siloserver.silo.tv.ui.focus.playTvNavigationSound
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.GuideFocusStyle
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType

private const val GUIDE_ROW_MS = 158
private const val GUIDE_TIME_MS = 179
private const val GUIDE_PAGE_REPEAT_MS = 400L
private const val GUIDE_NUMBER_DIGITS = 3
private val GuideRowGap = 3.dp

/** The grid starts paging. Its parent also sees releases and keys intercepted before the grid, such as Back. */
internal class GuidePageHold {
    private var code: Int? = null
    private var repeatJob: Job? = null

    fun cancel() {
        repeatJob?.cancel()
        repeatJob = null
        code = null
    }

    fun onInput(key: KeyEvent) {
        if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 ||
            key.keyCode == code && (key.action == KeyEvent.ACTION_UP || key.isCanceled)
        ) cancel()
    }

    fun start(keyCode: Int, scope: CoroutineScope, step: () -> Boolean) {
        if (!step()) return
        code = keyCode
        // Native repeat rates differ by remote. Only the initial down starts this clock.
        repeatJob = scope.launch {
            do {
                delay(GUIDE_PAGE_REPEAT_MS)
            } while (step())
        }
    }
}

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
    category: Category,
    helpOpen: Boolean,
    openHelp: () -> Unit,
    editor: GuideEditor?,
    updating: Boolean,
    startEdit: (GuideEditor) -> Unit,
    channels: List<LiveChannel>,
    sources: Map<String, PlaylistGuide>,
    favorites: Map<ChannelKey, String>,
    cursor: MutableState<GuidePosition>,
    pageHold: GuidePageHold,
    panel: GuidePanel,
    openCategories: () -> Unit,
    onGridFocused: () -> Unit,
    tune: (index: Int, expand: Boolean, replay: GuideProgram?) -> Unit,
    toggle: (LiveChannel) -> Unit,
    hide: (LiveChannel) -> Unit,
    manageChannels: (LiveChannel) -> Unit,
) {
    var position by cursor
    val categoriesOpen = panel != GuidePanel.Grid
    val grid = remember { FocusRequester() }
    var rowJump by remember { mutableIntStateOf(0) }
    var gridFocused by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(clockSeconds()) }
    // Only visible rows keep a refresh timer. Nearby rows share two background requests.
    val prefetchSlots = remember { Semaphore(2) }
    val selection = position
    val index = editor?.index ?: remember(channels, selection.channelKey, selection.channelIndex) {
        selection.indexIn(channels)
    }
    val channel = channels[index]
    val moving = editor is GuideEditor.Reorder && editor.moving
    val visibility = editor as? GuideEditor.Visibility
    val source = sources.getValue(channel.playlist)
    val global = category.playlist == null
    val displayName = channel.displayName
    val channelLabel = if (global && sources.size > 1) "$displayName · ${source.playlist.name}" else displayName
    val history = source.days(channel)
    val listings = source.schedules.listings(
        channel, history, selection.time,
        checkArchiveAt = selection.time.takeIf { selection.freeScroll && !categoriesOpen && editor == null },
        forGrid = true,
    )
    val schedule = listings.api
    val dvr = LocalDvr.current
    val selectedPrograms = listings.programs
    val program = selectedPrograms.firstOrNull { selection.time >= it.start && selection.time < it.end }
    // A lineup refresh can remove the highlighted channel while a dialog is open.
    var details by remember(channel.key) { mutableStateOf<GuideProgram?>(null) }
    var menuOpen by remember(channel.key) { mutableStateOf(false) }
    var renaming by remember(channel.key) { mutableStateOf(false) }
    var assigning by remember(channel.key) { mutableStateOf(false) }
    val press = remember { GuidePress() }
    val navigationSoundView = LocalView.current
    var ignoreHistoryEntryRepeats by remember { mutableStateOf(false) }
    fun handlePress(key: KeyEvent, tap: () -> Unit) {
        press.handle(key, tap) {
            if (key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                ignoreHistoryEntryRepeats = key.action == KeyEvent.ACTION_DOWN
                val previous = position
                position = previous.unpin(selectedPrograms, clockSeconds())
                if (position.time != previous.time) {
                    navigationSoundView.playTvNavigationSound(FocusDirection.Left)
                }
            } else {
                menuOpen = true
            }
        }
    }
    val context = LocalContext.current
    val locale = currentFormatLocale()
    val timeFormat = remember(context, locale, android.text.format.DateFormat.is24HourFormat(context)) {
        android.text.format.DateFormat.getTimeFormat(context)
    }
    val dateFormat = remember(locale) { SimpleDateFormat("EEE, MMM d", locale) }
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
    LaunchedEffect(cursor) {
        while (true) {
            now = clockSeconds()
            if (position.followNow) position = position.at(now)
            delay((60 - now % 60) * 1000)
        }
    }
    LaunchedEffect(details, menuOpen, assigning, renaming, categoriesOpen, helpOpen) {
        if (details == null && !menuOpen && !renaming && !assigning && !categoriesOpen && !helpOpen) grid.requestFocus()
    }

    fun activateSelection() {
        val instant = clockSeconds()
        when {
            program != null && program.start > instant -> details = program
            program != null && program.end <= instant -> {
                if (program.canRequestArchive(history, instant)) tune(index, true, program) else details = program
            }
            program == null && selection.freeScroll && selection.time < instant -> Unit
            else -> tune(index, false, null)
        }
    }

    // A direction and OK can arrive in the same frame. Keep the row, listing and
    // archive permissions together, even when the cursor has already moved on.
    var pendingEnter by remember { mutableStateOf<GuidePosition?>(null) }
    fun enter() {
        val target = position
        if (target == selection) activateSelection() else pendingEnter = target
    }
    pendingEnter?.let { target ->
        SideEffect {
            pendingEnter = null
            if (target == selection && target == position && target.channelKey == channel.key &&
                gridFocused && !categoriesOpen && !helpOpen && !updating && editor == null
            ) {
                activateSelection()
            }
        }
    }

    // Reserve the preview's height even before its first frame, so tuning never shifts the grid.
    val headerHeight = when {
        !options.showPreview -> 96.dp
        options.twoLineNames -> 162.dp
        else -> 171.dp
    }
    val editorHint = when {
        editor is GuideEditor.Favorites -> R.string.live_tv_favorites_controls
        visibility != null -> R.string.live_tv_channels_controls
        moving -> R.string.live_tv_moving_controls
        editor is GuideEditor.Reorder -> R.string.live_tv_reorder_controls
        else -> null
    }
    val hintHeight = if (editorHint != null && options.showPreview && options.twoLineNames) 20.dp else 0.dp
    val marked = dvr?.matching(channel, program)
    val recordingLabel = marked?.let { it.status.label() }
    val pastProgram = program?.takeIf { it.end <= now }
    val showCatchUp = pastProgram?.canRequestArchive(history, now) == true
    val heading = if (pastProgram != null && !showCatchUp) {
        stringResource(R.string.live_tv_not_recorded, label)
    } else label
    val range = program?.let { "${time(it.start)} – ${time(it.end)}" } ?: time(position.time)
    val stacked = categoriesOpen && options.showPreview
    val ink = MaterialTheme.colorScheme.onBackground
    val metadataStyle = MaterialTheme.typography.labelSmall.copy(letterSpacing = (-.2).sp)
    // The label changes as the sidebar opens. Keep its line metrics and the gap
    // below it stable so the program title can wrap without moving its first line.
    val headerLabelStyle = MaterialTheme.typography.titleSmall.copy(
        fontSize = 15.sp, lineHeight = 19.sp, letterSpacing = .35.sp)
    val favorite = if (editor is GuideEditor.Favorites) editor.checked(channel.key) else channel.key in favorites
    val day = date(position.time)
    val scheduleLabel = if (day == date(now)) range else "$day  ·  $range"
    Column(header.fillMaxWidth().height(headerHeight - hintHeight).padding(top = if (options.standardPreview) 13.dp else 0.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val labelSpace = Modifier.weight(1f).padding(end = 6.dp)
            if (stacked) {
                Text(channelLabel, labelSpace, style = headerLabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                GuideGroupHeading(category, channel, source, editor, headerLabelStyle, labelSpace)
            }
            if (recordingLabel != null) {
                Text("● $recordingLabel", style = metadataStyle, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 6.dp), maxLines = 1)
            }
            Box(Modifier.size(16.dp)) {
                if (favorite) {
                    Icon(Icons.Filled.Star, stringResource(R.string.live_tv_checked),
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxSize())
                }
            }
        }
        Text(heading, Modifier.padding(top = if (options.showPreview) 9.dp else 3.dp),
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 30.sp, lineHeight = 35.sp, letterSpacing = (-.8).sp),
            maxLines = if (stacked) 2 else 1, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth().padding(top = if (options.showPreview) 5.dp else 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!stacked) {
                Text("$displayName  ·", Modifier.weight(1f, fill = false), style = metadataStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(scheduleLabel, style = metadataStyle.copy(fontWeight = FontWeight.Normal), color = ink.copy(alpha = .92f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showCatchUp) {
                Icon(
                    Icons.Filled.History,
                    contentDescription = stringResource(R.string.live_tv_search_replay),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            } else if (program != null && now in program.start until program.end) {
                GuideProgress(program, now)
            }
        }
        Text(program?.description.orEmpty(),
            modifier = Modifier.fillMaxWidth().padding(top = if (options.showPreview) 10.dp else 3.dp),
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 17.5.sp, letterSpacing = (-.15).sp),
            color = ink.copy(alpha = .8f), overflow = TextOverflow.Ellipsis)
    }
    val rail = (if (options.twoLineNames) 272.dp else 250.dp) + (if (editor != null) 33.dp else 0.dp)
    val numberStyle = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum", textAlign = TextAlign.Center)
    // Center numbers in the same space across groups. Fit longer numbers without moving logos or names.
    val numberWidth = if (options.showChannelNumbers) {
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        remember(measurer, density, numberStyle) {
            val sample = "8".repeat(GUIDE_NUMBER_DIGITS)
            with(density) { measurer.measure(sample, numberStyle).size.width.toDp() }
        }
    } else null
    val window = animatedGuideWindow(position.window)
    val rulerHeight = if (options.standardPreview) 26.dp else 32.dp
    val height = if (options.twoLineNames) 56.dp else 43.dp
    Column(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val visible = ((maxHeight - rulerHeight) / height).toInt().coerceAtLeast(1)
            val top = firstGuideRow(index, channels.size, visible)
            val loop = options.loopChannels
            // Keep each job keyed as the row moves on screen. The visible
            // observer can then share an in-flight request or bypass the queue.
            val page = visible.coerceAtMost(channels.size)
            val nearbyRows = remember(top, page, channels.size, loop) {
                buildSet {
                    for (slot in top until top + page) add(slot % channels.size)
                    for (distance in 1..page) {
                        val below = top + page - 1 + distance
                        val above = top - distance
                        if (below < channels.size || loop) add(below % channels.size)
                        if (above >= 0 || loop) add(Math.floorMod(above, channels.size))
                    }
                }
            }
            for (row in nearbyRows) {
                val nearby = channels[row]
                key(nearby.key) {
                    val schedules = sources.getValue(nearby.playlist).schedules
                    LaunchedEffect(schedules, schedules.index, schedules.assignment(nearby), selection.window) {
                        if (Math.floorMod(row - top, channels.size) >= page) {
                            schedules.prefetch(nearby, prefetchSlots, selection.time, selection.window)
                        }
                    }
                }
            }
            // The visibility editor restores hidden rows above the highlighted channel.
            // Update the cursor to its new index without changing the guide time.
            LaunchedEffect(channels, cursor, visibility) {
                val current = position
                position = current.row(visibility?.index ?: current.indexIn(channels), channels)
            }
            val pageScope = rememberCoroutineScope()
            val windowInfo = LocalWindowInfo.current
            val pagingEnabled = !updating && (editor == null || visibility != null) && !categoriesOpen && !helpOpen &&
                details == null && !menuOpen && !renaming && !assigning && windowInfo.isWindowFocused
            LifecycleResumeEffect(channels, page, pagingEnabled, loop, options.reverseGuidePaging, visibility) {
                onPauseOrDispose { pageHold.cancel() }
            }
            fun movePage(down: Boolean): Boolean {
                if (!gridFocused || !windowInfo.isWindowFocused) return false
                val row = visibility?.index ?: position.indexIn(channels)
                // Stop at the end of a partial page before wrapping on the next step.
                val target = when {
                    loop && down && row == channels.lastIndex -> 0
                    loop && !down && row == 0 -> channels.lastIndex
                    down -> (row + page).coerceAtMost(channels.lastIndex)
                    else -> (row - page).coerceAtLeast(0)
                }
                if (target == row) return false
                rowJump++
                visibility?.moveTo(target)
                position = position.row(target, channels)
                return true
            }
            val visibilityLabel = visibility?.let {
                stringResource(if (it.hidden(channel.key)) R.string.live_tv_group_hidden else R.string.live_tv_group_visible)
            }
            Column(Modifier.fillMaxSize().focusRequester(grid).onFocusChanged {
                gridFocused = it.isFocused
                if (gridFocused) onGridFocused()
                if (!it.isFocused) {
                    press.cancel()
                    pageHold.cancel()
                }
            }
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    if (updating) return@onPreviewKeyEvent true
                    if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP || key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (key.action == KeyEvent.ACTION_DOWN) {
                            press.cancel()
                            // A held arrow can deliver multiple events before Compose draws another frame.
                            val row = editor?.index ?: position.indexIn(channels)
                            val next = row + if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1
                            val target = when {
                                next in channels.indices -> next
                                !loop || channels.size == 1 ->
                                    return@onPreviewKeyEvent true
                                else -> {
                                    rowJump++
                                    if (next < 0) channels.lastIndex else 0
                                }
                            }
                            editor?.moveTo(target)
                            position = position.row(target, channels)
                            navigationSoundView.playTvNavigationSound(
                                if (key.keyCode == KeyEvent.KEYCODE_DPAD_UP) FocusDirection.Up else FocusDirection.Down,
                            )
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (pagingEnabled && (key.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ||
                            key.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) {
                        if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 && !key.isCanceled) {
                            press.cancel()
                            val down = (key.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) != options.reverseGuidePaging
                            pageHold.start(key.keyCode, pageScope) { movePage(down) }
                        }
                        return@onPreviewKeyEvent true
                    }
                    if (editor != null) {
                        if (key.action == KeyEvent.ACTION_DOWN) {
                            when (key.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                                    if (key.repeatCount == 0) {
                                        val from = editor.index
                                        editor.horizontal(key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                                        if (from != editor.index) {
                                            rowJump++
                                            navigationSoundView.playTvNavigationSound(
                                                if (key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) FocusDirection.Right
                                                else FocusDirection.Left,
                                            )
                                        }
                                    }
                                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                                KeyEvent.KEYCODE_BUTTON_A -> if (key.repeatCount == 0) editor.select()
                                else -> return@onPreviewKeyEvent false
                            }
                            position = position.row(editor.index, channels)
                        }
                        return@onPreviewKeyEvent true
                    }
                    when (key.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                        KeyEvent.KEYCODE_BUTTON_A -> handlePress(key, ::enter)
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val right = key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            if (!right && ignoreHistoryEntryRepeats) {
                                // Only the hold that unlocked history is limited to one step.
                                if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount > 0) {
                                    return@onPreviewKeyEvent true
                                }
                                ignoreHistoryEntryRepeats = false
                            }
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
                                    if (next != position) {
                                        navigationSoundView.playTvNavigationSound(
                                            if (right) FocusDirection.Right else FocusDirection.Left,
                                        )
                                    }
                                    position = next
                                }
                            }
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                }.semantics {
                    val name = if (options.showChannelNumbers) "${index + 1} $displayName" else displayName
                    contentDescription = "$name, $label, ${date(position.time)}, ${time(position.time)}"
                    if (visibilityLabel != null) stateDescription = visibilityLabel
                    else if (recordingLabel != null) stateDescription = recordingLabel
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
                GuideRuler(rail, window, now, date, time, rulerHeight)
                // Snap on restore, wrap or page jumps. Animate individual row steps.
                val first = key(rowJump, channels.size, visible, visibility) {
                    animateFloatAsState(top.toFloat(), tween(GUIDE_ROW_MS), label = "guide rows").value
                }
                BoxWithConstraints(Modifier.fillMaxWidth().height(height * visible).clipToBounds()) {
                    val start = floor(first).toInt().coerceIn(channels.indices)
                    val end = (ceil(first).toInt() + visible).coerceAtMost(channels.size)
                    val colors = MaterialTheme.colorScheme
                    val shape = RoundedCornerShape(6.dp)
                    val showFocus = editor == null && (gridFocused || categoriesOpen)
                    // Held keys can move the selection several channels ahead of the scrolling rows.
                    // Both outlines use the same animated slot for emphasis while input follows index.
                    val outlineSlot = if (showFocus && options.focusStyle.usesOutline) {
                        key(rowJump, channels.size, visible) {
                            animateFloatAsState((index - top).toFloat(), tween(GUIDE_ROW_MS), label = "focus channel").value
                        }
                    } else null
                    val emphasizedRow = if (outlineSlot != null) (first + outlineSlot).roundToInt() else index
                    val outlineBounds = outlineSlot?.let {
                        Modifier.offset(y = height * it).height(height - GuideRowGap)
                    }
                    val trackWidth = maxWidth - rail
                    val nowX = trackWidth * ((now - window).toFloat() / GUIDE_SPAN).coerceIn(0f, 1f)
                    if (outlineBounds != null && options.focusStyle == GuideFocusStyle.OutlinePlus) {
                        val accent = colors.primary
                        val gradient = remember(accent) {
                            Brush.horizontalGradient(
                                0f to accent.copy(alpha = .19f),
                                .8f to accent.copy(alpha = .11f),
                                1f to Color.Transparent,
                            )
                        }
                        Box(outlineBounds.width(rail).background(gradient, shape))
                    } else if (editor != null) {
                        val focusRow = key(rowJump, visible) {
                            animateFloatAsState((index - top).toFloat(), tween(GUIDE_ROW_MS), label = "editor focus").value
                        }
                        Box(Modifier.offset(y = height * focusRow).fillMaxWidth().height(height)
                            .background(colors.secondary.copy(alpha = if (moving) .26f else .12f), shape)
                            .border(5.dp, colors.secondary.copy(alpha = .32f), shape)
                            .border(2.dp, colors.secondary, shape))
                    }
                    val traceRows = remember { android.util.Log.isLoggable(GUIDE_LOG_TAG, android.util.Log.DEBUG) }
                    for (row in start until end) {
                        val item = channels[row]
                        key(item.key) {
                            val owner = sources.getValue(item.playlist)
                            val days = owner.days(item)
                            val rowListings = if (row == index) listings else owner.schedules.listings(
                                item, days, selection.time, forGrid = true,
                            )
                            val data = rowListings.api
                            if (traceRows) {
                                val missing = if (data == null) "waiting" else "gap"
                                val state = if (rowListings.programs.any { it.overlapsGuide(window) }) "title" else missing
                                val left = if (rowListings.programs.any { window in it.start until it.end }) "title" else missing
                                DisposableEffect(state, left) {
                                    val entered = android.os.SystemClock.elapsedRealtime()
                                    android.util.Log.d(GUIDE_LOG_TAG, "row $row $state xml=${owner.schedules.index != null} left=$left")
                                    onDispose {
                                        val elapsed = android.os.SystemClock.elapsedRealtime() - entered
                                        android.util.Log.d(GUIDE_LOG_TAG, "end $row $state ms=$elapsed left=$left")
                                    }
                                }
                            }
                            // Animate a swap in lineup coordinates, then apply the same
                            // scroll offset as every other row so a carried channel stays put.
                            val itemRow = if (editor is GuideEditor.Reorder) key(rowJump) {
                                animateFloatAsState(row.toFloat(), tween(GUIDE_ROW_MS), label = "channel swap").value
                            } else row.toFloat()
                            val bounds = Modifier.offset(y = height * (itemRow - first)).height(height)
                            val hidden = visibility?.hidden(item.key) == true
                            if (visibility != null) {
                                // Keep the eye after the catch-up clock, outside the dimmed listing.
                                Box(bounds.offset(x = rail - 33.dp).width(33.dp).padding(bottom = GuideRowGap),
                                    contentAlignment = Alignment.CenterStart) {
                                    Icon(
                                        if (hidden) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        stringResource(if (hidden) R.string.live_tv_group_hidden else R.string.live_tv_group_visible),
                                        tint = colors.primary, modifier = Modifier.size(21.dp),
                                    )
                                }
                            }
                            Row(bounds.fillMaxWidth().then(if (hidden) Modifier.alpha(.55f) else Modifier),
                                verticalAlignment = Alignment.CenterVertically) {
                                val picked = moving && row == index
                                val selected = showFocus && row == emphasizedRow
                                val channelInk = when {
                                    picked -> colors.onSecondary
                                    selected -> colors.primary
                                    else -> colors.onBackground
                                }
                                val railStyle = when {
                                    picked -> Modifier.background(colors.secondary, shape)
                                    visibility != null -> Modifier.padding(end = 33.dp)
                                    else -> Modifier
                                }
                                Row(Modifier.width(rail).fillMaxHeight().padding(bottom = GuideRowGap).then(railStyle), verticalAlignment = Alignment.CenterVertically) {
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
                                    if (numberWidth != null) {
                                        val number = (row + 1).toString()
                                        BasicText(
                                            number,
                                            modifier = Modifier.padding(end = if (options.showLogos) 6.dp else 0.dp).width(numberWidth),
                                            style = numberStyle,
                                            color = { if (picked || selected) channelInk else channelInk.copy(alpha = .82f) },
                                            autoSize = if (number.length > GUIDE_NUMBER_DIGITS) {
                                                TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = numberStyle.fontSize)
                                            } else null,
                                            maxLines = 1,
                                        )
                                    }
                                    if (options.showLogos) Box(Modifier.size(42.dp, 30.dp), contentAlignment = Alignment.Center) {
                                        val logo = owner.logo(item)
                                        if (logo != null) LiveChannelLogo(logo, Modifier.fillMaxSize())
                                    }
                                    GuideChannelName(
                                        name = item.displayName,
                                        color = channelInk,
                                        twoLines = options.twoLineNames,
                                        scroll = options.scrollNames && gridFocused && row == index &&
                                            !categoriesOpen && !menuOpen && !renaming && details == null,
                                        modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                                    )
                                    if (days > 0) {
                                        Icon(
                                            Icons.Filled.Schedule,
                                            contentDescription = stringResource(R.string.live_tv_channel_catch_up),
                                            tint = if (selected) channelInk else channelInk.copy(alpha = .82f),
                                            modifier = Modifier.padding(end = 7.dp).size(16.dp),
                                        )
                                    }
                                }
                                GuideTrack(item, rowListings.programs, window, nowX, options,
                                    owner.playlist.genreColors, selection.time.takeIf { selected }, categoriesOpen,
                                    when {
                                        data == null -> loading
                                        data.failed -> unavailable
                                        else -> empty
                                    }, untitled)
                            }
                        }
                    }
                    if (outlineBounds != null) {
                        key(rowJump, channels.size, visible) {
                            GuideFocus(selectedPrograms, position, trackWidth, rail, categoriesOpen, outlineBounds)
                        }
                    }
                    // Keep the marker continuous through row gaps, even while the rows scroll.
                    if (now in window until window + GUIDE_SPAN) {
                        GuideNowLine(rail + nowX, height * page - GuideRowGap)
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
        val restartable = listing != null && listing.end > now && listing.canOpenArchive(history, now)
        val categoryTitle = category.title()
        val playlistLabel = when {
            sources.size == 1 -> null
            global -> stringResource(R.string.live_tv_all_playlists)
            else -> source.playlist.name
        }
        val pinned = remember { channel }
        val scheduled = dvr?.matching(pinned, listing)
        GuideChannelMenu(
            channel = channelLabel,
            recording = if (dvr == null || listing != null && listing.end <= now) null else {
                val action = when {
                    scheduled?.active == true -> R.string.dvr_recording
                    scheduled != null -> R.string.dvr_view_schedule
                    listing != null && listing.start > now -> R.string.dvr_record_airing
                    else -> R.string.dvr_record_now
                }
                action to {
                    menuOpen = false
                    dvr.open(pinned, listing)
                }
            },
            category = if (playlistLabel != null) "$categoryTitle · $playlistLabel" else categoryTitle,
            favorite = favorite,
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
            manageChannels = {
                menuOpen = false
                manageChannels(channel)
            },
            rename = {
                menuOpen = false
                renaming = true
            },
            assign = {
                menuOpen = false
                assigning = true
            },
            details = if (listing == null) null else ({
                menuOpen = false
                details = listing
            }),
            hide = {
                menuOpen = false
                hide(channel)
            },
            restart = if (!restartable) null else ({
                menuOpen = false
                val instant = clockSeconds()
                if (listing.end > instant && listing.canOpenArchive(history, instant)) tune(index, true, listing)
            }),
        )
    }
    if (renaming) {
        TvRenameDialog(LiveNameTarget.Channel(channel)) { renaming = false }
    }
    if (assigning) {
        AssignEpgDialog(channel, source, dismiss = { assigning = false })
    }
    details?.let { opened ->
        // A schedule recheck can finish after OK. Keep the dialog on the
        // same broadcast and never borrow a replacement program's recording.
        val listing = selectedPrograms.firstOrNull { it.start == opened.start && it.end == opened.end }
            ?: opened.copy(archiveStart = null, hasArchive = false)
        GuideProgramDetails(
            channel = channel,
            logo = if (options.showLogos) source.logo(channel) else null,
            listing = listing,
            airtime = "${date(listing.start)}   ·   ${time(listing.start)} – ${time(listing.end)}",
            past = listing.end <= now,
            replayable = listing.canRequestArchive(history, now),
            dismiss = { details = null },
            watch = { replay ->
                details = null
                if (replay == null || replay.canRequestArchive(history, clockSeconds())) tune(index, true, replay)
            },
        )
    }
}

@Composable
internal fun GuideProgramDetails(
    channel: LiveChannel,
    logo: ChannelLogo?,
    listing: GuideProgram,
    airtime: String,
    past: Boolean,
    replayable: Boolean,
    dismiss: () -> Unit,
    watch: (GuideProgram?) -> Unit,
    closeLabel: Int = R.string.live_tv_guide_close,
) {
    val dvr = LocalDvr.current
    val saved = dvr?.matching(channel, listing)
    val showRecordingActions = !past && dvr != null
    val duration = stringResource(R.string.live_tv_duration_minutes, ((listing.end - listing.start + 59) / 60).coerceAtLeast(1L))
    val scroll = rememberScrollState()
    TvDialog(
        title = listing.title.ifBlank { stringResource(R.string.live_tv_guide_untitled) },
        width = if (showRecordingActions) 820.dp else 680.dp,
        reserveActionSpace = showRecordingActions,
        useNavigationActions = showRecordingActions,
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
            if (!past && dvr != null) {
                val action = when {
                    saved?.active == true -> R.string.dvr_recording
                    saved != null -> R.string.dvr_view_schedule
                    listing.start <= clockSeconds() -> R.string.dvr_record_now
                    else -> R.string.dvr_record_airing
                }
                add(TvDialogAction(stringResource(action), onClick = {
                    dismiss()
                    dvr.open(channel, listing)
                }))
                if (listing.start > clockSeconds() && listing.title.isNotBlank() && saved?.ruleIds.isNullOrEmpty()) {
                    add(TvDialogAction(stringResource(R.string.dvr_record_series), onClick = {
                        dismiss()
                        dvr.open(channel, listing, series = true)
                    }))
                }
            }
            add(TvDialogAction(stringResource(closeLabel), onClick = dismiss))
        },
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (logo != null) LiveChannelLogo(logo, Modifier.size(62.dp, 46.dp))
            Column {
                Text(channel.displayName, style = TvPlayerType.Row, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** Offset from a session origin keeps sub-minute motion precise on the Unix time axis. */
@Composable
private fun animatedGuideWindow(target: Long): Long {
    val origin = remember { target }
    val offset = remember { Animatable(0f) }
    LaunchedEffect(target) {
        val next = (target - origin).toFloat()
        if (kotlin.math.abs(next - offset.value) > GUIDE_SPAN * 2) offset.snapTo(next)
        else offset.animateTo(next, tween(GUIDE_TIME_MS))
    }
    return origin + offset.value.roundToLong()
}

@Composable
private fun GuideGroupHeading(
    category: Category,
    channel: LiveChannel,
    source: PlaylistGuide,
    editor: GuideEditor?,
    style: TextStyle,
    modifier: Modifier,
) {
    val groupName = if (category is Category.Group) {
        category.title()
    } else {
        // Saved favorites and recalled channels carry only a playlist, stream ID and name.
        val groupId = channel.groupId ?: remember(source.catalog, channel.key) {
            source.catalog?.firstOrNull { it.id == channel.id }?.groupId
        }
        groupId?.let { id ->
            liveNamesFor(source.key).groups["group-$id"] ?: source.groups?.firstOrNull { it.id == id }?.name
        }
    }
    val group = groupName?.takeIf { it.isNotBlank() }
    val playlist = source.playlist.name
    val label = group ?: playlist
    val primary = when (editor) {
        is GuideEditor.Favorites -> "${stringResource(R.string.live_tv_manage_favorites)} · $label"
        is GuideEditor.Reorder -> "${stringResource(R.string.live_tv_reorder)} · $label"
        is GuideEditor.Visibility -> "${stringResource(R.string.live_tv_channels_manage)} · $label"
        null -> label
    }
    val secondary = buildString {
        if (group != null) append(" · $playlist")
        if (category.playlist == null && (category is Category.Favorites || category is Category.All)) {
            append(" · ${stringResource(R.string.live_tv_all_playlists)}")
        }
    }
    val ink = MaterialTheme.colorScheme.onBackground
    BoxWithConstraints(modifier) {
        // Shorten the group first, but don't let a very long playlist hide it entirely.
        val secondaryLimit = maxWidth * .75f
        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
            Text(primary, Modifier.weight(1f, fill = false).alignByBaseline(), color = ink.copy(alpha = .8f),
                style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (secondary.isNotEmpty()) {
                Text(secondary, Modifier.widthIn(max = secondaryLimit).alignByBaseline(), color = ink.copy(alpha = .65f),
                    style = style.copy(fontWeight = FontWeight.Medium, letterSpacing = 0.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun GuideProgress(program: GuideProgram, now: Long) {
    val colors = MaterialTheme.colorScheme
    val played = (now - program.start).toFloat() / (program.end - program.start)
    val shape = RoundedCornerShape(2.dp)
    Box(Modifier.size(64.dp, 3.dp).background(colors.onBackground.copy(alpha = .22f), shape)) {
        Box(Modifier.fillMaxWidth(played).fillMaxHeight().background(colors.primary, shape))
    }
    Text(stringResource(R.string.live_tv_minutes_left, (program.end - now + 59) / 60),
        style = MaterialTheme.typography.labelSmall.copy(fontSize = 15.5.sp),
        color = colors.primary, maxLines = 1)
}

@Composable
private fun GuideRuler(rail: Dp, window: Long, now: Long, date: (Long) -> String, time: (Long) -> String, height: Dp) {
    val colors = MaterialTheme.colorScheme
    val label = MaterialTheme.typography.labelSmall
    Row(Modifier.fillMaxWidth().height(height).drawBehind {
        val divider = size.height - 5.dp.toPx()
        drawLine(colors.onBackground.copy(alpha = .18f), Offset(0f, divider), Offset(size.width, divider), .65.dp.toPx())
        if (now in window until window + GUIDE_SPAN) {
            val x = rail.toPx() + (size.width - rail.toPx()) * ((now - window).toFloat() / GUIDE_SPAN)
            drawLine(colors.primary.copy(alpha = .75f), Offset(x, divider), Offset(x, size.height), 1.dp.toPx())
            drawCircle(colors.primary, 3.dp.toPx(), Offset(x, divider))
        }
    }.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(rail).padding(end = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Reserve the clock's full width even for a long localized date.
            BasicText(
                date(window), Modifier.weight(1f, fill = false),
                style = label.copy(color = colors.onBackground),
                autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = label.fontSize),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(time(now), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                maxLines = 1)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().clipToBounds()) {
            val slot = maxWidth / 4
            val first = guideTick(window)
            repeat(5) {
                val tick = first + it * GUIDE_TICK
                val tickLabel = if (date(tick) != date(tick - GUIDE_TICK)) "${date(tick)} · ${time(tick)}" else time(tick)
                Text(tickLabel, Modifier.offset(x = slot * ((tick - window).toFloat() / GUIDE_TICK)).width(slot),
                    style = label, maxLines = 1)
            }
        }
    }
}

/** One moving outline spans program cells of unequal widths and can reverse mid-flight. */
@Composable
private fun GuideFocus(
    programs: List<GuideProgram>, position: GuidePosition, width: Dp, rail: Dp, categoriesOpen: Boolean,
    modifier: Modifier,
) {
    val selected = programs.firstOrNull { position.time in it.start until it.end }
    val start = selected?.start ?: programs.lastOrNull { it.end <= position.time }?.end ?: position.window
    val end = selected?.end ?: programs.firstOrNull { it.start > position.time }?.start ?: position.window + GUIDE_SPAN
    fun fraction(t: Long) = ((t - position.window).toFloat() / GUIDE_SPAN).coerceIn(0f, 1f)
    val left by animateFloatAsState(fraction(start), tween(GUIDE_TIME_MS), label = "focus start")
    val right by animateFloatAsState(fraction(end), tween(GUIDE_TIME_MS), label = "focus end")
    Box(modifier.offset(x = rail + width * left)
        .width((width * (right - left) - 2.dp).coerceAtLeast(2.dp))
        .alpha(if (categoriesOpen) .52f else 1f)
        .guideFocusStyle(MaterialTheme.colorScheme))
}

private fun Modifier.guideFocusStyle(colors: ColorScheme): Modifier {
    val shape = RoundedCornerShape(5.dp)
    val washAlpha = if (colors.background.luminance() > .5f) .15f else .11f
    return background(colors.primary.copy(alpha = washAlpha), shape).border(2.dp, colors.primary, shape)
}

@Composable
private fun GuideNowLine(x: Dp, height: Dp) {
    Box(Modifier.offset(x = x - .5.dp).size(1.dp, height)
        .background(MaterialTheme.colorScheme.primary.copy(alpha = .75f)))
}

internal fun Modifier.guideNameMarquee(enabled: Boolean = true): Modifier =
    if (enabled) basicMarquee(iterations = Int.MAX_VALUE, initialDelayMillis = 1200, velocity = 28.dp) else this

@Composable
private fun GuideChannelName(name: String, color: Color, twoLines: Boolean, scroll: Boolean, modifier: Modifier) {
    val style = MaterialTheme.typography.labelLarge.copy(color = color, fontSize = 17.sp, letterSpacing = (-.35).sp)
    if (!scroll) {
        Text(name, modifier, maxLines = if (twoLines) 2 else 1, overflow = TextOverflow.Ellipsis, style = style)
        return
    }

    // basicMarquee measures its child with unlimited width. Wrap first so the
    // first line stays put and short names keep their normal layout.
    if (!twoLines) {
        Text(name, modifier.guideNameMarquee(), maxLines = 1, style = style)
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
                Text(name.substring(split), Modifier.guideNameMarquee(), maxLines = 1, style = style)
            }
        } else {
            Text(name, maxLines = 2, style = style)
        }
    }
}

@Composable
private fun GuideTrack(
    channel: LiveChannel,
    programs: List<GuideProgram>,
    window: Long,
    nowX: Dp,
    options: LiveGuideOptions,
    genreColors: Boolean,
    selectedTime: Long?,
    categoriesOpen: Boolean,
    fallback: String,
    untitled: String,
) {
    val solidProgram = if (selectedTime != null && options.focusStyle == GuideFocusStyle.Solid) {
        programs.firstOrNull { selectedTime in it.start until it.end }
    } else null
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = GuideRowGap).clip(RoundedCornerShape(5.dp))) {
        val width = maxWidth
        fun x(instant: Long): Dp = width * ((instant - window).toFloat() / GUIDE_SPAN)
        val end = window + GUIDE_SPAN
        // A program can enter the viewport before its start time does. Keep the fill
        // attached to that program and use visible bounds for gaps and placeholders.
        @Composable
        fun cell(start: Long, stop: Long, program: GuideProgram? = null) {
            val selected = if (solidProgram != null) program === solidProgram
            else selectedTime != null && selectedTime in start until stop
            val title = program?.title?.ifBlank { untitled } ?: fallback
            val marker = LocalDvr.current?.matching(channel, program)
            val prefix = when {
                marker == null -> ""
                marker.active -> "● "
                else -> "◷ "
            }
            GuideCell(x(start), x(stop), nowX, prefix + title, options,
                genre = if (genreColors) program?.genre else null, gap = program == null,
                selected = selected, categoriesOpen = categoriesOpen)
        }
        var cursor = window
        for (p in programs) {
            if (p.end <= cursor) continue
            if (p.start >= end) break
            if (cursor < p.start) cell(cursor, p.start)
            val start = maxOf(cursor, p.start)
            cursor = minOf(end, p.end)
            cell(start, cursor, p)
        }
        if (cursor < end) cell(cursor, end)
    }
}

// Markers and fills share the same genre hue. Only fills follow the strength and darkness sliders.
private fun GuideGenre.cellColor(): Color = when (this) {
    GuideGenre.Sports -> Color(0xFF045331)
    GuideGenre.News -> Color(0xFF064A89)
    GuideGenre.Movies -> Color(0xFF593183)
    GuideGenre.Children -> Color(0xFF703907)
    GuideGenre.Documentary -> Color(0xFF044D57)
    GuideGenre.Music -> Color(0xFF752148)
    GuideGenre.Entertainment -> Color(0xFFB43C28)
}

internal fun ColorScheme.guideProgramColor(
    genre: GuideGenre?,
    strength: Int,
    darkness: Int,
    light: Boolean = background.luminance() > .5f,
): Color {
    val neutral = onBackground.copy(alpha = .13f)
    if (genre == null || strength <= 0) return neutral
    // Darken only the base RGB. Strength still controls the blend with the neutral cell.
    val base = genre.cellColor()
    val scale = if (light) 1f else 1f - darkness / 100f
    val tint = Color(base.red * scale, base.green * scale, base.blue * scale, if (light) .28f else .80f)
    if (strength >= 100) return tint

    // Blend the two translucent fills in proportion to their opacity so 50%
    // is halfway between the visible neutral and full-strength cells.
    val fraction = strength / 100f
    val a = neutral.alpha * (1f - fraction)
    val b = tint.alpha * fraction
    val alpha = a + b
    return Color(
        red = (neutral.red * a + tint.red * b) / alpha,
        green = (neutral.green * a + tint.green * b) / alpha,
        blue = (neutral.blue * a + tint.blue * b) / alpha,
        alpha = alpha,
    )
}

@Composable
private fun GuideCell(
    left: Dp, right: Dp, nowX: Dp, title: String, options: LiveGuideOptions,
    genre: GuideGenre?, gap: Boolean = false, selected: Boolean = false, categoriesOpen: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val light = colors.background.luminance() > .5f
    val strength = if (options.genreFills) options.genreColorStrength else 0
    // Paint Solid under the title and marker. Both moving outlines sit above the grid.
    val solid = selected && options.focusStyle == GuideFocusStyle.Solid
    val surface = when {
        solid -> colors.primary
        gap -> colors.onBackground.copy(alpha = .055f)
        else -> colors.guideProgramColor(genre, strength, options.genreColorDarkness, light)
    }
    val ink = when {
        solid -> colors.onPrimary
        selected -> colors.onBackground
        else -> colors.onBackground.copy(alpha = .81f)
    }
    val elapsed = when {
        solid -> colors.onPrimary.copy(alpha = .09f)
        light -> Color.White.copy(alpha = .62f)
        genre != null && strength > 0 -> Color.White.copy(alpha = .075f)
        else -> Color.White.copy(alpha = .16f)
    }
    val marker = if (genre != null && options.genreMarkers) {
        // Follow the theme's contrasting text on Solid, including mid-tone accents like Silora Blue.
        val darkMarker = if (solid) colors.onPrimary.luminance() < .5f else light
        if (darkMarker) lerp(genre.cellColor(), Color.Black, .15f) else lerp(genre.cellColor(), Color.White, .48f)
    } else null
    val cellWidth = (right - left - 2.dp).coerceAtLeast(0.dp)
    Box(Modifier.offset(x = left).width(cellWidth).fillMaxHeight()
        .then(if (solid && categoriesOpen) Modifier.alpha(.52f) else Modifier)
        .clip(RoundedCornerShape(5.dp)).background(surface).drawBehind {
            val shaded = (nowX - left).toPx().coerceIn(0f, size.width)
            if (shaded > 0) drawRect(elapsed, size = Size(shaded, size.height))
        }, contentAlignment = Alignment.CenterStart) {
        if (marker != null) {
            Box(Modifier.padding(start = 4.dp).size(2.dp, 22.dp).background(marker, RoundedCornerShape(1.dp)))
        }
        var overflowingTitle by remember { mutableStateOf<TextLayoutResult?>(null) }
        Text(
            title,
            modifier = Modifier.padding(start = if (marker != null) 11.dp else 8.dp, end = 5.dp)
                .fadeGuideTitle(ink) { overflowingTitle },
            color = ink,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = FontWeight.Normal,
                letterSpacing = (-.2).sp, textGeometricTransform = TextGeometricTransform(scaleX = .91f),
            ),
            maxLines = 1,
            softWrap = false,
            overflow = if (gap) TextOverflow.Ellipsis else TextOverflow.Clip,
            onTextLayout = { layout -> overflowingTitle = layout.takeIf { !gap && it.didOverflowWidth } },
        )
    }
}

// Reuse the measured paragraph and fade its ink without an offscreen layer per listing.
private fun Modifier.fadeGuideTitle(ink: Color, overflow: () -> TextLayoutResult?) = drawWithCache {
    val layout = overflow() ?: return@drawWithCache onDrawWithContent { drawContent() }
    if (size.width <= 0f) return@drawWithCache onDrawWithContent {}

    // The grid is left-to-right, but a right-to-left listing starts at the right edge.
    val rtl = layout.getParagraphDirection(0) == ResolvedTextDirection.Rtl
    val left = if (rtl) layout.multiParagraph.width - size.width else 0f
    val fade = minOf(14.dp.toPx(), size.width / 3f)
    val brush = Brush.horizontalGradient(
        colors = listOf(ink.copy(alpha = 1f), ink.copy(alpha = 0f)),
        startX = if (rtl) left + fade else size.width - fade,
        endX = if (rtl) left else size.width,
    )
    onDrawWithContent {
        clipRect {
            translate(left = -left) {
                layout.multiParagraph.paint(drawContext.canvas, brush, alpha = ink.alpha)
            }
        }
    }
}

/** Render the same text, shading and selection as the guide without opening a playlist. */
@Composable
internal fun GuideGenrePreview(options: LiveGuideOptions) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(colors.background).padding(6.dp)) {
        val end = maxWidth + 2.dp
        val split = end / 2
        val nowX = split * .55f
        val rowHeight = 40.dp
        Column(verticalArrangement = Arrangement.spacedBy(GuideRowGap)) {
            Box(Modifier.fillMaxWidth().height(rowHeight)) {
                GuideCell(0.dp, split, nowX, stringResource(R.string.live_tv_genre_news), options,
                    GuideGenre.News, selected = true)
                GuideCell(split, end, nowX, stringResource(R.string.live_tv_genre_movies), options,
                    GuideGenre.Movies)
                if (options.focusStyle.usesOutline) {
                    Box(Modifier.size(split - 2.dp, rowHeight).guideFocusStyle(colors))
                }
            }
            Box(Modifier.fillMaxWidth().height(rowHeight)) {
                GuideCell(0.dp, split, nowX, stringResource(R.string.live_tv_genre_sports), options,
                    GuideGenre.Sports)
                GuideCell(split, end, nowX, stringResource(R.string.live_tv_genre_kids), options,
                    GuideGenre.Children)
            }
        }
        GuideNowLine(nowX, rowHeight * 2 + GuideRowGap)
    }
}

@Composable
internal fun LiveChannelLogo(logo: ChannelLogo, modifier: Modifier, onError: (() -> Unit)? = null) {
    val context = LocalContext.current
    AsyncImage(
        model = remember(logo) {
            ImageRequest.Builder(context).data(logo.url)
                .diskCachePolicy(if (logo.reusable) CachePolicy.ENABLED else CachePolicy.DISABLED)
                .build()
        }, contentDescription = null, contentScale = ContentScale.Fit,
        onError = { onError?.invoke() },
        modifier = modifier,
    )
}
