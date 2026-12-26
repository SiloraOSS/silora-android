package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeIntRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.sportsDisplayText

private const val MULTIVIEW_IDLE_MS = 30_000L

private class GridControls {
    var menu by mutableStateOf<ChannelKey?>(null)
    var hidden by mutableStateOf(false)
    var interaction by mutableIntStateOf(0)
        private set

    fun wake() {
        hidden = false
        interaction++
    }
}

@Composable
internal fun rememberMultiviewFold(): IntRect? {
    val activity = LocalActivity.current
    val owner = LocalLifecycleOwner.current
    val fold by produceState<IntRect?>(null, activity, owner) {
        if (activity == null) return@produceState
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { info ->
                value = info.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull {
                    it.isSeparating || it.occlusionType == FoldingFeature.OcclusionType.FULL
                }?.bounds?.toComposeIntRect()
            }
        }
    }
    return fold
}

@Composable
internal fun PhoneMultiviewGrid(pictures: PhoneMultiview, modifier: Modifier, hideScores: Boolean, onExpanded: () -> Unit) {
    val fold = rememberMultiviewFold()
    val channels = pictures.channels
    val playing = pictures.audible.key
    val paused = pictures.playback.session?.takeIf { !it.playing && !it.unavailable }
    val controls = remember(channels) { GridControls() }
    val watching = pictures.playback.session?.activelyPlaying == true && pictures.ready &&
        controls.menu == null && !pictures.picking && pictures.editing == null &&
        pictures.message == null && pictures.group.problem == null
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(controls, watching, controls.interaction, accessibility) {
        controls.hidden = false
        if (watching) {
            delay(accessibility?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = MULTIVIEW_IDLE_MS,
                containsIcons = true, containsText = true, containsControls = true,
            ) ?: MULTIVIEW_IDLE_MS)
            controls.hidden = true
        }
    }
    val chrome by animateFloatAsState(
        if (controls.hidden) 0f else 1f, tween(if (controls.hidden) 600 else 100), label = "Multiview controls",
    )
    val wake = if (controls.hidden) {
        val show = stringResource(R.string.phone_mv_show_controls)
        Modifier.clearAndSetSemantics {
            role = Role.Button
            contentDescription = show
            onClick { controls.wake(); true }
        }
    } else Modifier
    val density = LocalDensity.current
    val widthDp = LocalWindowInfo.current.containerSize.width / density.density
    val compact = widthDp < 280f * density.fontScale + if (paused == null) 0f else 48f
    // Observe the whole window, including gaps and insets. Only a wake-up tap
    // is consumed before it can switch sound or activate a hidden button.
    Column(modifier.fillMaxSize().background(PlayerChrome.Scrim).then(wake).pointerInput(controls) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (controls.hidden) down.consume()
            controls.wake()
        }
    }.windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().alpha(chrome).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = pictures::exit) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack),
                    tint = PlayerChrome.Paper)
            }
            Text(stringResource(R.string.phone_mv_title), Modifier.weight(1f), style = PlayerType.PanelTitle,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (paused != null) {
                // A headset disconnect or permanent focus loss pauses the group.
                // A transient focus loss leaves play intent intact and resumes itself.
                IconButton(onClick = { if (!paused.playing) paused.toggle() }) {
                    Icon(Icons.Rounded.PlayArrow, stringResource(R.string.phone_live_play), tint = PlayerChrome.Accent)
                }
            }
            if (compact) {
                IconButton(onClick = { pictures.open() }) {
                    Icon(Icons.Rounded.Add, stringResource(R.string.phone_mv_picker_add), tint = PlayerChrome.Accent)
                }
            } else {
                Row(Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button) { pictures.open() }
                    .padding(horizontal = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(20.dp), tint = PlayerChrome.Accent)
                    Text(stringResource(R.string.phone_mv_picker_add), style = PlayerType.PillLabel,
                        color = PlayerChrome.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        // Keys retain the same PlayerViews, including when a previous row disappears.
        var origin by remember { mutableStateOf(IntOffset.Zero) }
        Layout(
            content = {
                channels.forEach { channel ->
                    key(channel.key) { Picture(pictures, channel, channel.key == playing, hideScores, controls, chrome, onExpanded) }
                }
            },
            modifier = Modifier.fillMaxSize().padding(start = 6.dp, end = 6.dp, bottom = 6.dp)
                .onGloballyPositioned { origin = it.positionInWindow().round() },
        ) { children, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            val bounds = phoneMultiviewBounds(children.size, width, height, 6.dp.roundToPx(),
                fold, 8.dp.roundToPx(), origin, captionPx = 48.dp.roundToPx())
            val tiles = children.mapIndexed { i, child ->
                val rect = bounds[i]
                child.measure(Constraints.fixed(rect.width, rect.height))
            }
            layout(width, height) {
                tiles.forEachIndexed { i, tile -> tile.place(bounds[i].left, bounds[i].top) }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun Picture(
    pictures: PhoneMultiview,
    channel: LiveChannel,
    selected: Boolean,
    hideScores: Boolean,
    controls: GridControls,
    chrome: Float,
    onExpanded: () -> Unit,
) {
    val primary = channel.key == pictures.primary.key
    val tile = pictures.tile(channel)
    val player = if (primary) pictures.playback.session?.engine else tile?.player
    val ready = primary || tile?.ready == true
    val sound = stringResource(R.string.phone_mv_sound)
    val source = pictures.sources.takeIf { it.keys.size > 1 }?.name(channel.playlist)
    val display = channel.displayName.sportsDisplayText(hideScores, stringResource(CommonR.string.sports_channel_fallback))
    val name = if (source == null) display else "$display, $source"
    val label = stringResource(R.string.phone_mv_listen, name)
    val shape = RoundedCornerShape(12.dp)
    // As on TV, leave a faint sound outline and keep the video and caption space fixed.
    val stroke = if (selected) {
        val color = PlayerChrome.Highlight
        val brightness = lerp(.85f, 1f, chrome)
        color.copy(red = color.red * brightness, green = color.green * brightness,
            blue = color.blue * brightness, alpha = color.alpha * lerp(.16f, 1f, chrome))
    } else PlayerChrome.PanelStroke.copy(alpha = PlayerChrome.PanelStroke.alpha * chrome)
    BoxWithConstraints(
        Modifier.fillMaxSize().clip(shape).background(Color.Black)
            .border(if (selected) 2.dp else 1.dp, stroke, shape),
    ) {
        val compact = maxWidth < 220.dp
        val footer = maxHeight >= maxWidth * (9f / 16f) + 47.dp
        Box(Modifier.fillMaxSize().padding(bottom = if (footer) 48.dp else 0.dp).clipToBounds()) {
            if (player != null) PhoneVideoView(player)
            if (!ready) CircularProgressIndicator(Modifier.size(28.dp).align(Alignment.Center), color = PlayerChrome.Accent)
        }
        Box(Modifier.fillMaxSize().semantics {
            contentDescription = name
            if (selected) stateDescription = sound
        }.clickable(enabled = ready, role = Role.Button, onClickLabel = label) { pictures.listen(channel) })
        val bar = if (footer) Modifier.background(PlayerChrome.Card) else Modifier.background(
            Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .82f))))
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().alpha(chrome).then(bar).heightIn(min = 48.dp)
            .padding(start = if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (selected) Icon(Icons.AutoMirrored.Rounded.VolumeUp, null,
                Modifier.size(if (compact) 18.dp else 21.dp), tint = PlayerChrome.Highlight)
            Column(Modifier.weight(1f).clearAndSetSemantics {}) {
                Text(display, style = if (compact) PlayerType.PillLabel else PlayerType.HudTitle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (source != null) Text(source, style = PlayerType.RowDetail, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            PictureActions(pictures, channel, name, ready, controls, onExpanded)
        }
    }
}

@Composable
private fun PictureActions(
    pictures: PhoneMultiview,
    channel: LiveChannel,
    label: String,
    ready: Boolean,
    controls: GridControls,
    onExpanded: () -> Unit,
) {
    Box {
        IconButton(onClick = { controls.menu = channel.key }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.phone_mv_options, label),
                tint = PlayerChrome.Paper)
        }
        DropdownMenu(controls.menu == channel.key, onDismissRequest = { controls.menu = null }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phone_mv_expand)) },
                leadingIcon = { Icon(Icons.Rounded.Fullscreen, null) },
                enabled = ready,
                onClick = {
                    controls.menu = null
                    if (pictures.expand(channel)) onExpanded()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phone_mv_picker_change)) },
                leadingIcon = { Icon(Icons.Rounded.SwapHoriz, null) },
                enabled = pictures.ready && pictures.playback.session?.playing == true,
                onClick = { controls.menu = null; pictures.open(channel) },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.phone_mv_remove)) },
                leadingIcon = { Icon(Icons.Rounded.Close, null) },
                enabled = channel.key != pictures.primary.key || pictures.ready,
                onClick = { controls.menu = null; pictures.remove(channel) },
            )
        }
    }
}
