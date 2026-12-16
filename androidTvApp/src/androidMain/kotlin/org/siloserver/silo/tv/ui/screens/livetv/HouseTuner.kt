package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Build
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import org.siloserver.silo.tv.BuildConfig

/*
 * A House Tuner server (https://github.com/kyle95wm/house-tuner) as a Live TV source.
 *
 * The server's TV port uses its own self-signed certificate. Silora reads it once when the
 * viewer picks the server, shows its check code so they can compare it with the admin page,
 * and from then on trusts only that certificate, byte for byte. Each Silo profile pairs as
 * its own House Tuner device. See Silora-House-Tuner-Plan.md.
 */

internal const val HOUSE_TUNER_PORT = 8787

/** A saved House Tuner server: its address and the certificate it gave when it was chosen. */
internal data class HouseTunerLogin(val server: String, val certificate: ByteString) : SourceLogin {
    // The certificate, not the address, identifies the server, so a new address keeps the key.
    override fun lineupKey(): String =
        Json.encodeToString(listOf("house_tuner", certificate.sha256().hex())).encodeUtf8().sha256().hex()

    override fun defaultName() = "House Tuner (${server.toHttpUrl().host})"

    val checkCode get() = houseTunerCheckCode(certificate)
}

/** One Silo profile's House Tuner device. The token authorizes every API call. */
internal data class HouseTunerPairing(
    val deviceId: String,
    val claimSecret: String,
    val token: String,
    val name: String,
) {
    override fun toString() = "HouseTunerPairing(redacted)"

    companion object {
        fun newDevice(): Pair<String, String> {
            val secret = ByteArray(24).also { SecureRandom().nextBytes(it) }
            return UUID.randomUUID().toString() to Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
        }
    }
}

internal enum class HouseTunerProblem {
    /** The address doesn't answer, or the network is down. */
    UNREACHABLE,

    /** Something answered, but not a House Tuner server. */
    NOT_HOUSE_TUNER,

    /** The server's certificate isn't the one this source trusts. */
    CERTIFICATE_CHANGED,

    /** The server no longer accepts this profile's token. */
    UNPAIRED,

    /** The admin refused or revoked this device. */
    REVOKED,

    /** The server knows this device ID with another secret. */
    CLAIM_MISMATCH,

    /** Any other error reply. */
    SERVER,
}

/** [reason] and [detail] are the server's own error, kept for replies the caller explains (streams). */
internal class HouseTunerFailure(
    val problem: HouseTunerProblem,
    val status: Int = 0,
    val reason: String? = null,
    val detail: JsonObject? = null,
) : IOException(problem.name)

private class CertificateChanged : CertificateException("House Tuner certificate changed")

/** The check code the House Tuner admin page shows: the start of the certificate's SHA-256. */
internal fun houseTunerCheckCode(certificate: ByteString): String {
    val hex = certificate.sha256().hex().take(8).uppercase()
    return "${hex.take(4)}-${hex.drop(4)}"
}

/** `host`, `host:port` or a URL, as `https://host:port` (port 8787 when none is given). */
internal fun normaliseHouseTunerAddress(input: String): String? {
    val text = input.trim().takeIf { it.isNotEmpty() } ?: return null
    val withScheme = if ("://" in text) text else "https://$text"
    val url = withScheme.toHttpUrlOrNull() ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    val authority = withScheme.substringAfter("://").substringBefore('/')
    val explicitPort = Regex(""":\d+$""").containsMatchIn(authority)
    val port = if (explicitPort) url.port else HOUSE_TUNER_PORT
    return HttpUrl.Builder().scheme("https").host(url.host).port(port).build().toString().trimEnd('/')
}

internal data class FoundHouseTuner(val login: HouseTunerLogin, val version: String, val standby: Boolean)

internal sealed interface HouseTunerRegistration {
    data class Pending(val pairingCode: String) : HouseTunerRegistration
    data class Approved(val token: String, val name: String) : HouseTunerRegistration {
        override fun toString() = "Approved(redacted)"
    }
    data object Revoked : HouseTunerRegistration
}

internal data class HouseTunerDevice(val name: String)

