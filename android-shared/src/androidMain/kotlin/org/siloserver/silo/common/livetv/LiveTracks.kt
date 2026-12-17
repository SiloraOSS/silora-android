package org.siloserver.silo.common.livetv

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

data class LiveTrack(val group: Tracks.Group, val index: Int) {
    val selected get() = group.isTrackSelected(index)
    val format get() = group.getTrackFormat(index)
}

class LiveTracks(private val tracks: Tracks) {
    private fun options(type: Int) = tracks.groups.filter { it.type == type }.flatMap { group ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { LiveTrack(group, it) }
    }
    val audio = options(C.TRACK_TYPE_AUDIO)
    val captions = options(C.TRACK_TYPE_TEXT)
    val video = options(C.TRACK_TYPE_VIDEO)

    // Media3 can mark several adaptive renditions selected. Only a fixed override
    // means the viewer chose one of them instead of Auto.
    fun fixedVideo(player: Player) = video.firstOrNull {
        player.trackSelectionParameters.overrides[it.group.mediaTrackGroup]?.trackIndices?.singleOrNull() == it.index
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
fun Player.selectLiveTrack(type: Int, track: LiveTrack?) {
    val selection = trackSelectionParameters.buildUpon()
        .clearOverridesOfType(type)
        .setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && track == null)
    if (track != null) {
        selection.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
    }
    trackSelectionParameters = selection.build()
}
