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
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.siloserver.silo.network.AndroidServerRegistry.Companion.accountScopedKey
import org.siloserver.silo.network.IdentityTransitionBarrier

/** How a saved source is reached: an Xtream Codes login ([ProviderLogin]) or a House Tuner server. */
internal sealed interface SourceLogin {
    /** Identifies the source's lineup. Stream IDs, favorites and caches are keyed by it. */
    fun lineupKey(): String

    fun defaultName(): String
}

internal data class ProviderLogin(val address: String, val username: String, val password: String) : SourceLogin {
    override fun toString() = "ProviderLogin(redacted)"

    fun provider() = XtreamProvider(address, username, password)

    override fun defaultName(): String = address.toHttpUrl().host

    // Stream ids belong to a lineup. A password rotation keeps favorites, while a
    // different endpoint or subscription can reuse those same numeric ids.
    override fun lineupKey(): String {
        val endpoint = address.trim().toHttpUrl().toString().trimEnd('/').removeSuffix("/player_api.php")
        return Json.encodeToString(listOf(endpoint, username)).encodeUtf8().sha256().hex()
    }
}

internal data class LivePlaylist(
    val login: SourceLogin,
    val name: String = login.defaultName(),
    val enabled: Boolean = true,
) {
    val key = login.lineupKey()
    override fun toString() = "LivePlaylist(redacted)"
}

internal class LiveTvStorageFailure : IOException("Live TV settings unavailable")

internal const val LIVE_HISTORY_LIMIT = 20

private const val HOUSE_TUNER_KIND = "house_tuner"

internal data class EpgAssignment(val streamId: Long, val guideId: String?, val name: String)