/** Trusts only [certificate], compared byte for byte, so the server needs no certificate authority. */
internal class PinnedCertificate(private val certificate: ByteString) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        if (chain.isNullOrEmpty() || chain[0].encoded.toByteString() != certificate) throw CertificateChanged()
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Records the certificate a server offers and refuses the connection, so nothing is sent to it. */
private class CertificateReader : X509TrustManager {
    @Volatile var certificate: ByteString? = null
        private set

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        certificate = chain?.firstOrNull()?.encoded?.toByteString()
        throw CertificateException("Certificate read")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

private val json = "application/json".toMediaType()

internal fun houseTunerAppVersion() = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

/**
 * The House Tuner TV API, over a connection that trusts only [login]'s certificate.
 * Errors are reported as [HouseTunerFailure], never with server bodies or tokens.
 */
internal class HouseTunerClient(
    private val login: HouseTunerLogin,
    base: OkHttpClient = liveTvHttpClient(),
) {
    private val base = login.server.toHttpUrl()
    private val http: OkHttpClient = run {
        val trust = PinnedCertificate(login.certificate)
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        base.newBuilder()
            .sslSocketFactory(ssl.socketFactory, trust)
            // The certificate itself was checked byte for byte, so its addresses needn't match
            // the one the TV uses. Check the same certificate again here.
            .hostnameVerifier { _, session ->
                session.peerCertificates.firstOrNull()?.encoded?.toByteString() == login.certificate
            }
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder()
                    .header("X-App-Version", houseTunerAppVersion())
                    // House Tuner offers its own app's updates only to its own package.
                    .header("X-App-Package", BuildConfig.APPLICATION_ID)
                    .build())
            }
            .build()
    }

    /** The server's `hello`: confirms it is House Tuner and whether it is a backup. */
    suspend fun hello(): Pair<String, Boolean> {
        val reply = call(get("api/v1/hello")) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.NOT_HOUSE_TUNER)
        val also = (reply["also"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        if (reply.text("service") != "housetuner" && "housetuner" !in also) {
            throw HouseTunerFailure(HouseTunerProblem.NOT_HOUSE_TUNER)
        }
        return reply.text("version").orEmpty() to (reply.text("role") == "standby")
    }

    suspend fun register(deviceId: String, claimSecret: String, model: String): HouseTunerRegistration {
        val body = buildJsonObject {
            put("device_id", deviceId)
            put("claim_secret", claimSecret)
            put("model", model.take(100))
            put("android_version", Build.VERSION.RELEASE.orEmpty().take(20))
            put("app_version", houseTunerAppVersion().take(30))
            put("cert_check", login.checkCode)
        }
        val reply = call(post("api/v1/devices/register", body)) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        return when (reply.text("status")) {
            "pending" -> HouseTunerRegistration.Pending(
                reply.text("pairing_code") ?: throw HouseTunerFailure(HouseTunerProblem.SERVER))
            "approved" -> HouseTunerRegistration.Approved(
                reply.text("token") ?: throw HouseTunerFailure(HouseTunerProblem.SERVER),
                reply.text("name").orEmpty(),
            )
            "revoked" -> HouseTunerRegistration.Revoked
            else -> throw HouseTunerFailure(HouseTunerProblem.SERVER)
        }
    }

    /** This profile's device as the server knows it. Fails with UNPAIRED or REVOKED when it doesn't. */
    suspend fun me(pairing: HouseTunerPairing): HouseTunerDevice {
        val reply = call(get("api/v1/devices/me", pairing.token)) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        return HouseTunerDevice(reply.text("name").orEmpty())
    }

    /** The lineup this profile's House Tuner account sees: channels, providers and favourite lists. */
    suspend fun lineup(pairing: HouseTunerPairing): HouseTunerLineup {
        val reply = call(get("api/v1/lineup", pairing.token), LINEUP_LIMIT) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        return try {
            houseTunerLineup(reply)
        } catch (_: RuntimeException) {
            throw HouseTunerFailure(HouseTunerProblem.SERVER)
        }
    }

    /** A cheap number that changes whenever [lineup] would. */
    suspend fun lineupVersion(pairing: HouseTunerPairing): Long {
        val reply = call(get("api/v1/lineup/version", pairing.token)) as? JsonObject
        return reply?.text("version")?.toLongOrNull() ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
    }

    /**
     * Listings overlapping [start, end) for up to [GRID_CHANNELS] channels, by channel ID.
     * Channels without a guide are left out.
     */
    suspend fun grid(pairing: HouseTunerPairing, channels: Collection<Long>, start: Long, end: Long): Map<Long, List<GuideProgram>> {
        require(channels.size <= GRID_CHANNELS)
        val query = mapOf("channels" to channels.joinToString(","), "start" to "$start", "end" to "$end")
        val reply = call(get("api/v1/epg/grid", pairing.token, query)) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        val rows = reply["channels"] as? JsonObject ?: return emptyMap()
        return rows.mapNotNull { (id, programs) ->
            id.toLongOrNull()?.let { it to (programs as? JsonArray).orEmpty().mapNotNull { program -> houseTunerProgram(program) } }
        }.toMap()
    }

    /** Programs whose titles have every word of [text], with their channel IDs, soonest first. */
    suspend fun search(pairing: HouseTunerPairing, text: String): List<Pair<Long, GuideProgram>> {
        val reply = call(get("api/v1/epg/search", pairing.token, mapOf("q" to text.take(100), "limit" to "100"))) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        return (reply["results"] as? JsonArray).orEmpty().mapNotNull { result ->
            val channel = ((result as? JsonObject)?.get("channel_id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            val program = houseTunerProgram(result)
            if (channel == null || program == null) null else channel to program
        }
    }

    /** Asks for a stream slot on [channel]'s provider. [takeover] names a lease to take over. */
    suspend fun tune(
        pairing: HouseTunerPairing,
        channel: Long,
        takeover: String? = null,
        catchup: GuideProgram? = null,
    ): HouseTunerStream {
        val body = buildJsonObject {
            put("channel_id", channel)
            if (takeover != null) put("takeover_lease_id", takeover)
            // Catch-up: this stretch of a past or airing program, from its own start time.
            if (catchup != null) {
                put("catchup_start", catchup.start)
                put("catchup_end", catchup.end)
                put("catchup_title", catchup.title.take(200))
            }
        }
        val reply = call(post("api/v1/streams/tune", body, pairing.token)) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        val fallback = reply["fallback"] as? JsonObject
        return HouseTunerStream(
            leaseId = reply.text("lease_id") ?: throw HouseTunerFailure(HouseTunerProblem.SERVER),
            url = reply.text("url")?.toHttpUrlOrNull() ?: throw HouseTunerFailure(HouseTunerProblem.SERVER),
            proxied = (reply["proxied"] as? JsonPrimitive)?.booleanOrNull == true,
            userAgent = reply.text("user_agent").orEmpty(),
            heartbeatSeconds = reply.text("heartbeat_s")?.toLongOrNull()?.coerceIn(1, 60) ?: 10,
            tookOver = reply.text("took_over"),
            fallback = fallback?.let {
                LiveNotice.Fallback(it.text("channel").orEmpty(), it.text("source").orEmpty(),
                    it.text("from_source").orEmpty(), down = it.text("why") == "down")
            },
        )
    }

    /** Adds [channel] to the account's favourites list [list], or takes it off. */
    suspend fun setFavorite(pairing: HouseTunerPairing, list: Long, channel: Long, on: Boolean) {
        val request = request("api/v1/favourites/$list/channels/$channel", pairing.token)
        call((if (on) request.put(ByteArray(0).toRequestBody()) else request.delete()).build())
    }

    /**
     * Send to TV: waits up to 25 s for a channel sent to this profile's pairing from a phone or the
     * web player. Null when none came; ask again.
     */
    suspend fun listen(pairing: HouseTunerPairing): HouseTunerSend? {
        val reply = call(get("api/v1/devices/listen", pairing.token), client = listening) as? JsonObject
            ?: throw HouseTunerFailure(HouseTunerProblem.SERVER)
        val command = reply["command"] as? JsonObject ?: return null
        if (command.text("type") != "play") return null
        return HouseTunerSend(
            channel = command.text("channel_id")?.toLongOrNull() ?: return null,
            takeover = command.text("takeover_lease_id")?.takeIf { it.isNotBlank() },
            from = command.text("from").orEmpty(),
        )
    }

    // The server holds a listen request open for up to 25 seconds.
    private val listening by lazy { http.newBuilder().readTimeout(40, TimeUnit.SECONDS).build() }

    /** Keeps [lease] alive. Fails with the server's reason when it has ended. */
    suspend fun heartbeat(pairing: HouseTunerPairing, lease: String) {
        call(post("api/v1/streams/$lease/heartbeat", buildJsonObject {
            put("device_time_ms", System.currentTimeMillis())
        }, pairing.token))
    }

    /** Frees [lease] without waiting for the reply: the TV may be leaving Live TV. */
    fun release(pairing: HouseTunerPairing, lease: String) {
        http.newCall(request("api/v1/streams/$lease", pairing.token).delete().build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    /** Plays a URL on this server: the pinned connection, with this profile's token. */
    fun streamClient(pairing: HouseTunerPairing): OkHttpClient = http.newBuilder()
        .readTimeout(20, TimeUnit.SECONDS)
        .apply {
            // First, so every other step sees the request as sent. Only this server gets the
            // token, even if a playlist links elsewhere.
            interceptors().add(0, Interceptor { chain ->
                val request = chain.request()
                chain.proceed(if (request.url.host == base.host && request.url.port == base.port) {
                    request.newBuilder().header("Authorization", "Bearer ${pairing.token}").build()
                } else request)
            })
        }
        .build()

    private fun get(path: String, token: String? = null, query: Map<String, String> = emptyMap()) =
        request(path, token, query).get().build()

    private fun post(path: String, body: JsonObject, token: String? = null) =
        request(path, token).post(Json.encodeToString(body).toRequestBody(json)).build()

    private fun request(path: String, token: String?, query: Map<String, String> = emptyMap()): Request.Builder {
        val url = base.newBuilder().encodedPath("/$path")
            .apply { for ((name, value) in query) addQueryParameter(name, value) }.build()
        return Request.Builder().url(url).apply { if (token != null) header("Authorization", "Bearer $token") }
    }

    private suspend fun call(request: Request, limit: Long = REPLY_LIMIT, client: OkHttpClient = http): JsonElement {
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val changed = generateSequence<Throwable>(e) { it.cause }.any { it is CertificateChanged }
                    continuation.resumeWithException(HouseTunerFailure(
                        if (changed) HouseTunerProblem.CERTIFICATE_CHANGED else HouseTunerProblem.UNREACHABLE))
                }

                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(response.use {
                        try {
                            Result.success(parse(it, limit))
                        } catch (failure: HouseTunerFailure) {
                            Result.failure(failure)
                        } catch (_: Exception) {
                            Result.failure(HouseTunerFailure(HouseTunerProblem.SERVER))
                        }
                    })
                }
            })
        }
    }

    private fun parse(response: Response, limit: Long): JsonElement {
        val body = response.body?.source()?.let {
            if (it.request(limit + 1)) throw HouseTunerFailure(HouseTunerProblem.SERVER)
            it.readUtf8()
        }.orEmpty()
        val element = try {
            Json.parseToJsonElement(body)
        } catch (_: Exception) {
            null
        }
        if (response.isSuccessful) return element ?: throw HouseTunerFailure(HouseTunerProblem.NOT_HOUSE_TUNER)
        // FastAPI errors: {"detail": {"reason": ...}}
        val detail = (element as? JsonObject)?.get("detail") as? JsonObject
        val reason = detail?.text("reason")
        throw HouseTunerFailure(when {
            response.code == 401 && reason == "revoked" -> HouseTunerProblem.REVOKED
            response.code == 401 -> HouseTunerProblem.UNPAIRED
            reason == "claim_mismatch" -> HouseTunerProblem.CLAIM_MISMATCH
            else -> HouseTunerProblem.SERVER
        }, response.code, reason, detail)
    }
}

