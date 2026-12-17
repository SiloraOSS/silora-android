package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.siloserver.silo.common.livetv.ChannelTransport

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ChannelTraceTest {
    private val spec = DataSpec(Uri.parse("https://live.invalid/channel.ts"))

    private fun transport(code: Int, live: Boolean = true, trace: ChannelTrace? = null): ChannelTransport {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("private").body("private".toResponseBody()).build()
        }.build()
        return ChannelTransport(http, "https://example.invalid/private".toHttpUrl(), trace, live)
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
}
