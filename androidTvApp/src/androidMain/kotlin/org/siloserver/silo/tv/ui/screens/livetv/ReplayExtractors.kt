package org.siloserver.silo.tv.ui.screens.livetv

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

// The panel already positioned this recording to within a minute of the target
// (two for an unfinished minute). Binary search over TS timestamps can cost
// dozens of HTTP requests, especially where timestamps repeat near the end.
private const val MAX_SCAN_US = 120_000_000L

@UnstableApi
internal fun replayExtractors(): ExtractorsFactory = ExtractorsFactory {
    DefaultExtractorsFactory().createExtractors().map {
        if (it is TsExtractor) ReplayTsExtractor(it) else it
    }.toTypedArray()
}

@UnstableApi
internal class ReplayTsExtractor(extractor: Extractor) : ForwardingExtractor(extractor) {
    override fun init(output: ExtractorOutput) {
        super.init(object : ForwardingExtractorOutput(output) {
            override fun seekMap(map: SeekMap) {
                super.seekMap(object : SeekMap by map {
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
