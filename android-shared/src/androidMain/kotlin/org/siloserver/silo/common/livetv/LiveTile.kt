package org.siloserver.silo.common.livetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.datasource.DataSource
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import okhttp3.OkHttpClient

// Only these resources cross a promotion. In particular no references to
// the old player, its audio listener, connection checks or allocator survive.
@UnstableApi
class PromotedChannel(
    val player: ExoPlayer,
    val transport: ChannelTransport,
    val rewind: TileTimeshift?,
    val adaptiveAudio: AdaptiveLiveAudio?,
    val trace: ChannelTrace?,
    val audio: LiveAudioMonitor?,
    val loadControl: LiveLoadControl,
)

/**
 * A secondary live TS player. It never requests audio focus, builds rewind
 * history, adjusts speed or preloads another channel. A failed tune returns
 * control to the original player instead of starting another retry loop.
 */
@UnstableApi
class LiveTile private constructor(
    val channel: LiveChannel,
    val player: ExoPlayer,
    private val transport: ChannelTransport,
    private val rewind: TileTimeshift?,
    private val adaptiveAudio: AdaptiveLiveAudio?,
    private val trace: ChannelTrace?,
    private val audio: LiveAudioMonitor?,
    private val sound: LiveMultiviewAudio,
    private val reservation: LiveTileReservation,
    private val failed: (MultiviewProblem) -> Unit,
) : Player.Listener, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    var ready by mutableStateOf(false)
        private set
    val selected get() = sound.selected === player
    private var closed = false
    private val timeout = Runnable { failed(MultiviewProblem.Playback) }

    private fun start() {
        sound.attach(player)
        player.addListener(this)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val sourceForRewind = rewind
        val factory = if (sourceForRewind != null) {
            ProgressiveMediaSource.Factory(DataSource.Factory { sourceForRewind }, sourceForRewind.extractors())
        } else ProgressiveMediaSource.Factory(transport)
        val source = factory.setLoadErrorHandlingPolicy(LiveLoadErrors)
            .createMediaSource(MediaItem.fromUri(channelUri))
        player.setMediaSource(source)
        main.postDelayed(timeout, 20_000L)
        player.prepare()
    }

    override fun onRenderedFirstFrame() {
        main.removeCallbacks(timeout)
        ready = true
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) report(MultiviewProblem.Playback)
    }

    override fun onTrackSelectionParametersChanged(parameters: TrackSelectionParameters) {
        if (C.TRACK_TYPE_AUDIO in parameters.disabledTrackTypes) reservation.loadControl.requestCarouselAudio(false)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) reservation.loadControl.requestCarouselAudio(false)
    }

    override fun onPlayerError(error: PlaybackException) {
        report(when (error.errorCode) {
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED -> MultiviewProblem.Resources
            else -> MultiviewProblem.Playback
        })
    }

    // Leave Media3's callback stack before releasing the player.
    private fun report(reason: MultiviewProblem) {
        if (!closed) main.post { if (!closed) failed(reason) }
    }

    fun select(secondary: Boolean, carousel: Boolean = false) {
        if (closed) return
        if (carousel && secondary && ready && !selected && player.isPlaying) {
            sound.select(player) {
                val muted = !closed && C.TRACK_TYPE_AUDIO in player.trackSelectionParameters.disabledTrackTypes
                reservation.loadControl.requestCarouselAudio(muted && player.isPlaying)
            }
        } else {
            reservation.loadControl.requestCarouselAudio(false)
            sound.select(if (secondary) player else null)
        }
    }

    // No second prepare. The full-screen listener takes over the existing
    // decoder, transport and load control after the old primary is released.
    fun detach() {
        reservation.loadControl.requestCarouselAudio(false)
        sound.preparePromotion(player)
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
    }

    fun promote(): PromotedChannel {
        closed = true
        reservation.promote()
        sound.promote(player)
        return PromotedChannel(player, transport, rewind, adaptiveAudio, trace, audio, reservation.loadControl)
    }

    override fun close() {
        if (closed) return
        closed = true
        reservation.loadControl.requestCarouselAudio(false)
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
        transport.cancel()
        rewind?.release()
        trace?.finish()
        try {
            player.release()
        } finally {
            sound.remove(player)
            reservation.close()
        }
    }

    companion object {
        fun open(
            context: Context,
            http: OkHttpClient,
            provider: XtreamProvider,
            channel: LiveChannel,
            primary: LiveLoadControl,
            original: ExoPlayer,
            useRewind: Boolean,
            adaptive: Boolean,
            preferSurroundSound: Boolean,
            trace: ChannelTrace?,
            failed: (MultiviewProblem) -> Unit,
        ): LiveTile? {
            val reservation = primary.reserveTile(context, original.videoFormat?.sampleMimeType) ?: return null
            var tile: LiveTile? = null
            try {
                val client = http.newBuilder().retryOnConnectionFailure(false).build()
                val transport = ChannelTransport(client, provider.streamUrl(channel), trace, live = true)
                val rewind = if (useRewind) TileTimeshift(transport.createDataSource()) else null
                val renderer = if (adaptive) AdaptiveLiveAudio(context) else null
                val builder = ExoPlayer.Builder(context, renderer ?: standardLiveRenderers(context))
                val player = builder.setTrackSelector(LiveAudioTrackSelector(context, preferSurroundSound))
                    .setLoadControl(reservation.loadControl).build()
                val audio = if (adaptive || trace != null) LiveAudioMonitor(trace).also { player.addAnalyticsListener(it) } else null
                tile = LiveTile(channel, player, transport, rewind, renderer, trace, audio,
                    primary.soundFor(original), reservation, failed)
                trace?.begin("multiview", 0L)
                tile.start()
                return tile
            } catch (_: RuntimeException) {
                tile?.close() ?: reservation.close()
                return null
            }
        }
    }
}
