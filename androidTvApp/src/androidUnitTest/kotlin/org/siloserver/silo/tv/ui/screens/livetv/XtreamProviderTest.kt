package org.siloserver.silo.tv.ui.screens.livetv

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class XtreamProviderTest {
    private val requests = mutableListOf<HttpUrl>()
    private fun provider(vararg bodies: String): XtreamProvider {
        val responses = bodies.iterator()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .request(request).body(responses.next().toResponseBody()).build()
        }.build()
        return XtreamProvider("https://test.invalid:8443/panel/player_api.php", "u+ser", "p/a ss&?", http)
    }

    @Test fun browsesOneGroupAndEncodesCredentials() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["ts","m3u8"]}}""",
            """[{"category_id":"9","category_name":"Sports"}]""",
            """[{"stream_id":101,"name":"One"},{"stream_id":"102","name":"Two"},{"stream_id":101,"name":"Duplicate"}]""",
        )
        val group = provider.groups().single()
        assertEquals(LiveGroup("9", "Sports"), group)
        val channels = provider.channels(group)
        assertEquals(listOf(LiveChannel(101, "One"), LiveChannel(102, "Two")), channels)
        assertEquals(listOf(null, "get_live_categories", "get_live_streams"), requests.map { it.queryParameter("action") })
        assertEquals("9", requests.last().queryParameter("category_id"))
        requests.forEach {
            assertEquals("/panel/player_api.php", it.encodedPath)
            assertEquals("p/a ss&?", it.queryParameter("password"))
            assertEquals("u+ser", it.queryParameter("username"))
        }
        val url = provider.streamUrl(channels.last())
        assertEquals(8443, url.port)
        assertEquals(listOf("panel", "live", "u+ser", "p/a ss&?", "102.ts"), url.pathSegments)
    }

    @Test fun expiredAccountNeverRequestsLineup() = runBlocking {
        val provider = provider("""{"user_info":{"auth":1,"status":"Expired"}}""")
        assertEquals(ProviderProblem.LOGIN, assertFailsWith<ProviderFailure> { provider.groups() }.problem)
        assertEquals(1, requests.size)
    }

    @Test fun hlsOnlyAccountGetsAnExplicitFormatError() = runBlocking {
        val provider = provider("""{"user_info":{"auth":"1","allowed_output_formats":["m3u8"]}}""")
        assertEquals(ProviderProblem.FORMAT, assertFailsWith<ProviderFailure> { provider.groups() }.problem)
    }

    @Test fun malformedReplyDoesNotEscapeThroughException() = runBlocking {
        val error = assertFailsWith<ProviderFailure> { provider("p/a ss&? invalid").groups() }
        assertEquals(ProviderProblem.PROVIDER, error.problem)
        assertFalse(error.stackTraceToString().contains("p/a ss&?"))
        assertEquals(null, error.cause)
    }
}
