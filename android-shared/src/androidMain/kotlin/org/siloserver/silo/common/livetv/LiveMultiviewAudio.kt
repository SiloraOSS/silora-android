package org.siloserver.silo.common.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * One coordinator per group, on the application looper. Only the
 * primary owns focus, including while listening to a different channel.
 */
@UnstableApi
class LiveMultiviewAudio(
    private var primary: ExoPlayer,
) : Player.Listener {
    private val extras = mutableSetOf<ExoPlayer>()
    private var originalAudio = primary.audioEnabled
    private var owner = primary
    private var switching = false
    private var beforeEnable: (() -> Unit)? = null
    private var generation = 0L
    private var transferring = false
    var selected by mutableStateOf<ExoPlayer?>(null)
        private set
    val videoFormats get() = extras.mapNotNullTo(mutableSetOf()) { it.videoFormat?.sampleMimeType }

    fun attach(player: ExoPlayer) {
        player.audioEnabled = false
        if (extras.isEmpty()) primary.addListener(this)
        extras.add(player)
        followFocus()
    }

    // Null means listen to the primary.
    fun select(player: ExoPlayer?, beforeEnable: (() -> Unit)? = null) {
        if (transferring || extras.isEmpty() || (player != null && player !in extras)) return
        selected = player
        // A handoff in flight will use the latest selection.
        if (!switching && owner === (selected ?: primary)) return
        this.beforeEnable = beforeEnable
        if (switching) return
        switching = true
        val ticket = ++generation
        owner.audioEnabled = false
        // Run after the old playback thread processes track deselection.
        // Waiting only for onAudioDisabled can strand a video-only stream,
        // or one that was still preparing when the viewer switched back.
        owner.createMessage { _, _ ->
            if (ticket == generation && !primary.isReleased) finishHandoff()
        }.setLooper(primary.applicationLooper).send()
    }

    private fun finishHandoff() {
        switching = false
        owner = selected ?: primary
        val prepare = beforeEnable
        beforeEnable = null
        if (owner.isReleased) return
        // Disabling the previous renderer can itself take hundreds of ms.
        // Start the restart timer when the incoming track is enabled.
        if (owner !== primary) prepare?.invoke()
        owner.audioEnabled = owner !== primary || originalAudio
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = followFocus()
    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = followFocus()
    override fun onPlayerError(error: PlaybackException) = followFocus()

    // Buffering one tile must not stall the others. An actual focus loss
    // or pause on the primary must also silence the selected tile.
    private fun followFocus() {
        if (transferring || primary.isReleased) return
        val play = primary.playWhenReady && primary.playerError == null &&
            primary.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (!play) beforeEnable = null
        extras.forEach { if (!it.isReleased) it.playWhenReady = play }
    }

    /** Call after release. A released owner may never deliver its handoff message. */
    fun remove(player: ExoPlayer) {
        if (!extras.remove(player)) return
        if (selected === player) {
            selected = null
            beforeEnable = null
        }
        if (extras.isEmpty() && !primary.isReleased) primary.removeListener(this)
        if (owner === player || extras.isEmpty()) {
            generation++
            if (!transferring) finishHandoff()
        }
    }

    /** Stop following the old focus owner before it is released. */
    fun preparePromotion(player: ExoPlayer) {
        transferring = true
        beforeEnable = null
        generation++
        primary.removeListener(this)
        if (owner !== primary && owner !== player) owner.audioEnabled = false
    }

    /** Rebind the survivors without preparing any player again. */
    fun promote(player: ExoPlayer) {
        extras.remove(player)
        primary = player
        originalAudio = true
        selected = null
        transferring = false
        finishHandoff()
        if (extras.isNotEmpty()) {
            primary.addListener(this)
            followFocus()
        }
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
