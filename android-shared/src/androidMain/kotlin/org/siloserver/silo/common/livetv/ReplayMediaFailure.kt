package org.siloserver.silo.common.livetv

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.ts.Ac3Reader

internal enum class ReplayMediaFailure { PARSER, DECODER }

@UnstableApi
internal fun replayMediaFailure(error: PlaybackException, retryingDecoderFrame: Boolean = false): ReplayMediaFailure? {
    return when (error.errorCode) {
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> ReplayMediaFailure.PARSER
        PlaybackException.ERROR_CODE_DECODING_FAILED -> ReplayMediaFailure.DECODER
        // Reopening a failed H.264 frame can render that frame, then stall
        // without loading. A stand-alone stall must never arm a skip.
        PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK -> {
            val stuck = error.cause as? StuckPlayerException ?: return null
            if (retryingDecoderFrame && stuck.stuckType == StuckPlayerException.STUCK_BUFFERING_NOT_LOADING) {
                ReplayMediaFailure.DECODER
            } else null
        }
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> {
            // Media3 reports the AC-3 syncframe bounds failure as generic I/O.
            // R8 can inline Ac3Util into Ac3Reader and rename both classes.
            val loader = error.cause as? Loader.UnexpectedLoaderException ?: return null
            val bounds = loader.cause as? ArrayIndexOutOfBoundsException ?: return null
            val ac3 = bounds.stackTrace.any {
                it.className == Ac3Reader::class.java.name || it.className == Ac3Util::class.java.name
            }
            if (ac3) ReplayMediaFailure.PARSER else null
        }
        else -> null
    }
}
