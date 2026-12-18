package org.siloserver.silo.android.ui.screens.livetv

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerMenu
import org.siloserver.silo.android.ui.screens.player.PlayerMenuScrollColumn
import org.siloserver.silo.android.ui.screens.player.PlayerSheetHeader
import org.siloserver.silo.android.ui.screens.player.PlayerTrackRow
import org.siloserver.silo.android.ui.screens.player.PlayerType
import org.siloserver.silo.android.ui.screens.player.audioChannelsDisplayName
import org.siloserver.silo.android.ui.screens.player.rememberPlayerMenuController
import org.siloserver.silo.android.ui.screens.player.trackLabelStrings
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.i18n.LocaleFormat
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.LiveTrack
import org.siloserver.silo.common.livetv.LiveTracks
import org.siloserver.silo.common.livetv.selectLiveTrack
import org.siloserver.silo.player.trackLanguageDisplayName

internal enum class PhonePlayerTool(@StringRes val title: Int) {
    Audio(CommonR.string.player_hud_audioTrack),
    Subtitles(CommonR.string.player_tracks_subtitles),
    Video(R.string.phone_live_tool_video),
    Statistics(R.string.phone_live_tool_statistics),
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhonePlayerTools(
    tool: PhonePlayerTool,
    player: ExoPlayer,
    tracks: LiveTracks,
    trace: ChannelTrace?,
    fps: Float,
    replay: Boolean,
    delay: LivePlaybackDelay,
    onDismiss: () -> Unit,
) {
    if (player.isReleased) return
    when (tool) {
        PhonePlayerTool.Audio -> TrackSheet(
            tool, player, C.TRACK_TYPE_AUDIO, tracks.audio, tracks.audio.firstOrNull { it.selected }, onDismiss,
        )
        PhonePlayerTool.Subtitles -> TrackSheet(
            tool, player, C.TRACK_TYPE_TEXT, tracks.captions, tracks.captions.firstOrNull { it.selected }, onDismiss,
        )
        PhonePlayerTool.Video -> TrackSheet(
            tool, player, C.TRACK_TYPE_VIDEO, tracks.video, tracks.fixedVideo(player), onDismiss,
        )
        PhonePlayerTool.Statistics -> PhonePlayerStatistics(player, trace, fps, replay, delay, onDismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun TrackSheet(
    tool: PhonePlayerTool,
    player: ExoPlayer,
    type: Int,
    options: List<LiveTrack>,
    selected: LiveTrack?,
    onDismiss: () -> Unit,
) {
    val menu = rememberPlayerMenuController(onDismiss)
    fun canChoose() = !player.isReleased && player.isCommandAvailable(Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS)
    val enabled = canChoose()
    fun choose(track: LiveTrack?) {
        // A reconnect or playlist refresh can replace the groups while the sheet is open.
        if (canChoose() &&
            (track == null || player.currentTracks.groups.any { group ->
                group.mediaTrackGroup == track.group.mediaTrackGroup && group.isTrackSupported(track.index)
            })
        ) {
            player.selectLiveTrack(type, track)
        }
        menu.dismiss()
    }

    PlayerMenu(menu, tabletopPaneHeight = null) {
        PlayerSheetHeader(title = stringResource(tool.title), onDismiss = { menu.dismiss() })
        PlayerMenuScrollColumn(Modifier.selectableGroup()) {
            val strings = trackLabelStrings()
            if (options.isEmpty()) {
                Text(stringResource(CommonR.string.detail_trackUnavailable), Modifier.padding(16.dp), style = PlayerType.RowDetail)
            } else if (tool != PhonePlayerTool.Audio) {
                PlayerTrackRow(
                    title = stringResource(
                        if (tool == PhonePlayerTool.Video) CommonR.string.player_versions_auto else CommonR.string.player_tracks_subtitlesOff,
                    ),
                    selected = selected == null,
                    onClick = { choose(null) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    enabled = enabled,
                )
            }
            options.forEachIndexed { index, track ->
                val format = track.format
                val language = trackLanguageDisplayName(format.language, strings.languageLocale)
                val label = if (tool == PhonePlayerTool.Video) format.phoneSize else language
                val number = stringResource(CommonR.string.detail_track, index + 1)
                val detail = listOfNotNull(
                    number.takeIf { options.size > 1 && label != null },
                    format.phoneCodec(),
                    format.phoneChannels(),
                    format.phoneFrameRate(),
                    format.averageBitrate.takeIf { it > 0 && tool == PhonePlayerTool.Video }?.let {
                        stringResource(R.string.phone_live_tool_mbps, it / 1e6)
                    },
                    stringResource(R.string.phone_live_tool_commentary).takeIf {
                        format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0
                    },
                    stringResource(R.string.phone_live_tool_descriptive).takeIf {
                        format.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO != 0
                    },
                    strings.forced.takeIf { format.selectionFlags and C.SELECTION_FLAG_FORCED != 0 },
                    strings.sdh.takeIf { format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0 },
                    strings.default.takeIf { format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 },
                )
                PlayerTrackRow(
                    title = label ?: number,
                    detail = detail.joinToString(" · ").ifBlank { null },
                    selected = selected == track,
                    onClick = { choose(track) },
                    modifier = Modifier.heightIn(min = 48.dp),
                    enabled = enabled,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PhoneFormatBadges(
    player: ExoPlayer,
    tracks: LiveTracks,
    fps: Float,
    modifier: Modifier = Modifier,
) {
    if (player.isReleased) return
    // Adaptive rendition changes need not change the selected track group. Sample only
    // while the badges are on screen, and never guess a size from multiple renditions.
    var video by remember(player, tracks) { mutableStateOf(player.videoFormat) }
    var audio by remember(player, tracks) { mutableStateOf(player.audioFormat) }
    LaunchedEffect(player, tracks) {
        while (!player.isReleased) {
            video = player.videoFormat
            audio = player.audioFormat
            delay(1_000)
        }
    }
    val picture = video ?: tracks.video.singleOrNull { it.selected }?.format
    val sound = audio ?: tracks.audio.singleOrNull { it.selected }?.format
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        picture?.phoneSize?.let { FormatBadge(it) }
        picture?.phoneFrameRate(fps)?.let { FormatBadge(it) }
        sound?.phoneChannels()?.let { FormatBadge(it, speaker = true) }
    }
}

@Composable
private fun FormatBadge(label: String, speaker: Boolean = false) {
    Row(
        Modifier.background(Color.White.copy(alpha = .15f), RoundedCornerShape(5.dp))
            .heightIn(min = 23.dp).padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (speaker) Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, Modifier.size(15.dp), tint = Color.White)
        Text(label, style = PlayerType.Time, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1)
    }
}

internal val Format.phoneSize: String? get() = if (width > 0 && height > 0) "${width}×${height}" else null

@Composable
internal fun Format.phoneChannels(): String? =
    audioChannelsDisplayName(channelCount.takeIf { it > 0 }, trackLabelStrings())

@Composable
internal fun Format.phoneFrameRate(estimate: Float = 0f): String? {
    val reported = frameRate.isFinite() && frameRate > 0f
    val value = if (reported) frameRate else estimate.takeIf { it.isFinite() && it > 0f } ?: return null
    return stringResource(
        if (reported) R.string.phone_live_tool_fps else R.string.phone_live_tool_estimated_fps,
        LocaleFormat.decimal(value.toDouble(), maxFractionDigits = 2),
    )
}

// Keep unrecognised provider-supplied strings out of the diagnostics panel.
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Format.phoneCodec(): String? = when (sampleMimeType) {
    MimeTypes.VIDEO_H264 -> "H.264"
    MimeTypes.VIDEO_H265 -> "HEVC"
    MimeTypes.VIDEO_MPEG2 -> "MPEG-2"
    MimeTypes.VIDEO_MP4V -> "MPEG-4"
    MimeTypes.VIDEO_DOLBY_VISION -> "Dolby Vision"
    MimeTypes.VIDEO_AV1 -> "AV1"
    MimeTypes.VIDEO_VP9 -> "VP9"
    MimeTypes.AUDIO_AAC -> "AAC"
    MimeTypes.AUDIO_AC3 -> "DD"
    MimeTypes.AUDIO_E_AC3 -> "DD+"
    MimeTypes.AUDIO_E_AC3_JOC -> "Atmos"
    MimeTypes.AUDIO_AC4 -> "AC-4"
    MimeTypes.AUDIO_MPEG_L1 -> "MP1"
    MimeTypes.AUDIO_MPEG_L2 -> "MP2"
    MimeTypes.AUDIO_MPEG -> "MP3"
    MimeTypes.AUDIO_DTS -> "DTS"
    MimeTypes.AUDIO_DTS_HD -> "DTS-HD"
    MimeTypes.AUDIO_TRUEHD -> "TrueHD"
    MimeTypes.AUDIO_OPUS -> "Opus"
    MimeTypes.APPLICATION_CEA608 -> "CEA-608"
    MimeTypes.APPLICATION_CEA708 -> "CEA-708"
    MimeTypes.APPLICATION_DVBSUBS -> "DVB"
    MimeTypes.TEXT_VTT -> "WebVTT"
    else -> null
}
