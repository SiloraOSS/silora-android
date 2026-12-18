package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.common.player.audio.NightModeParameters
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import kotlin.test.assertEquals
import java.io.IOException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import okhttp3.HttpUrl
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HouseTunerTest {
    private val serverA = certificate(CERT_A)
    private val serverB = certificate(CERT_B)
    private val login = HouseTunerLogin("https://192.168.1.20:8787", serverA.encoded.toByteString())

    @Test fun checkCodeAndAddressesMatchHouseTuner() {
        // The first 8 hex digits of the certificate's SHA-256, as House Tuner's admin page shows them.
        assertEquals("F2A5-7453", login.checkCode)
        assertEquals("https://192.168.1.20:8787", normaliseHouseTunerAddress(" 192.168.1.20 "))
        assertEquals("https://192.168.1.20:9000", normaliseHouseTunerAddress("192.168.1.20:9000"))
        assertEquals("https://tuner.home.arpa:8787", normaliseHouseTunerAddress("http://tuner.home.arpa/admin"))
        assertNull(normaliseHouseTunerAddress(""))
        assertNull(normaliseHouseTunerAddress("https://admin:secret@tuner.home.arpa"))
    }

    @Test fun trustsOnlyTheSavedCertificate() {
        val trust = PinnedCertificate(login.certificate)
        trust.checkServerTrusted(arrayOf(serverA), "ECDHE_ECDSA")
        assertFailsWith<CertificateException> { trust.checkServerTrusted(arrayOf(serverB), "ECDHE_ECDSA") }
        assertFailsWith<CertificateException> { trust.checkServerTrusted(emptyArray(), "ECDHE_ECDSA") }
    }

    @Test fun sourceKeyFollowsTheCertificateNotTheAddress() {
        val moved = login.copy(server = "https://192.168.1.99:8787")
        val replaced = login.copy(certificate = serverB.encoded.toByteString())
        assertEquals(login.lineupKey(), moved.lineupKey())
        assertTrue(login.lineupKey() != replaced.lineupKey())
    }

    @Test fun pairingRepliesBecomeRegistrationsAndProblems() = runBlocking {
        val replies = ArrayDeque(listOf(
            200 to """{"status":"pending","pairing_code":"K7Q-2M4"}""",
            200 to """{"status":"approved","token":"device-token","name":"Living Room"}""",
            200 to """{"status":"revoked"}""",
            403 to """{"detail":{"reason":"claim_mismatch"}}""",
            200 to """{"id":"d","name":"Living Room","priority":50}""",
            401 to """{"detail":{"reason":"revoked"}}""",
            401 to """{"detail":{"reason":"unknown_token"}}""",
            200 to "<html>not House Tuner</html>",
        ))
        val requests = mutableListOf<Request>()
        val client = HouseTunerClient(login, fake { request ->
            requests += request
            replies.removeFirst()
        })
        assertEquals(HouseTunerRegistration.Pending("K7Q-2M4"), client.register("device", "secret", "SHIELD · Kyle"))
        assertEquals(HouseTunerRegistration.Approved("device-token", "Living Room"), client.register("device", "secret", "SHIELD"))
        assertEquals(HouseTunerRegistration.Revoked, client.register("device", "secret", "SHIELD"))
        assertProblem(HouseTunerProblem.CLAIM_MISMATCH) { client.register("device", "secret", "SHIELD") }
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Living Room")
        assertEquals(HouseTunerDevice("Living Room"), client.me(pairing))
        assertProblem(HouseTunerProblem.REVOKED) { client.me(pairing) }
        assertProblem(HouseTunerProblem.UNPAIRED) { client.me(pairing) }
        assertProblem(HouseTunerProblem.NOT_HOUSE_TUNER) { client.hello() }

        val register = requests.first()
        assertEquals("https://192.168.1.20:8787/api/v1/devices/register", register.url.toString())
        assertNull(register.header("Authorization"))
        val body = Buffer().also { register.body!!.writeTo(it) }.readUtf8()
        assertTrue(""""cert_check":"F2A5-7453"""" in body)
        assertTrue(""""model":"SHIELD · Kyle"""" in body)
        assertEquals("Bearer device-token", requests[4].header("Authorization"))
        assertEquals(false, pairing.toString().contains("device-token"))
    }

    @Test fun lineupBecomesFavoritesThenListsThenCategories() {
        val lineup = houseTunerLineup(Json.parseToJsonElement(HOUSE_TUNER_LINEUP).jsonObject)
        assertEquals(7, lineup.version)
        // Channel 99 is in a list but hidden from this lineup.
        assertEquals(listOf(3L, 1L), lineup.favorites)
        assertEquals(
            listOf(
                LiveGroup("fav:11", "Sports") to listOf(2L),
                LiveGroup("fav:13", "Kids · Cartoons") to listOf(3L),
                LiveGroup("fav:14", "Rogers · Evening") to emptyList(),
                LiveGroup("cat:21", "Rogers · News") to listOf(1L, 2L),
                LiveGroup("cat:31", "Free · Movies") to listOf(3L),
            ),
            lineup.groups,
        )
        assertEquals(ChannelLogo("https://logos.example/cbc.png"), lineup.byId.getValue(1).logo)
        assertNull(lineup.byId.getValue(2).logo)
        assertEquals(listOf(0, 0, 3), lineup.channels.map { it.archiveDays })
        assertEquals(10L, lineup.favoritesList)
        // Night Mode is the server's values on Silora's own steps, for flagged channels only.
        assertEquals(setOf(3L), lineup.nightMode)
        assertEquals(NightModeParameters(compressorRatio = 6f, limiterThresholdDb = -4f), lineup.nightModeParameters)
    }

    @Test fun favoritesChangeOnTheServerAndSentChannelsArrive() = runBlocking {
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Den")
        val listens = ArrayDeque(listOf(
            """{"command":null}""",
            """{"command":{"type":"play","channel_id":3,"takeover_lease_id":"L4","from":"Kyle’s phone"}}""",
            """{"command":{"type":"wake"}}""",
        ))
        val requests = mutableListOf<Request>()
        val source = HouseTunerSource(login, pairing, HouseTunerClient(login, fake { request ->
            requests += request
            when (request.url.encodedPath) {
                "/api/v1/lineup" -> 200 to HOUSE_TUNER_LINEUP
                "/api/v1/devices/listen" -> 200 to listens.removeFirst()
                else -> 200 to """{"version":8}"""
            }
        }))
        val treehouse = LiveChannel(3, "Treehouse")
        assertNull(source.nightMode(treehouse))
        source.lineup()
        assertEquals(NightModeParameters(compressorRatio = 6f, limiterThresholdDb = -4f), source.nightMode(treehouse))
        assertNull(source.nightMode(LiveChannel(1, "CBC")))

        source.setFavorite(LiveChannel(2, "TSN"), on = true)
        source.setFavorite(treehouse, on = false)
        assertNull(source.nightMode(treehouse))
        source.lineup()
        assertEquals(
            // Each change drops the loaded lineup, so the next read brings the server's version.
            listOf("GET /api/v1/lineup", "PUT /api/v1/favourites/10/channels/2", "GET /api/v1/lineup",
                "DELETE /api/v1/favourites/10/channels/3", "GET /api/v1/lineup"),
            requests.map { "${it.method} ${it.url.encodedPath}" },
        )

        assertTrue(source.paired)
        assertNull(source.listen())
        assertEquals(HouseTunerSend(3, "L4", "Kyle’s phone"), source.listen())
        // Commands this TV doesn't know are skipped.
        assertNull(source.listen())
        assertEquals("Bearer device-token", requests.last().header("Authorization"))
    }

    @Test fun sourceUsesThisProfilesPairingAndReloadsWhenTheLineupChanges() = runBlocking {
        val unpaired = HouseTunerSource(login, null, HouseTunerClient(login, fake { 200 to HOUSE_TUNER_LINEUP }))
        assertEquals(ProviderProblem.HOUSE_TUNER_UNPAIRED, assertFailsWith<ProviderFailure> { unpaired.groups() }.problem)
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Den")
        val replies = ArrayDeque(listOf(
            200 to HOUSE_TUNER_LINEUP,
            200 to """{"version":7,"offer_update":null}""",
            200 to """{"version":8,"offer_update":null}""",
            200 to HOUSE_TUNER_LINEUP.replace(""""version": 7""", """"version": 8"""),
            401 to """{"detail":{"reason":"revoked"}}""",
        ))
        val paths = mutableListOf<String>()
        val source = HouseTunerSource(login, pairing, HouseTunerClient(login, fake { request ->
            assertEquals("Bearer device-token", request.header("Authorization"))
            paths += request.url.encodedPath
            replies.removeFirst()
        }))
        assertEquals(listOf("Treehouse", "CBC"), source.favorites().map { it.name })
        assertEquals(listOf("CBC", "TSN"), source.channels(LiveGroup("cat:21", "News")).map { it.name })
        assertEquals(3, source.guideLineup().channels.size)
        assertEquals(false, source.changed())
        assertEquals(true, source.changed())
        assertEquals(8, source.lineup().version)
        assertEquals(ProviderProblem.HOUSE_TUNER_UNPAIRED, assertFailsWith<ProviderFailure> { source.changed() }.problem)
        assertEquals(
            listOf("/api/v1/lineup", "/api/v1/lineup/version", "/api/v1/lineup/version", "/api/v1/lineup", "/api/v1/lineup/version"),
            paths,
        )
    }

    @Test fun visibleRowsShareOneGuideRequestAndSearchSkipsHiddenChannels() = runBlocking {
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Den")
        val requests = mutableListOf<HttpUrl>()
        val source = HouseTunerSource(login, pairing, HouseTunerClient(login, fake { request ->
            requests += request.url
            when (request.url.encodedPath) {
                "/api/v1/lineup" -> 200 to HOUSE_TUNER_LINEUP
                "/api/v1/epg/grid" -> 200 to """{"now":0,"channels":{
                    "1":[{"start":1000,"stop":2800,"title":"The National","subtitle":"Election night","description":"Results."}],
                    "2":[{"start":1000,"stop":1000,"title":"Broken"}]}}"""
                "/api/v1/epg/search" -> 200 to """{"now":0,"results":[
                    {"channel_id":1,"start":1000,"stop":2800,"title":"The National"},
                    {"channel_id":99,"start":1000,"stop":2800,"title":"The National"}]}"""
                else -> 404 to "{}"
            }
        }))
        val channels = source.lineup().channels
        val rows = coroutineScope { channels.map { async { source.schedule(it) } }.awaitAll() }
        // House Tuner replays by start time; the minute string lets the guide seek within a show.
        assertEquals(listOf(GuideProgram(1000, 2800, "The National", "Election night\nResults.", "1970-01-01:00-16", true)), rows[0])
        // A listing that ends as it starts is dropped, and a channel without a guide has none.
        assertEquals(emptyList(), rows[1])
        assertEquals(emptyList(), rows[2])
        val grids = requests.filter { it.encodedPath == "/api/v1/epg/grid" }
        assertEquals(1, grids.size)
        assertEquals(setOf("1", "2", "3"), grids.single().queryParameter("channels")!!.split(",").toSet())
        val start = grids.single().queryParameter("start")!!.toLong()
        assertEquals(26 * 3600L, grids.single().queryParameter("end")!!.toLong() - start)

        assertEquals(listOf(1L), source.searchPrograms(" national ").map { it.first })
        source.searchPrograms("national")
        assertEquals(1, requests.count { it.encodedPath == "/api/v1/epg/search" })
        assertEquals("national", requests.last().queryParameter("q"))
    }

    @Test fun streamsAreLeasedKeptAliveAndGivenBack() = runBlocking {
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Den")
        val tunes = ArrayDeque(listOf(
            409 to """{"detail":{"reason":"full","source":"Rogers","max_streams":1,
                "in_use":[{"lease_id":"L9","device":"Kitchen","channel":"TSN","can_take_over":true}]}}""",
            403 to """{"detail":{"reason":"lower_priority","device":"Kitchen"}}""",
            503 to """{"detail":{"reason":"provider_down","source":"Rogers","message":"down"}}""",
            200 to """{"lease_id":"L1","url":"https://192.168.1.20:8787/api/v1/streams/L1/live.ts","proxied":true,
                "user_agent":"VLC/3.0","heartbeat_s":1,"took_over":"Kitchen","fallback":null}""",
            200 to """{"lease_id":"L2","url":"http://provider.example/live/1.ts","proxied":false,
                "user_agent":"VLC/3.0","heartbeat_s":1,"took_over":null,
                "fallback":{"source":"Free","from_source":"Rogers","channel":"CBC East","why":"full"}}""",
        ))
        val beats = ArrayDeque(listOf(
            200 to """{"ok":true}""",
            500 to "{}",
            410 to """{"detail":{"reason":"taken_over","by":"Kitchen"}}""",
            410 to """{"detail":{"reason":"expired","by":""}}""",
        ))
        val requests = mutableListOf<Request>()
        val source = HouseTunerSource(login, pairing, HouseTunerClient(login, fake { request ->
            synchronized(requests) { requests += request }
            when {
                request.url.encodedPath == "/api/v1/streams/tune" -> tunes.removeFirst()
                request.url.encodedPath.endsWith("/heartbeat") -> beats.removeFirst()
                request.method == "DELETE" -> 200 to """{"ok":true}"""
                else -> 404 to "{}"
            }
        }))
        val channel = LiveChannel(1, "CBC")
        assertTrue(source.streamsBySession)
        val full = assertFailsWith<LiveRefused> { source.openLive(channel) }.refusal
        assertEquals(LiveRefusal.Full("Rogers", listOf(StreamInUse("L9", "Kitchen", "TSN", true))), full)
        assertEquals(LiveRefusal.LowerPriority("Kitchen"), assertFailsWith<LiveRefused> { source.openLive(channel, "L9") }.refusal)
        assertEquals(LiveRefusal.ProviderDown("Rogers"), assertFailsWith<LiveRefused> { source.openLive(channel) }.refusal)
        val body = Buffer().also { requests[1].body!!.writeTo(it) }.readUtf8()
        assertTrue(""""takeover_lease_id":"L9"""" in body)

        val proxied = source.openLive(channel)
        assertEquals(LiveNotice.TookOver("Kitchen"), proxied.notice)
        assertEquals(false, proxied.hls)
        // One beat, one missed beat, then another TV takes the stream.
        assertEquals(LiveRefusal.TakenOver("Kitchen"), proxied.keepAlive())
        proxied.release()
        proxied.release()
        val direct = source.openLive(channel)
        assertEquals(LiveNotice.Fallback("CBC East", "Free", "Rogers", down = false), direct.notice)
        // A lapsed lease tunes again quietly.
        assertEquals(null, direct.keepAlive())
        direct.release()
        Thread.sleep(200)
        val deletes = synchronized(requests) { requests.filter { it.method == "DELETE" }.map { it.url.encodedPath } }
        assertEquals(listOf("/api/v1/streams/L1", "/api/v1/streams/L2"), deletes)

        // The token goes to this server only, never to a provider a playlist links to.
        val seen = mutableListOf<Request>()
        val player = HouseTunerClient(login, fake { seen += it; 200 to "{}" }).streamClient(pairing)
        player.newCall(Request.Builder().url("https://192.168.1.20:8787/api/v1/streams/L1/live.ts").build()).execute().close()
        player.newCall(Request.Builder().url("https://cdn.example/segment.ts").build()).execute().close()
        assertEquals("Bearer device-token", seen[0].header("Authorization"))
        assertNull(seen[1].header("Authorization"))
    }

    @Test fun replaysTuneTheStretchToPlayAndGiveBackEachLease() = runBlocking {
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Den")
        val tunes = ArrayDeque(listOf(
            400 to """{"detail":{"reason":"catchup","message":"This channel keeps only 3 days"}}""",
            200 to """{"lease_id":"R1","url":"https://192.168.1.20:8787/api/v1/streams/R1/catchup.ts","proxied":true,"user_agent":"","heartbeat_s":30}""",
            200 to """{"lease_id":"R2","url":"https://192.168.1.20:8787/api/v1/streams/R2/catchup.ts","proxied":true,"user_agent":"","heartbeat_s":30}""",
            200 to """{"lease_id":"R3","url":"http://provider.example/index-1000-1800.m3u8","proxied":false,"user_agent":"","heartbeat_s":30}""",
        ))
        val requests = mutableListOf<Request>()
        val source = HouseTunerSource(login, pairing, HouseTunerClient(login, fake { request ->
            synchronized(requests) { requests += request }
            if (request.url.encodedPath == "/api/v1/streams/tune") tunes.removeFirst() else 200 to """{"ok":true}"""
        }))
        val channel = LiveChannel(3, "Treehouse", archiveDays = 3)
        val show = GuideProgram(1000, 2800, "Paw Patrol", "", "1970-01-01:00-16", true)
        assertEquals(LiveRefusal.NoReplay("This channel keeps only 3 days"),
            assertFailsWith<LiveRefused> { source.openReplay(channel, show) }.refusal)
        val endings = mutableListOf<LiveRefusal>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val replays = ReplaySessions(source, channel, scope) { synchronized(endings) { endings += it } }
        val first = withContext(Dispatchers.IO) { replays.open(show.copy(start = 1600)) }
        assertEquals("/api/v1/streams/R1/catchup.ts", first.url.encodedPath)
        withContext(Dispatchers.IO) { replays.open(show) }
        // A provider's HLS catch-up can't play as a replay here.
        assertFailsWith<IOException> { withContext(Dispatchers.IO) { replays.open(show) } }
        replays.release()
        Thread.sleep(300)
        scope.cancel()
        val sent = synchronized(requests) { requests.toList() }
        val bodies = sent.filter { it.url.encodedPath == "/api/v1/streams/tune" }
            .map { Buffer().also { buffer -> it.body!!.writeTo(buffer) }.readUtf8() }
        assertTrue(""""catchup_start":1600""" in bodies[1] && """"catchup_end":2800""" in bodies[1])
        assertTrue(""""catchup_title":"Paw Patrol"""" in bodies[1])
        assertEquals(setOf("/api/v1/streams/R1", "/api/v1/streams/R2", "/api/v1/streams/R3"),
            sent.filter { it.method == "DELETE" }.map { it.url.encodedPath }.toSet())
        assertEquals(listOf<LiveRefusal>(LiveRefusal.NoReplay(null)), synchronized(endings) { endings.toList() })
    }

    @Test fun pairingsBelongToOneProfileAndLeaveWithTheirSource() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("house-tuner-test", 0)
        val transitions = DefaultIdentityTransitionBarrier()
        fun store(profile: String) =
            LiveTvStore(prefs, context.filesDir, "a", "1", profile, transitions, transitions.generation.value)
        val first = store("first")
        val second = store("second")
        val xtream = LivePlaylist(ProviderLogin("https://provider.example", "member", "test-secret"))
        first.savePlaylists(emptyList(), listOf(xtream))
        val source = LivePlaylist(login)
        val pairing = HouseTunerPairing("device", "secret", "device-token", "Living Room")

        val added = first.addHouseTuner(listOf(xtream), source, pairing)
        assertEquals(listOf(xtream, source), added)
        assertEquals(added, second.playlists())
        assertEquals("House Tuner (192.168.1.20)", second.playlists().last().name)
        assertEquals(pairing, first.houseTunerPairing(source.key))
        assertNull(second.houseTunerPairing(source.key))
        assertFailsWith<LiveTvStorageFailure> { first.addHouseTuner(added, source, pairing) }

        val other = pairing.copy(deviceId = "device-2", token = "token-2")
        second.savePairing(source.key, other)
        assertEquals(other, second.houseTunerPairing(source.key))
        first.forgetPairing(source.key)
        assertNull(first.houseTunerPairing(source.key))

        assertEquals(listOf(xtream), second.removePlaylist(added, source))
        assertNull(second.houseTunerPairing(source.key))
        assertFailsWith<LiveTvStorageFailure> { second.savePairing(source.key, other) }
        Unit
    }

    @Test fun aProfileKeepsItsDeviceWhenItsPairingOrSourceGoes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("house-tuner-device-test", 0)
        val transitions = DefaultIdentityTransitionBarrier()
        fun store(profile: String) =
            LiveTvStore(prefs, context.filesDir, "a", "1", profile, transitions, transitions.generation.value)
        val first = store("first")
        val second = store("second")
        val source = LivePlaylist(login)

        // A first attempt keeps its device even if it never finishes.
        val device = first.houseTunerDevice(source.key)
        assertEquals(device, store("first").houseTunerDevice(source.key))

        // A pairing saved by an earlier build holds the only copy of its device.
        val added = first.addHouseTuner(emptyList(), source, HouseTunerPairing(device.first, device.second, "token", "Den"))
        second.savePairing(source.key, HouseTunerPairing("old-device", "old-secret", "token-2", "Den"))
        store("third").savePairing(source.key, HouseTunerPairing("third-device", "third-secret", "token-3", "Den"))
        second.forgetPairing(source.key)
        assertNull(second.houseTunerPairing(source.key))
        assertEquals("old-device" to "old-secret", second.houseTunerDevice(source.key))

        // Removing the source drops every profile's token, not its device.
        first.removePlaylist(added, source)
        assertNull(first.houseTunerPairing(source.key))
        assertEquals(device, first.houseTunerDevice(source.key))
        assertEquals("third-device" to "third-secret", store("third").houseTunerDevice(source.key))
    }

    private suspend fun assertProblem(problem: HouseTunerProblem, block: suspend () -> Unit) {
        val failure = try {
            block()
            null
        } catch (failure: HouseTunerFailure) {
            failure
        }
        assertEquals(problem, failure?.problem)
    }

    private fun fake(reply: (Request) -> Pair<Int, String>) = OkHttpClient.Builder()
        .addInterceptor(Interceptor { chain ->
            val (code, body) = reply(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        })
        .build()

    private fun certificate(pem: String) =
        CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate

    private companion object {
        // Throwaway self-signed certificates (no private keys kept), standing in for two servers.
        const val CERT_A = """-----BEGIN CERTIFICATE-----
MIIBkDCCATWgAwIBAgIUS2mFHYIpDnFJszherhJObHJv8qQwCgYIKoZIzj0EAwIw
HTEbMBkGA1UEAwwSSG91c2UgVHVuZXIgdGVzdCBhMB4XDTI2MTIxNjA3MDc0MloX
DTQ2MTIxMTA3MDc0MlowHTEbMBkGA1UEAwwSSG91c2UgVHVuZXIgdGVzdCBhMFkw
EwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEHUdRPOeIDvZ0rvnsdljSzc/2DlaPr8A2
/qEm1TM7RAkVTCTB0HcvSkiWhSsPzB+gIDQ55QJ4OKjCXDFuz4Dpr6NTMFEwHQYD
VR0OBBYEFCg7hk8HPZbQhGp+PISIej/Z6AjYMB8GA1UdIwQYMBaAFCg7hk8HPZbQ
hGp+PISIej/Z6AjYMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwIDSQAwRgIh
AOsY4bIwWOMsSS8SId5YiX5BtzGE64aQghynt6baWQESAiEAnPin4ClHKdVqs/zz
BGJmknKdcHJpmeK3iEzcc50FvgY=
-----END CERTIFICATE-----"""
        const val CERT_B = """-----BEGIN CERTIFICATE-----
MIIBjzCCATWgAwIBAgIUbRxmXxG129QNRzVzRiA12IBBuQcwCgYIKoZIzj0EAwIw
HTEbMBkGA1UEAwwSSG91c2UgVHVuZXIgdGVzdCBiMB4XDTI2MTIxNjA3MDc0MloX
DTQ2MTIxMTA3MDc0MlowHTEbMBkGA1UEAwwSSG91c2UgVHVuZXIgdGVzdCBiMFkw
EwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEQaIfSQ2Sn8eEENjXgtf62rsfo7Ik6zG5
Mtw1zdiqbTGeylSPnShNlON/eT6fm9si4F8oGUq8zgQje6ImsIofhqNTMFEwHQYD
VR0OBBYEFNfsWW20hOS/4MbN7d2uwusfeeRlMB8GA1UdIwQYMBaAFNfsWW20hOS/
4MbN7d2uwusfeeRlMA8GA1UdEwEB/wQFMAMBAf8wCgYIKoZIzj0EAwIDSAAwRQIg
B4wwaQBFN7aX1vl1Qi1RJJOLt2QVfrT4IsLOxoewVeACIQCEeyzasqYs4ZFcIo4k
AnQw0OrIJCJu8vCqab++K6UkqQ==
-----END CERTIFICATE-----"""
    }
}

// A small House Tuner lineup: a main list, a list, a folder with a list, and two providers.
internal const val HOUSE_TUNER_LINEUP = """
{
  "version": 7,
  "favourites": [
    {"id": 10, "name": "Favourites", "label": "Favourites", "source_id": null, "builtin": "favourites", "folder": false, "parent_id": null, "channel_ids": [3, 99, 1]},
    {"id": 11, "name": "Sports", "label": "Sports", "source_id": null, "builtin": null, "folder": false, "parent_id": null, "channel_ids": [2]},
    {"id": 12, "name": "Kids", "label": "Kids", "source_id": null, "builtin": null, "folder": true, "parent_id": null, "channel_ids": [3]},
    {"id": 13, "name": "Cartoons", "label": "Cartoons", "source_id": null, "builtin": null, "folder": false, "parent_id": 12, "channel_ids": [3]},
    {"id": 14, "name": "Evening", "label": "Rogers · Evening", "source_id": 2, "builtin": null, "folder": false, "parent_id": null, "channel_ids": []}
  ],
  "providers": [
    {"id": 2, "name": "Rogers", "categories": [{"id": 21, "name": "News", "channel_ids": [1, 2]}]},
    {"id": 3, "name": "Free", "categories": [{"id": 31, "name": "Movies", "channel_ids": [3]}]}
  ],
  "night_mode": {"compressor_ratio": 6, "limiter_threshold_db": -4.2, "unknown": 1},
  "channels": [
    {"id": 1, "number": 2, "name": "CBC", "logo": "https://logos.example/cbc.png", "epg_id": "cbc", "catchup_days": 0, "source_id": 2},
    {"id": 2, "number": 5, "name": "TSN", "logo": "", "epg_id": "", "catchup_days": 0, "source_id": 2},
    {"id": 3, "number": 9, "name": "Treehouse", "logo": null, "epg_id": "", "catchup_days": 3, "source_id": 3, "night_mode": true}
  ]
}
"""
