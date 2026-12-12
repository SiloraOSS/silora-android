package org.siloserver.silo.tv.ui.screens.livetv

import java.io.IOException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resumeWithException

internal data class LiveGroup(val id: String, val name: String)
internal data class LiveChannel(val id: Long, val name: String)

internal enum class ProviderProblem { ADDRESS, LOGIN, FORMAT, PROVIDER }

internal class ProviderFailure(val problem: ProviderProblem) : IOException(problem.name)

private fun JsonObject.field(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull

/** A route-local provider session. Never pass provider credentials to the Silo HTTP client. */
internal class XtreamProvider(
    address: String,
    private val username: String,
    private val password: String,
    private val http: OkHttpClient = OkHttpClient(),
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

    suspend fun groups(): List<LiveGroup> {
        val account = (request() as? JsonObject)?.get("user_info") as? JsonObject
            ?: throw ProviderFailure(ProviderProblem.LOGIN)
        val status = account.field("status")
        if (account.field("auth") != "1" || (status != null && !status.equals("active", true))) {
            throw ProviderFailure(ProviderProblem.LOGIN)
        }
        val formats = account["allowed_output_formats"] as? JsonArray
        if (!formats.isNullOrEmpty() && formats.none { (it as? JsonPrimitive)?.content == "ts" }) {
            throw ProviderFailure(ProviderProblem.FORMAT)
        }
        return rows("get_live_categories").mapNotNull { row ->
            val id = row.field("category_id") ?: return@mapNotNull null
            row.field("category_name")?.let { LiveGroup(id, it) }
        }.distinctBy { it.id }
    }

    suspend fun channels(group: LiveGroup): List<LiveChannel> =
        rows("get_live_streams", group.id).mapNotNull { row ->
            val id = row.field("stream_id")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            row.field("name")?.let { LiveChannel(id, it) }
        }.distinctBy { it.id }

    fun streamUrl(channel: LiveChannel): HttpUrl = endpoint()
        .addPathSegment("live").addPathSegment(username).addPathSegment(password)
        .addPathSegment("${channel.id}.ts").build()

    private suspend fun rows(action: String, group: String? = null): List<JsonObject> =
        (request(action, group) as? JsonArray)?.filterIsInstance<JsonObject>()
            ?: throw ProviderFailure(ProviderProblem.PROVIDER)

    private suspend fun request(action: String? = null, group: String? = null): JsonElement {
        val url = endpoint().addPathSegment("player_api.php")
            .addQueryParameter("username", username).addQueryParameter("password", password)
        if (action != null) url.addQueryParameter("action", action)
        if (group != null) url.addQueryParameter("category_id", group)
        val call = http.newCall(Request.Builder().url(url.build()).build())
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
                            if (source.request(12L * 1024 * 1024 + 1)) throw ProviderFailure(ProviderProblem.PROVIDER)
                            Result.success(Json.parseToJsonElement(source.readUtf8()))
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
