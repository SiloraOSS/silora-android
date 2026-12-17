package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.OndemandVideo
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.*
import java.text.NumberFormat
import java.util.Locale
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.common.R as CommonR

internal enum class LiveTrackTool(val type: Int) {
    Captions(C.TRACK_TYPE_TEXT), Audio(C.TRACK_TYPE_AUDIO), Video(C.TRACK_TYPE_VIDEO)
}

internal val Format.liveVideoSize: String? get() = if (width > 0 && height > 0) "${width}×${height}" else null

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.liveVideoCodec(): String? = when (sampleMimeType) {
    MimeTypes.VIDEO_H264 -> "H.264"
    MimeTypes.VIDEO_H265 -> "HEVC"
    MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
    MimeTypes.VIDEO_MP4V -> "MPEG-4"
    MimeTypes.VIDEO_AV1 -> "AV1"
    MimeTypes.VIDEO_VP9 -> "VP9"
    MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
    else -> null
}

internal data class LiveTrack(val group: Tracks.Group, val index: Int) {
    val selected get() = group.isTrackSelected(index)
    val format get() = group.getTrackFormat(index)
    val label: String? get() {
        val language = format.language?.takeUnless { it.isBlank() || it == "und" }
            ?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()) }
        return format.label?.takeIf { it.isNotBlank() } ?: language?.takeIf { it.isNotBlank() }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun LiveTrack.videoLabel(): String? = with(format) {
    val fps = remember(Locale.getDefault()) { NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 } }
    listOfNotNull(
        liveVideoSize,
        if (frameRate.isFinite() && frameRate > 0) stringResource(R.string.live_tv_fps, fps.format(frameRate)) else null,
        liveVideoCodec(),
        if (bitrate > 0) stringResource(R.string.live_tv_video_bitrate, bitrate / 1_000_000.0) else null,
        this@videoLabel.label,
    ).distinct().joinToString(" · ").ifBlank { null }
}

internal class LiveTracks(private val tracks: Tracks) {
    private fun options(type: Int) = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { LiveTrack(group, it) }
    }
    val audio = options(C.TRACK_TYPE_AUDIO)
    val captions = options(C.TRACK_TYPE_TEXT)
    val video = options(C.TRACK_TYPE_VIDEO)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Player.selectTrack(type: Int, track: LiveTrack?) {
    val selection = trackSelectionParameters.buildUpon()
        .clearOverridesOfType(type)
        .setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && track == null)
    if (track != null) {
        selection.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
    }
    trackSelectionParameters = selection.build()
}

