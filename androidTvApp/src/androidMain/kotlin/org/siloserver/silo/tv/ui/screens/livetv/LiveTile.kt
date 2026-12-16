package org.siloserver.silo.tv.ui.screens.livetv

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import okhttp3.OkHttpClient

/**
 * A secondary live TS player. It never requests audio focus, builds rewind
 * history, adjusts speed or preloads another channel. A failed tune returns
 * control to the original player instead of starting another retry loop.
 */
@UnstableApi
internal class LiveTile private constructor(
    val channel: LiveChannel,
    val player: ExoPlayer,
    private val transport: ChannelTransport,
    private val reservation: LiveTileReservation,
    private val failed: (MultiviewProblem) -> Unit,
) : Player.Listener, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private val timeout = Runnable { failed(MultiviewProblem.Playback) }

    private fun start() {
        player.addListener(this)
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        val source = ProgressiveMediaSource.Factory(transport)
            .setLoadErrorHandlingPolicy(LiveLoadErrors)
            .createMediaSource(MediaItem.fromUri(channelUri))
        player.setMediaSource(source)
        main.postDelayed(timeout, 20_000L)
        player.prepare()
        player.play()
    }

    override fun onRenderedFirstFrame() {
        main.removeCallbacks(timeout)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) report(MultiviewProblem.Playback)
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

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        player.removeListener(this)
        transport.cancel()
        try {
            player.release()
        } finally {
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
            mime: String?,
            failed: (MultiviewProblem) -> Unit,
        ): LiveTile? {
            val reservation = primary.reserveTile(context, mime) ?: return null
            var tile: LiveTile? = null
            try {
                val client = http.newBuilder().retryOnConnectionFailure(false).build()
                val transport = ChannelTransport(client, provider.streamUrl(channel), null, null, live = true)
                val player = ExoPlayer.Builder(context).setLoadControl(reservation.loadControl).build()
                tile = LiveTile(channel, player, transport, reservation, failed)
                tile.start()
                return tile
            } catch (_: RuntimeException) {
                tile?.close() ?: reservation.close()
                return null
            }
        }
    }
}
