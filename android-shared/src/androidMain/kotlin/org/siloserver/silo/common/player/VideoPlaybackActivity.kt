package org.siloserver.silo.common.player

import androidx.media3.common.Player

/**
 * Called by a video screen that still owns playback. A source remains resumable
 * while paused or replacing the engine. At EOF only the owner knows about an
 * automatic countdown, shuffle request or handoff awaiting its first frame.
 */
fun videoPlaybackInProgress(
    playbackState: Int?,
    preparing: Boolean,
    hasSource: Boolean,
    failed: Boolean,
    continuesAfterEpisode: (streamEnded: Boolean) -> Boolean,
): Boolean {
    if (failed) return false
    val ended = playbackState == Player.STATE_ENDED
    return preparing || (hasSource && !ended) || continuesAfterEpisode(ended)
}
