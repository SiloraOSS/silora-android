package org.siloserver.silo.common.livetv

import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.AndroidServerRegistry.Companion.accountScopedKey
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.TokenManager

class LiveTvStorageFailure : IOException("Live TV settings unavailable")
class NoLiveTvPlaylists : IOException("No Live TV playlists")

const val LIVE_HISTORY_LIMIT = 20
// Preserve PM2's on-disk filename, never a URL or user-supplied name.
private val EpgSource.fileKey get() = if (isProvider) "xtream" else "external-$id"
private const val GUIDE_SPACE_RESERVE = 64L * 1024 * 1024

data class EpgAssignment(val streamId: Long, val guideId: String?, val name: String)

enum class InsetCorner(internal val storageId: String) {
    TopRight("top_right"),
    TopLeft("top_left"),
    BottomRight("bottom_right"),
    BottomLeft("bottom_left"),
}

data class TvMultiviewPair(val pip: Boolean = false, val corner: InsetCorner = InsetCorner.TopRight)

/** Uses the encrypted account slot that the Silo registry erases on sign-out or server removal. */
class LiveTvStore(
    private val preferences: SharedPreferences,
    filesDir: File,
    private val serverId: String,
    private val accountId: String,
    private val profileId: String,
    private val transitions: IdentityTransitionBarrier,
    private val generation: Long,
    legacyLiveHls: Boolean = false,
    private val legacyGenreColors: Boolean = false,
) {
    companion object {
        /** Only a signed-in, persistent Silo session may open the account's encrypted settings. */
        suspend fun open(
            preferences: SharedPreferences,
            filesDir: File,
            active: AccountEntry?,
            tokens: TokenManager,
            transitions: IdentityTransitionBarrier,
            generation: Long,
            legacyLiveHls: Boolean = false,
            legacyGenreColors: Boolean = false,
        ): LiveTvStore? {
            // A superseded screen should cancel. A current screen without a login should exit.
            val result = transitions.withCurrentGeneration(generation) {
                val identity = tokens.snapshotCurrentScope()
                val profile = identity?.profileId
                val store = if (active != null && !active.needsSignIn && !profile.isNullOrBlank() &&
                    identity.serverId == active.serverId && identity.accountId == active.localAccountId &&
                    identity.credentialGenerationId == null && !tokens.getAccessToken().isNullOrBlank()
                ) {
                    LiveTvStore(preferences, filesDir, active.serverId, active.localAccountId, profile,
                        transitions, generation, legacyLiveHls, legacyGenreColors)
                } else null
                Result.success(store)
            } ?: throw CancellationException("Silo identity changed")
            return result.getOrThrow()
        }
    }

    // Only rows missing a per-playlist choice inherit the corresponding old device switch.
    private val legacyTransport = if (legacyLiveHls) LiveTransport.Hls else LiveTransport.MpegTs
    private val prefix = accountScopedKey(serverId, accountId, "live_tv.v1.")
    private val cache = LiveTvLineupFiles(filesDir, serverId, accountId)
    private val loginKey = prefix + "login"
    private val playlistsKey = prefix + "playlists"
    private val seededKey = prefix + "global_order_seeded." + profileId
    private val historyKey = prefix + "recents." + profileId
    private val sportsKey = prefix + "sports." + profileId
    internal val sports by lazy { SportsProfile(this) }

    internal suspend fun readSports() = access {
        preferences.getString(sportsKey, null)?.let { Json.decodeFromString<SportsPreferences>(it) }
            ?: SportsPreferences()
    }

    internal suspend fun saveSports(settings: SportsPreferences) = access {
        if (!preferences.edit().putString(sportsKey, Json.encodeToString(settings)).commit()) {
            throw LiveTvStorageFailure()
        }
    }

    private val categoryPrefix = prefix + "guide_category."
    private val browsePrefix = prefix + "browse."
    private val epgPrefix = prefix + "epg."
    private val sourcesPrefix = prefix + "sources."
    private val updatePrefix = prefix + "updates."
    private val subscriptionPrefix = prefix + "subscription."
    private val guideChangedPrefix = prefix + "guide_days_changed."
    // Signed artwork is valid only for this account session. The catalog
    // file deliberately excludes those URLs, even when the guide is active.
    private val sessionLogos = mutableMapOf<String, Map<Long, ChannelLogo>>()

    // Profiles share both the policy and the first Live TV visit of an app session.
    val updateAccount get() = prefix
    fun updateKey(playlist: LivePlaylist) = "$updatePrefix${playlist.key}.$generation"

    private fun readSources(key: String) = EpgSource.decode(preferences.getString(sourcesPrefix + key, null))

    suspend fun epgSources(playlist: LivePlaylist) = access { readSources(playlist.key) }
    suspend fun enabledSourceIds(key: String) = access { readSources(key).filter { it.enabled }.map { it.id } }

    suspend fun saveEpgSources(playlist: LivePlaylist, previous: List<EpgSource>, updated: List<EpgSource>) = access {
        if (!owns(playlist) || readSources(playlist.key) != previous) throw LiveTvStorageFailure()
        val encoded = EpgSource.encode(updated)
        if (EpgSource.decode(encoded) != updated) throw LiveTvStorageFailure()
        if (!preferences.edit().putString(sourcesPrefix + playlist.key, encoded).commit()) throw LiveTvStorageFailure()
        removeObsoleteGuides(playlist.key, obsoleteSources(previous, updated))
    }

    private fun obsoleteSources(previous: List<EpgSource>, updated: List<EpgSource>) =
        previous.filter { old -> !old.isProvider && updated.none { it.id == old.id && it.url == old.url } }

    private fun removeObsoleteGuides(key: String, obsolete: List<EpgSource>) {
        for (old in obsolete) cache.withGuideFile(key, old.fileKey) { it.delete() }
    }

    private fun readPolicy(key: String): PlaylistUpdatePolicy {
        val raw = preferences.getString(updatePrefix + key, null)
        return if (raw == null) PlaylistUpdatePolicy() else PlaylistUpdatePolicy.decode(raw)
    }

    suspend fun updatePolicy(playlist: LivePlaylist) = access { readPolicy(playlist.key) }
    internal suspend fun guideRange(key: String) = access { readPolicy(key).range }

    suspend fun saveUpdatePolicy(playlist: LivePlaylist, policy: PlaylistUpdatePolicy) = access {
        if (!owns(playlist)) throw LiveTvStorageFailure()
        val edit = preferences.edit().putString(updatePrefix + playlist.key, policy.encode())
        if (policy.range != readPolicy(playlist.key).range) {
            // A wider window needs new data. Keep each last good file usable while it refreshes.
            edit.putLong(guideChangedPrefix + playlist.key, System.currentTimeMillis())
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    // Guide controls are shared across subscriptions for this profile on this device.
    private val helpKey = prefix + "guide_help." + profileId
    private val searchHiddenKey = prefix + "search_include_hidden." + profileId
    private val tvCarouselKey = prefix + "tv_multiview_carousel." + profileId
    private val tvPipKey = prefix + "tv_multiview_pip." + profileId
    private val tvCornerKey = prefix + "tv_multiview_corner." + profileId

    suspend fun tvMultiviewCarousel() = access { preferences.getBoolean(tvCarouselKey, false) }

    suspend fun saveTvMultiviewCarousel(enabled: Boolean) = access {
        // Report a failed disk write before the next cold launch.
        val edit = preferences.edit().putBoolean(tvCarouselKey, enabled)
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    suspend fun tvMultiviewPair(): TvMultiviewPair = access {
        val savedCorner = preferences.getString(tvCornerKey, null)
        TvMultiviewPair(
            pip = preferences.getBoolean(tvPipKey, false),
            corner = InsetCorner.entries.firstOrNull { it.storageId == savedCorner } ?: InsetCorner.TopRight,
        )
    }

    suspend fun saveTvMultiviewPair(value: TvMultiviewPair) = access {
        val edit = preferences.edit()
            .putBoolean(tvPipKey, value.pip)
            .putString(tvCornerKey, value.corner.storageId)
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    suspend fun searchIncludesHiddenChannels() = access { preferences.getBoolean(searchHiddenKey, false) }

    suspend fun saveSearchIncludesHiddenChannels(include: Boolean) = access {
        if (!preferences.edit().putBoolean(searchHiddenKey, include).commit()) throw LiveTvStorageFailure()
    }

    suspend fun guideHelpDismissed() = access { preferences.getBoolean(helpKey, false) }

    suspend fun dismissGuideHelp() = access {
        if (!preferences.edit().putBoolean(helpKey, true).commit()) throw LiveTvStorageFailure()
    }

    suspend fun guideCategory() = access { preferences.getString(categoryPrefix + profileId, null) }

    suspend fun saveGuideCategory(key: String) = access {
        if (!preferences.edit().putString(categoryPrefix + profileId, key).commit()) throw LiveTvStorageFailure()
    }

    suspend fun browseState() = access {
        GuideBrowseState.decode(preferences.getString(browsePrefix + profileId, null))
    }

    suspend fun saveBrowseState(state: GuideBrowseState) = access {
        val safe = state.retaining(readPlaylists().mapTo(mutableSetOf()) { it.key })
        if (!preferences.edit().putString(browsePrefix + profileId, safe.encode()).commit()) throw LiveTvStorageFailure()
    }

    // The provider's guide is shared by every profile using this subscription.
    private fun readAssignments(playlist: String): Map<Long, EpgAssignment> {
        val json = preferences.getString(epgPrefix + playlist, null) ?: return emptyMap()
        return Json.decodeFromString<Map<Long, Triple<Long, String?, String>>>(json)
            .mapValues { (_, row) -> EpgAssignment(row.first, row.second, row.third) }
    }

    suspend fun epgAssignments(playlist: String) = access { readAssignments(playlist) }

    private fun encodeAssignments(assignments: Map<Long, EpgAssignment>): String? =
        if (assignments.isEmpty()) null else Json.encodeToString(
            assignments.mapValues { (_, row) -> Triple(row.streamId, row.guideId, row.name) },
        )

    suspend fun assignEpg(target: ChannelKey, source: EpgAssignment?) = access {
        if (readPlaylists().none { it.key == target.playlist }) throw LiveTvStorageFailure()
        val updated = readAssignments(target.playlist).toMutableMap()
        if (source == null) updated.remove(target.id) else updated[target.id] = source
        val key = epgPrefix + target.playlist
        val encoded = encodeAssignments(updated)
        val edit = preferences.edit()
        if (encoded == null) edit.remove(key) else edit.putString(key, encoded)
        if (!edit.commit()) throw LiveTvStorageFailure()
        updated
    }

    fun visitKey(login: ProviderLogin) = "${prefix}visit.${login.lineupKey()}.$profileId.$generation"

    // Sports filters span all playlists in one signed-in profile.
    val sportsVisitKey get() = "$sportsKey.$generation"

    // A pending UI message may outlive its Activity. Keep a local scope key,
    // never the store, its preferences or the provider login, for that message.
    val profileVisitKey get() = "${prefix}profile.$profileId.$generation"

    /** A fresh Activity must re-open the same account, profile and generation. */
    fun sameVisit(other: LiveTvStore) = prefix == other.prefix && profileId == other.profileId &&
        generation == other.generation && transitions === other.transitions && identityCurrent

    val identityCurrent get() = transitions.generation.value == generation

    /** Observe the account slot even when no catalog is on screen. Register before
     * checking the saved login so that an edit during attachment cannot be missed. */
    suspend fun awaitPlaylistRemoval(playlist: LivePlaylist) {
        val changed = Channel<Unit>(Channel.CONFLATED)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == playlistsKey) changed.trySend(Unit)
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        try {
            while (isCurrent(playlist)) changed.receive()
        } finally {
            preferences.unregisterOnSharedPreferenceChangeListener(listener)
            changed.close()
        }
    }

    suspend fun awaitIdentityChange() {
        transitions.generation.first { it != generation }
    }

    suspend fun hasEnabledPlaylist(): Boolean = access { readPlaylists().any { it.enabled } }

    suspend fun hasGenreColors(): Boolean = access { readPlaylists(migrate = false).any { it.enabled && it.genreColors } }

    // The phone still used its global switch when the shared playlist writer began
    // storing false for every subscription. Seed existing rows once, even those with
    // that placeholder. An empty account must not opt in subscriptions added later.
    suspend fun migratePhoneGenreColors() = access {
        val key = prefix + "phone_genre_colors_migrated"
        if (preferences.getBoolean(key, false)) return@access
        val saved = readPlaylists(migrate = false)
        val edit = preferences.edit().putBoolean(key, true)
        if (saved.isNotEmpty()) {
            edit.putString(playlistsKey, encodePlaylists(saved.map { it.copy(genreColors = true) })).remove(loginKey)
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

    /** Background work can read subscriptions without migrating the login or
     * seeding the selected profile's guide before its first visit. */
    suspend fun accountPlaylists() = access { readPlaylists(migrate = false) }

    suspend fun playlists(): List<LivePlaylist> = access {
        val saved = readPlaylists()
        // Seed the two new global views once from the profile's old guide.
        val first = saved.firstOrNull { it.enabled }
        if (first != null && !preferences.contains(seededKey)) {
            val edit = preferences.edit().putBoolean(seededKey, true)
            for (category in listOf("favorites", "all")) {
                val old = readOrder(first.key, category)
                val key = orderKey(null, category)
                if (old.isNotEmpty() && !preferences.contains(key)) edit.putString(key, encodeGlobal(old))
            }
            if (!edit.commit()) throw LiveTvStorageFailure()
        }
        saved
    }

    private fun readPlaylists(migrate: Boolean = true): List<LivePlaylist> {
        preferences.getString(playlistsKey, null)?.let { json ->
            return Json.decodeFromString<List<JsonObject>>(json).map { item ->
                fun field(key: String) = (item[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                fun required(key: String) = requireNotNull(field(key))
                LivePlaylist(
                    ProviderLogin(required("address"), required("username"), required("password")),
                    required("name"),
                    required("enabled").toBooleanStrict(),
                    verifiedConnections = field("verifiedConnections")?.toIntOrNull()?.takeIf { it > 0 },
                    channelNames = ChannelNames(field("prefixes").orEmpty(), field("suffixes").orEmpty()),
                    genreColors = if ("genreColors" in item) field("genreColors") == "true" else legacyGenreColors,
                    transport = when {
                        "transport" !in item -> legacyTransport
                        field("transport") == LiveTransport.Hls.name -> LiveTransport.Hls
                        else -> LiveTransport.MpegTs
                    },
                )
            }
        }
        val legacy = preferences.getString(loginKey, null) ?: return emptyList()
        val fields = Json.decodeFromString<List<String>>(legacy)
        require(fields.size == 3)
        val login = ProviderLogin(fields[0], fields[1], fields[2])
        val migrated = listOf(LivePlaylist(login, transport = legacyTransport, genreColors = legacyGenreColors))
        // Replace the legacy slot in the same encrypted edit. All lineup keys stay valid.
        if (migrate) writePlaylists(migrated)
        return migrated
    }

    suspend fun savePlaylists(previous: List<LivePlaylist>, updated: List<LivePlaylist>) = access {
        // A delayed credential check must never overwrite a newer edit.
        if (readPlaylists() != previous) throw LiveTvStorageFailure()
        require(updated.size >= previous.size)
        require(updated.distinctBy { it.key }.size == updated.size)
        require(updated.none { it.name.isBlank() })
        val replaced = previous.filter { old -> updated.none { it.key == old.key } }
        // A password rotation keeps the lineup key but invalidates provider details.
        val changedLogins = previous.filter { old -> updated.none { it.login == old.login } }
        writePlaylists(updated, replaced = replaced, changedLogins = changedLogins)
        // Changing provider or username replaces the lineup. A rename or
        // password rotation keeps the same key and the existing guide.
        for (old in replaced) {
            sessionLogos.remove(old.key)
            cache.removeLineup(old.key)
        }
    }

    suspend fun saveConnectionLimit(playlist: String, limit: Int?) = access {
        val items = readPlaylists().toMutableList()
        val index = items.indexOfFirst { it.key == playlist && it.enabled }
        if (index < 0) throw LiveTvStorageFailure()
        items[index] = items[index].copy(verifiedConnections = limit)
        writePlaylists(items)
    }

    suspend fun removePlaylist(previous: List<LivePlaylist>, playlist: LivePlaylist) = access {
        if (readPlaylists() != previous || playlist !in previous) throw LiveTvStorageFailure()
        val updated = previous - playlist
        writePlaylists(updated, removed = playlist.key)
        sessionLogos.remove(playlist.key)
        cache.removeLineup(playlist.key)
        updated
    }

    private fun encodePlaylists(playlists: List<LivePlaylist>): String {
        val rows = playlists.map { playlist ->
            buildMap {
                put("address", playlist.login.address)
                put("username", playlist.login.username)
                put("password", playlist.login.password)
                put("name", playlist.name)
                put("enabled", playlist.enabled.toString())
                put("transport", playlist.transport.name)
                put("genreColors", playlist.genreColors.toString())
                put("prefixes", playlist.channelNames.prefixes)
                put("suffixes", playlist.channelNames.suffixes)
                playlist.verifiedConnections?.let { put("verifiedConnections", it.toString()) }
            }
        }
        return Json.encodeToString(rows)
    }

    private fun writePlaylists(
        playlists: List<LivePlaylist>,
        removed: String? = null,
        replaced: List<LivePlaylist> = emptyList(),
        changedLogins: List<LivePlaylist> = emptyList(),
    ) {
        val edit = preferences.edit().putString(playlistsKey, encodePlaylists(playlists)).remove(loginKey)
        for (old in changedLogins) edit.remove(subscriptionPrefix + old.key)
        if (removed != null || replaced.isNotEmpty()) {
            val remaining = playlists.mapTo(mutableSetOf()) { it.key }
            for ((key, value) in preferences.all) if (key.startsWith(browsePrefix)) {
                val state = GuideBrowseState.decode(value as? String).retaining(remaining)
                if (state.positions.isEmpty() && state.selected == null) edit.remove(key)
                else edit.putString(key, state.encode())
            }
        }
        for (playlist in playlists) if (!playlist.enabled) sessionLogos.remove(playlist.key)
        for (old in replaced) {
            edit.remove(updatePrefix + old.key).remove(sourcesPrefix + old.key).remove(guideChangedPrefix + old.key)
        }
        if (removed != null) {
            edit.remove(subscriptionPrefix + removed)
            edit.remove(updatePrefix + removed).remove(sourcesPrefix + removed).remove(guideChangedPrefix + removed)
            edit.remove(epgPrefix + removed)
            val scopes = listOf("favorites", "history", "order", "groups", "names").map { "$prefix$it.$removed." }
            for (key in preferences.all.keys) {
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

    suspend fun cachedGroups(login: ProviderLogin) = cacheAccess {
        cache.read(login.lineupKey(), null)?.map { LiveGroup(it.key, it.value) }
    }

    suspend fun cacheGroups(login: ProviderLogin, groups: List<LiveGroup>) = cacheAccess {
        cache.write(login.lineupKey(), null, groups.associate { it.id to it.name })
    }

    // Display only. Keep these three fields in the encrypted account store,
    // outside backups, playlist update timers and Multiview admission checks.
    suspend fun cachedSubscription(playlist: LivePlaylist): XtreamSubscription? = cacheAccess {
        if (!owns(playlist)) return@cacheAccess null
        preferences.getString(subscriptionPrefix + playlist.key, null)?.let {
            Json.decodeFromString<XtreamSubscription>(it)
        }
    }

    suspend fun cacheSubscription(playlist: LivePlaylist, details: XtreamSubscription) = cacheAccess {
        if (owns(playlist)) {
            preferences.edit().putString(subscriptionPrefix + playlist.key, Json.encodeToString(details)).apply()
        }
    }

    suspend fun cachedSchedule(key: ChannelKey) = cacheAccess {
        val saved = cache.readSchedule(key.playlist, key.id) ?: return@cacheAccess null
        val now = clockSeconds()
        if (now - saved.refreshed !in 0 until 86_400L) return@cacheAccess null
        val window = readPolicy(key.playlist).range.window(now)
        val programs = saved.programs.mapNotNull {
            if (!window.includes(it.start, it.end)) return@mapNotNull null
            GuideProgram(it.start, it.end, it.title, it.description, it.archiveStart, it.hasArchive,
                genre = GuideGenre.fromId(it.genreId ?: 0))
        }
        // Previous partial files only held upcoming programs. In newer ones
        // the leading, already ended entries are grid titles, never recordings.
        val elapsed = if (saved.partial) programs.takeWhile { it.end <= saved.refreshed } else emptyList()
        val current = if (elapsed.isEmpty()) programs else programs.drop(elapsed.size)
        val expired = saved.refreshed * 1000L < preferences.getLong(guideChangedPrefix + key.playlist, 0L)
        ScheduleEntry(current, saved.refreshed, partial = saved.partial || expired, elapsedTitles = elapsed)
    }

    suspend fun cacheSchedule(key: ChannelKey, entry: ScheduleEntry) = cacheAccess {
        if (readPlaylists().none { it.key == key.playlist }) return@cacheAccess
        val window = readPolicy(key.playlist).range.window(entry.refreshed)
        val programs = entry.programs.mapNotNull {
            if (!window.includes(it.start, it.end)) return@mapNotNull null
            LiveTvLineupFiles.Program(it.start, it.end, it.title, it.description, it.archiveStart, it.hasArchive,
                genreId = it.genre?.id)
        }
        cache.writeSchedule(key.playlist, key.id, LiveTvLineupFiles.Schedule(entry.refreshed, programs))
    }

    suspend fun clearSchedules(playlist: LivePlaylist) = cacheAccess { cache.clearSchedules(playlist.key) }

    // Use each file's timestamp for scheduling. A successful low-priority
    // download must never postpone retrying a stale or missing source.
    suspend fun guideTimes(playlist: LivePlaylist, forUpdate: Boolean = false) = access {
        val changed = if (forUpdate) preferences.getLong(guideChangedPrefix + playlist.key, 0L) else 0L
        readSources(playlist.key).filter { it.enabled }.associateWith { source ->
            cache.fullUpdateTimes(playlist.key, source.fileKey)?.guideMillis?.takeIf { it >= changed }
        }
    }

    suspend fun updateTimes(playlist: String) = cacheAccess {
        val saved = cache.updateTimes(playlist) ?: return@cacheAccess null
        val enabled = readSources(playlist).filter { it.enabled }
        if (enabled == listOf(EpgSource.PROVIDER)) saved else saved.copy(
            guideMillis = enabled.mapNotNull { cache.fullUpdateTimes(playlist, it.fileKey)?.guideMillis }.maxOrNull()
        )
    }

    suspend fun fullUpdateTimes(playlist: LivePlaylist) = cacheAccess { cache.fullUpdateTimes(playlist.key) }

    suspend fun cachedCatalog(playlist: LivePlaylist) = cacheAccess {
        if (!owns(playlist)) return@cacheAccess null
        val saved = cache.readPlaylistCatalog(playlist.key) ?: return@cacheAccess null
        val transient = sessionLogos[playlist.key].orEmpty()
        if (transient.isEmpty()) saved else saved.copy(lineup = saved.lineup.copy(logos = transient + saved.lineup.logos))
    }

    suspend fun saveCatalog(playlist: LivePlaylist, catalog: PlaylistCatalog) = access {
        if (!owns(playlist) || !cache.writePlaylistCatalog(playlist.key, catalog)) throw LiveTvStorageFailure()
        sessionLogos[playlist.key] = catalog.lineup.logos.filterValues { !it.reusable }
    }

    suspend fun isCurrent(playlist: LivePlaylist) = access { owns(playlist) }

    private fun owns(playlist: LivePlaylist) = readPlaylists().any { it.enabled && it.login == playlist.login }

    private fun active(playlist: LivePlaylist, source: EpgSource) =
        source.enabled && owns(playlist) && source in readSources(playlist.key)

    suspend fun openGuide(
        playlist: LivePlaylist,
        now: Long = clockSeconds(),
        source: EpgSource = EpgSource.PROVIDER,
    ): XmlGuideIndex? {
        var reader: RandomAccessFile? = null
        try {
            cacheAccess {
                if (active(playlist, source)) cache.withGuideFile(playlist.key, source.fileKey) { path ->
                    if (path.isFile) reader = RandomAccessFile(path, "r")
                }
            }
            val handle = reader ?: return null
            val index = withContext(Dispatchers.IO) { XmlGuideIndex.reopen(handle, now, retainPast = !source.isProvider) }
            if (cacheAccess { active(playlist, source) } != true) return null
            reader = null // Ownership passes to the session only after successful delivery.
            return index
        } catch (_: IOException) {
            return null
        } finally {
            reader?.let { withContext(NonCancellable + Dispatchers.IO) { it.close() } }
        }
    }

    suspend fun saveGuide(
        playlist: LivePlaylist,
        index: XmlGuideIndex,
        snapshot: ByteArray? = null,
        source: EpgSource = EpgSource.PROVIDER,
    ): Boolean {
        val persisted = publishGuide(playlist, index, snapshot, source)
        // Keep the lightweight startup path on devices without room for a full
        // index, but never put a newer snapshot in front of an older index.
        if (!persisted && source.isProvider && snapshot != null) cacheAccess {
            if (active(playlist, source) && index.range == readPolicy(playlist.key).range) {
                cache.withGuideFile(playlist.key, source.fileKey) { file ->
                    if (!file.exists()) cache.writeGuideTitles(playlist.key, snapshot)
                }
            }
        }
        return persisted
    }

    private suspend fun publishGuide(
        playlist: LivePlaylist,
        index: XmlGuideIndex,
        snapshot: ByteArray?,
        source: EpgSource,
    ): Boolean {
        var staged: File? = null
        var output: FileOutputStream? = null
        try {
            cacheAccess {
                if (!active(playlist, source)) return@cacheAccess
                val path = cache.beginGuideWrite(playlist.key, source.fileKey) ?: return@cacheAccess
                staged = path
                if (index.fitsOnDisk(path.usableSpace, GUIDE_SPACE_RESERVE)) {
                    output = FileOutputStream(path)
                }
            }
            val path = staged ?: return false
            val target = output ?: return false
            // Keep bulk writes and sync outside the identity and server locks.
            withContext(Dispatchers.IO) {
                target.use { index.writeTo(it, path) }
                output = null
            }
            return cacheAccess {
                if (!active(playlist, source) || index.range != readPolicy(playlist.key).range ||
                    !cache.commitGuideWrite(playlist.key, source.fileKey, path)) return@cacheAccess false
                staged = null
                if (source.isProvider && snapshot != null) cache.writeGuideTitles(playlist.key, snapshot)
                true
            } == true
        } catch (_: IOException) {
            // The fresh session is still usable. Leave the previous file in place.
            return false
        } finally {
            staged?.let { path ->
                withContext(NonCancellable + Dispatchers.IO) {
                    try {
                        output?.close()
                    } finally {
                        cache.abortGuideWrite(path)
                    }
                }
            }
        }
    }

    suspend fun cachedGuideTitles(playlist: String): GuideTitleSnapshot? {
        val bytes = cacheAccess {
            if (readSources(playlist).firstOrNull { it.enabled }?.isProvider == true) cache.readGuideTitles(playlist) else null
        } ?: return null
        return withContext(Dispatchers.Default) { GuideTitleSnapshot.decode(bytes, clockSeconds()) }
    }

    suspend fun cacheGuideTitles(playlist: String, bytes: ByteArray) = cacheAccess {
        if (readPlaylists().any { it.key == playlist }) cache.writeGuideTitles(playlist, bytes)
    }

    suspend fun cachedChannels(login: ProviderLogin, group: LiveGroup? = null) = cacheAccess {
        val key = login.lineupKey()
        val rows = if (group == null) cache.readAllChannels(key) else cache.read(key, group.id)
        rows?.mapNotNull { (id, name) ->
            id.toLongOrNull()?.let { LiveChannel(it, name) }
        }
    }

    suspend fun groupNeedsUpdate(login: ProviderLogin, group: LiveGroup) =
        cacheAccess { cache.groupNeedsUpdate(login.lineupKey(), group.id) } == true

    suspend fun cacheChannels(login: ProviderLogin, group: LiveGroup, channels: List<LiveChannel>) = cacheAccess {
        val key = login.lineupKey()
        if (readPlaylists().none { it.enabled && it.login == login }) return@cacheAccess
        cache.write(key, group.id, channels.associate { it.id.toString() to it.providerName })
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
        cache.writeAllChannels(login.lineupKey(), channels.associate { it.id.toString() to it.providerName })
    }

    suspend fun cacheLogos(login: ProviderLogin, logos: Map<Long, ChannelLogo>) = cacheAccess {
        cache.writeLogos(login.lineupKey(), logos.entries.mapNotNull { (id, logo) ->
            if (logo.reusable) id.toString() to logo.url else null
        }.toMap())
    }

    private fun favoritesKey(playlist: String) = prefix + "favorites.$playlist.$profileId"

    private fun namesKey(playlist: String?) = prefix + "names." + (playlist ?: "global") + "." + profileId

    private fun readNames(playlist: String?) = preferences.getString(namesKey(playlist), null)?.let {
        Json.decodeFromString<LiveNameOverrides>(it).also { names -> names.validate(playlist == null) }
    } ?: LiveNameOverrides()

    private fun encodeNames(names: LiveNameOverrides) =
        if (names == LiveNameOverrides()) null else Json.encodeToString(names)

    internal suspend fun customNames(playlists: Set<String>): Map<String?, LiveNameOverrides> = access {
        buildMap {
            put(null, readNames(null))
            for (key in playlists) put(key, readNames(key))
        }
    }

    internal suspend fun rename(target: LiveNameTarget, label: String?) = access {
        val key = target.playlist
        require(key == null || readPlaylists(migrate = false).any { it.key == key })
        // Merge one edit with saved IDs, including those absent from a partial refresh.
        val updated = target.update(readNames(key), label?.trim())
        updated.validate(key == null)
        val edit = preferences.edit()
        val encoded = encodeNames(updated)
        if (encoded == null) edit.remove(namesKey(key)) else edit.putString(namesKey(key), encoded)
        if (!edit.commit()) throw LiveTvStorageFailure()
        updated
    }

    private fun groupsKey(playlist: String?) = prefix + "groups." + (playlist ?: "global") + "." + profileId

    private fun readGroups(playlist: String?) = preferences.getString(groupsKey(playlist), null)?.let {
        Json.decodeFromString<ChannelGroupLayout>(it).also { layout -> layout.validate(playlist == null) }
    } ?: ChannelGroupLayout()

    suspend fun groupLayouts(playlists: Set<String>): Map<String?, ChannelGroupLayout> = access {
        buildMap {
            put(null, readGroups(null))
            for (key in playlists) put(key, readGroups(key))
        }
    }

    suspend fun saveGroupLayouts(changes: Map<String?, ChannelGroupLayout>) = access {
        val current = readPlaylists(migrate = false).mapTo(mutableSetOf()) { it.key }
        val edit = preferences.edit()
        for ((key, layout) in changes) {
            require(key == null || key in current)
            layout.validate(key == null)
            if (layout == ChannelGroupLayout()) edit.remove(groupsKey(key))
            else edit.putString(groupsKey(key), Json.encodeToString(layout))
        }
        if (!edit.commit()) throw LiveTvStorageFailure()
    }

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

    suspend fun saveChannelOrder(
        playlist: String?,
        category: String,
        channels: List<LiveChannel>,
        hiddenChannels: Set<ChannelKey> = emptySet(),
    ) = access {
        val visible = channels.map { it.key }
        val before = if (playlist == null || hiddenChannels.isNotEmpty()) readOrder(playlist, category) else emptyList()
        // Reorder only the rows the viewer could move, leaving hidden slots intact for later.
        val order = if (hiddenChannels.isEmpty()) visible else buildList {
            val moved = visible.iterator()
            for (key in before) {
                if (key in hiddenChannels) add(key) else if (moved.hasNext()) add(moved.next())
            }
            addAll(moved.asSequence())
        }
        val value = if (playlist == null) {
            // A disabled or temporarily unavailable playlist may come back later.
            val retained = order.toHashSet()
            encodeGlobal(order + before.filterNot { it in retained })
        } else {
            require(order.all { it.playlist == playlist })
            Json.encodeToString(order.map { it.id })
        }
        if (!preferences.edit().putString(orderKey(playlist, category), value).commit()) throw LiveTvStorageFailure()
        order
    }

    // Persist one list per profile. Names are a fallback for offline playlists.
    private fun encodeHistory(rows: List<LiveChannel>) =
        Json.encodeToString(rows.map { Triple(it.playlist, it.id, it.providerName) })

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

    // The visible list can exclude the current channel and disabled playlists.
    suspend fun clearRecentChannels(keys: Set<ChannelKey>) = access {
        if (keys.isEmpty()) return@access
        val previous = profileHistory()
        val retained = previous.filterNot { it.key in keys }
        if (retained.size == previous.size) return@access
        if (!preferences.edit().putString(historyKey, encodeHistory(retained)).commit()) throw LiveTvStorageFailure()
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

    suspend fun saveFavorites(channels: List<LiveChannel>, changes: Map<ChannelKey, Boolean>) =
        updateFavorites(channels.filter { it.key in changes }) { key, _ -> changes.getValue(key) }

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
                    updated.putIfAbsent(channel.id, channel.providerName)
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

    // Read existing keys to discover saved group orders even when the guide is offline.
    // Do not migrate legacy settings or write anything during export or confirmation.
    private fun profileOrder(key: String): Pair<String, String>? {
        val start = prefix + "order."
        if (!key.startsWith(start)) return null
        val suffix = key.substring(start.length)
        val scope = Json.decodeFromString<List<String>>(suffix.substringAfter('.'))
        if (scope.size != 2 || scope.first() != profileId) return null
        return suffix.substringBefore('.') to scope.last()
    }

    private fun backupState(): Map<String, *> = preferences.all.filterKeys { key ->
        key == playlistsKey || key == loginKey || key == seededKey || profileOrder(key) != null ||
            key.startsWith(sourcesPrefix) || key.startsWith(epgPrefix) || key.startsWith(updatePrefix) ||
            key.startsWith(guideChangedPrefix) ||
            (key.startsWith(prefix + "names.") &&
                key.removePrefix(prefix + "names.").substringAfter('.') == profileId) ||
            (key.startsWith(prefix + "groups.") &&
                key.removePrefix(prefix + "groups.").substringAfter('.') == profileId) ||
            (key.startsWith(prefix + "favorites.") &&
                key.removePrefix(prefix + "favorites.").substringAfter('.') == profileId)
    }

    private fun globalOrder(category: String, playlists: List<LivePlaylist>): List<ChannelKey> {
        // Mirror playlists() for an older account that has not yet opened the combined guide.
        if (!preferences.contains(seededKey) && !preferences.contains(orderKey(null, category))) {
            playlists.firstOrNull { it.enabled }?.let { return readOrder(it.key, category) }
        }
        return readOrder(null, category)
    }

    fun matchesOwner(server: String, account: String, profile: String) =
        serverId == server && accountId == account && profileId == profile

    // The file picker and other callers only handle ciphertext.
    suspend fun createBackup(password: CharArray, device: LiveTvBackupDevice? = null): ByteArray = withContext(Dispatchers.Default) {
        val payload = exportBackup(device)
        try {
            LiveTvBackupFile.encrypt(payload, password)
        } finally {
            payload.fill(0)
        }
    }

    suspend fun previewBackup(
        file: ByteArray,
        password: CharArray,
        device: LiveTvBackupDevice? = null,
    ): LiveTvBackupPreview = withContext(Dispatchers.Default) {
        val payload = LiveTvBackupFile.decrypt(file, password)
        try {
            previewBackup(payload, device)
        } finally {
            payload.fill(0)
        }
    }

    internal suspend fun exportBackup(device: LiveTvBackupDevice? = null): ByteArray = access {
        val items = readPlaylists(migrate = false)
        if (items.isEmpty()) throw NoLiveTvPlaylists()
        val indices = items.mapIndexed { i, item -> item.key to i }.toMap()
        val groups = backupState().keys.mapNotNull(::profileOrder).groupBy({ it.first }, { it.second })
        // Preserve the original BR2 format when all playlists agree. Only mixed choices need overrides.
        val settings = device?.snapshot()?.let {
            it.copy(guide = it.guide.copy(genreColors = items.all { playlist -> playlist.genreColors }))
        }
        val playlists = items.map { item ->
            val orders = groups[item.key].orEmpty().associateWith { category ->
                readOrder(item.key, category).map { it.id }
            }.filterValues { it.isNotEmpty() }
            BackupPlaylist(item.login.address, item.login.username, item.login.password, item.name, item.enabled,
                item.transport.name, item.channelNames.prefixes, item.channelNames.suffixes, readFavorites(item.key), orders,
                BackupEpg.from(readSources(item.key), readAssignments(item.key), readPolicy(item.key),
                    item.genreColors.takeUnless { it == settings?.guide?.genreColors }), readGroups(item.key), readNames(item.key))
        }
        fun combined(category: String) = globalOrder(category, items).mapNotNull { key ->
            val index = indices[key.playlist] ?: return@mapNotNull null
            if (category == "favorites" && key.id !in playlists[index].favorites) return@mapNotNull null
            index to key.id
        }
        // Keep exports readable by older TVs when there's no channel visibility to carry.
        val version = if (playlists.any { !it.groups?.hiddenChannels.isNullOrEmpty() }) 5 else 4
        LiveTvBackup(version, playlists, combined("all"), combined("favorites"), settings, readGroups(null), readNames(null)).encode()
    }

    internal suspend fun previewBackup(
        payload: ByteArray,
        device: LiveTvBackupDevice? = null,
    ): LiveTvBackupPreview {
        val backup = withContext(Dispatchers.Default) { LiveTvBackup.decode(payload) }
        val incoming = withContext(Dispatchers.Default) { backup.validatedPlaylists() }
        return access {
            val before = if (backup.settings != null) device?.snapshot() else null
            val session = BackupSession(this, backupState(), backup, incoming, device, before)
            // Device playback may enable a second connection or depend on different audio hardware.
            planRestore(session, session.available - LiveTvBackupCategory.Playback)
        }
    }

    private fun checkSession(session: BackupSession) {
        if (session.owner !== this || session.before != backupState() ||
            (session.deviceBefore != null && session.device?.snapshot() != session.deviceBefore)
        ) throw LiveTvStorageFailure()
    }

    suspend fun selectBackup(
        preview: LiveTvBackupPreview,
        selected: Set<LiveTvBackupCategory>,
    ): LiveTvBackupPreview = access {
        checkSession(preview.session)
        require(preview.available.containsAll(selected))
        planRestore(preview.session, selected.toSet())
    }

    private fun planRestore(session: BackupSession, selected: Set<LiveTvBackupCategory>): LiveTvBackupPreview {
        val destination = readPlaylists(migrate = false)
        val current = destination.associateBy { it.key }
        val missing = session.incoming.filter { it.key !in current }
        val add = LiveTvBackupCategory.Playlists in selected
        val rows = buildMap {
            session.incoming.forEachIndexed { index, item ->
                if (add || item.key in current) put(item.key, session.backup.playlists[index])
            }
        }
        val changes = mutableMapOf<String, Any?>()
        // Never apply the old device-wide choice to an unrelated account or playlist.
        val merged = if (add) destination + missing else destination
        val restored = if (LiveTvBackupCategory.Epg in selected) merged.map { playlist ->
            val epg = rows[playlist.key]?.epg ?: return@map playlist
            val colors = epg.genreColors ?: session.backup.settings?.guide?.genreColors
            if (colors == null || colors == playlist.genreColors) playlist else playlist.copy(genreColors = colors)
        } else merged
        if (restored != destination) {
            changes[playlistsKey] = encodePlaylists(restored)
            changes[loginKey] = null
        }
        val obsolete = mutableMapOf<String, List<EpgSource>>()
        for ((key, row) in rows) {
            val epg = row.epg ?: continue
            if (LiveTvBackupCategory.Epg in selected) {
                val previous = readSources(key)
                val sources = epg.sources()
                changes[sourcesPrefix + key] = EpgSource.encode(sources)
                changes[epgPrefix + key] = encodeAssignments(epg.assignments())
                obsolete[key] = obsoleteSources(previous, sources)
            }
            if (LiveTvBackupCategory.Schedules in selected) {
                val policy = epg.policy()
                changes[updatePrefix + key] = policy.encode()
                if (policy.range != readPolicy(key).range) changes[guideChangedPrefix + key] = System.currentTimeMillis()
            }
        }
        val restoreGroups = LiveTvBackupCategory.Groups in selected
        val restoreChannels = LiveTvBackupCategory.HiddenChannels in selected
        if (rows.isNotEmpty() && (restoreGroups || restoreChannels)) {
            fun restoreLayout(key: String?, layout: ChannelGroupLayout) {
                changes[groupsKey(key)] = if (layout == ChannelGroupLayout()) null
                    else Json.encodeToString(layout)
            }
            if (restoreGroups) restoreLayout(null, requireNotNull(session.backup.combinedGroups))
            for ((key, row) in rows) {
                val incoming = requireNotNull(row.groups)
                val previous = readGroups(key)
                val layout = if (restoreGroups) incoming else previous
                val visibility = if (restoreChannels) incoming else previous
                restoreLayout(key, layout.copy(hiddenChannels = visibility.hiddenChannels))
            }
        }
        if (rows.isNotEmpty() && LiveTvBackupCategory.Names in selected) {
            changes[namesKey(null)] = encodeNames(requireNotNull(session.backup.combinedNames))
            for ((key, row) in rows) changes[namesKey(key)] = encodeNames(requireNotNull(row.names))
        }
        val favorites = LiveTvBackupCategory.Favorites in selected
        val order = LiveTvBackupCategory.ChannelOrder in selected
        val orders = if (rows.isNotEmpty() && (favorites || order)) {
            planProfileChanges(session, destination, rows, favorites, order, changes)
        } else 0
        val deviceChange = if (selected.any { it == LiveTvBackupCategory.Guide ||
                it == LiveTvBackupCategory.Playback || it == LiveTvBackupCategory.Shortcuts }) {
            session.device?.prepare(requireNotNull(session.backup.settings), selected)
        } else null
        return LiveTvBackupPreview(
            newPlaylistNames = if (add) missing.map { it.name } else emptyList(),
            existingPlaylistNames = session.incoming.mapNotNull { current[it.key]?.name },
            skippedPlaylistNames = if (add) emptyList() else missing.map { it.name },
            favorites = if (favorites) rows.values.sumOf { it.favorites.size } else 0,
            orders = orders,
            selected = selected,
            session = session,
            changes = changes,
            settingsChange = deviceChange,
            obsoleteGuides = obsolete,
            changedGuides = if (LiveTvBackupCategory.Schedules in selected || LiveTvBackupCategory.Epg in selected)
                rows.keys else emptySet(),
        )
    }

    private fun planProfileChanges(
        session: BackupSession,
        destination: List<LivePlaylist>,
        rows: Map<String, BackupPlaylist>,
        favorites: Boolean,
        order: Boolean,
        changes: MutableMap<String, Any?>,
    ): Int {
        // Favorite membership and its order are independent choices. Keep the relative
        // order of surviving favorites when importing only membership, just like an edit.
        val membership = rows.mapValues { (key, row) -> if (favorites) row.favorites else readFavorites(key) }
        var count = 0
        if (order) {
            for (key in session.before.keys) {
                val (playlist, _) = profileOrder(key) ?: continue
                if (playlist in rows) changes[key] = null
            }
        }
        for ((key, row) in rows) {
            if (favorites) changes[favoritesKey(key)] = Json.encodeToString(row.favorites)
            if (order) {
                for ((category, ids) in row.orders) {
                    val valid = if (category == "favorites") ids.filter { it in membership.getValue(key) } else ids
                    if (valid.isEmpty()) continue
                    changes[orderKey(key, category)] = Json.encodeToString(valid)
                    count++
                }
            } else {
                val existing = readOrder(key, "favorites")
                val kept = existing.mapNotNull { it.id.takeIf(row.favorites::containsKey) }
                if (kept.size != existing.size) changes[orderKey(key, "favorites")] = Json.encodeToString(kept)
            }
        }
        fun combined(category: String, imported: List<Pair<Int, Long>>) {
            val existing = globalOrder(category, destination)
            if (!order) {
                val kept = existing.filter { it.playlist !in rows || it.id in membership.getValue(it.playlist) }
                if (kept.size != existing.size) changes[orderKey(null, category)] = encodeGlobal(kept)
                return
            }
            val valid = imported.mapNotNull { (i, id) ->
                val key = session.incoming[i].key
                if (key !in rows || category == "favorites" && id !in membership.getValue(key)) null
                else ChannelKey(key, id)
            }
            if (valid.isNotEmpty()) count++
            changes[orderKey(null, category)] = encodeGlobal(mergeBackupOrder(existing, valid, rows.keys))
        }
        if (order) {
            combined("all", session.backup.allChannels)
            changes[seededKey] = true
        }
        combined("favorites", session.backup.allFavorites)
        return count
    }

    suspend fun restoreBackup(preview: LiveTvBackupPreview) = access {
        checkSession(preview.session)
        if (!preview.canRestore) throw LiveTvStorageFailure()
        fun write(values: Map<String, *>): Boolean {
            if (preview.changes.isEmpty()) return true
            val edit = preferences.edit()
            for (key in preview.changes.keys) {
                when (val value = values[key]) {
                    null -> edit.remove(key)
                    is String -> edit.putString(key, value)
                    is Boolean -> edit.putBoolean(key, value)
                    is Long -> edit.putLong(key, value)
                    else -> throw LiveTvStorageFailure()
                }
            }
            return edit.commit()
        }
        // Even a failed commit can publish new values in memory. Undo only the
        // touched keys, under the same identity gate, before allowing another read.
        var applyingSettings = false
        try {
            if (!write(preview.changes)) throw LiveTvStorageFailure()
            applyingSettings = true
            preview.settingsChange?.apply()
        } catch (failure: Exception) {
            if (applyingSettings) runCatching { preview.settingsChange?.rollback() }
            runCatching { write(preview.session.before) }
            if (failure is CancellationException) throw failure
            throw LiveTvStorageFailure()
        }
        for ((key, obsolete) in preview.obsoleteGuides) removeObsoleteGuides(key, obsolete)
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
