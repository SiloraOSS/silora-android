package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveRecoveryTest {
    @Test fun prolongedOutageAndRepeatedShortClipsExhaustFiveRetries() = runTest {
        val recovery = LiveRecovery(this)
        var opens = 0
        for ((index, wait) in listOf(500L, 1000L, 2000L, 4000L, 8000L).withIndex()) {
            assertEquals(wait, recovery.schedule(0) { opens++ })
            delay(wait - 1)
            assertEquals(index, opens)
            delay(2)
            assertEquals(index + 1, opens)
            recovery.playingChanged(true, 1_000)
            recovery.playingChanged(false, 2_000)
        }
        assertNull(recovery.schedule(3_000) { opens++ })
        delay(20_000)
        assertEquals(5, opens)
    }

    @Test fun stablePlaybackRestoresBudgetAndLeavingCancelsPendingRetry() = runTest {
        val recovery = LiveRecovery(this)
        var reopens = 0
        assertEquals(500L, recovery.schedule(0) { reopens++ })
        delay(501)
        recovery.playingChanged(true, 600)
        assertEquals(500L, recovery.schedule(30_600) { reopens++ })
        recovery.cancel()
        delay(2_000)
        assertEquals(1, reopens)
    }

    private val spec = DataSpec(Uri.parse("https://live.invalid/channel.ts"))
    private fun transport(
        code: Int,
        live: Boolean = true,
        body: ResponseBody = "private".toResponseBody(),
        trace: ChannelTrace? = null,
    ): ChannelTransport {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .apply { if (body.contentLength() >= 0) header("Content-Length", body.contentLength().toString()) }
                .code(code).message("private").body(body).build()
        }.build()
        return ChannelTransport(http, "https://example.invalid/private".toHttpUrl(), trace, null, live)
    }

    @Test fun preloadWaitsForEndOfInputAndCloseAndIgnoresProbes() {
        val bytes = ByteArray(32)
        for (request in listOf(spec, spec.subrange(2), spec.subrange(0, 3))) {
            val connection = transport(200, live = false)
            val source = connection.createDataSource()
            source.open(request)
            assertTrue(source.read(bytes, 0, bytes.size) > 0)
            assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, bytes.size))
            assertFalse(connection.fullyRead)
            source.close()
            assertEquals(request === spec, connection.fullyRead)
        }
        val partial = transport(200, live = false)
        val source = partial.createDataSource()
        source.open(spec)
        source.read(bytes, 0, 2)
        source.close()
        assertFalse(partial.fullyRead)
    }

    @Test fun preloadBudgetCoversMultipleRequestsAndStopsApplyingAtHandoff() {
        val limit = ReplayPreloadLimit(10)
        fun read() {
            val source = limit.wrap(transport(200, live = false).createDataSource())
            source.open(spec)
            try {
                assertEquals(7, source.read(ByteArray(32), 0, 32))
            } finally {
                source.close()
            }
        }
        read()
        assertFailsWith<IOException> { read() }
        limit.adopt()
        read()
    }

    @Test fun statsSurviveSuccessfulReconnectWithoutWritingLogsOrRetainingProviderData() {
        ShadowLog.setLoggable("SiloraLive", android.util.Log.INFO)
        assertNull(ChannelTrace.create(live = true, debugLogging = false, nerdStatistics = false))
        val trace = checkNotNull(ChannelTrace.create(live = true, debugLogging = false, nerdStatistics = true))
        val first = transport(503, trace = trace).createDataSource()
        assertFailsWith<IOException> { first.open(spec) }
        first.close()
        trace.retry()
        val second = transport(200, trace = trace).createDataSource()
        second.open(spec)
        second.read(ByteArray(32), 0, 32)
        second.close()
        assertEquals("HTTP 503", trace.lastFailure)
        assertEquals(1, trace.retries)
        assertEquals(7L, trace.bytesRead)
        trace.finish()
        assertTrue(ShadowLog.getLogsForTag("SiloraLive").isEmpty())
        val next = checkNotNull(ChannelTrace.create(live = true, debugLogging = false, nerdStatistics = true))
        assertNull(next.lastFailure)
        assertEquals(0, next.retries)
    }

    @Test fun loggingAloneRecordsSafeFailureReasonsForLiveAndReplay() {
        for (live in listOf(true, false)) {
            val trace = checkNotNull(ChannelTrace.create(live, debugLogging = true, nerdStatistics = false))
            val source = transport(403, live, trace = trace).createDataSource()
            assertFailsWith<IOException> { source.open(spec) }
            source.close()
            trace.transportFailure(IOException(SocketTimeoutException("private")))
            trace.finish()
            val messages = ShadowLog.getLogsForTag(if (live) "SiloraLive" else "SiloraReplay").map { it.msg }
            assertTrue(messages.any { "HTTP 403" in it })
            assertTrue(messages.any { "Timeout" in it })
            assertTrue(messages.none { "private" in it || "example.invalid" in it })
        }
    }

    @Test fun classifiesHttpFailuresWithoutPassingProviderDataToMedia3() {
        for (code in listOf(401, 403, 404, 410, 408, 429, 500, 502, 503, 504)) {
            val transport = transport(code)
            val source = transport.createDataSource()
            val error = assertFailsWith<IOException> { source.open(spec) }
            assertFalse(error.stackTraceToString().contains("private"))
            assertNull(error.cause)
            assertEquals(code in listOf(408, 429, 500, 502, 503, 504), transport.retryableFailure, "HTTP $code")
            source.close()
        }
        assertTrue(SocketTimeoutException().canRetryLive())
        assertFalse(IOException(SSLHandshakeException("private")).canRetryLive())
    }

    @Test fun liveEndOfInputIsRecoverableAndArchiveEndIsIndependent() {
        for (live in listOf(true, false)) {
            val transport = transport(200, live)
            val source = transport.createDataSource()
            assertEquals(if (live) C.LENGTH_UNSET.toLong() else 7L, source.open(spec))
            val bytes = ByteArray(32)
            assertEquals(7, source.read(bytes, 0, bytes.size))
            assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, bytes.size))
            assertEquals(if (live) true else null, transport.retryableFailure)
            source.close()
        }
    }

    @Test fun droppedReadLetsLiveDrainButStillSignalsAnArchiveError() {
        for (live in listOf(true, false)) {
            val interrupted = object : ForwardingSource(Buffer().writeUtf8("video")) {
                override fun read(sink: Buffer, byteCount: Long): Long {
                    val count = super.read(sink, byteCount)
                    if (count < 0) throw SocketTimeoutException("private")
                    return count
                }
            }
            val transport = transport(200, live, interrupted.buffer().asResponseBody())
            val source = transport.createDataSource()
            source.open(spec)
            val bytes = ByteArray(32)
            assertEquals(5, source.read(bytes, 0, bytes.size))
            if (live) {
                assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, bytes.size))
                assertEquals(true, transport.retryableFailure)
            } else {
                val error = assertFailsWith<IOException> { source.read(bytes, 0, bytes.size) }
                assertFalse(error.stackTraceToString().contains("private"))
                assertNull(transport.retryableFailure)
            }
            source.close()
        }
    }
}
