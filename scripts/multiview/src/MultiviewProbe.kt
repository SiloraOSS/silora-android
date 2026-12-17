package org.siloserver.silo.tv.ui.screens.livetv

import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.siloserver.silo.common.livetv.AdaptiveLiveAudio
import org.siloserver.silo.common.livetv.ChannelTransport
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveLoadControl
import org.siloserver.silo.common.livetv.LiveLoadErrors
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.awaitStart
import org.siloserver.silo.tv.ui.theme.SiloTvTheme
import java.net.Proxy

private fun event(message: String) = Log.i("SiloraMV1", message)

/** Isolated local test. No playlist access, network discovery or URL input. */
@UnstableApi
@Suppress("DEPRECATION") // One focus lease for both players, including API 24.
class MultiviewProbe : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val focus = AudioManager.OnAudioFocusChangeListener { if (it < 0) finish() }
    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .followRedirects(false).retryOnConnectionFailure(false).build()
    private val tiles = mutableStateListOf<Tile>()
    private var selected by mutableStateOf<Tile?>(null)
    private var owner: Tile? = null
    private var selectedAt = 0L
    private val decodeDolby by lazy { intent.getBooleanExtra("decodeDolby", false) }
    private val perTileBytes by lazy { tvPlaybackBudget(this) / 2 }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (tiles.size == 2) expand(tiles.first()) else finish()
            }
        })
        setContent { SiloTvTheme { ProbeLayout(tiles, selected) } }
    }

    override fun onResume() {
        super.onResume()
        if (audio.requestAudioFocus(focus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            event("focus-denied")
            finish()
            return
        }
        event("start bytesPerTile=$perTileBytes decodeDolby=$decodeDolby")
        add("A")
        main.postDelayed(::sample, 1000)
    }

    override fun onPause() {
        main.removeCallbacksAndMessages(null)
        selected = null
        tiles.toList().forEach { it.close() }
        audio.abandonAudioFocus(focus)
        event("exit")
        super.onPause()
    }

    private fun sample() {
        if (tiles.isEmpty()) return
        tiles.forEach { it.sample() }
        main.postDelayed(::sample, 1000)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode !in keys) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0 || tiles.isEmpty()) return true
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> select(tiles.first())
            KeyEvent.KEYCODE_DPAD_RIGHT -> select(tiles.last())
            else -> if (tiles.size == 1) add(if (tiles.first().id == "A") "B" else "A")
                    else selected?.let { expand(it) }
        }
        return true
    }

    private val keys = setOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)

    private fun add(id: String) {
        val tile = Tile(id)
        tiles.add(tile)
        if (tiles.size == 1) select(tile)
        tile.start()
    }

    private fun expand(keep: Tile) {
        event("expand ${keep.id}")
        tiles.filter { it !== keep }.forEach { it.close() }
        select(keep)
    }

    private fun select(tile: Tile) {
        if (selected !== tile) {
            selected = tile
            selectedAt = elapsedRealtime()
            event("select ${tile.id}")
        }
        routeSound()
    }

    // Never let a second audio renderer start while its predecessor is active.
    // During rapid input, apply only the latest selection at the callback.
    private fun routeSound() {
        val target = selected ?: return
        val current = owner
        if (current == null) {
            owner = target
            target.enableSound(true)
        } else if (current !== target && current.audioActive) {
            current.enableSound(false)
        }
    }

    internal inner class Tile(val id: String) : Player.Listener, AnalyticsListener {
        val player = with(this@MultiviewProbe) {
            val builder = if (decodeDolby) ExoPlayer.Builder(this, AdaptiveLiveAudio(this)) else ExoPlayer.Builder(this)
            builder.setLoadControl(LiveLoadControl(LiveBufferSize.Small, perTileBytes)).build()
        }
        private val url = "http://127.0.0.1:18761/${id.lowercase()}.ts".toHttpUrl()
        private val transport = ChannelTransport(http, url, null, live = true)
        private val opened = elapsedRealtime()
        private var rendered = false
        private var stalls = 0
        private var lastFrameNs = 0L
        var audioActive by mutableStateOf(false)
            private set
        var size by mutableStateOf("")
            private set
        var output by mutableStateOf("")
            private set

        fun start() {
            event("open $id")
            // Only renderer callbacks touch lastFrameNs. Count visible
            // interruptions separately from short Media3 buffering states.
            player.setVideoFrameMetadataListener { _, deadlineNs, _, _ ->
                val gapMs = (deadlineNs - lastFrameNs) / 1_000_000
                if (lastFrameNs != 0L && gapMs >= 100 && elapsedRealtime() - opened > 4000) {
                    event("frame-gap $id ms=$gapMs")
                }
                lastFrameNs = deadlineNs
            }
            player.addListener(this)
            player.addAnalyticsListener(this)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, owner !== this).build()
            val source = ProgressiveMediaSource.Factory(transport)
                .setLoadErrorHandlingPolicy(LiveLoadErrors)
                .createMediaSource(MediaItem.fromUri(url.toString()))
            player.setMediaSource(source)
            player.prepare()
            lifecycleScope.launch {
                LivePlaybackBuffer.Three.awaitStart(opened)
                if (this@Tile in tiles) player.play()
            }
        }

        fun enableSound(enable: Boolean) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !enable).build()
        }

        fun close() {
            if (!tiles.remove(this)) return
            sample()
            if (owner === this) owner = null
            player.removeListener(this)
            player.removeAnalyticsListener(this)
            transport.cancel()
            player.release()
            event("closed $id")
        }

        private fun fail(reason: String) {
            event("failed $id reason=$reason")
            main.post {
                if (this in tiles) {
                    close()
                    if (tiles.isEmpty()) finish() else select(tiles.first())
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) = fail(error.errorCodeName)

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) fail("ended")
            if (state == Player.STATE_BUFFERING && rendered) stalls++
            event("state $id code=$state stalls=$stalls")
        }

        override fun onRenderedFirstFrame() {
            rendered = true
            val format = player.videoFormat ?: return
            size = "${format.width}×${format.height}"
            event("frame $id elapsedMs=${elapsedRealtime() - opened} size=$size")
        }

        override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) {
            event("decoder $id name=$decoderName")
        }

        override fun onAudioEnabled(eventTime: EventTime, decoderCounters: DecoderCounters) {
            audioActive = true
            event("audio-on $id count=${tiles.count { it.audioActive }}")
            routeSound()
        }

        override fun onAudioDisabled(eventTime: EventTime, decoderCounters: DecoderCounters) {
            audioActive = false
            output = ""
            event("audio-off $id")
            if (owner === this) {
                owner = null
                main.post { routeSound() }
            }
        }

        override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            val config = audioTrackConfig
            output = when {
                config.offload -> "Offload"
                Util.isEncodingLinearPcm(config.encoding) -> "PCM · ${Integer.bitCount(config.channelConfig)} ch"
                else -> "Passthrough"
            }
            event("output $id path=$output encoding=${config.encoding}")
        }

        override fun onAudioPositionAdvancing(eventTime: EventTime, playoutStartSystemTimeMs: Long) {
            event("sound $id elapsedMs=${elapsedRealtime() - selectedAt} selected=${selected?.id}")
        }

        override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            event("underrun $id")
        }

        override fun onAudioSinkError(eventTime: EventTime, audioSinkError: Exception) {
            event("sink-error $id")
        }

        fun sample() {
            val video = player.videoDecoderCounters ?: return
            video.ensureUpdated()
            event("video $id pos=${player.currentPosition} ahead=${player.totalBufferedDuration} " +
                "frames=${video.renderedOutputBufferCount} dropped=${video.droppedBufferCount} stalls=$stalls audio=$audioActive")
        }
    }
}
