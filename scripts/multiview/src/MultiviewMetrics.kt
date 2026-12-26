package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock.elapsedRealtime
import android.util.Log
import android.view.KeyEvent
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.core.view.allViews
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.ui.PlayerView
import java.util.WeakHashMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private fun record(message: String) {
    Log.i("SiloraMV3", "ms=${elapsedRealtime()} $message")
}

/** Observe the real controls without replacing the player's video timing listener. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class MultiviewMetrics(private val activity: ComponentActivity) {
    private val observed = WeakHashMap<ExoPlayer, Events>()
    private val location = IntArray(2)
    private var motion: Job? = null
    private var count = 0

    init {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                try {
                    while (true) {
                        sample()
                        delay(1_000)
                    }
                } finally {
                    motion?.cancel()
                    observed.forEach { (player, events) ->
                        if (!player.isReleased) player.removeAnalyticsListener(events)
                    }
                    observed.clear()
                    count = 0
                }
            }
        }
    }

    fun key(event: KeyEvent) {
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 1) return
        val direction = event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        if (!direction && event.keyCode != KeyEvent.KEYCODE_DPAD_CENTER && event.keyCode != KeyEvent.KEYCODE_BACK) return
        record("key=${KeyEvent.keyCodeToString(event.keyCode)} repeat=${event.repeatCount}")
        if (!direction || event.repeatCount != 0 || count < 3) return
        motion?.cancel()
        motion = activity.lifecycleScope.launch {
            repeat(6) {
                delay(50)
                sample()
            }
        }
    }

    private fun sample() {
        val readings = StringBuilder()
        var active = 0
        for (view in activity.window.decorView.allViews.filterIsInstance<PlayerView>()) {
            val player = view.player as? ExoPlayer ?: continue
            if (player.isReleased) continue
            active++
            val id = System.identityHashCode(player)
            if (player !in observed) observed[player] = Events(id).also(player::addAnalyticsListener)
            val output = view.videoSurfaceView ?: view
            output.getLocationOnScreen(location)
            val validSurface = (output as? SurfaceView)?.holder?.surface?.isValid
            val video = player.videoDecoderCounters
            video?.ensureUpdated()
            readings.append(" [id=$id view=${System.identityHashCode(output)}")
                .append(" xywh=${location[0]},${location[1]},${output.width},${output.height}")
                .append(" shown=${output.isShown} surface=$validSurface")
                .append(" frames=${video?.renderedOutputBufferCount} dropped=${video?.droppedBufferCount}")
                .append(" playing=${player.isPlaying} audio=${player.audioFormat != null}")
                .append(" aheadMs=${player.totalBufferedDuration} speed=${player.playbackParameters.speed}]")
        }
        if (active != 0 || count != 0) record("views=$active$readings")
        count = active
    }

    // Keep only the ID. The probe must never keep a player alive.
    private class Events(private val id: Int) : AnalyticsListener {
        override fun onAudioEnabled(eventTime: EventTime, decoderCounters: DecoderCounters) =
            record("audio-on id=$id aheadMs=${eventTime.totalBufferedDurationMs}")
        override fun onAudioDisabled(eventTime: EventTime, decoderCounters: DecoderCounters) = record("audio-off id=$id")
        override fun onAudioTrackInitialized(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            val channels = Integer.bitCount(audioTrackConfig.channelConfig)
            record("output-created id=$id encoding=${audioTrackConfig.encoding} channels=$channels " +
                "aheadMs=${eventTime.totalBufferedDurationMs}")
        }
        override fun onAudioTrackReleased(eventTime: EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) =
            record("output-released id=$id")
        override fun onAudioSinkError(eventTime: EventTime, audioSinkError: Exception) =
            record("output-error id=$id type=${audioSinkError.javaClass.simpleName}")
        override fun onAudioPositionAdvancing(eventTime: EventTime, playoutStartSystemTimeMs: Long) =
            record("sound id=$id aheadMs=${eventTime.totalBufferedDurationMs}")
        override fun onPlaybackStateChanged(eventTime: EventTime, state: Int) =
            record("state=$state id=$id aheadMs=${eventTime.totalBufferedDurationMs}")
        override fun onAudioUnderrun(eventTime: EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
            record("underrun id=$id aheadMs=${eventTime.totalBufferedDurationMs}")
        override fun onVideoDecoderInitialized(eventTime: EventTime, decoderName: String,
            initializedTimestampMs: Long, initializationDurationMs: Long) = record("decoder id=$id")
        override fun onPlayerReleased(eventTime: EventTime) = record("released id=$id")
    }
}
