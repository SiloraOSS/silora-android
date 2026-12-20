package org.siloserver.silo.common.livetv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorInput
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.ts.TsExtractor

// The requested minute can be the first minute of the show. Avoid a binary
// search over TS timestamps, which can cost dozens of HTTP requests.
private const val MAX_SCAN_US = 120_000_000L

@UnstableApi
internal fun replayExtractors(window: ReplayWindow, completed: GuideProgram?): ExtractorsFactory = ExtractorsFactory {
    DefaultExtractorsFactory().createExtractors().map {
        if (it is TsExtractor) ReplayTsExtractor(it, window, completed) else it
    }.toTypedArray()
}

@UnstableApi
internal class ReplayTsExtractor(
    extractor: Extractor,
    private val window: ReplayWindow,
    private val completed: GuideProgram?,
) : ForwardingExtractor(extractor) {
    private var probing = completed == null
    private var probeLength = Long.MAX_VALUE

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        // Media3 locates the last PCR relative to the input length. If every
        // range response has grown, it keeps seeking a little farther ahead
        // without reading a timestamp. Give only this probe a stable end.
        if (probing && input.length > 0) {
            probeLength = minOf(probeLength, input.length)
            if (input.length > probeLength && input.position <= probeLength) {
                return super.read(object : ForwardingExtractorInput(input) {
                    override fun getLength() = probeLength
                }, seekPosition)
            }
        }
        return super.read(input, seekPosition)
    }

    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(map: SeekMap) {
                probing = false
                // A short TS estimate can clamp seeks and trip Media3's stuck
                // playback check even on a completed recording. Keep its seek
                // map and let EOF establish the length, just as for live growth.
                val extendable = map.isSeekable && map.durationUs > 0 &&
                    (completed == null || window.position(map.durationUs / 1000) < (completed.end - completed.start) * 1000)
                if (extendable) window.snapshotDuration(map.durationUs)
                super.seekMap(object : SeekMap by map {
                    override fun getDurationUs() = if (extendable) C.TIME_UNSET else map.durationUs

                    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints =
                        if (timeUs in 0..MAX_SCAN_US) SeekMap.SeekPoints(SeekPoint.START)
                        else map.getSeekPoints(timeUs)
                })
            }
        })
    }

    override fun seek(position: Long, timeUs: Long) {
        // Keep the sample timestamps relative to byte zero. Media3 still has
        // the exact requested position and discards samples before that point.
        super.seek(position, if (position == 0L && timeUs in 0..MAX_SCAN_US) 0L else timeUs)
    }
}