private const val REPLY_LIMIT = 4L * 1024 * 1024

/** A channel sent to this TV: play it, taking over [takeover] (the sender's own stream). */
internal data class HouseTunerSend(val channel: Long, val takeover: String?, val from: String)

/** A stream slot House Tuner granted, and where to play it. */
internal data class HouseTunerStream(
    val leaseId: String,
    val url: HttpUrl,
    val proxied: Boolean,
    val userAgent: String,
    val heartbeatSeconds: Long,
    val tookOver: String?,
    val fallback: LiveNotice.Fallback?,
) {
    override fun toString() = "HouseTunerStream(redacted)"
}

private val HOUSE_TUNER_MINUTE = DateTimeFormatter.ofPattern("uuuu-MM-dd:HH-mm", Locale.ROOT)

/** The most channels House Tuner returns listings for in one guide request. */
internal const val GRID_CHANNELS = 150

/** A House Tuner program. The subtitle (an episode title) leads the description. */
internal fun houseTunerProgram(element: JsonElement): GuideProgram? {
    val program = element as? JsonObject ?: return null
    val start = program.text("start")?.toLongOrNull() ?: return null
    val end = program.text("stop")?.toLongOrNull() ?: return null
    if (end <= start) return null
    val details = listOfNotNull(program.text("subtitle"), program.text("description")).filter { it.isNotBlank() }
    // House Tuner replays by start time. The guide uses this minute string to seek within a show.
    val minute = Instant.ofEpochSecond(start).atOffset(ZoneOffset.UTC).format(HOUSE_TUNER_MINUTE)
    return GuideProgram(start, end, program.text("title").orEmpty(), details.joinToString("\n"), minute, hasArchive = true)
}