@Composable
internal fun LivePlayerTools(
    state: LiveBannerState,
    tracks: LiveTracks,
    player: Player,
    onSearch: () -> Unit,
    nerdStatistics: Boolean,
    onMultiview: (() -> Unit)? = null,
    onSettings: () -> Unit,
) {
    val chrome = TvPlayerChrome
    val captions = tracks.captions
    val audio = tracks.audio
    val video = tracks.video
    val showVideo = video.size > 1
    // Media3 can mark several adaptive renditions selected. Only a fixed override
    // means the viewer chose one of them instead of Auto.
    val fixedVideo = if (showVideo) video.firstOrNull {
        player.trackSelectionParameters.overrides[it.group.mediaTrackGroup]?.trackIndices?.singleOrNull() == it.index
    } else null
    val showMultiview = onMultiview != null
    val size = when {
        showMultiview && showVideo && nerdStatistics -> ToolSize.Seven
        showMultiview && (showVideo || nerdStatistics) -> ToolSize.Six
        showMultiview || (showVideo && nerdStatistics) -> ToolSize.Compact
        else -> ToolSize.Regular
    }
    val captionOn = captions.any { it.selected }
    val ccFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    val videoFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val multiviewFocus = remember { FocusRequester() }
    val statsFocus = remember { FocusRequester() }
    var shortcutFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val picking = state.panel == LiveBanner.Picker
    val cc = stringResource(R.string.live_tv_captions)
    val sound = stringResource(R.string.live_tv_audio)
    val videoTitle = stringResource(R.string.live_tv_stats_video)
    val auto = stringResource(R.string.live_tv_video_auto)
    val off = stringResource(R.string.live_tv_track_off)
    // Capture the focused shortcut before its button is detached. Compose
    // may move focus to another tool while applying the new row.
    val removedShortcut = (!showMultiview && shortcutFocus == multiviewFocus) ||
        (!nerdStatistics && shortcutFocus == statsFocus)
    LaunchedEffect(state.panel, tracks, nerdStatistics, showMultiview) {
        if (removedShortcut) {
            withFrameNanos { }
            shortcutFocus = searchFocus
        }
        if (state.panel != LiveBanner.Tools) return@LaunchedEffect
        val target = shortcutFocus ?: when {
            showVideo && state.trackTool == LiveTrackTool.Video -> videoFocus
            audio.size > 1 && (state.trackTool == LiveTrackTool.Audio || captions.isEmpty()) -> audioFocus
            captions.isNotEmpty() -> ccFocus
            showVideo -> videoFocus
            else -> settingsFocus
        }
        target.requestFocus()
    }
    // Retain the shortcut focus while the overlay replaces the tools row.
    if (state.panel == LiveBanner.Statistics) return
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(
            0f to Color.Transparent, .3f to chrome.Scrim.copy(alpha = .7f), 1f to chrome.Scrim.copy(alpha = .94f),
        ))
            .padding(horizontal = if (size == ToolSize.Regular) 48.dp else 28.dp)
            .padding(top = 60.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (picking) {
            val tool = state.trackTool
            val (title, options) = when (tool) {
                LiveTrackTool.Audio -> sound to audio
                LiveTrackTool.Captions -> cc to captions
                LiveTrackTool.Video -> videoTitle to video
            }
            val items = if (tool == LiveTrackTool.Audio) options else listOf(null) + options
            val selectedTrack = if (tool == LiveTrackTool.Video) fixedVideo else options.firstOrNull { it.selected }
            val active = items.indexOf(selectedTrack).coerceAtLeast(0)
            val focus = remember { FocusRequester() }
            LaunchedEffect(tool, options.size) {
                if (options.size <= 1) state.back() else focus.requestFocus()
            }
            Column(
                Modifier.width(if (tool == LiveTrackTool.Video) 480.dp else 420.dp)
                    .background(chrome.palette?.surface ?: Color(0xF51A2028), RoundedCornerShape(18.dp)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(title, color = chrome.OverlayText, style = MaterialTheme.typography.titleLarge)
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEachIndexed { index, track ->
                        val number = if (tool == LiveTrackTool.Audio) index + 1 else index
                        val name = if (track == null) {
                            if (tool == LiveTrackTool.Video) auto else off
                        } else {
                            val label = if (tool == LiveTrackTool.Video) track.videoLabel() else track.label
                            label?.let { "$number   ·   $it" } ?: stringResource(R.string.live_tv_track_number, number)
                        }
                        val chosen = track == selectedTrack
                        Button(
                            modifier = Modifier.fillMaxWidth().semantics { selected = chosen }
                                .then(if (index == active) Modifier.focusRequester(focus) else Modifier),
                            onClick = {
                                player.selectTrack(tool.type, track)
                                state.back()
                            },
                        ) {
                            Text(name, Modifier.weight(1f), maxLines = if (tool == LiveTrackTool.Video) 2 else 1,
                                overflow = TextOverflow.Ellipsis)
                            if (chosen) Icon(Icons.Rounded.Check, null)
                        }
                    }
                }
            }
        } else {
            Text(
                stringResource(R.string.live_tv_tools),
                color = chrome.OverlayText,
                style = MaterialTheme.typography.titleLarge,
            )
            val unavailable = stringResource(R.string.live_tv_unavailable_track)
            val audioValue = if (audio.size > 1) audio.firstOrNull { it.selected }?.label
                ?: stringResource(R.string.live_tv_select_track) else unavailable
            // Leave room for track labels and values even when all seven tools are present.
            val ccWeight = when {
                showMultiview -> 13f
                nerdStatistics || showVideo -> 1.35f
                else -> 1f
            }
            val trackWeight = if (showMultiview) 10f else 1f
            val shortcutWeight = if (showMultiview) 8f else 1f
            Row(
                Modifier.widthIn(max = 954.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (showMultiview || nerdStatistics || showVideo) 10.dp else 14.dp),
            ) {
                ToolButton(Modifier.weight(ccWeight), Icons.Rounded.ClosedCaption, cc,
                    captions.isNotEmpty(), ccFocus, size, {
                        shortcutFocus = null
                        state.trackTool = LiveTrackTool.Captions
                    }, value = when {
                        captions.isEmpty() -> unavailable
                        captionOn -> stringResource(R.string.live_tv_track_on)
                        else -> off
                    }) {
                    if (captions.size == 1) player.selectTrack(C.TRACK_TYPE_TEXT, captions.single().takeUnless { captionOn })
                    else state.panel = LiveBanner.Picker
                }
                ToolButton(Modifier.weight(trackWeight), Icons.AutoMirrored.Rounded.VolumeUp, sound,
                    audio.size > 1, audioFocus, size, {
                        shortcutFocus = null
                        state.trackTool = LiveTrackTool.Audio
                    }, value = audioValue) {
                    state.panel = LiveBanner.Picker
                }
                if (showVideo) {
                    val videoValue = if (fixedVideo == null) auto else fixedVideo.format.liveVideoSize
                        ?: stringResource(R.string.live_tv_track_number, video.indexOf(fixedVideo) + 1)
                    ToolButton(Modifier.weight(trackWeight), Icons.Rounded.OndemandVideo, videoTitle,
                        true, videoFocus, size, {
                            shortcutFocus = null
                            state.trackTool = LiveTrackTool.Video
                        }, value = videoValue) {
                        state.panel = LiveBanner.Picker
                    }
                }
                ToolButton(Modifier.weight(shortcutWeight), Icons.Rounded.Settings, stringResource(CommonR.string.menu_settings),
                    true, settingsFocus, size, { shortcutFocus = settingsFocus }, action = onSettings)
                ToolButton(Modifier.weight(shortcutWeight), Icons.Rounded.Search, stringResource(CommonR.string.topBar_search),
                    true, searchFocus, size, { shortcutFocus = searchFocus }, action = onSearch)
                if (onMultiview != null) {
                    ToolButton(Modifier.weight(9f), Icons.Rounded.GridView, stringResource(R.string.live_tv_multiview),
                        true, multiviewFocus, size, { shortcutFocus = multiviewFocus }, action = onMultiview)
                }
                if (nerdStatistics) {
                    ToolButton(Modifier.weight(if (showMultiview) 9f else 1f), Icons.Rounded.BarChart, stringResource(R.string.live_tv_nerd_statistics),
                        true, statsFocus, size, { shortcutFocus = statsFocus }) {
                        state.panel = LiveBanner.Statistics
                    }
                }
            }
        }
    }
}

