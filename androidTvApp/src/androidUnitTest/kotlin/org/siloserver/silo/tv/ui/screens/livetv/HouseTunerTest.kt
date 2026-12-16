package org.siloserver.silo.tv.ui.screens.livetv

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
