package org.siloserver.silo.tv.ui.screens.livetv

import android.util.JsonReader
import android.util.JsonToken
import java.io.IOException
import java.util.zip.GZIPInputStream
import okio.BufferedSource
import okio.ByteString.Companion.toByteString
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Authenticator
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.siloserver.silo.tv.BuildConfig
import kotlin.coroutines.resumeWithException

internal data class LiveGroup(val id: String, val name: String)
internal data class XtreamConnections(val limit: Int?, val active: Int?)
internal enum class SubscriptionStatus { ACTIVE, EXPIRED, DISABLED, BANNED, UNKNOWN }
internal data class XtreamSubscription(val status: SubscriptionStatus, val expiresAtSeconds: Long?, val limit: Int?)
internal data class ChannelLogo(val url: String, val reusable: Boolean = true)
// Provider stream IDs are unique only within one subscription.
internal data class ChannelKey(val playlist: String, val id: Long) : java.io.Serializable

internal data class LiveChannel(
    val id: Long,
    val name: String,
    val logo: ChannelLogo? = null,
    val archiveDays: Int = 0,
    val playlist: String = "",
    val groupId: String? = null,
) {
    val key = ChannelKey(playlist, id)
}
internal data class GuideLineup(
    val guideIds: Map<Long, String>,
    val logos: Map<Long, ChannelLogo>,
    val channels: List<LiveChannel>,
)

internal enum class ProviderProblem { ADDRESS, LOGIN, FORMAT, PROVIDER }

internal class ProviderFailure(val problem: ProviderProblem) : IOException(problem.name)

private fun archiveDays(enabled: String?, days: String?): Int =
    if (enabled == "1") days?.toIntOrNull()?.coerceAtLeast(0) ?: 0 else 0

private val panelTime = Regex("""([0-9]{4}-[0-9]{2}-[0-9]{2}) ([01][0-9]|2[0-3]):([0-5][0-9])(?::[0-5][0-9])?""")

// Xtream timeshift uses the panel's local YYYY-MM-DD:HH-MM. A second colon can lose the minutes.
private fun archiveStart(panelStart: String): String? {
    val (date, hour, minute) = panelTime.matchEntire(panelStart)?.destructured ?: return null
    return "$date:$hour-$minute"
}

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

// Only inspect the listing itself. The playlist's category_id describes a
// channel group, which can contain many different types of program.
private val genreFields = listOf("genre", "genres", "category", "categories")

private fun JsonObject.programGenre(): GuideGenre? {
    var result: GuideGenre? = null
    fun match(element: JsonElement) {
        val text = (element as? JsonPrimitive)?.contentOrNull ?: return
        if (text.length !in 2..256) return
        val genre = GuideGenre.parse(text) ?: GuideGenre.parse(guideText(text))
        result = result.including(genre)
    }
    for (field in genreFields) {
        val value = get(field) ?: continue
        if (value is JsonArray) value.forEach(::match) else match(value)
    }
    return result
}

internal fun liveTvHttpClient(): OkHttpClient = OkHttpClient.Builder()
    .addInterceptor { chain ->
        val request = chain.request().newBuilder()
            .header("User-Agent", "Silora TV/${BuildConfig.VERSION_NAME}")
            .build()
        chain.proceed(request)
    }
    .build()

