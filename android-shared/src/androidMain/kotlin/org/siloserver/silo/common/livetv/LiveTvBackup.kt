package org.siloserver.silo.common.livetv

import java.nio.charset.CharacterCodingException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

const val MAX_LIVE_TV_BACKUP_BYTES = 8 * 1024 * 1024

enum class LiveTvBackupCategory {
    Playlists, Favorites, ChannelOrder, Groups, HiddenChannels, Names, Epg, Schedules, Guide, Playback, Shortcuts,
}

internal class BackupSession(
    val owner: LiveTvStore,
    val before: Map<String, *>,
    val backup: LiveTvBackup,
    val incoming: List<LivePlaylist>,
    val device: LiveTvBackupDevice?,
    val deviceBefore: LiveTvBackupSettings?,
) {
    val available = buildSet {
        add(LiveTvBackupCategory.Playlists)
        add(LiveTvBackupCategory.Favorites)
        add(LiveTvBackupCategory.ChannelOrder)
        if (backup.version >= 3) add(LiveTvBackupCategory.Groups)
        if (backup.version >= 4) add(LiveTvBackupCategory.Names)
        if (backup.version >= 5) add(LiveTvBackupCategory.HiddenChannels)
        if (backup.version >= 2) {
            add(LiveTvBackupCategory.Epg)
            add(LiveTvBackupCategory.Schedules)
        }
        if (backup.settings != null && device != null) {
            add(LiveTvBackupCategory.Guide)
            add(LiveTvBackupCategory.Playback)
            if (backup.settings.includesTvControls) add(LiveTvBackupCategory.Shortcuts)
        }
        // Applies even to older files without a device settings block.
        if (device != null) removeAll(device.unsupportedCategories)
    }
}

/** A confirmation belongs only to the store and destination state that created it. */
class LiveTvBackupPreview internal constructor(
    val newPlaylistNames: List<String>,
    val existingPlaylistNames: List<String>,
    val favorites: Int,
    val orders: Int,
    val skippedPlaylistNames: List<String>,
    val selected: Set<LiveTvBackupCategory>,
    internal val session: BackupSession,
    internal val changes: Map<String, Any?>,
    internal val settingsChange: LiveTvSettingsChange?,
    internal val obsoleteGuides: Map<String, List<EpgSource>>,
    // Matching readers can hold old assignments, source indexes and update timers.
    val changedGuides: Set<String>,
) {
    val available get() = session.available
    val canRestore get() = changes.isNotEmpty() || settingsChange != null
    val needsRewindFolder get() = LiveTvBackupCategory.Playback in selected &&
        session.backup.settings?.needsRewindFolder == true
    val preloadsReplay get() = LiveTvBackupCategory.Playback in selected &&
        session.backup.settings?.playback?.preloadNextReplay == true
    val newPlaylists get() = newPlaylistNames.size
    val existingPlaylists get() = existingPlaylistNames.size
}

