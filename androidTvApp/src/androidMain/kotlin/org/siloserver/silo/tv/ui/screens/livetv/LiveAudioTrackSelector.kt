package org.siloserver.silo.tv.ui.screens.livetv

import android.content.Context
import android.util.Pair
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.ExoTrackSelection

// Only change automatic audio selection. Media3 still applies explicit track
// overrides and disabled renderers, including muted multiview tiles.
@UnstableApi
internal class LiveAudioTrackSelector(context: Context, private val preferSurround: Boolean) :
    DefaultTrackSelector(context) {
    override fun selectAudioTrack(
        info: MappedTrackInfo,
        supports: Array<Array<IntArray>>,
        mixedMimeTypeAdaptationSupports: IntArray,
        params: Parameters,
    ): Pair<ExoTrackSelection.Definition, Int>? {
        val normal = super.selectAudioTrack(info, supports, mixedMimeTypeAdaptationSupports, params) ?: return null
        val selected = normal.first.group.getFormat(normal.first.tracks.first())
        if (preferred(selected)) return normal

        // Rank the compatible alternatives before decoding. Never alter the
        // capabilities reported to the picker or force a particular codec.
        val candidates = supports.copyOf()
        var found = false
        for (renderer in 0 until info.rendererCount) {
            if (info.getRendererType(renderer) != C.TRACK_TYPE_AUDIO) continue
            val groups = info.getTrackGroups(renderer)
            candidates[renderer] = Array(groups.length) { group ->
                val tracks = groups[group]
                IntArray(tracks.length) { index ->
                    val format = tracks.getFormat(index)
                    if (info.getTrackSupport(renderer, group, index) == C.FORMAT_HANDLED &&
                        preferred(format) && sameProgram(selected, format)) {
                        found = true
                        supports[renderer][group][index]
                    } else C.FORMAT_UNSUPPORTED_TYPE
                }
            }
        }
        if (!found) return normal
        return super.selectAudioTrack(info, candidates, mixedMimeTypeAdaptationSupports, params) ?: normal
    }

    private fun preferred(format: Format) =
        if (preferSurround) format.channelCount > 2 else format.channelCount == 2

    private fun sameProgram(selected: Format, candidate: Format): Boolean {
        // A secondary track may be commentary, described audio or a different dub.
        val roles = C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO or C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND
        if ((selected.roleFlags and roles) != (candidate.roleFlags and roles)) return false
        val language = selected.language?.substringBefore('-')
        val other = candidate.language?.substringBefore('-')
        return language == other || language == null || other == null
    }
}
