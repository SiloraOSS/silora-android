package org.siloserver.silo.common.livetv

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.ts.TsExtractor
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplayExtractorsTest {
    private val show = GuideProgram(100, 700, "News", "", "2026-12-14:10-00")

    @Test fun growingTimestampProbeReachesTheTailEvenIfTheRecordingGrowsOnEveryRequest() {
        val probe = TimestampProbe()
        val first = 7_138_360L
        assertEquals(Extractor.RESULT_SEEK, probe.read(0L, first))
        assertEquals(first - TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES, probe.next.position)
        assertEquals(Extractor.RESULT_CONTINUE, probe.read(probe.next.position, 7_184_608L))
        assertEquals(first, probe.seenLength)
        probe.read(0L, 7_231_608L)
        assertEquals(7_231_608L, probe.seenLength)
    }

    @Test fun completedUnknownAndShorterResponsesKeepTheirReportedLengths() {
        val completed = TimestampProbe(show)
        completed.read(0L, 700_000L)
        completed.read(completed.next.position, 750_000L)
        assertEquals(750_000L, completed.seenLength)
        val growing = TimestampProbe()
        growing.read(0L, 700_000L)
        growing.read(growing.next.position, 650_000L)
        assertEquals(650_000L, growing.seenLength)
        growing.read(0L, C.LENGTH_UNSET.toLong())
        assertEquals(C.LENGTH_UNSET.toLong(), growing.seenLength)
    }

    // TsDurationReader asks to seek again whenever the latest length
    // would put its PCR probe at a different byte offset.
    private class TimestampProbe(completed: GuideProgram? = null) : Extractor {
        private val extractor = ReplayTsExtractor(this, ReplayWindow(), completed)
        private lateinit var output: ExtractorOutput
        val next = PositionHolder()
        var seenLength = 0L
        init {
            extractor.init(object : ExtractorOutput by ExtractorOutput.PLACEHOLDER {
                override fun seekMap(seekMap: SeekMap) = Unit
            })
        }

        fun read(position: Long, length: Long) = extractor.read(
            DefaultExtractorInput({ _, _, _ -> error("Only inspecting the length") }, position, length), next)

        override fun init(output: ExtractorOutput) { this.output = output }
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            seenLength = input.length
            if (seenLength == C.LENGTH_UNSET.toLong()) return Extractor.RESULT_CONTINUE
            seekPosition.position = seenLength - TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES
            if (seekPosition.position != input.position) return Extractor.RESULT_SEEK
            output.seekMap(SeekMap.Unseekable(C.TIME_UNSET))
            return Extractor.RESULT_CONTINUE
        }
        override fun sniff(input: ExtractorInput) = true
        override fun seek(position: Long, timeUs: Long) = Unit
        override fun release() = Unit
    }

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
