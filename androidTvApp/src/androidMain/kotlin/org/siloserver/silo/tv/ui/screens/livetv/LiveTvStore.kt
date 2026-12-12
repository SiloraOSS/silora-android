package org.siloserver.silo.tv.ui.screens.livetv

import android.content.SharedPreferences
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.encodeUtf8
import org.siloserver.silo.network.AndroidServerRegistry.Companion.accountScopedKey
import org.siloserver.silo.network.IdentityTransitionBarrier

// An ordinary class keeps the password out of generated toString output.
internal class ProviderLogin(val address: String, val username: String, val password: String) {
    fun provider() = XtreamProvider(address, username, password)

    // Stream ids belong to a lineup. A password rotation keeps favorites, while a
    // different endpoint or subscription can reuse those same numeric ids.
    fun lineupKey(): String {
        val endpoint = address.trim().toHttpUrl().toString().trimEnd('/').removeSuffix("/player_api.php")
        return Json.encodeToString(listOf(endpoint, username)).encodeUtf8().sha256().hex()
    }
}

internal class LiveTvStorageFailure : IOException("Live TV settings unavailable")

/** Uses the encrypted account slot that the Silo registry erases on sign-out or server removal. */
internal class LiveTvStore(
    private val preferences: SharedPreferences,
    serverId: String,
    accountId: String,
    private val profileId: String,
    private val transitions: IdentityTransitionBarrier,
    private val generation: Long,
) {
    private val prefix = accountScopedKey(serverId, accountId, "live_tv.v1.")
    private val loginKey = prefix + "login"

    suspend fun login(): ProviderLogin? = access {
        preferences.getString(loginKey, null)?.let {
            val fields = Json.decodeFromString<List<String>>(it)
            require(fields.size == 3)
            ProviderLogin(fields[0], fields[1], fields[2])
        }
    }

    suspend fun save(login: ProviderLogin) = access {
        val value = Json.encodeToString(listOf(login.address, login.username, login.password))
        if (!preferences.edit().putString(loginKey, value).commit()) throw LiveTvStorageFailure()
    }

    private fun favoritesKey(login: ProviderLogin) = prefix + "favorites." + login.lineupKey() + "." + profileId

    private fun readFavorites(key: String): Map<Long, String> =
        preferences.getString(key, null)?.let { Json.decodeFromString<Map<Long, String>>(it) } ?: emptyMap()

    suspend fun favorites(login: ProviderLogin) = access { readFavorites(favoritesKey(login)) }

    suspend fun toggle(login: ProviderLogin, channel: LiveChannel) = access {
        val key = favoritesKey(login)
        val current = readFavorites(key)
        val updated = if (channel.id in current) current - channel.id else current + (channel.id to channel.name)
        if (!preferences.edit().putString(key, Json.encodeToString(updated)).commit()) throw LiveTvStorageFailure()
        updated
    }

    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        // Serializing reads and writes with sign-out prevents a late provider response
        // from recreating an account's encrypted slot after the registry has erased it.
        try {
            val result = transitions.withCurrentGeneration(generation) { Result.success(block()) }
                ?: throw CancellationException("Silo identity changed")
            result.getOrThrow()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            throw LiveTvStorageFailure()
        }
    }
}
