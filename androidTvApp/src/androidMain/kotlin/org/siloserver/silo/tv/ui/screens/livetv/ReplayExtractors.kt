package org.siloserver.silo.tv.ui.screens.livetv

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ForwardingExtractor
import androidx.media3.extractor.ForwardingExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.ts.TsExtractor

// The requested minute can be the first minute of the show. Avoid a binary
// search over TS timestamps, which can cost dozens of HTTP requests.
private const val MAX_SCAN_US = 120_000_000L

@UnstableApi
internal fun replayExtractors(growing: ReplayWindow?): ExtractorsFactory = ExtractorsFactory {
    DefaultExtractorsFactory().createExtractors().map {
        if (it is TsExtractor) ReplayTsExtractor(it, growing) else it
    }.toTypedArray()
}

@UnstableApi
internal class ReplayTsExtractor(extractor: Extractor, private val growing: ReplayWindow? = null) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(map: SeekMap) {
                // A fixed duration clamps seeks and makes Media3 flag playback
                // as stuck a minute past the first snapshot, even with frames
                // queued. Keep the seek map and let Media3 finalize it at EOF.
                val extendable = growing != null && map.isSeekable && map.durationUs > 0
                if (extendable) growing?.snapshotDuration(map.durationUs)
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