// The portable format is deliberately independent of SharedPreferences. Global rows
// use (playlist index, stream ID), never a caller-provided preference or lineup key.
@Serializable
internal class LiveTvBackup(
    val version: Int,
    val playlists: List<BackupPlaylist>,
    val allChannels: List<Pair<Int, Long>>,
    val allFavorites: List<Pair<Int, Long>>,
    val settings: LiveTvBackupSettings? = null,
    val combinedGroups: ChannelGroupLayout? = null,
    val combinedNames: LiveNameOverrides? = null,
) {
    fun validatedPlaylists(): List<LivePlaylist> {
        require(version in 1..5 && playlists.size in 1..256)
        require((version >= 5) == playlists.any { !it.groups?.hiddenChannels.isNullOrEmpty() })
        require(version >= 2 || settings == null)
        if (version < 3) require(combinedGroups == null) else requireNotNull(combinedGroups).validate(combined = true)
        if (version < 4) require(combinedNames == null) else requireNotNull(combinedNames).validate(combined = true)
        settings?.validate()
        for (row in playlists) {
            if (version == 1) require(row.epg == null) else requireNotNull(row.epg).validate()
            if (version < 3) require(row.groups == null) else requireNotNull(row.groups).validate(combined = false)
            if (version < 4) require(row.names == null) else requireNotNull(row.names).validate(combined = false)
        }
        val items = playlists.map { it.validatedPlaylist() }
        require(items.distinctBy { it.key }.size == items.size)
        for (order in listOf(allChannels, allFavorites)) {
            require(order.size <= 200_000 && order.toSet().size == order.size)
            for ((index, id) in order) {
                require(index in playlists.indices && id > 0)
                if (order === allFavorites) require(id in playlists[index].favorites)
            }
        }
        return items
    }

    fun encode(): ByteArray {
        validatedPlaylists()
        val bytes = Json.encodeToString(this).encodeToByteArray()
        if (bytes.size > MAX_LIVE_TV_BACKUP_BYTES) {
            bytes.fill(0)
            throw LiveTvStorageFailure()
        }
        return bytes
    }

    companion object {
        fun decode(bytes: ByteArray): LiveTvBackup {
            require(bytes.size in 1..MAX_LIVE_TV_BACKUP_BYTES)
            // Decoder messages can include the offending input, including credentials.
            try {
                return Json.decodeFromString<LiveTvBackup>(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (_: CharacterCodingException) {
                throw IllegalArgumentException("Invalid Live TV backup")
            } catch (_: RuntimeException) {
                throw IllegalArgumentException("Invalid Live TV backup")
            }
        }
    }
}

@Serializable
internal class BackupPlaylist(
    val address: String,
    val username: String,
    val password: String,
    val name: String,
    val enabled: Boolean,
    val transport: String,
    val prefixes: String,
    val suffixes: String,
    val favorites: Map<Long, String>,
    val orders: Map<String, List<Long>>,
    val epg: BackupEpg? = null,
    val groups: ChannelGroupLayout? = null,
    val names: LiveNameOverrides? = null,
) {
    fun validatedPlaylist(): LivePlaylist {
        require(name.isNotBlank() && name.length <= 512 && name.none { it.isISOControl() })
        require(address.length <= 4096 && address.none { it.isISOControl() || it == '\\' })
        val base = requireNotNull(address.toHttpUrlOrNull())
        require(base.username.isEmpty() && base.password.isEmpty() && base.query == null && base.fragment == null)
        require(username.isNotBlank() && listOf(username, password).all {
            it.length in 1..4096 && it != "." && it != ".." && it.none { c -> c.isISOControl() }
        })
        val method = requireNotNull(LiveTransport.entries.find { it.name == transport })
        require(prefixes.length <= 16_384 && suffixes.length <= 16_384)
        require(favorites.size <= 100_000 && favorites.all { (id, label) -> id > 0 && label.length <= 4096 })
        require(orders.size <= 4096)
        for ((category, ids) in orders) {
            require(category == "favorites" || category == "all" ||
                (category.startsWith("group-") && category.length in 7..512 && category.none { it.isISOControl() }))
            require(ids.size in 1..200_000 && ids.toSet().size == ids.size)
            require(ids.all { it > 0 && (category != "favorites" || it in favorites) })
        }
        // A manually verified connection budget is local to the destination.
        return LivePlaylist(ProviderLogin(address, username, password), name, enabled,
            transport = method, channelNames = ChannelNames(prefixes, suffixes))
    }
}

/** Keep other playlists' relative positions when importing a subset into a populated account. */
internal fun mergeBackupOrder(
    destination: List<ChannelKey>,
    imported: List<ChannelKey>,
    affected: Set<String>,
): List<ChannelKey> = buildList {
    val rows = imported.iterator()
    for (key in destination) {
        if (key.playlist !in affected) add(key) else if (rows.hasNext()) add(rows.next())
    }
    while (rows.hasNext()) add(rows.next())
}
