package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.seekLimit

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplayExtractorsTest {
    private val show = GuideProgram(100, 700, "News", "", "2026-12-14:10-00")

    @Test fun shortScanKeepsTheStreamClockAndDelegatesLongerSeeks() {
        val lastFiveMinutes = ReplayWindow.forTarget(show, 300_000, show.end)
        verifySeekMap(lastFiveMinutes, show, open = false)
    }

    @Test fun growingArchiveKeepsSeekingBeyondTheFirstResponseUntilActualEnd() =
        verifySeekMap(ReplayWindow(), null, open = true)

    @Test fun shortCompletedArchiveAllowsSeekingIntoBufferedVideoPastEstimate() {
        val window = ReplayWindow.forTarget(show, 240_000, show.end)
        verifySeekMap(window, show, open = true)
        val recorded = window.duration(C.TIME_UNSET, 351_000)
        assertEquals(590_999L, show.seekLimit(recorded, show.end))
        assertEquals(599_999L, show.seekLimit(window.duration(C.TIME_UNSET, 370_000), show.end))
    }

    private fun verifySeekMap(window: ReplayWindow, completed: GuideProgram?, open: Boolean) {
        val original = object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = 300_000_000L
            override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint(timeUs, 123_456))
        }
        var requested: SeekPoint? = null
        val extractor = ReplayTsExtractor(object : Extractor {
            override fun init(output: ExtractorOutput) = output.seekMap(original)
            override fun seek(position: Long, timeUs: Long) {
                requested = SeekPoint(timeUs, position)
            }
            override fun sniff(input: ExtractorInput) = true
            override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
            override fun release() = Unit
        }, window, completed)
        lateinit var map: SeekMap
        extractor.init(object : ExtractorOutput by ExtractorOutput.PLACEHOLDER {
            override fun seekMap(seekMap: SeekMap) {
                map = seekMap
            }
        })
        assertEquals(true, map.isSeekable)
        if (!open) {
            assertEquals(original.durationUs, map.durationUs)
        } else {
            assertEquals(C.TIME_UNSET, map.durationUs)
            assertEquals(window.startMs + 300_000, window.duration(map.durationUs))
            assertEquals(window.startMs + 400_000, window.duration(map.durationUs, 400_000))
            assertEquals(window.startMs + 431_000, window.duration(431_000))
        }
        for (timeUs in listOf(43_000_000L, 120_000_000L, 120_000_001L)) {
            val point = map.getSeekPoints(timeUs).first
            extractor.seek(point.position, timeUs)
            val expected = if (timeUs <= 120_000_000L) SeekPoint.START else original.getSeekPoints(timeUs).first
            assertEquals(expected, point)
            assertEquals(expected, requested)
        }
    }
}
