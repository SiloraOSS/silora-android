package org.siloserver.silo.common.livetv

import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class XtreamProviderTest {
    private val requests = mutableListOf<HttpUrl>()
    private val cacheControls = mutableListOf<CacheControl>()
    private fun provider(vararg bodies: String): XtreamProvider {
        val responses = bodies.iterator()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url
            cacheControls += request.cacheControl
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .request(request).body(responses.next().toResponseBody()).build()
        }.build()
        return XtreamProvider("https://test.invalid:8443/panel/player_api.php", "u+ser", "p/a ss&?", http)
    }

    @Test fun playlistValidationReusesTheAccountResponseWithoutReusingItForAnotherStream() = runBlocking {
        val expired = """{"user_info":{"auth":1,"status":"Expired","exp_date":1750000000,"max_connections":"2"}}"""
        val provider = provider(
            """{"user_info":{"auth":"1","status":"Active","exp_date":" 1800086400 ","max_connections":3,"active_cons":"1"}}""",
            "[]", expired, expired,
        )
        val seen = mutableListOf<XtreamSubscription>()
        val setup = provider.playlistSetup { seen += it }
        assertEquals(XtreamSubscription(SubscriptionStatus.ACTIVE, 1_800_086_400L, 3), setup.subscription)
        assertEquals(setup.subscription, seen.single())
        assertEquals(ProviderProblem.LOGIN, assertFailsWith<ProviderFailure> {
            provider.playlistSetup { seen += it }
        }.problem)
        assertEquals(XtreamSubscription(SubscriptionStatus.EXPIRED, 1_750_000_000L, 2), seen.last())
        assertEquals(3, provider.knownLimit)
        assertEquals(ProviderProblem.LOGIN, assertFailsWith<ProviderFailure> { provider.connections() }.problem)
        assertEquals(listOf(null, "get_live_categories", null, null), requests.map { it.queryParameter("action") })
        assertTrue(requests.all { it.encodedPath == "/panel/player_api.php" })
        assertTrue(listOf(0, 2, 3).all { cacheControls[it].noCache && cacheControls[it].noStore })
    }

    @Test fun subscriptionHandlesMissingFieldsAndNeverDisplaysRawProviderErrors() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":1}}""", "[]",
            """{"user_info":{"auth":1,"status":"private provider message","exp_date":"0","max_connections":0}}""",
            """{"user_info":{"auth":1,"status":"Disabled","exp_date":null,"max_connections":"unlimited"}}""",
            """{"user_info":{"auth":1,"status":"Banned","exp_date":"1800086400000","max_connections":-1}}""",
            """{"user_info":{"auth":0,"status":"Active","max_connections":3}}""",
            "private provider message",
        )
        assertEquals(XtreamSubscription(SubscriptionStatus.UNKNOWN, null, null), provider.playlistSetup().subscription)
        val seen = mutableListOf<XtreamSubscription>()
        for (status in listOf(SubscriptionStatus.UNKNOWN, SubscriptionStatus.DISABLED, SubscriptionStatus.BANNED,
            SubscriptionStatus.REJECTED, null)) {
            val failure = assertFailsWith<ProviderFailure> { provider.playlistSetup { seen += it } }
            assertEquals(if (status == null) ProviderProblem.PROVIDER else ProviderProblem.LOGIN, failure.problem)
            assertFalse(failure.stackTraceToString().contains("private provider message"))
            assertEquals(if (status == null) emptyList() else listOf(XtreamSubscription(status, null, null)), seen)
            seen.clear()
        }
    }

    @Test fun missingCountsCannotOverrideAnEarlierSingleConnectionLimit() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":1,"max_connections":"1","active_cons":"1"}}""",
            """{"user_info":{"auth":1}}""",
            """{"user_info":{"auth":1,"max_connections":"3","active_cons":"2"}}""",
        )
        assertEquals(XtreamConnections(1, 1), provider.connections(3))
        assertEquals(XtreamConnections(1, null), provider.connections(3))
        assertEquals(XtreamConnections(3, 2), provider.connections(3))
    }

    @Test fun connectionChecksRefreshOnlyTheAccountAndKeepZeroActiveDistinctFromUnknown() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":1,"status":"Active","max_connections":"3","active_cons":0}}""",
            """{"user_info":{"auth":"1","max_connections":2,"active_cons":"2"}}""",
            """{"user_info":{"auth":1,"max_connections":"0","active_cons":" 1 "}}""",
            """{"user_info":{"auth":1,"max_connections":1}}""",
            """{"user_info":{"auth":1,"max_connections":"unlimited","active_cons":-1}}""",
            """{"user_info":{"auth":1,"max_connections":-1,"active_cons":"99999999999"}}""",
        )
        assertEquals(XtreamConnections(3, 0), provider.connections())
        assertEquals(XtreamConnections(2, 2), provider.connections())
        assertEquals(XtreamConnections(null, 1), provider.connections())
        assertEquals(XtreamConnections(1, null), provider.connections())
        repeat(2) { assertEquals(XtreamConnections(null, null), provider.connections()) }
        assertEquals(6, requests.size)
        assertTrue(requests.all { it.encodedPath == "/panel/player_api.php" && it.queryParameter("action") == null })
        assertTrue(cacheControls.all { it.noCache && it.noStore })
    }

    @Test fun connectionChecksRejectUnusableAccountsAndSanitizeFailures() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":0,"max_connections":3}}""",
            """{"user_info":{"auth":1,"status":"Expired","max_connections":3}}""",
            """{"user_info":{"auth":1,"allowed_output_formats":["m3u8"]}}""",
            "p/a ss&? invalid",
        )
        for (problem in listOf(ProviderProblem.LOGIN, ProviderProblem.LOGIN, ProviderProblem.FORMAT, ProviderProblem.PROVIDER)) {
            val failure = assertFailsWith<ProviderFailure> { provider.connections() }
            assertEquals(problem, failure.problem)
            assertFalse(failure.stackTraceToString().contains("p/a ss&?"))
            assertEquals(null, failure.cause)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun multiviewWaitsTwentySecondsForCountsAndCancelsTheTimedOutCall() = runTest {
        val started = ArrayBlockingQueue<Pair<Call, Int>>(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).addInterceptor { chain ->
            started.add(chain.call() to chain.readTimeoutMillis())
            release.await(5, TimeUnit.SECONDS)
            throw IOException("cancelled")
        }.build()
        val provider = XtreamProvider("https://test.invalid", "user", "pass", http)
        val check = async { assertFailsWith<ProviderFailure> { provider.multiviewConnections(null) } }
        try {
            runCurrent()
            val (call, readTimeout) = checkNotNull(started.poll(3, TimeUnit.SECONDS))
            assertEquals(20_000, readTimeout)
            assertEquals(5_000, http.readTimeoutMillis)
            testScheduler.advanceTimeBy(19_999L)
            assertTrue(check.isActive)
            assertFalse(call.isCanceled())
            testScheduler.advanceTimeBy(1L)
            runCurrent()
            assertTrue(check.isCompleted)
            assertEquals(ProviderProblem.PROVIDER, check.await().problem)
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
    }

    @Test fun leavingMultiviewCancelsAnInFlightAccountCheck() = runBlocking {
        val started = CompletableDeferred<Call>()
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            started.complete(chain.call())
            release.await(5, TimeUnit.SECONDS)
            throw IOException("cancelled")
        }.build()
        val check = async { XtreamProvider("https://test.invalid", "user", "pass", http).multiviewConnections(null) }
        try {
            val call = withTimeout(3_000L) { started.await() }
            check.cancelAndJoin()
            assertTrue(call.isCanceled())
        } finally {
            release.countDown()
        }
    }

    @Test fun programTagsCanVaryWithinASportsGroupAndUnlabeledShowsStayNeutral() = runBlocking {
        val provider = provider("""{"epg_listings":[
            {"start_timestamp":100,"stop_timestamp":200,"genres":["Series","Documentary"]},
            {"start_timestamp":200,"stop_timestamp":300,"category":"Live | Soccer"},
            {"start_timestamp":300,"stop_timestamp":400,"genre":"TmV3cw=="},
            {"start_timestamp":400,"stop_timestamp":500,"category_id":"Sports","title":"Football"},
            {"start_timestamp":500,"stop_timestamp":600,"genre":{"invalid":true}}
        ]}""")
        val listings = provider.schedule(LiveChannel(1, "ESPN", groupId = "Sports"))
        assertEquals(listOf(GuideGenre.Documentary, GuideGenre.Sports, GuideGenre.News, null, null),
            listings.map { it.genre })
        assertEquals(1, requests.size)
    }

    @Test fun browsesOneGroupAndEncodesCredentials() = runBlocking {
        val provider = provider(
            """{"user_info":{"auth":1,"status":"Active","allowed_output_formats":["ts","m3u8"]}}""",
            """[{"category_id":"9","category_name":"Sports"}]""",
            """[{"stream_id":101,"name":"One"},{"stream_id":"102","name":"Two"},{"stream_id":101,"name":"Duplicate"}]""",
        )
        val group = provider.playlistSetup().groups.single()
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
        val hls = provider.streamUrl(channels.last(), hls = true)
        assertEquals(listOf("panel", "live", "u+ser", "p/a ss&?", "102.m3u8"), hls.pathSegments)
        assertEquals(listOf("panel", "live", "u+ser", "p/a ss&?", "102.ts"), url.pathSegments)
    }

    @Test fun readsFullScheduleBySavedStreamIdAndUsesAbsoluteTimes() = runBlocking {
        val provider = provider("""{"epg_listings":[
            {"start_timestamp":200,"stop_timestamp":250,"title":"News at ten"},
            {"start_timestamp":"100","stop_timestamp":"215","title":"TW92aWU=","description":"RGV0YWlscw=="},
            {"start_timestamp":200,"stop_timestamp":250,"title":"duplicate"},
            {"start_timestamp":250,"stop_timestamp":200,"title":"invalid"}
        ]}""")
        assertEquals(listOf(GuideProgram(100, 200, "Movie", "Details"), GuideProgram(200, 250, "News at ten", "")),
            provider.schedule(LiveChannel(42, "Saved favorite")))
        assertEquals("get_simple_data_table", requests.single().queryParameter("action"))
        assertEquals("42", requests.single().queryParameter("stream_id"))
    }

    @Test fun readsChannelIconsFromTheLineupWithoutDependingOnGuideIds() = runBlocking {
        val rows = provider("""[
            {"stream_id":1,"name":"Local","stream_icon":"logos/local.png"},
            {"stream_id":2,"name":"Signed","stream_icon":"https://images.example/two.png?token=temporary"},
            {"stream_id":3,"name":"Missing"},
            {"stream_id":4,"name":"Invalid","stream_icon":"file:///bad.png"}
        ]""").channels(LiveGroup("7", "Local"))
        assertEquals(listOf(
            ChannelLogo("https://test.invalid:8443/panel/logos/local.png"),
            ChannelLogo("https://images.example/two.png?token=temporary", reusable = false),
            null, null,
        ), rows.map { it.logo })
    }

    @Test fun expiredAccountNeverRequestsLineup() = runBlocking {
        val provider = provider("""{"user_info":{"auth":1,"status":"Expired"}}""")
        assertEquals(ProviderProblem.LOGIN, assertFailsWith<ProviderFailure> { provider.playlistSetup() }.problem)
        assertEquals(1, requests.size)
    }

    @Test fun hlsOnlyAccountGetsAnExplicitFormatError() = runBlocking {
        val provider = provider("""{"user_info":{"auth":"1","allowed_output_formats":["m3u8"]}}""")
        assertEquals(ProviderProblem.FORMAT, assertFailsWith<ProviderFailure> { provider.playlistSetup() }.problem)
    }

    @Test fun malformedReplyDoesNotEscapeThroughException() = runBlocking {
        val error = assertFailsWith<ProviderFailure> { provider("p/a ss&? invalid").playlistSetup() }
        assertEquals(ProviderProblem.PROVIDER, error.problem)
        assertFalse(error.stackTraceToString().contains("p/a ss&?"))
        assertEquals(null, error.cause)
    }

    @Test fun archiveUsesPanelTimeAndRespectsChannelAndProgramLimits() = runBlocking {
        val provider = provider(
            """[
                {"stream_id":"42","name":"East","tv_archive":1,"tv_archive_duration":"3"},
                {"stream_id":"43","name":"West","tv_archive":"0","tv_archive_duration":3}
            ]""",
            """{"epg_listings":[
                {"start_timestamp":1797138000,"stop_timestamp":1797141600,"start":"2026-12-13 05:00:00","has_archive":"1"},
                {"start_timestamp":1797141600,"stop_timestamp":1797145200,"start":"2026-12-13 06:00:00","has_archive":0}
            ]}""",
        )
        val (east, west) = provider.channels(LiveGroup("1", "Local"))
        assertEquals(3, east.archiveDays)
        assertEquals(0, west.archiveDays)
        val (past, current) = provider.schedule(east)
        val now = current.start + 600
        assertEquals(true, past.canReplay(east.archiveDays, now))
        assertFalse(past.canReplay(west.archiveDays, now))
        assertFalse(past.canReplay(3, past.start + 3 * 86400 + 1))
        assertFalse(current.canReplay(3, current.start - 1))
        assertEquals(true, current.canReplay(3, now))
        assertFalse(current.canReplay(3, current.end))
        assertFalse(past.copy(archiveStart = null).canReplay(3, now))
        val url = provider.replayUrl(east, past)
        assertEquals(listOf("panel", "timeshift", "u+ser", "p/a ss&?", "60", "2026-12-13:05-00", "42.ts"), url.pathSegments)
    }

    @Test fun replayPreservesThePanelMinuteForPastAndInProgressPrograms() = runBlocking {
        val provider = provider("""{"epg_listings":[
            {"start_timestamp":1797134400,"stop_timestamp":1797136200,"start":"2026-12-12 20:00:00","has_archive":1},
            {"start_timestamp":1797136200,"stop_timestamp":1797141600,"start":"2026-12-12 20:30:00","has_archive":1},
            {"start_timestamp":1797141600,"stop_timestamp":1797143700,"start":"2026-12-12 22:00:00","has_archive":1},
            {"start_timestamp":1797143700,"stop_timestamp":1797145500,"start":"2026-12-12 22:35","has_archive":0}
        ]}""")
        val channel = LiveChannel(42, "NBC East", archiveDays = 3)
        val programs = provider.schedule(channel)
        val now = programs.last().start + 60
        val requests = programs.filter { it.canReplay(channel.archiveDays, now) }.map {
            provider.replayUrl(channel, it).pathSegments.takeLast(3)
        }
        assertEquals(listOf(
            listOf("30", "2026-12-12:20-00", "42.ts"),
            listOf("90", "2026-12-12:20-30", "42.ts"),
            listOf("35", "2026-12-12:22-00", "42.ts"),
            listOf("30", "2026-12-12:22-35", "42.ts"),
        ), requests)
    }
}
