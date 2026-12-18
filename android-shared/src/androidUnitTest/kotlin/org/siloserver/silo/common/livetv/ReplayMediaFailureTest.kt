package org.siloserver.silo.common.livetv

import android.app.Application
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.ts.Ac3Reader
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplayMediaFailureTest {
    private fun classify(code: Int, cause: Throwable? = null) =
        replayMediaFailure(PlaybackException("test", cause, code))

    @Test fun malformedMediaAndPlaybackDecoderFailureAreSeparate() {
        assertEquals(ReplayMediaFailure.PARSER, classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertEquals(ReplayMediaFailure.DECODER, classify(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertNull(classify(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertNull(classify(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertNull(classify(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
    }

    @Test fun recognizesTheAc3LoaderFailureEvenWithAnInlinedParserAndRenamedMethod() {
        for (parser in listOf(Ac3Util::class.java, Ac3Reader::class.java)) {
            val bounds = ArrayIndexOutOfBoundsException().apply {
                stackTrace = arrayOf(StackTraceElement(parser.name, "a", "SourceFile", 1))
            }
            val wrapped = Loader.UnexpectedLoaderException(bounds)
            assertEquals(ReplayMediaFailure.PARSER, classify(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, wrapped))
            assertNull(classify(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, bounds))
            assertNull(classify(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, wrapped))
        }
    }

    @Test fun transportFailuresAndUnrelatedLoaderBugsCannotTriggerASkip() {
        assertNull(classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, SocketTimeoutException()))
        assertNull(classify(PlaybackException.ERROR_CODE_TIMEOUT))
        assertNull(classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertNull(classify(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException()))
        for (cause in listOf(SocketTimeoutException(), ArrayIndexOutOfBoundsException(), IllegalStateException())) {
            assertNull(classify(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, Loader.UnexpectedLoaderException(cause)))
        }
    }

    @Test fun stuckPlaybackAloneOrWhileLoadingCannotTriggerASkip() {
        for (type in listOf(
            StuckPlayerException.STUCK_BUFFERING_NOT_LOADING,
            StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
            StuckPlayerException.STUCK_PLAYING_NO_PROGRESS,
            StuckPlayerException.STUCK_PLAYING_NOT_ENDING,
            StuckPlayerException.STUCK_SUPPRESSED,
        )) {
            val error = PlaybackException(
                "stall", StuckPlayerException(type, 4_000), PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            )
            assertNull(replayMediaFailure(error))
            val expected = if (type == StuckPlayerException.STUCK_BUFFERING_NOT_LOADING) ReplayMediaFailure.DECODER else null
            assertEquals(expected, replayMediaFailure(error, retryingDecoderFrame = true))
        }
    }
}
