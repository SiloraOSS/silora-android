package org.siloserver.silo.tv.ui.screens.livetv

import android.content.SharedPreferences
import java.io.File
import org.siloserver.silo.common.store.LiveTvLineupFiles
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.encodeUtf8
import org.siloserver.silo.network.AndroidServerRegistry.Companion.accountScopedKey
import org.siloserver.silo.network.IdentityTransitionBarrier

internal data class ProviderLogin(val address: String, val username: String, val password: String) {
    override fun toString() = "ProviderLogin(redacted)"

    fun provider() = XtreamProvider(address, username, password)

    // Stream ids belong to a lineup. A password rotation keeps favorites, while a
    // different endpoint or subscription can reuse those same numeric ids.
    fun lineupKey(): String {
        val endpoint = address.trim().toHttpUrl().toString().trimEnd('/').removeSuffix("/player_api.php")
        return Json.encodeToString(listOf(endpoint, username)).encodeUtf8().sha256().hex()
    }
}

internal data class LivePlaylist(
    val login: ProviderLogin,
    val name: String = login.address.toHttpUrl().host,
    val enabled: Boolean = true,
) {
    val key = login.lineupKey()
    override fun toString() = "LivePlaylist(redacted)"
}

internal class LiveTvStorageFailure : IOException("Live TV settings unavailable")

internal const val LIVE_HISTORY_LIMIT = 20