private enum class ToolSize(val inset: Dp, val icon: Dp, val gap: Dp) {
    Regular(16.dp, 28.dp, 12.dp),
    Compact(10.dp, 22.dp, 8.dp),
    Six(8.dp, 20.dp, 6.dp),
    Seven(6.dp, 18.dp, 4.dp),
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ToolButton(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    focus: FocusRequester,
    size: ToolSize,
    focused: () -> Unit,
    value: String? = null,
    action: () -> Unit,
) {
    Surface(
        onClick = action,
        enabled = enabled,
        modifier = modifier.focusRequester(focus).focusProperties { canFocus = enabled }
            .onFocusChanged { if (it.isFocused) focused() },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        colors = liveControlColors(Color(0xFF273341)),
        border = liveControlBorder(RoundedCornerShape(14.dp)),
    ) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = size.inset),
            horizontalArrangement = Arrangement.spacedBy(size.gap), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(size.icon))
            Column {
                val typography = MaterialTheme.typography
                val title = when (size) {
                    ToolSize.Seven -> typography.labelMedium
                    ToolSize.Six -> typography.titleSmall
                    else -> typography.titleMedium
                }
                Text(label, style = title,
                    maxLines = if (value == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (value != null) Text(value, style = if (size == ToolSize.Seven) typography.bodySmall else typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
