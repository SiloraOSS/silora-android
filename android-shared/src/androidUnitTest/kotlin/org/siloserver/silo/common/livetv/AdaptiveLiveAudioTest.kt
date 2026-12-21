package org.siloserver.silo.common.livetv

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class AdaptiveLiveAudioTest {
    @Implements(FfmpegLibrary::class, isInAndroidSdk = false)
    class AvailableDecoder {
        companion object {
            @JvmStatic @Implementation fun isAvailable() = true
            @JvmStatic @Implementation fun supportsFormat(mime: String) = mime == MimeTypes.AUDIO_E_AC3_JOC
        }
    }

    @Implements(AudioTrack::class)
    class SurroundOutput : ShadowAudioTrack() {
        companion object {
            @JvmStatic @Implementation
            fun isDirectPlaybackSupported(format: AudioFormat, attributes: AudioAttributes) =
                attributes.usage == AudioAttributes.USAGE_MEDIA && format.encoding == AudioFormat.ENCODING_PCM_16BIT &&
                    format.channelMask == AudioFormat.CHANNEL_OUT_5POINT1 && format.sampleRate == 48_000
        }
    }

    @Test
    @Config(shadows = [AvailableDecoder::class], instrumentedPackages = ["androidx.media3.decoder.ffmpeg"])
    fun standardPlaybackOffersDolbyFallbackAfterThePlatformRenderer() {
        val renderers = standardLiveRenderers(ApplicationProvider.getApplicationContext()).createRenderers(
            Handler(Looper.getMainLooper()), object : VideoRendererEventListener {},
            object : AudioRendererEventListener {}, {}, {},
        )
        try {
            val platform = renderers.indexOfFirst { it is MediaCodecAudioRenderer }
            val fallback = renderers.indexOfFirst { it is FfmpegAudioRenderer }
            assertTrue(platform >= 0 && fallback > platform)
        } finally {
            renderers.forEach { it.release() }
        }
    }

    @Test
    @Config(
        sdk = [30], shadows = [AvailableDecoder::class, SurroundOutput::class],
        instrumentedPackages = ["androidx.media3.decoder.ffmpeg"],
    )
    fun ddPlusAtmosRequiresMatchingSurroundPcmAndRespectsFallback() {
        val audio = AdaptiveLiveAudio(ApplicationProvider.getApplicationContext())
        val atmos = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_E_AC3_JOC)
            .setChannelCount(6).setSampleRate(48_000).build()
        assertTrue(audio.shouldDecode(atmos))
        assertFalse(audio.shouldDecode(atmos.buildUpon().setSampleRate(44_100).build()))
        assertFalse(audio.shouldDecode(atmos.buildUpon().setChannelCount(8).build()))
        assertTrue(audio.retryWithoutDecode(failure(MimeTypes.AUDIO_E_AC3_JOC)))
        assertFalse(audio.shouldDecode(atmos))
        assertFalse(audio.retryWithoutDecode(failure(MimeTypes.AUDIO_E_AC3_JOC)))
    }

    @Test fun dolbyFailureCanFallBackOnlyOncePerTune() {
        val audio = AdaptiveLiveAudio(ApplicationProvider.getApplicationContext())
        assertFalse(audio.retryWithoutDecode(failure(MimeTypes.VIDEO_H264)))
        assertFalse(audio.retryWithoutDecode(failure(MimeTypes.AUDIO_AAC)))
        assertTrue(audio.retryWithoutDecode(failure(MimeTypes.AUDIO_E_AC3)))
        assertFalse(audio.retryWithoutDecode(failure(MimeTypes.AUDIO_AC3)))
    }

    private fun failure(mime: String) = ExoPlaybackException.createForRenderer(
        IllegalStateException(), "renderer", 0, Format.Builder().setSampleMimeType(mime).build(),
        C.FORMAT_HANDLED, null, false, PlaybackException.ERROR_CODE_DECODING_FAILED,
    )
}