/** A route-local provider session. Never pass provider credentials to the Silo HTTP client. */
internal class XtreamProvider(
    address: String,
    private val username: String,
    private val password: String,
    private val http: OkHttpClient = liveTvHttpClient(),
) {
    private val base = address.trim().toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
    } ?: throw ProviderFailure(ProviderProblem.ADDRESS)

    init {
        // Dot segments normalize away when a credential is inserted into a stream path.
        if (listOf(username, password).any { it.isEmpty() || it == "." || it == ".." }) {
            throw ProviderFailure(ProviderProblem.LOGIN)
        }
    }

    private fun endpoint(): HttpUrl.Builder = base.newBuilder().apply {
        if (base.pathSegments.last() == "player_api.php") removePathSegment(base.pathSegments.lastIndex)
    }

    // Preserve a known lower cap for this provider session when a later
    // response omits max_connections. Never reuse a previous active count.
    @Volatile var knownLimit: Int? = null
        private set

    // Mirrors may use another host. Changing scheme, port, path or password on
    // the same host must not grant the same subscriber another stream budget.
    fun sharesSubscription(other: XtreamProvider): Boolean =
        (base.host.trimEnd('.') == other.base.host.trimEnd('.') &&
            username.trim().equals(other.username.trim(), ignoreCase = true)) ||
            (username == other.username && password == other.password)

    private fun authenticatedAccount(response: JsonElement): JsonObject {
        val account = (response as? JsonObject)?.get("user_info") as? JsonObject
            ?: throw ProviderFailure(ProviderProblem.LOGIN)
        if (account.field("auth") != "1") throw ProviderFailure(ProviderProblem.LOGIN)
        return account
    }

    private fun checkedAccount(response: JsonElement): JsonObject {
        val account = authenticatedAccount(response)
        val status = account.field("status")
        if (status != null && !status.equals("active", true)) {
            throw ProviderFailure(ProviderProblem.LOGIN)
        }
        val formats = account["allowed_output_formats"] as? JsonArray
        if (!formats.isNullOrEmpty() && formats.none { (it as? JsonPrimitive)?.content == "ts" }) {
            throw ProviderFailure(ProviderProblem.FORMAT)
        }
        account.maximum()?.let { knownLimit = it }
        return account
    }

    private fun JsonObject.maximum() =
        field("max_connections")?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    private suspend fun <T : Any> accountRequest(parse: (JsonElement) -> T): T = withTimeoutOrNull(5_000L) {
        readResponse(apiUrl().build(), fresh = true) { source -> parse(source.json(64L * 1024)) }
    } ?: throw ProviderFailure(ProviderProblem.PROVIDER)

    // An authenticated but expired subscription is useful in Settings. It must
    // never authorize playback or replace the viewer's confirmed Multiview limit.
    suspend fun subscription(): XtreamSubscription = accountRequest { response ->
        val account = authenticatedAccount(response)
        val status = when (account.field("status")?.trim()?.lowercase()) {
            "active" -> SubscriptionStatus.ACTIVE
            "expired" -> SubscriptionStatus.EXPIRED
            "disabled" -> SubscriptionStatus.DISABLED
            "banned" -> SubscriptionStatus.BANNED
            else -> SubscriptionStatus.UNKNOWN
        }
        // Xtream uses Unix seconds. Zero, missing dates and invalid units are not a promise of lifetime service.
        val expiry = account.field("exp_date")?.trim()?.toLongOrNull()?.takeIf { it in 1..253_402_300_799L }
        XtreamSubscription(status, expiry, account.maximum())
    }

    // Fetch only on an explicit request for another stream. A missing or zero
    // maximum does not establish that a second connection is available.
    suspend fun connections(verified: Int? = null): XtreamConnections = accountRequest { response ->
        val account = checkedAccount(response)
        XtreamConnections(
            limit = account.maximum() ?: knownLimit?.takeIf { verified != null },
            active = account.field("active_cons")?.trim()?.toIntOrNull()?.takeIf { it >= 0 },
        )
    }

    suspend fun groups(): List<LiveGroup> {
        checkedAccount(request())
        return rows("get_live_categories").mapNotNull { row ->
            val id = row.field("category_id") ?: return@mapNotNull null
            row.field("category_name")?.let { LiveGroup(id, it) }
        }.distinctBy { it.id }
    }

    suspend fun channels(group: LiveGroup): List<LiveChannel> =
        rows("get_live_streams", group.id).mapNotNull { row ->
            val id = row.field("stream_id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            row.field("name")?.let {
                LiveChannel(id, it, logoUrl(row.field("stream_icon")),
                    archiveDays(row.field("tv_archive"), row.field("tv_archive_duration")))
            }
        }.distinctBy { it.id }

    suspend fun schedule(channel: LiveChannel): List<GuideProgram> = withContext(Dispatchers.Default) {
        val response = request("get_simple_data_table", streamId = channel.id)
        val rows = (response as? JsonObject)?.get("epg_listings") as? JsonArray
            ?: if (response is JsonArray && response.isEmpty()) return@withContext emptyList()
            else throw ProviderFailure(ProviderProblem.PROVIDER)
        val programs = rows.filterIsInstance<JsonObject>().mapNotNull { row ->
            val start = row.field("start_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            val end = row.field("stop_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            if (start <= 0 || end <= start) return@mapNotNull null
            GuideProgram(start, end, guideText(row.field("title")), guideText(row.field("description")),
                row.field("start")?.let(::archiveStart), row.field("has_archive") == "1", row.programGenre())
        }
        normalizedPrograms(programs)
    }

    // Only reusable artwork addresses belong in the unencrypted lineup cache.
    private fun logoUrl(raw: String?): ChannelLogo? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val url = base.resolve(value) ?: return null
        if (url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) return null
        // Signed artwork can be displayed for this session. Keep its query and provider
        // credentials out of the lineup and Coil disk caches.
        val reusable = url.query == null && url.pathSegments.none { it == password || it == username }
        return ChannelLogo(url.toString(), reusable)
    }

    suspend fun guideLineup(): GuideLineup {
        val url = apiUrl().addQueryParameter("action", "get_live_streams").build()
        return readResponse(url) { source ->
            val reader = JsonReader(source.inputStream().reader(Charsets.UTF_8))
            val channels = linkedMapOf<Long, LiveChannel>()
            val ids = mutableMapOf<Long, String>()
            val logos = mutableMapOf<Long, ChannelLogo>()
            reader.beginArray()
            while (reader.hasNext()) {
                reader.beginObject()
                var streamId: Long? = null
                var channelName: String? = null
                var groupId: String? = null
                var guideId: String? = null
                var icon: String? = null
                var archive: String? = null
                var days: String? = null
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    when (reader.peek()) {
                        JsonToken.STRING, JsonToken.NUMBER -> when (name) {
                            "stream_id" -> streamId = reader.nextString().toLongOrNull()
                            "name" -> channelName = reader.nextString()
                            "category_id" -> groupId = reader.nextString()
                            "stream_icon" -> icon = reader.nextString()
                            "tv_archive" -> archive = reader.nextString()
                            "tv_archive_duration" -> days = reader.nextString()
                            "epg_channel_id" -> guideId = reader.nextString().trim()
                            else -> reader.skipValue()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (streamId != null && streamId > 0) {
                    if (!channelName.isNullOrBlank()) {
                        channels.putIfAbsent(streamId, LiveChannel(streamId, channelName,
                            archiveDays = archiveDays(archive, days), groupId = groupId))
                    }
                    if (!guideId.isNullOrBlank()) ids[streamId] = guideId
                    logoUrl(icon)?.let { logos[streamId] = it }
                }
            }
            reader.endArray()
            GuideLineup(ids, logos, channels.values.toList())
        }
    }

    suspend fun loadXmlGuide(index: XmlGuideIndex, now: Long): ByteArray =
        readResponse(apiUrl("xmltv.php").build()) { it.readGuide(index, now) }

    // Reuse connection and timeout settings, never provider authentication or cached responses.
    private val externalHttp by lazy {
        http.newBuilder().authenticator(Authenticator.NONE).cookieJar(CookieJar.NO_COOKIES).cache(null).build()
    }

    suspend fun loadExternalGuide(source: EpgSource, index: XmlGuideIndex, now: Long): ByteArray {
        val url = source.externalUrl()?.takeIf { source.enabled } ?: throw ProviderFailure(ProviderProblem.ADDRESS)
        return try {
            readResponse(url, fresh = true, client = externalHttp) { it.readGuide(index, now) }
        } catch (_: ProviderFailure) {
            // A rejected feed key says nothing about the playlist's Xtream login.
            throw ProviderFailure(ProviderProblem.PROVIDER)
        }
    }

    // OkHttp normally decodes Content-Encoding. A .gz file can also be served
    // directly with any MIME type. Bound expanded input inside XmlGuideIndex.
    private fun BufferedSource.readGuide(index: XmlGuideIndex, now: Long): ByteArray {
        val stream = if (rangeEquals(0, gzipSignature)) GZIPInputStream(inputStream()) else inputStream()
        return stream.use { index.build(it, now) }
    }

    private fun apiUrl(script: String = "player_api.php") = endpoint().addPathSegment(script)
        .addQueryParameter("username", username).addQueryParameter("password", password)

    fun streamUrl(channel: LiveChannel, hls: Boolean = false): HttpUrl = endpoint()
        .addPathSegment("live").addPathSegment(username).addPathSegment(password)
        .addPathSegment(if (hls) "${channel.id}.m3u8" else "${channel.id}.ts").build()

    fun replayUrl(channel: LiveChannel, program: GuideProgram): HttpUrl {
        val minutes = (program.end - program.start + 59) / 60
        return endpoint().addPathSegment("timeshift").addPathSegment(username).addPathSegment(password)
            .addPathSegment(minutes.toString()).addPathSegment(requireNotNull(program.archiveStart))
            .addPathSegment("${channel.id}.ts").build()
    }

    private suspend fun rows(action: String, group: String? = null): List<JsonObject> =
        (request(action, group) as? JsonArray)?.filterIsInstance<JsonObject>()
            ?: throw ProviderFailure(ProviderProblem.PROVIDER)

    private suspend fun request(action: String? = null, group: String? = null, streamId: Long? = null): JsonElement {
        val url = apiUrl()
        if (action != null) url.addQueryParameter("action", action)
        if (group != null) url.addQueryParameter("category_id", group)
        if (streamId != null) url.addQueryParameter("stream_id", streamId.toString())
        return readResponse(url.build()) { it.json(12L * 1024 * 1024) }
    }

    private fun BufferedSource.json(maxBytes: Long): JsonElement {
        if (request(maxBytes + 1)) throw ProviderFailure(ProviderProblem.PROVIDER)
        return Json.parseToJsonElement(readUtf8())
    }

    private suspend fun <T> readResponse(
        url: HttpUrl,
        fresh: Boolean = false,
        client: OkHttpClient = http,
        parse: (BufferedSource) -> T,
    ): T {
        val request = Request.Builder().url(url)
        if (fresh) request.cacheControl(CacheControl.Builder().noCache().noStore().build())
        val call = client.newCall(request.build())
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(ProviderFailure(ProviderProblem.PROVIDER))
                }

                override fun onResponse(call: Call, response: Response) {
                    // Do not propagate HTTP exceptions, provider bodies or request URLs to diagnostics.
                    val result = response.use {
                        try {
                            if (it.code == 401 || it.code == 403) throw ProviderFailure(ProviderProblem.LOGIN)
                            if (!it.isSuccessful) throw ProviderFailure(ProviderProblem.PROVIDER)
                            val source = it.body?.source() ?: throw ProviderFailure(ProviderProblem.PROVIDER)
                            Result.success(parse(source))
                        } catch (failure: ProviderFailure) {
                            Result.failure(failure)
                        } catch (_: Exception) {
                            Result.failure(ProviderFailure(ProviderProblem.PROVIDER))
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
    }
}

private fun guideText(value: String?): String {
    val raw = value?.trim().orEmpty()
    return try {
        val decoded = Base64.getDecoder().decode(raw).toString(Charsets.UTF_8)
        if (decoded.any { it == '\uFFFD' || (it.isISOControl() && !it.isWhitespace()) }) raw else decoded.trim()
    } catch (_: IllegalArgumentException) {
        raw
    }
}

private val gzipSignature = byteArrayOf(0x1f, 0x8b.toByte()).toByteString()
