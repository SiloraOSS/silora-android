package org.siloserver.silo.common.livetv

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import org.siloserver.silo.common.player.FfmpegAudioSupport
import org.siloserver.silo.common.player.PlaybackSpeedAudioPolicy

// Keep normal decoding and passthrough first. A Dolby-only channel still
// needs the bundled fallback during catch-up or with adaptive buffering off.
@UnstableApi
fun standardLiveRenderers(context: Context) = DefaultRenderersFactory(context).apply {
    if (FfmpegAudioSupport.isAvailable()) {
        setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
    }
}

// Keep the same audio path for the whole tune. Switching on the first slowdown
// would require reopening an unseekable live stream and losing our reserve.
@UnstableApi
class AdaptiveLiveAudio(private val context: Context) : DefaultRenderersFactory(context) {
    @Volatile private var allowDecode = true

    init {
        // Platform first. Some TVs can pass Dolby through but lack a local decoder.
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean,
    ): AudioSink = object : ForwardingAudioSink(checkNotNull(super.buildAudioSink(context, false, false))) {
        override fun supportsFormat(format: Format) = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

        override fun getFormatSupport(format: Format): Int =
            if (shouldDecode(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

        override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
            if (shouldDecode(format)) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)
    }

    // Media3 reports DD+ with Atmos metadata as a distinct JOC format.
    private fun allowsAdaptiveDecode(mime: String?) = allowDecode &&
        (mime == MimeTypes.AUDIO_AC3 || mime == MimeTypes.AUDIO_E_AC3 || mime == MimeTypes.AUDIO_E_AC3_JOC)

    internal fun shouldDecode(format: Format): Boolean {
        val mime = format.sampleMimeType ?: return false
        if (!allowsAdaptiveDecode(mime)) return false
        if (format.channelCount != 2 && (format.channelCount != 6 || !supportsSurroundPcm(format.sampleRate))) return false
        return PlaybackSpeedAudioPolicy.shouldDecode(format, decodedAudioNeeded = true) {
            FfmpegAudioSupport.supportsMimeType(mime) || runCatching {
                MediaCodecUtil.getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, it, false, false)
                    .any { decoder -> decoder.isFormatSupported(context, it) }
            }.getOrDefault(false)
        }
    }

    // A device advertising six channels for encoded Dolby may only accept stereo
    // PCM. Probe the exact PCM layout and sample rate, not the Dolby input mask.
    @Suppress("DEPRECATION")
    private fun supportsSurroundPcm(sampleRate: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || sampleRate <= 0) return false
        return runCatching {
            val pcm = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_5POINT1).setSampleRate(sampleRate).build()
            val attributes = AudioAttributes.DEFAULT.audioAttributesV21.audioAttributes
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                AudioManager.getDirectPlaybackSupport(pcm, attributes) != AudioManager.DIRECT_PLAYBACK_NOT_SUPPORTED
            } else {
                AudioTrack.isDirectPlaybackSupported(pcm, attributes)
            }
        }.getOrDefault(false)
    }

    // Give the normal renderer one chance on this tune if a decoder or output
    // advertised support but failed. Network or video failures never switch audio.
    fun retryWithoutDecode(error: PlaybackException): Boolean {
        if (error !is ExoPlaybackException || error.type != ExoPlaybackException.TYPE_RENDERER) return false
        if (!allowsAdaptiveDecode(error.rendererFormat?.sampleMimeType)) return false
        allowDecode = false
        return true
    }
}

@UnstableApi
class LiveAudioMonitor(private val trace: TransportTrace?) : AnalyticsListener {
    var canChangeSpeed = false
        private set

    override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
        val config = audioTrackConfig
        val pcm = Util.isEncodingLinearPcm(config.encoding)
        canChangeSpeed = !config.tunneling && !config.offload && config.encoding == C.ENCODING_PCM_16BIT
        val path = when {
            config.offload -> "Offload"
            pcm -> "PCM"
            else -> "Passthrough"
        }
        trace?.audioOutput = if (pcm) "$path · ${Integer.bitCount(config.channelConfig)} ch" else path
    }

    // A previous track's asynchronous release can arrive after the new track starts.
    override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
        canChangeSpeed = false
        trace?.audioOutput = null
    }
}
