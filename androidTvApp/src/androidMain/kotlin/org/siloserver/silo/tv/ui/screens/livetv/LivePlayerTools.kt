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
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.*
import java.util.Locale
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.common.R as CommonR

internal data class LiveTrack(val group: Tracks.Group, val index: Int) {
    val selected get() = group.isTrackSelected(index)
    val label: String? get() {
        val format = group.getTrackFormat(index)
        val language = format.language?.takeUnless { it.isBlank() || it == "und" }
            ?.let { Locale.forLanguageTag(it).getDisplayLanguage(Locale.getDefault()) }
        return format.label?.takeIf { it.isNotBlank() } ?: language?.takeIf { it.isNotBlank() }
    }
}

internal class LiveTracks(private val tracks: Tracks) {
    private fun options(type: Int) = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { LiveTrack(group, it) }
    }
    val audio = options(C.TRACK_TYPE_AUDIO)
    val captions = options(C.TRACK_TYPE_TEXT)
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun Player.selectTrack(type: Int, track: LiveTrack?) {
    val selection = trackSelectionParameters.buildUpon()
        .clearOverridesOfType(type)
        .setTrackTypeDisabled(type, track == null)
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
    onSettings: () -> Unit,
) {
    val chrome = TvPlayerChrome
    val captions = tracks.captions
    val audio = tracks.audio
    val captionOn = captions.any { it.selected }
    val ccFocus = remember { FocusRequester() }
    val audioFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val statsFocus = remember { FocusRequester() }
    var shortcutFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val picking = state.panel == LiveBanner.Picker
    val cc = stringResource(R.string.live_tv_captions)
    val sound = stringResource(R.string.live_tv_audio)
    val off = stringResource(R.string.live_tv_track_off)
    LaunchedEffect(state.panel, tracks, nerdStatistics) {
        if (!nerdStatistics && shortcutFocus == statsFocus) shortcutFocus = searchFocus
        if (state.panel != LiveBanner.Tools) return@LaunchedEffect
        val target = shortcutFocus ?: when {
            audio.size > 1 && (state.audioTool || captions.isEmpty()) -> audioFocus
            captions.isNotEmpty() -> ccFocus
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
            .padding(start = 48.dp, end = 48.dp, top = 60.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (picking) {
            val chooseAudio = state.audioTool
            val options = if (chooseAudio) audio else captions
            val items = if (chooseAudio) options else listOf(null) + options
            val active = items.indexOfFirst { it?.selected == true }.coerceAtLeast(0)
            val focus = remember { FocusRequester() }
            LaunchedEffect(chooseAudio, options.size) {
                if (options.size <= 1) state.back() else focus.requestFocus()
            }
            Column(
                Modifier.width(420.dp).background(chrome.palette?.surface ?: Color(0xF51A2028), RoundedCornerShape(18.dp)).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(if (chooseAudio) sound else cc, color = chrome.OverlayText, style = MaterialTheme.typography.titleLarge)
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.forEachIndexed { index, track ->
                        val number = if (chooseAudio) index + 1 else index
                        val name = if (track == null) off else track.label?.let { "$number   ·   $it" }
                            ?: stringResource(R.string.live_tv_track_number, number)
                        val chosen = track?.selected ?: !captionOn
                        Button(
                            modifier = Modifier.fillMaxWidth().semantics { selected = chosen }
                                .then(if (index == active) Modifier.focusRequester(focus) else Modifier),
                            onClick = {
                                player.selectTrack(if (chooseAudio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT, track)
                                state.back()
                            },
                        ) {
                            Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            Row(
                Modifier.widthIn(max = 954.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (nerdStatistics) 10.dp else 14.dp),
            ) {
                ToolButton(Modifier.weight(if (nerdStatistics) 1.35f else 1f), Icons.Rounded.ClosedCaption, cc,
                    captions.isNotEmpty(), ccFocus, {
                        shortcutFocus = null
                        state.audioTool = false
                    }, value = when {
                        captions.isEmpty() -> unavailable
                        captionOn -> stringResource(R.string.live_tv_track_on)
                        else -> off
                    }) {
                    if (captions.size == 1) player.selectTrack(C.TRACK_TYPE_TEXT, captions.single().takeUnless { captionOn })
                    else state.panel = LiveBanner.Picker
                }
                ToolButton(Modifier.weight(1f), Icons.AutoMirrored.Rounded.VolumeUp, sound,
                    audio.size > 1, audioFocus, {
                        shortcutFocus = null
                        state.audioTool = true
                    }, value = audioValue) {
                    state.panel = LiveBanner.Picker
                }
                ToolButton(Modifier.weight(1f), Icons.Rounded.Settings, stringResource(CommonR.string.menu_settings),
                    true, settingsFocus, { shortcutFocus = settingsFocus }, action = onSettings)
                ToolButton(Modifier.weight(1f), Icons.Rounded.Search, stringResource(CommonR.string.topBar_search),
                    true, searchFocus, { shortcutFocus = searchFocus }, action = onSearch)
                if (nerdStatistics) {
                    ToolButton(Modifier.weight(1f), Icons.Rounded.BarChart, stringResource(R.string.live_tv_nerd_statistics),
                        true, statsFocus, { shortcutFocus = statsFocus }) {
                        state.panel = LiveBanner.Statistics
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ToolButton(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    focus: FocusRequester,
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
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
            Column {
                Text(label, style = MaterialTheme.typography.titleMedium,
                    maxLines = if (value == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (value != null) Text(value, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