/** Uses the encrypted account slot that the Silo registry erases on sign-out or server removal. */
internal class LiveTvStore(
    private val preferences: SharedPreferences,
    filesDir: File,
    serverId: String,
    accountId: String,
    private val profileId: String,
    private val transitions: IdentityTransitionBarrier,
    private val generation: Long,
) {
    private val prefix = accountScopedKey(serverId, accountId, "live_tv.v1.")
    private val cache = LiveTvLineupFiles(filesDir, serverId, accountId)
    private val loginKey = prefix + "login"
    private val playlistsKey = prefix + "playlists"

    // Guide controls are shared across subscriptions for this profile on this TV.
    private val helpKey = prefix + "guide_help." + profileId

    suspend fun guideHelpDismissed() = access { preferences.getBoolean(helpKey, false) }

    suspend fun dismissGuideHelp() = access {
        if (!preferences.edit().putBoolean(helpKey, true).commit()) throw LiveTvStorageFailure()
    }

    fun visitKey(login: ProviderLogin) = "${prefix}visit.${login.lineupKey()}.$profileId.$generation"

    suspend fun awaitIdentityChange() {
        transitions.generation.first { it != generation }
    }

    suspend fun playlists(): List<LivePlaylist> = access { readPlaylists() }

    private fun readPlaylists(): List<LivePlaylist> {
        preferences.getString(playlistsKey, null)?.let { json ->
            return Json.decodeFromString<List<Map<String, String>>>(json).map { item ->
                LivePlaylist(
                    ProviderLogin(item.getValue("address"), item.getValue("username"), item.getValue("password")),
                    item.getValue("name"),
                    item.getValue("enabled").toBooleanStrict(),
                )
            }
        }
        val legacy = preferences.getString(loginKey, null) ?: return emptyList()
        val fields = Json.decodeFromString<List<String>>(legacy)
        require(fields.size == 3)
        val migrated = listOf(LivePlaylist(ProviderLogin(fields[0], fields[1], fields[2])))
        // Replace the legacy slot in the same encrypted edit. All lineup keys stay valid.
        writePlaylists(migrated)
        return migrated
    }

    suspend fun savePlaylists(previous: List<LivePlaylist>, updated: List<LivePlaylist>) = access {
        // A delayed credential check must never overwrite a newer edit.
        if (readPlaylists() != previous) throw LiveTvStorageFailure()
        require(updated.size >= previous.size)
        require(updated.distinctBy { it.key }.size == updated.size)
        require(updated.none { it.name.isBlank() })
        writePlaylists(updated)
    }

    suspend fun removePlaylist(previous: List<LivePlaylist>, playlist: LivePlaylist) = access {
        if (readPlaylists() != previous || playlist !in previous) throw LiveTvStorageFailure()
        val updated = previous - playlist
        writePlaylists(updated, removed = playlist.key)
        cache.removeLineup(playlist.key)
        updated
    }

    private fun writePlaylists(playlists: List<LivePlaylist>, removed: String? = null) {
        val rows = playlists.map {
            mapOf(
                "address" to it.login.address, "username" to it.login.username, "password" to it.login.password,
                "name" to it.name, "enabled" to it.enabled.toString(),
            )
        }
        val edit = preferences.edit().putString(playlistsKey, Json.encodeToString(rows)).remove(loginKey)
        if (removed != null) {
            val scopes = listOf("favorites", "history", "order").map { "$prefix$it.$removed." }
            for (key in preferences.all.keys) {
                if (scopes.any { key.startsWith(it) }) edit.remove(key)
            }
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    // Lineup files are disposable. A local cache failure must never prevent a provider refresh.
    private suspend fun <T> cacheAccess(block: () -> T): T? = try {
        access(block)
    } catch (_: LiveTvStorageFailure) {
        null
    }

    suspend fun cachedGroups(login: ProviderLogin) = cacheAccess {
        cache.read(login.lineupKey(), null)?.map { LiveGroup(it.key, it.value) }
    }

    suspend fun cacheGroups(login: ProviderLogin, groups: List<LiveGroup>) = cacheAccess {
        cache.write(login.lineupKey(), null, groups.associate { it.id to it.name })
    }

    suspend fun cachedChannels(login: ProviderLogin, group: LiveGroup? = null) = cacheAccess {
        val key = login.lineupKey()
        val rows = if (group == null) cache.readAllChannels(key) else cache.read(key, group.id)
        rows?.mapNotNull { (id, name) ->
            id.toLongOrNull()?.let { LiveChannel(it, name) }
        }
    }

    suspend fun cacheChannels(login: ProviderLogin, group: LiveGroup, channels: List<LiveChannel>) = cacheAccess {
        val key = login.lineupKey()
        cache.write(key, group.id, channels.associate { it.id.toString() to it.name })
        // A group refresh may succeed even when the full catalog is unavailable.
        val saved = cache.readLogos(key).orEmpty()
        val changes = channels.filter { saved[it.id.toString()] != it.logo?.takeIf(ChannelLogo::reusable)?.url }
        if (changes.isNotEmpty()) {
            val updated = saved.toMutableMap()
            for (channel in changes) {
                val url = channel.logo?.takeIf(ChannelLogo::reusable)?.url
                if (url == null) updated.remove(channel.id.toString()) else updated[channel.id.toString()] = url
            }
            cache.writeLogos(key, updated)
        }
    }

    suspend fun cachedLogos(login: ProviderLogin) = cacheAccess {
        cache.readLogos(login.lineupKey()).orEmpty().mapNotNull { (id, url) ->
            id.toLongOrNull()?.let { it to ChannelLogo(url) }
        }.toMap()
    }.orEmpty()

    suspend fun cacheAllChannels(login: ProviderLogin, channels: List<LiveChannel>) = cacheAccess {
        cache.writeAllChannels(login.lineupKey(), channels.associate { it.id.toString() to it.name })
    }

    suspend fun cacheLogos(login: ProviderLogin, logos: Map<Long, ChannelLogo>) = cacheAccess {
        cache.writeLogos(login.lineupKey(), logos.entries.mapNotNull { (id, logo) ->
            if (logo.reusable) id.toString() to logo.url else null
        }.toMap())
    }

    private fun favoritesKey(login: ProviderLogin) = prefix + "favorites." + login.lineupKey() + "." + profileId

    private fun orderKey(login: ProviderLogin, category: String) =
        prefix + "order." + login.lineupKey() + "." + Json.encodeToString(listOf(profileId, category))

    suspend fun channelOrder(login: ProviderLogin, category: String): List<Long> = access {
        preferences.getString(orderKey(login, category), null)?.let { Json.decodeFromString<List<Long>>(it) }.orEmpty()
    }

    suspend fun saveChannelOrder(login: ProviderLogin, category: String, channels: List<LiveChannel>) = access {
        val order = channels.map { it.id }
        if (!preferences.edit().putString(orderKey(login, category), Json.encodeToString(order)).commit()) {
            throw LiveTvStorageFailure()
        }
        order
    }

    private fun historyKey(login: ProviderLogin) = prefix + "history." + login.lineupKey() + "." + profileId

    // Persist only ordered IDs and display names. Resolve artwork from the lineup
    // on each visit so signed image URLs and replay addresses never enter history.
    private fun readHistory(key: String): List<Pair<Long, String>> =
        preferences.getString(key, null)?.let { Json.decodeFromString<List<Pair<Long, String>>>(it) } ?: emptyList()

    suspend fun recentChannels(login: ProviderLogin) = access {
        readHistory(historyKey(login)).map { (id, name) -> LiveChannel(id, name) }
    }

    suspend fun recordChannel(login: ProviderLogin, channel: LiveChannel) = access {
        val key = historyKey(login)
        val previous = readHistory(key)
        val entry = channel.id to channel.name
        val updated = listOf(entry) + previous.filterNot { it.first == channel.id }.take(LIVE_HISTORY_LIMIT - 1)
        if (updated != previous && !preferences.edit().putString(key, Json.encodeToString(updated)).commit()) {
            throw LiveTvStorageFailure()
        }
        updated.map { (id, name) -> LiveChannel(id, name) }
    }

    private fun readFavorites(key: String): Map<Long, String> =
        preferences.getString(key, null)?.let { Json.decodeFromString<Map<Long, String>>(it) } ?: emptyMap()

    suspend fun favorites(login: ProviderLogin) = access { readFavorites(favoritesKey(login)) }

    suspend fun toggle(login: ProviderLogin, channel: LiveChannel) =
        updateFavorites(login, listOf(channel)) { _, favorite -> !favorite }

    suspend fun saveFavorites(login: ProviderLogin, draft: GuideEditor.Favorites) =
        updateFavorites(login, draft.channels) { id, favorite ->
            if (id in draft.changes) draft.checked(id) else favorite
        }

    private suspend fun updateFavorites(
        login: ProviderLogin,
        channels: List<LiveChannel>,
        shouldKeep: (Long, Boolean) -> Boolean,
    ) = access {
        val key = favoritesKey(login)
        val updated = readFavorites(key).toMutableMap()
        for (channel in channels) {
            val id = channel.id
            val favorite = id in updated
            if (shouldKeep(id, favorite)) {
                if (!favorite) updated[id] = channel.name
            } else {
                updated.remove(id)
            }
        }
        val edit = preferences.edit().putString(key, Json.encodeToString(updated))
        // A removed favorite should be appended if it is added back later.
        val orderKey = orderKey(login, "favorites")
        preferences.getString(orderKey, null)?.let { saved ->
            val order = Json.decodeFromString<List<Long>>(saved)
            val retained = order.filter { it in updated }
            if (retained.size != order.size) edit.putString(orderKey, Json.encodeToString(retained))
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
        updated.toMap()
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
