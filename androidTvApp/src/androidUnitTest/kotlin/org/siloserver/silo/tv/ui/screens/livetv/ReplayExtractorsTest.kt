package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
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

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplayExtractorsTest {
    @Test fun shortScanKeepsTheStreamClockAndDelegatesLongerSeeks() {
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
        })
        lateinit var map: SeekMap
        extractor.init(object : ExtractorOutput by ExtractorOutput.PLACEHOLDER {
            override fun seekMap(seekMap: SeekMap) {
                map = seekMap
            }
        })
        assertEquals(original.durationUs, map.durationUs)
        for (timeUs in listOf(43_000_000L, 120_000_000L, 120_000_001L)) {
            val point = map.getSeekPoints(timeUs).first
            extractor.seek(point.position, timeUs)
            val expected = if (timeUs <= 120_000_000L) SeekPoint.START else original.getSeekPoints(timeUs).first
            assertEquals(expected, point)
            assertEquals(expected, requested)
        }
    }
}
