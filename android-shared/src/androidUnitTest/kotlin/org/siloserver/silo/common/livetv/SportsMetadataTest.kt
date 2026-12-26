package org.siloserver.silo.common.livetv

import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy

class SportsMetadataTest {
    private val day = LocalDate.of(2026, 12, 20)
    private val utc = day.toEpochDay() * 86_400
    private val origin = "https://sports.invalid".toHttpUrl()
    private val game = """{"id":"3","league":"NHL","start":$utc,"title":"A vs B","home":{"name":"A"},"away":{"name":"B"},"status":"live","homeScore":0,"awayScore":1}"""
    private val card = """{"id":"4","league":"UFC","start":$utc,"title":"Fight Night 201","segments":[{"name":"Main card"}],"bouts":[{"first":{"name":"Sam"},"second":{"name":"Lou"}}]}"""

    private fun page(vararg items: String) = """{"updatedAt":$utc,"events":[${items.joinToString()}]}"""

    private fun v3() = MockResponse().setHeader("X-Silora-Sports", "3")

    @Test fun racingRowsCannotInjectTeamFieldsOrUseAnUnconfirmedStartForLive() {
        val race = """{"id":"r","league":"F1","start":0,"title":"Japan GP","race":{"season":"2026","date":"$day"}}"""
        val data = decodeSportsPage(page(
            race, game, race.replace("F1", "NFL"), race.replace(day.toString(), "2026-12-21"),
            race.dropLast(1) + ""","status":"live"}""", race.dropLast(1) + ""","homeScore":1}""",
            race.replace("F1", "unknown"), game.replace("NHL", "F1"),
        ), day)
        assertTrue(data.partial)
        assertEquals(listOf("r", "3"), data.events.map { it.id })
        assertTrue(data.events.first().dateOnlyRace)
    }

