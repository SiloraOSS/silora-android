package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveAudioMonitor

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveAudioMonitorTest {
    @Test fun onlyDecodedUntunneledAudioAllowsSlowdown() {
        val trace = checkNotNull(ChannelTrace.create(live = true, debugLogging = false, nerdStatistics = true))
        val monitor = LiveAudioMonitor(trace)
        val time = AnalyticsListener.EventTime(0, Timeline.EMPTY, 0, null, 0, Timeline.EMPTY, 0, null, 0, 0)
        fun open(encoding: Int, tunneled: Boolean = false, offload: Boolean = false) {
            val track = AudioSink.AudioTrackConfig(encoding, 48_000, AudioFormat.CHANNEL_OUT_5POINT1, tunneled, offload, 4096)
            monitor.onAudioTrackInitialized(time, track)
        }
        assertFalse(monitor.canChangeSpeed)
        open(C.ENCODING_AC3)
        assertFalse(monitor.canChangeSpeed)
        assertEquals("Passthrough", trace.audioOutput)
        open(C.ENCODING_PCM_16BIT, tunneled = true)
        assertFalse(monitor.canChangeSpeed)
        open(C.ENCODING_E_AC3, offload = true)
        assertFalse(monitor.canChangeSpeed)
        open(C.ENCODING_PCM_16BIT)
        assertTrue(monitor.canChangeSpeed)
        assertEquals("PCM · 6 ch", trace.audioOutput)
        monitor.onAudioDisabled(time, DecoderCounters())
        assertFalse(monitor.canChangeSpeed)
        assertNull(trace.audioOutput)
    }
}
