package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "television")
@androidx.annotation.OptIn(UnstableApi::class)
class LiveAudioTrackSelectorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val stereo = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC)
        .setLanguage("en").setChannelCount(2).setSampleRate(48000).build()
    private val surround = stereo.buildUpon().setSampleMimeType(MimeTypes.AUDIO_AC3).setChannelCount(6).build()
    private val renderer = object : RendererCapabilities {
        override fun getName() = "Test audio"
        override fun getTrackType() = C.TRACK_TYPE_AUDIO
        override fun supportsFormat(format: Format) = RendererCapabilities.create(
            if (format.id == "unsupported") C.FORMAT_UNSUPPORTED_SUBTYPE else C.FORMAT_HANDLED)
        override fun supportsMixedMimeTypeAdaptation() = RendererCapabilities.ADAPTIVE_NOT_SUPPORTED
    }

    private fun select(surround: Boolean, vararg tracks: Format, manual: Int? = null, muted: Boolean = false): Format? {
        val selector = LiveAudioTrackSelector(context, surround)
        // ExoPlayer normally activates the parameters on its playback thread.
        selector.init({ selector.onParametersActivated(it) }, DefaultBandwidthMeter.Builder(context).build())
        try {
            val groups = tracks.mapIndexed { index, format -> TrackGroup(index.toString(), format) }
            selector.setParameters(selector.buildUponParameters()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)
                .apply { if (manual != null) setOverrideForType(TrackSelectionOverride(groups[manual], 0)) })
            val result = selector.selectTracks(arrayOf(renderer), TrackGroupArray(*groups.toTypedArray()),
                MediaSource.MediaPeriodId("live"), Timeline.EMPTY)
            return result.selections.single()?.selectedFormat
        } finally {
            selector.release()
        }
    }

    @Test fun layoutWinsInEitherOrderEvenWhenTheProviderMarksTheOtherTrackDefault() {
        val defaultStereo = stereo.buildUpon().setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        val defaultSurround = surround.buildUpon().setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        assertEquals(stereo, select(false, defaultSurround, stereo))
        assertEquals(stereo, select(false, stereo, defaultSurround))
        assertEquals(surround, select(true, defaultStereo, surround))
        assertEquals(surround, select(true, surround, defaultStereo))
    }

    @Test fun keepThePlayableTrackWhenThePreferredLayoutIsMissingOrUnsupported() {
        assertEquals(surround, select(false, surround))
        assertEquals(stereo, select(true, stereo))
        assertEquals(stereo, select(true, stereo, surround.buildUpon().setId("unsupported").build()))
        assertEquals(surround, select(false, stereo.buildUpon().setId("unsupported").build(), surround))
    }

    @Test fun preserveTheProgramLanguageRoleManualOverrideAndMutedTile() {
        val main = stereo.buildUpon().setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
        assertEquals(main, select(true, main, surround.buildUpon().setLanguage("es").build()))
        assertEquals(main, select(true, main, surround.buildUpon().setRoleFlags(C.ROLE_FLAG_COMMENTARY).build()))
        assertEquals(main, select(true, main, surround.buildUpon().setRoleFlags(C.ROLE_FLAG_DESCRIBES_VIDEO).build()))
        assertEquals(stereo, select(true, stereo, surround, manual = 0))
        assertEquals(surround, select(false, stereo, surround, manual = 1))
        assertNull(select(true, stereo, surround, muted = true))
    }
}
