package org.siloserver.silo.tv.ui.screens.livetv

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Both players use the TV application looper. Only the original player owns
 * audio focus, even when the viewer is listening to the other channel.
 */
@UnstableApi
internal class LiveMultiviewAudio(
    private val primary: ExoPlayer,
    private val secondary: ExoPlayer,
) : Player.Listener, AutoCloseable {
    private val originalAudio = primary.audioEnabled
    private var owner: ExoPlayer? = primary
    private var closed = false
    var secondarySelected = false
        private set

    init {
        primary.addListener(this)
        followFocus()
    }

    fun select(secondary: Boolean) {
        if (closed) return
        secondarySelected = secondary
        // A handoff in flight will use the most recent D-pad selection.
        val previous = owner ?: return
        if (previous === selected()) return
        owner = null
        previous.audioEnabled = false
        // Run after the old playback thread processes track deselection.
        // Waiting only for onAudioDisabled can strand a video-only stream,
        // or one that was still preparing when the viewer switched back.
        previous.createMessage { _, _ ->
            if (!closed && !primary.isReleased) {
                val next = selected()
                owner = next
                next.audioEnabled = next === this.secondary || originalAudio
            }
        }.setLooper(primary.applicationLooper).send()
    }

    private fun selected() = if (secondarySelected && !secondary.isReleased) secondary else primary

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = followFocus()
    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = followFocus()
    override fun onPlayerError(error: PlaybackException) = followFocus()

    // Buffering A alone must not stall B. An actual focus loss or pause
    // on the focus owner, however, must also silence the selected tile.
    private fun followFocus() {
        if (closed || secondary.isReleased) return
        secondary.playWhenReady = primary.playWhenReady && primary.playerError == null &&
            primary.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
    }

    /** Release B before calling this, including when B fails to tune. */
    override fun close() {
        if (closed) return
        closeForPromotion()
        if (!primary.isReleased) primary.audioEnabled = originalAudio
    }

    /** Detach without restoring A. The host enables B after A is released. */
    fun closeForPromotion() {
        if (closed) return
        closed = true
        if (!primary.isReleased) primary.removeListener(this)
    }

    // Preserve preferred languages, explicit audio overrides and subtitles.
    private var ExoPlayer.audioEnabled: Boolean
        get() = C.TRACK_TYPE_AUDIO !in trackSelectionParameters.disabledTrackTypes
        set(value) {
            if (audioEnabled == value) return
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !value).build()
        }
}