/** Uses the encrypted account slot that the Silo registry erases on sign-out or server removal. */
internal class LiveTvStore(
    private val preferences: SharedPreferences,
    filesDir: File,
    serverId: String,
    accountId: String,
    private val profileId: String,
    private val transitions: IdentityTransitionBarrier,
    private val generation: Long,
    /** The Silo profile's name, so a House Tuner admin can tell this profile's device apart. */
    val profileName: String? = null,
) {
    private val prefix = accountScopedKey(serverId, accountId, "live_tv.v1.")
    private val cache = LiveTvLineupFiles(filesDir, serverId, accountId)
    private val loginKey = prefix + "login"
    private val playlistsKey = prefix + "playlists"
    private val historyKey = prefix + "recents." + profileId
    private val categoryPrefix = prefix + "guide_category."
    private val epgPrefix = prefix + "epg."

    // Guide controls are shared across subscriptions for this profile on this TV.
    private val helpKey = prefix + "guide_help." + profileId

    suspend fun guideHelpDismissed() = access { preferences.getBoolean(helpKey, false) }

    suspend fun dismissGuideHelp() = access {
        if (!preferences.edit().putBoolean(helpKey, true).commit()) throw LiveTvStorageFailure()
    }

    suspend fun guideCategory() = access { preferences.getString(categoryPrefix + profileId, null) }

    suspend fun saveGuideCategory(key: String) = access {
        if (!preferences.edit().putString(categoryPrefix + profileId, key).commit()) throw LiveTvStorageFailure()
    }

    // The provider's guide is shared by every profile using this subscription.
    private fun readAssignments(playlist: String): Map<Long, EpgAssignment> {
        val json = preferences.getString(epgPrefix + playlist, null) ?: return emptyMap()
        return Json.decodeFromString<Map<Long, Triple<Long, String?, String>>>(json)
            .mapValues { (_, row) -> EpgAssignment(row.first, row.second, row.third) }
    }

    suspend fun epgAssignments(playlist: String) = access { readAssignments(playlist) }

    suspend fun assignEpg(target: ChannelKey, source: EpgAssignment?) = access {
        if (readPlaylists().none { it.key == target.playlist }) throw LiveTvStorageFailure()
        val updated = readAssignments(target.playlist).toMutableMap()
        if (source == null) updated.remove(target.id) else updated[target.id] = source
        val key = epgPrefix + target.playlist
        val edit = preferences.edit()
        if (updated.isEmpty()) edit.remove(key) else {
            val rows = updated.mapValues { (_, row) -> Triple(row.streamId, row.guideId, row.name) }
            edit.putString(key, Json.encodeToString(rows))
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
        updated
    }

    fun visitKey(login: SourceLogin) = "${prefix}visit.${login.lineupKey()}.$profileId.$generation"

    suspend fun awaitIdentityChange() {
        transitions.generation.first { it != generation }
    }

    suspend fun hasEnabledPlaylist(): Boolean = access { readPlaylists().any { it.enabled } }

    suspend fun playlists(): List<LivePlaylist> = access {
        val saved = readPlaylists()
        // Seed the two new global views once from the profile's old guide.
        val migrated = prefix + "global_order_seeded." + profileId
        val first = saved.firstOrNull { it.enabled }
        if (first != null && !preferences.contains(migrated)) {
            val edit = preferences.edit().putBoolean(migrated, true)
            for (category in listOf("favorites", "all")) {
                val old = readOrder(first.key, category)
                val key = orderKey(null, category)
                if (old.isNotEmpty() && !preferences.contains(key)) edit.putString(key, encodeGlobal(old))
            }
            if (!edit.commit()) throw LiveTvStorageFailure()
        }
        saved
    }

    private fun readPlaylists(): List<LivePlaylist> {
        preferences.getString(playlistsKey, null)?.let { json ->
            return Json.decodeFromString<List<Map<String, String>>>(json).map { item ->
                val login = when (item["kind"]) {
                    null -> ProviderLogin(item.getValue("address"), item.getValue("username"), item.getValue("password"))
                    HOUSE_TUNER_KIND -> HouseTunerLogin(item.getValue("server"),
                        requireNotNull(item.getValue("certificate").decodeBase64()))
                    else -> throw IllegalStateException("Unknown Live TV source")
                }
                LivePlaylist(login, item.getValue("name"), item.getValue("enabled").toBooleanStrict())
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

    private fun encodePlaylist(playlist: LivePlaylist): Map<String, String> {
        val login = when (val login = playlist.login) {
            is ProviderLogin -> mapOf("address" to login.address, "username" to login.username, "password" to login.password)
            is HouseTunerLogin -> mapOf(
                "kind" to HOUSE_TUNER_KIND, "server" to login.server, "certificate" to login.certificate.base64())
        }
        return login + mapOf("name" to playlist.name, "enabled" to playlist.enabled.toString())
    }

    private fun writePlaylists(playlists: List<LivePlaylist>, removed: String? = null) {
        val rows = playlists.map { encodePlaylist(it) }
        val edit = preferences.edit().putString(playlistsKey, Json.encodeToString(rows)).remove(loginKey)
        if (removed != null) {
            edit.remove(epgPrefix + removed)
            val scopes = listOf("favorites", "history", "order", "house_tuner").map { "$prefix$it.$removed." }
            for (key in preferences.all.keys) {
                if (key.startsWith("${prefix}house_tuner.$removed.")) keepDevice(edit, removed, key.removePrefix("${prefix}house_tuner.$removed."))
                if (scopes.any { key.startsWith(it) }) edit.remove(key)
                if (key.startsWith(categoryPrefix) && preferences.getString(key, null)?.startsWith("$removed:") == true) {
                    edit.remove(key)
                }
                if (key.startsWith(prefix + "recents.")) {
                    val history = readHistory(key)
                    val retained = history.filterNot { it.playlist == removed }
                    if (retained.size != history.size) edit.putString(key, encodeHistory(retained))
                }
                if (key.startsWith(prefix + "order.global.")) {
                    val order = decodeGlobal(preferences.getString(key, null) ?: continue)
                    val retained = order.filterNot { it.playlist == removed }
                    if (retained.size != order.size) edit.putString(key, encodeGlobal(retained))
                }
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

    suspend fun cachedGroups(login: SourceLogin) = cacheAccess {
        cache.read(login.lineupKey(), null)?.map { LiveGroup(it.key, it.value) }
    }

    suspend fun cacheGroups(login: SourceLogin, groups: List<LiveGroup>) = cacheAccess {
        cache.write(login.lineupKey(), null, groups.associate { it.id to it.name })
    }

    suspend fun cachedSchedule(key: ChannelKey) = cacheAccess {
        val saved = cache.readSchedule(key.playlist, key.id) ?: return@cacheAccess null
        if (clockSeconds() - saved.refreshed !in 0 until 86_400L) return@cacheAccess null
        GuideSchedules.Entry(saved.programs.map {
            GuideProgram(it.start, it.end, it.title, it.description, it.archiveStart, it.hasArchive)
        }, saved.refreshed, partial = saved.partial)
    }

    suspend fun cacheSchedule(key: ChannelKey, entry: GuideSchedules.Entry) = cacheAccess {
        if (readPlaylists().none { it.key == key.playlist }) return@cacheAccess
        val programs = entry.programs.map {
            LiveTvLineupFiles.Program(it.start, it.end, it.title, it.description, it.archiveStart, it.hasArchive)
        }
        cache.writeSchedule(key.playlist, key.id, LiveTvLineupFiles.Schedule(entry.refreshed, programs))
    }

    suspend fun clearSchedules(playlist: LivePlaylist) = cacheAccess { cache.clearSchedules(playlist.key) }

    suspend fun cachedGuideTitles(playlist: String): GuideTitleSnapshot? {
        val bytes = cacheAccess { cache.readGuideTitles(playlist) } ?: return null
        return withContext(Dispatchers.Default) { GuideTitleSnapshot.decode(bytes, clockSeconds()) }
    }

    suspend fun cacheGuideTitles(playlist: String, bytes: ByteArray) = cacheAccess {
        if (readPlaylists().any { it.key == playlist }) cache.writeGuideTitles(playlist, bytes)
    }

    suspend fun cachedChannels(login: SourceLogin, group: LiveGroup? = null) = cacheAccess {
        val key = login.lineupKey()
        val rows = if (group == null) cache.readAllChannels(key) else cache.read(key, group.id)
        rows?.mapNotNull { (id, name) ->
            id.toLongOrNull()?.let { LiveChannel(it, name) }
        }
    }

    suspend fun cacheChannels(login: SourceLogin, group: LiveGroup, channels: List<LiveChannel>) = cacheAccess {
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

    suspend fun cachedLogos(login: SourceLogin) = cacheAccess {
        cache.readLogos(login.lineupKey()).orEmpty().mapNotNull { (id, url) ->
            id.toLongOrNull()?.let { it to ChannelLogo(url) }
        }.toMap()
    }.orEmpty()

    suspend fun cacheAllChannels(login: SourceLogin, channels: List<LiveChannel>) = cacheAccess {
        cache.writeAllChannels(login.lineupKey(), channels.associate { it.id.toString() to it.name })
    }

    suspend fun cacheLogos(login: SourceLogin, logos: Map<Long, ChannelLogo>) = cacheAccess {
        cache.writeLogos(login.lineupKey(), logos.entries.mapNotNull { (id, logo) ->
            if (logo.reusable) id.toString() to logo.url else null
        }.toMap())
    }

    // Each Silo profile pairs as its own House Tuner device, under the source it belongs to.
    private fun pairingKey(source: String, profile: String = profileId) = prefix + "house_tuner.$source.$profile"

    suspend fun houseTunerPairing(source: String): HouseTunerPairing? = access { readPairing(source, profileId) }

    private fun readPairing(source: String, profile: String): HouseTunerPairing? {
        val json = preferences.getString(pairingKey(source, profile), null) ?: return null
        val fields = Json.decodeFromString<List<String>>(json)
        require(fields.size == 4)
        return HouseTunerPairing(fields[0], fields[1], fields[2], fields[3])
    }

    // The device ID and claim secret a profile registers with. They outlive the pairing and the
    // source: a new ID would look like a new TV to the server and get around a revoke.
    private fun deviceKey(source: String, profile: String) = prefix + "house_tuner_device.$source.$profile"

    /** This profile's device ID and claim secret for a House Tuner server, the same on every attempt. */
    suspend fun houseTunerDevice(source: String): Pair<String, String> = access {
        val key = deviceKey(source, profileId)
        preferences.getString(key, null)?.let { return@access Json.decodeFromString<Pair<String, String>>(it) }
        val device = readPairing(source, profileId)?.let { it.deviceId to it.claimSecret } ?: HouseTunerPairing.newDevice()
        if (!preferences.edit().putString(key, Json.encodeToString(device)).commit()) throw LiveTvStorageFailure()
        device
    }

    // Pairings saved before the device had its own entry hold the only copy of it.
    private fun keepDevice(edit: SharedPreferences.Editor, source: String, profile: String) {
        if (preferences.contains(deviceKey(source, profile))) return
        val pairing = readPairing(source, profile) ?: return
        edit.putString(deviceKey(source, profile), Json.encodeToString(pairing.deviceId to pairing.claimSecret))
    }

    private fun pairingValue(pairing: HouseTunerPairing) =
        Json.encodeToString(listOf(pairing.deviceId, pairing.claimSecret, pairing.token, pairing.name))

    /** Adds a House Tuner source with the current profile's pairing, in one write. */
    suspend fun addHouseTuner(previous: List<LivePlaylist>, source: LivePlaylist, pairing: HouseTunerPairing) = access {
        if (readPlaylists() != previous || previous.any { it.key == source.key }) throw LiveTvStorageFailure()
        require(source.login is HouseTunerLogin && source.name.isNotBlank())
        val updated = previous + source
        val rows = Json.encodeToString(updated.map { encodePlaylist(it) })
        val edit = preferences.edit().putString(playlistsKey, rows).remove(loginKey)
            .putString(pairingKey(source.key), pairingValue(pairing))
        if (!edit.commit()) throw LiveTvStorageFailure()
        updated
    }

    suspend fun savePairing(source: String, pairing: HouseTunerPairing) = access {
        if (readPlaylists().none { it.key == source && it.login is HouseTunerLogin }) throw LiveTvStorageFailure()
        if (!preferences.edit().putString(pairingKey(source), pairingValue(pairing)).commit()) throw LiveTvStorageFailure()
    }

    /** Drops this profile's token but keeps its device, so the server still knows it. */
    suspend fun forgetPairing(source: String) = access {
        val edit = preferences.edit().remove(pairingKey(source))
        keepDevice(edit, source, profileId)
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    private fun favoritesKey(playlist: String) = prefix + "favorites.$playlist.$profileId"

    private fun orderKey(playlist: String?, category: String) =
        prefix + "order." + (playlist ?: "global") + "." + Json.encodeToString(listOf(profileId, category))

    private fun readOrder(playlist: String?, category: String): List<ChannelKey> {
        val key = orderKey(playlist, category)
        val value = preferences.getString(key, null) ?: return emptyList()
        return if (playlist == null) decodeGlobal(value)
        else Json.decodeFromString<List<Long>>(value).map { ChannelKey(playlist, it) }
    }

    private fun decodeGlobal(value: String) =
        Json.decodeFromString<List<Pair<String, Long>>>(value).map { ChannelKey(it.first, it.second) }

    private fun encodeGlobal(keys: List<ChannelKey>) = Json.encodeToString(keys.map { it.playlist to it.id })

    suspend fun channelOrder(playlist: String?, category: String) = access {
        readOrder(playlist, category)
    }

    suspend fun saveChannelOrder(playlist: String?, category: String, channels: List<LiveChannel>) = access {
        val order = channels.map { it.key }
        val value = if (playlist == null) {
            // A disabled or temporarily unavailable playlist may come back later.
            val visible = order.toHashSet()
            encodeGlobal(order + readOrder(null, category).filterNot { it in visible })
        } else {
            require(order.all { it.playlist == playlist })
            Json.encodeToString(order.map { it.id })
        }
        if (!preferences.edit().putString(orderKey(playlist, category), value).commit()) throw LiveTvStorageFailure()
        order
    }

    // Persist one list per profile. Names are a fallback for offline playlists.
    private fun encodeHistory(rows: List<LiveChannel>) =
        Json.encodeToString(rows.map { Triple(it.playlist, it.id, it.name) })

    private fun readHistory(key: String): List<LiveChannel> {
        val json = preferences.getString(key, null) ?: return emptyList()
        return Json.decodeFromString<List<Triple<String, Long, String>>>(json).map { (playlist, id, name) ->
            LiveChannel(id, name, playlist = playlist)
        }
    }

    private fun profileHistory(): List<LiveChannel> {
        if (preferences.contains(historyKey)) return readHistory(historyKey)
        // 7G had no cross-provider timestamps. Keep each list's order, starting
        // with the first enabled playlist that previously opened in the guide.
        val edit = preferences.edit()
        val previous = buildList {
            for (playlist in readPlaylists().sortedByDescending { it.enabled }) {
                val key = prefix + "history.${playlist.key}.$profileId"
                val json = preferences.getString(key, null) ?: continue
                for ((id, name) in Json.decodeFromString<List<Pair<Long, String>>>(json)) {
                    if (size >= LIVE_HISTORY_LIMIT) break
                    add(LiveChannel(id, name, playlist = playlist.key))
                }
                edit.remove(key)
            }
        }
        if (previous.isNotEmpty() && !edit.putString(historyKey, encodeHistory(previous)).commit()) {
            throw LiveTvStorageFailure()
        }
        return previous
    }

    suspend fun recentChannels(enabled: Set<String>) = access {
        profileHistory().filter { it.playlist in enabled }
    }

    suspend fun recordChannel(channel: LiveChannel) = access {
        require(channel.playlist.isNotEmpty())
        val previous = profileHistory()
        val recent = listOf(channel) + previous.filterNot { it.key == channel.key }.take(LIVE_HISTORY_LIMIT - 1)
        if (!preferences.edit().putString(historyKey, encodeHistory(recent)).commit()) throw LiveTvStorageFailure()
    }

    private fun readFavorites(playlist: String): Map<Long, String> =
        preferences.getString(favoritesKey(playlist), null)?.let { Json.decodeFromString<Map<Long, String>>(it) } ?: emptyMap()

    suspend fun favorites(playlists: Set<String>) = access {
        buildMap {
            for (playlist in playlists) {
                for ((id, name) in readFavorites(playlist)) put(ChannelKey(playlist, id), name)
            }
        }
    }

    suspend fun toggle(channel: LiveChannel) = updateFavorites(listOf(channel)) { _, favorite -> !favorite }

    suspend fun saveFavorites(draft: GuideEditor.Favorites) =
        updateFavorites(draft.channels.filter { it.key in draft.changes }) { key, _ -> draft.checked(key) }

    private suspend fun updateFavorites(
        channels: List<LiveChannel>,
        shouldKeep: (ChannelKey, Boolean) -> Boolean,
    ) = access {
        // One commit for the entire editor, even if the grid spans several providers.
        val edit = preferences.edit()
        val removed = mutableSetOf<ChannelKey>()
        for ((playlist, rows) in channels.groupBy { it.playlist }) {
            require(playlist.isNotEmpty())
            val updated = readFavorites(playlist).toMutableMap()
            for (channel in rows) {
                if (shouldKeep(channel.key, channel.id in updated)) {
                    updated.putIfAbsent(channel.id, channel.name)
                } else {
                    updated.remove(channel.id)
                    removed.add(channel.key)
                }
            }
            edit.putString(favoritesKey(playlist), Json.encodeToString(updated))
            val order = readOrder(playlist, "favorites")
            val retained = order.filter { it.id in updated }
            if (retained.size != order.size) {
                edit.putString(orderKey(playlist, "favorites"), Json.encodeToString(retained.map { it.id }))
            }
        }
        if (removed.isNotEmpty()) {
            val order = readOrder(null, "favorites")
            val retained = order.filterNot { it in removed }
            if (retained.size != order.size) edit.putString(orderKey(null, "favorites"), encodeGlobal(retained))
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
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