    @Test fun unversionedGatewayKeepsAewWithBoundedV2Fallback() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val from = utc + 8 * 3600
            val show = """{"id":"6","league":"AEW","start":$utc,"title":"AEW Collision"}"""
            for (test in listOf(false, true)) {
                val calendar = SportsCalendar(server.url("/"), if (test) "org.silora.app.iptvtest" else "org.silora.app")
                server.enqueue(MockResponse().setBody(page()))
                repeat(2) { server.enqueue(MockResponse().setBody(page(show))) }
                server.enqueue(v3().setBody(page(show)))
                for (seconds in listOf(0, 120, 901)) {
                    assertEquals("AEW", calendar.read(from, from + 60, utc + seconds, force = true).events.single().league)
                }
                val suffix = if (test) "-iptvtest" else ""
                for (version in listOf(3, 2, 2, 3)) {
                    assertEquals("$version$suffix", server.takeRequest().getHeader("X-Silora-Sports"))
                }
            }
        }
    }

    @Test fun explicitRoutingAndPackageAreBothRequiredForLoopback() {
        val test = "org.silora.app.iptvtest"
        val prod = "org.silora.app"
        val local = "http://127.0.0.1:18765"
        assertNull(sportsOrigin(local, prod))
        assertEquals(local.toHttpUrl(), sportsOrigin(local, test))
        for (bad in listOf("", "http://sports.invalid", "$local/api", "https://user@sports.invalid",
            "https://sports.invalid/?query", "https://sports.invalid/#fragment")) {
            assertNull(sportsOrigin(bad, test))
        }
        assertEquals(origin, sportsOrigin("https://sports.invalid", prod))
    }

    @Test fun httpsOriginPreservesTheSportsGatewayPort() {
        val base = "https://sports.invalid:8443"
        for (applicationId in listOf("org.silora.app", "org.silora.app.iptvtest")) {
            val url = checkNotNull(sportsOrigin(base, applicationId)).newBuilder()
                .addPathSegments("v1/events").addQueryParameter("date", day.toString()).build()
            assertEquals("$base/v1/events?date=$day", url.toString())
            assertNull(sportsOrigin("", applicationId))
        }
    }

    @Test fun namedAewShowsNeedNoParticipantsAndCannotInjectScoresOrMatchResults() {
        val show = """{"id":"6","league":"AEW","start":$utc,"title":"AEW Collision #176 Holiday Bash","status":"scheduled"}"""
        val parsed = decodeSportsPage(page(show), day)
        assertFalse(parsed.partial)
        val event = parsed.events.single()
        assertEquals("AEW Collision #176 Holiday Bash", event.safeTitle())
        assertNull(event.asGame())
        val malformed = decodeSportsPage(page(show, game.replace("NHL", "AEW"), card.replace("UFC", "AEW"),
            show.replace("AEW Collision #176 Holiday Bash", "AEW"), show.dropLast(1) + ""","result":"Winner"}"""), day)
        assertTrue(malformed.partial)
        assertEquals(parsed.events, malformed.events)
    }

    @Test fun missingTeamsAllowedOnlyForCardsAndUnknownRowsDoNotPoisonTheDay() {
        val data = decodeSportsPage(page(
            game, card, "{}", card.replace("UFC", "NHL"), game.replace("NHL", "unknown"),
            game.replace(utc.toString(), (utc - 1).toString()),
        ), day)
        assertTrue(data.partial)
        assertEquals(listOf("3", "4"), data.events.map { it.id })
        assertEquals(SportsStatus.LIVE, data.events.first().status)
        assertEquals(0, data.events.first().homeScore)
        assertNull(data.events.last().bouts.single().start)
        assertNull(data.events.last().segments.single().start)
        assertFalse(data.events.last().local)
    }

    @Test fun acceptsBothLegacyScoresAndOptionalLiveClockSnapshots() {
        val nfl = game.replace("NHL", "NFL").replace("\"3\"", "\"5\"")
            .dropLast(1) + ""","period":"Q2","clock":"09:25"}"""
        val data = decodeSportsPage(page(game, nfl), day)
        assertFalse(data.partial)
        assertNull(data.events.first().period)
        assertNull(data.events.first().clock)
        assertEquals("Q2", data.events.last().period)
        assertEquals("09:25", data.events.last().clock)
    }

    @Test fun onlyExactIptvTestPackageRequestsAndAcceptsSimulations() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            for (pkg in listOf("org.silora.app", "org.silora.app.iptvtest", "other.iptvtest", "org.silora.app.iptvtest.debug")) {
                val test = pkg == "org.silora.app.iptvtest"
                val calendar = SportsCalendar(server.url("/"), pkg)
                val from = utc + 8 * 3600
                server.enqueue(v3().setBody(page(game)))
                val normal = calendar.read(from, from + 100, utc)
                assertEquals("3", normal.events.single().id)
                server.enqueue(v3().setHeader("X-Silora-Diagnostics", "1")
                    .setBody(page(game.replace("\"3\"", "\"diagnostic-NHL\""))))
                val next = calendar.read(from, from + 100, utc + 1, force = true)
                assertEquals(if (test) "diagnostic-NHL" else "3", next.events.single().id)
                assertEquals(!test, next.stale)
                repeat(2) {
                    val request = server.takeRequest()
                    assertEquals("/v1/events?date=$day", request.path)
                    assertEquals(if (test) "3-iptvtest" else "3", request.getHeader("X-Silora-Sports"))
                    assertNull(request.getHeader("X-Silora-Diagnostics"))
                    assertFalse(request.headers.toString().contains(pkg))
                }
            }
        }
    }

    @Test fun metadataRequestsOnlyCarryDateAndIgnoreRedirectsAndMalformedData() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(v3().setBody(page(game)))
            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/feed"))
            server.enqueue(v3().setBody("not JSON"))
            server.enqueue(v3().setBody(page("{}", "null")))
            server.enqueue(v3().setBody("x".repeat(4 * 1024 * 1024 + 1)))
            server.enqueue(v3().setBody(page()))
            server.start()
            val calendar = SportsCalendar(server.url("/"))
            val from = utc + 8 * 3600
            val good = calendar.read(from, from + 100, utc)
            assertEquals("3", good.events.single().id)
            assertFalse(good.partial || good.stale)
            repeat(4) {
                val old = calendar.read(from, from + 100, utc, force = true)
                assertEquals(good.events, old.events)
                assertTrue(old.stale)
            }
            val empty = calendar.read(from, from + 100, utc, force = true)
            assertTrue(empty.events.isEmpty())
            assertFalse(empty.partial || empty.stale)
            assertEquals(6, server.requestCount)
            repeat(6) {
                val request = server.takeRequest()
                assertEquals("GET", request.method)
                assertEquals("/v1/events?date=2026-12-20", request.path)
                assertEquals("3", request.getHeader("X-Silora-Sports"))
                assertEquals(0L, request.bodySize)
                for (header in listOf("Authorization", "Cookie", "X-API-KEY", "X-Silo-Client")) {
                    assertNull(request.getHeader(header))
                }
            }
        }
    }

    @Test fun refreshUsesAFreshConnectionWhenTheServiceClosedItsIdleSocket() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val calendar = SportsCalendar(server.url("/"))
            val from = utc + 8 * 3600
            repeat(4) { poll ->
                // Like an idle timeout, a successful reply can be followed by
                // a socket close without a Connection: close header.
                val body = page(game.replace("\"homeScore\":0", "\"homeScore\":$poll"))
                server.enqueue(v3().setBody(body).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
                val result = calendar.read(from, from + 100, utc + poll * SPORTS_REFRESH_SECONDS)
                assertFalse(result.stale, "Stale data on poll $poll")
                assertEquals(poll, result.events.single().homeScore)
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun scopeCancellationClosesInFlightRequests() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(v3().setBody(page(game)).setBodyDelay(3, TimeUnit.SECONDS))
            server.start()
            val calendar = SportsCalendar(server.url("/"))
            val request = async { calendar.read(utc + 40_000L, utc + 50_000L, utc) }
            // Blocking the runBlocking event loop here starves the async day requests.
            assertTrue(withContext(Dispatchers.IO) { server.takeRequest(3, TimeUnit.SECONDS) } != null)
            request.cancelAndJoin()
            assertTrue(request.isCancelled)
        }
    }

    @Test fun fallBackDayUsesAdjacentDatesAndRefreshesRespectFreshnessAndRetry() = runBlocking {
        val zone = ZoneId.of("America/Los_Angeles")
        val fall = LocalDate.of(2026, 11, 1)
        val start = fall.atStartOfDay(zone).toEpochSecond()
        val end = fall.plusDays(1).atStartOfDay(zone).toEpochSecond()
        assertEquals(25 * 3600L, end - start)
        val requests = mutableListOf<LocalDate>()
        var online = true
        val calendar = SportsCalendar(origin) { _, date ->
            requests += date
            if (online) SportsMetadata(updatedAt = utc) else null
        }
        val first = calendar.read(start, end, start)
        assertEquals(setOf(fall.minusDays(1), fall, fall.plusDays(1)), requests.toSet())
        assertFalse(first.partial || first.stale)
        val count = requests.size
        online = false
        assertEquals(first, calendar.read(start, end, start + 119))
        assertEquals(start, calendar.checkedAt)
        assertEquals(count, requests.size)
        assertTrue(calendar.read(start, end, start + 120).stale)
        assertEquals(start + 120, calendar.checkedAt)
        assertEquals(2 * count, requests.size)
        assertTrue(calendar.read(start, end, start + 130).stale)
        assertEquals(start + 120, calendar.checkedAt)
        assertEquals(2 * count, requests.size)
        val expired = calendar.read(start, end, start + 13 * 3600)
        assertNull(expired.updatedAt)
        assertTrue(expired.partial)
        online = true
        assertEquals(first, calendar.read(start, end, start + 13 * 3600 + 1, force = true))
    }

    @Test fun quickReturnsKeepTheScoreDeadlineAndFinalDatesDoNotDrivePolling() = runBlocking {
        val requests = mutableListOf<LocalDate>()
        val calendar = SportsCalendar(origin) { _, date ->
            requests += date
            val status = if (date == day) SportsStatus.LIVE else SportsStatus.FINAL
            SportsMetadata(listOf(SportsEvent(date.toString(), "NFL", utc, "A vs B", status = status)), utc)
        }
        suspend fun read(seconds: Long, force: Boolean = false) =
            calendar.read(utc, utc + 86_400, utc + seconds, force)
        read(0)
        assertEquals(2, requests.size)
        read(119)
        assertEquals(utc, calendar.checkedAt)
        assertEquals(2, requests.size)
        read(120)
        assertEquals(utc + 120, calendar.checkedAt)
        assertEquals(3, requests.size)
        assertEquals(day, requests.last())
        read(121, force = true)
        assertEquals(utc + 121, calendar.checkedAt)
        assertEquals(5, requests.size)
    }

    @Test fun movedCardUsesFreshPageAndCannotSilentlyChangeDuringSelection() = runBlocking {
        val original = SportsEvent("123", "UFC", utc + 23 * 3600, "UFC 324",
            bouts = listOf(SportsBout(SportsParticipant("First"), SportsParticipant("Second"))))
        val replacement = original.copy(bouts = listOf(original.bouts.single().copy(second = SportsParticipant("New"))))
        val moved = replacement.copy(start = utc + 25 * 3600)
        var updated = false
        val calendar = SportsCalendar(origin) { _, date ->
            when {
                !updated && date == day -> SportsMetadata(listOf(original), utc)
                !updated -> SportsMetadata(updatedAt = utc)
                date == day -> null
                else -> SportsMetadata(listOf(moved), utc + 120)
            }
        }
        val from = utc + 8 * 3600
        assertEquals(original, calendar.read(from, from + 86_400, utc).events.single())
        updated = true
        val result = calendar.read(from, from + 86_400, utc + 120)
        assertTrue(result.stale)
        assertEquals(moved, result.events.single())
        assertFalse(original.sameBroadcastAs(replacement))
        assertFalse(replacement.sameBroadcastAs(moved))
        assertFalse(original.sameBroadcastAs(original.copy(status = SportsStatus.CANCELED)))
        assertTrue(original.sameBroadcastAs(original.copy(status = SportsStatus.LIVE)))
    }

    @Test fun noServiceStillSupportsLocalDiscovery() = runBlocking {
        val calendar = SportsCalendar(null) { _, _ -> error("unexpected request") }
        assertEquals(SportsMetadata(), calendar.read(utc, utc + 86_400, utc))
    }
}
