package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.GuideTitleSnapshot
import org.siloserver.silo.common.livetv.XmlGuideIndex

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ExternalGuideRequestTest {
    private val builtIn = EpgSource.PROVIDER
    private val address = "https://guide.example/region.xml?key=private%2Btoken"
    private val feed = checkNotNull(EpgSource.external(" Local ", " $address "))

    private val now = Instant.parse("2025-01-01T00:00:00Z").epochSecond
    private val xml = """<tv><programme channel="east" start="20250101000000" stop="20250101010000">
        <title>Local News</title><desc>Headlines</desc></programme></tv>""".toByteArray()
    private val requests = mutableListOf<Request>()

    private fun provider(bytes: ByteArray, code: Int = 200): XtreamProvider {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().protocol(Protocol.HTTP_1_1).code(code).message("response")
                .request(chain.request()).body(bytes.toResponseBody()).build()
        }.build()
        return XtreamProvider("https://provider.example", "viewer", "password", client)
    }

    private fun index() = XmlGuideIndex(
        ApplicationProvider.getApplicationContext<Context>().cacheDir, mapOf(7L to "east"),
    )

    @Test fun plainAndUnlabelledGzipUseOnlyTheExternalFeedAndCannotAuthorizeReplay() = runBlocking {
        val compressed = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(xml) } }.toByteArray()
        for (bytes in listOf(xml, compressed)) {
            index().use { guide ->
                val saved = provider(bytes).loadExternalGuide(feed, guide, now)
                val program = guide.programs(7L).single()
                assertEquals("Local News", program.title)
                assertFalse(program.canReplay(7, now + 600))
                val snapshot = checkNotNull(GuideTitleSnapshot.decode(saved, now))
                assertEquals(program.title, snapshot.programs(7L, null, now).single().title)
            }
        }
        assertEquals(2, requests.size)
        for (request in requests) {
            assertEquals(address, request.url.toString())
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertTrue(request.cacheControl.noCache && request.cacheControl.noStore)
        }
    }

    @Test fun disabledAndBuiltInFeedsAreNeverRequestedAndErrorsStayLocalToTheFeed() = runBlocking {
        val rejected = provider("private error".toByteArray(), 403)
        for (source in listOf(builtIn, feed.copy(enabled = false))) {
            index().use { guide ->
                assertFailsWith<ProviderFailure> { rejected.loadExternalGuide(source, guide, now) }
            }
        }
        assertTrue(requests.isEmpty())
        for (client in listOf(rejected, provider("<tv>private".toByteArray()), provider(byteArrayOf(31, -117)))) {
            index().use { guide ->
                val failure = assertFailsWith<ProviderFailure> { client.loadExternalGuide(feed, guide, now) }
                assertEquals(ProviderProblem.PROVIDER, failure.problem)
                assertFalse(failure.stackTraceToString().contains("private"))
            }
        }
    }
}