// A household lineup can list tens of thousands of channels.
private const val LINEUP_LIMIT = 48L * 1024 * 1024

private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

/** Finds House Tuner servers: on this TV's /24 network, or at an address the viewer typed. */
internal class HouseTunerFinder(private val base: OkHttpClient = liveTvHttpClient()) {
    private val reader: OkHttpClient = base.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()

    /** Reads [address]'s certificate, then says hello over a connection pinned to it. */
    suspend fun probe(address: String): FoundHouseTuner {
        val server = normaliseHouseTunerAddress(address) ?: throw HouseTunerFailure(HouseTunerProblem.UNREACHABLE)
        val certificate = readCertificate(server)
        val login = HouseTunerLogin(server, certificate)
        val (version, standby) = HouseTunerClient(login, base).hello()
        return FoundHouseTuner(login, version, standby)
    }

    private suspend fun readCertificate(server: String): ByteString = withContext(Dispatchers.IO) {
        val trust = CertificateReader()
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = reader.newBuilder().sslSocketFactory(ssl.socketFactory, trust).build()
        try {
            client.newCall(Request.Builder().url("$server/api/v1/hello").build()).execute().close()
        } catch (_: IOException) {
            // Expected: the reader refuses every certificate once it has seen it.
        }
        trust.certificate ?: throw HouseTunerFailure(HouseTunerProblem.UNREACHABLE)
    }

    suspend fun scan(port: Int = HOUSE_TUNER_PORT): List<FoundHouseTuner> = coroutineScope {
        val local = siteLocalAddress() ?: return@coroutineScope emptyList()
        val prefix = local.substringBeforeLast('.')
        val gate = Semaphore(48)
        (1..254).map { "$prefix.$it" }.map { host ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    if (!portOpen(host, port)) return@withPermit null
                    try {
                        probe("$host:$port")
                    } catch (_: HouseTunerFailure) {
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
            .sortedWith(compareBy<FoundHouseTuner> { it.standby }.thenBy { it.login.server.toHttpUrl().host.hostOrder() })
    }

    private fun portOpen(host: String, port: Int) = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 400) }
        true
    } catch (_: IOException) {
        false
    }

    private fun siteLocalAddress(): String? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
            ?.hostAddress
    } catch (_: Exception) {
        null
    }
}

private fun String.hostOrder() = split('.').lastOrNull()?.toIntOrNull() ?: Int.MAX_VALUE
