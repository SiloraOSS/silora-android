package org.siloserver.silo.tv.dvr

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.siloserver.silo.model.server.AccountEntry

// The first three digests identify the library for its lifetime. A migrated
// login can learn its server user id after timers and files already exist.
// Keep that proof alongside the original key without changing a live job,
// observer, alarm or WorkManager identity. No username or token is involved.
@Serializable
internal data class DvrOwner(
    val server: String,
    val account: String,
    val key: String,
    private val login: String? = null,
    private val verified: String? = null,
) {
    override fun equals(other: Any?) = other is DvrOwner &&
        server == other.server && account == other.account && key == other.key

    override fun hashCode() = key.hashCode()

    fun belongsTo(entry: AccountEntry): Boolean {
        if (server != serverKey(entry.serverId)) return false
        val user = userKey(entry)
        // Once linked, even reuse of the original local slot cannot grant
        // the recording library to a different server user.
        return if (verified != null) verified == user else account == user || account == localKey(entry)
    }

    fun matches(entry: AccountEntry, profile: String) = belongsTo(entry) && key == digest(account, profile)
    fun sameLogin(entry: AccountEntry) = login == null || login == localKey(entry)
    fun usesLocalKey(entry: AccountEntry) = account == localKey(entry)
    fun supersededBy(current: DvrOwner) = login != null && current.login != null && login != current.login

    fun bind(entry: AccountEntry): DvrOwner {
        require(belongsTo(entry))
        val slot = localKey(entry)
        val proof = userKey(entry)?.takeUnless { it == account }
        if (login == slot && verified == proof) return this
        return copy(login = slot, verified = proof)
    }

    companion object {
        private fun digest(vararg values: String): String {
            val bytes = java.security.MessageDigest.getInstance("SHA-256")
                .digest(Json.encodeToString(values.toList()).toByteArray())
            return bytes.toHexString()
        }

        fun serverKey(server: String) = digest(server)
        private fun localKey(entry: AccountEntry) = digest(entry.serverId, "local", entry.localAccountId)
        private fun userKey(entry: AccountEntry) = entry.serverUserId?.takeIf(String::isNotBlank)
            ?.let { digest(entry.serverId, "user", it) }

        fun of(entry: AccountEntry, profile: String): DvrOwner {
            val local = localKey(entry)
            val account = userKey(entry) ?: local
            return DvrOwner(serverKey(entry.serverId), account, digest(account, profile), login = local)
        }
    }
}

/**
 * Only accessible inside the TV process. Keep the schedule and each time index in separate
 * rows so checkpointing a growing writer never copies every previous recording. Mutable state
 * becomes observable only after commit. A failed read must never become a blank writable library.
 */
internal class DvrRepository(context: Context) : Closeable {
    private class Database(context: Context) : SQLiteOpenHelper(
        context, context.noBackupFilesDir.resolve("tv-dvr.db").path, null, 1,
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE library(owner TEXT PRIMARY KEY, identity TEXT NOT NULL, schedule BLOB NOT NULL)")
            db.execSQL("CREATE TABLE media(owner TEXT NOT NULL, id TEXT NOT NULL, payload BLOB NOT NULL, PRIMARY KEY(owner,id))")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            error("Unsupported recording library version")
        }
    }

    private val helper = Database(context)
    private val json = Json { ignoreUnknownKeys = true }
    private val cache = ConcurrentHashMap<DvrOwner, MutableStateFlow<DvrLibrary>>()
    private val identities = ConcurrentHashMap<String, DvrOwner>()

    override fun close() = helper.close()

    // Session checks also run on the main thread. Never open SQLite or wait
    // for a large payload transaction just to check a viewer's identity.
    fun identity(owner: DvrOwner) = identities[owner.key] ?: owner

    // A retired key may still be held by an old observer in this process.
    private fun libraries() = identities.entries.mapNotNull { (key, owner) -> owner.takeIf { it.key == key } }

    @Synchronized
    fun owners(): List<DvrOwner> = helper.readableDatabase.rawQuery("SELECT owner,identity FROM library", null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val key = c.getString(0)
                val owner = identities[key] ?: json.decodeFromString<DvrOwner>(c.getString(1)).also {
                    check(it.key == key)
                    identities[key] = it
                }
                add(owner)
            }
        }
    }

    // Include an attached editor that has not made its first write yet.
    // A backfill can arrive between opening Settings and confirming a folder.
    @Synchronized
    fun bindAccounts(accounts: List<AccountEntry>) {
        owners()
        for (owner in libraries()) {
            val matches = accounts.filter { !it.needsSignIn && owner.belongsTo(it) }
            val entry = matches.firstOrNull(owner::sameLogin) ?: matches.singleOrNull() ?: continue
            bind(owner, entry)
        }
        for (entry in accounts) {
            if (entry.needsSignIn || entry.serverUserId.isNullOrBlank()) continue
            val owned = libraries().filter { it.sameLogin(entry) && it.belongsTo(entry) }
            if (owned.size < 2 || owned.none { it.usesLocalKey(entry) }) continue
            val profiles = entry.cachedProfiles.mapTo(mutableSetOf()) { it.id }
            entry.profileId?.let(profiles::add)
            for (profile in profiles) existing(owned, entry, profile)
        }
    }

    @Synchronized
    fun resolve(entry: AccountEntry, profile: String): DvrOwner {
        require(!entry.needsSignIn && entry.localAccountId.isNotBlank() && entry.serverId.isNotBlank() && profile.isNotBlank())
        owners()
        existing(libraries(), entry, profile)?.let { return it }
        val fresh = DvrOwner.of(entry, profile)
        // A missing user id must never overwrite a previously verified binding.
        check(fresh.key !in identities.keys)
        identities[fresh.key] = fresh
        return fresh
    }

    private fun existing(owners: List<DvrOwner>, entry: AccountEntry, profile: String): DvrOwner? {
        val matches = owners.filter { it.matches(entry, profile) }
        val local = matches.firstOrNull { it.usesLocalKey(entry) }
        val preferred = local ?: matches.firstOrNull { it.sameLogin(entry) } ?: matches.firstOrNull() ?: return null
        val current = bind(preferred, entry)
        if (local != null && !entry.serverUserId.isNullOrBlank()) {
            for (previous in matches) if (previous != current) recoverHistory(current, previous)
        }
        return current
    }

    // A paired login can create timers before /me identifies it as the owner
    // of a signed-out library. Keep its live handles and move only retired
    // history. Media references are per recording id, independent of owner.
    private fun recoverHistory(current: DvrOwner, previous: DvrOwner) {
        val source = state(previous)
        val saved = source.value
        if (saved.settings != DvrSettings() || saved.rules.isNotEmpty() || saved.airings.any { !it.finished }) return
        val target = state(current)
        val live = target.value
        val ids = live.airings.mapTo(mutableSetOf()) { it.id } + live.recordings.keys
        if (saved.airings.any { it.id in ids } || saved.recordings.keys.any { it in ids }) return
        val merged = live.copy(airings = live.airings + saved.airings, recordings = live.recordings + saved.recordings)
        val db = helper.writableDatabase
        db.transaction {
            if (merged != DvrLibrary()) db.writeSchedule(current, merged)
            val args = arrayOf(previous.key)
            db.update("media", ContentValues().apply { put("owner", current.key) }, "owner=?", args)
            db.delete("library", "owner=?", args)
        }
        identities[previous.key] = current
        source.value = DvrLibrary()
        target.value = merged
    }

    private fun bind(owner: DvrOwner, entry: AccountEntry): DvrOwner {
        val linked = owner.bind(entry)
        if (linked === owner) return owner
        if (!owner.sameLogin(entry)) {
            // A verified return on a new local login can recover media, never
            // the previous login's schedules. The process may have missed the
            // sign-out notification. Retire its timers before exposing the link.
            change(owner) { old ->
                old.copy(settings = DvrSettings(), rules = emptyList(), airings = old.airings.mapNotNull { row ->
                    when {
                        row.finished -> row
                        row.active || old.hasStarted(row) -> row.outcome(old.recordings[row.id], DvrIssue.Authorization, false)
                        else -> null
                    }
                })
            }
        }
        val header = ContentValues().apply { put("identity", json.encodeToString(linked)) }
        helper.writableDatabase.update("library", header, "owner=?", arrayOf(owner.key))
        identities[owner.key] = linked
        return linked
    }

    // Both the recurring schedule and an hours-long media index can exceed a CursorWindow.
    // Fetch bounded slices and decode the UTF-8 only after all bytes have been assembled.
    private fun SQLiteDatabase.payload(owner: DvrOwner, id: String? = null): String? {
        val query = if (id == null)
            "SELECT length(schedule), substr(schedule,?,262144) FROM library WHERE owner=?"
        else
            "SELECT length(payload), substr(payload,?,262144) FROM media WHERE owner=? AND id=?"
        val bytes = java.io.ByteArrayOutputStream()
        do {
            val offset = (bytes.size() + 1).toString()
            val args = if (id == null) arrayOf(offset, owner.key) else arrayOf(offset, owner.key, id)
            val length = rawQuery(query, args).use { row ->
                if (!row.moveToFirst()) {
                    check(bytes.size() == 0)
                    return null
                }
                val slice = row.getBlob(1)
                check(slice.isNotEmpty())
                bytes.write(slice)
                row.getInt(0)
            }
        } while (bytes.size() < length)
        return bytes.toString(Charsets.UTF_8.name())
    }

    @Synchronized
    private fun state(owner: DvrOwner): MutableStateFlow<DvrLibrary> = cache.getOrPut(owner) {
        val db = helper.readableDatabase
        val args = arrayOf(owner.key)
        if (owner.key !in identities.keys) {
            db.rawQuery("SELECT identity FROM library WHERE owner=?", args).use { c ->
                val stored = if (c.moveToFirst()) json.decodeFromString<DvrOwner>(c.getString(0)) else owner
                check(stored == owner)
                identities[owner.key] = stored
            }
        }
        check(identity(owner) == owner)
        val schedule = db.payload(owner)?.let { json.decodeFromString<DvrLibrary>(it) } ?: DvrLibrary()
        val media = db.rawQuery("SELECT id FROM media WHERE owner=?", args).use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val recording = json.decodeFromString<DvrRecording>(checkNotNull(db.payload(owner, id)))
                    check(recording.id == id)
                    put(id, recording)
                }
            }
        }
        MutableStateFlow(schedule.copy(recordings = media))
    }

    fun observe(owner: DvrOwner): StateFlow<DvrLibrary> = state(owner)
    fun read(owner: DvrOwner) = state(owner).value

    private fun SQLiteDatabase.writeSchedule(owner: DvrOwner, library: DvrLibrary) {
        val values = ContentValues().apply {
            put("owner", owner.key)
            put("identity", json.encodeToString(identity(owner)))
            put("schedule", json.encodeToString(library.copy(recordings = emptyMap())).toByteArray())
        }
        check(insertWithOnConflict("library", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
    }

    /** Calls are short, synchronous and serialized on IO. Never perform network or USB work here. */
    @Synchronized
    fun change(owner: DvrOwner, transform: (DvrLibrary) -> DvrLibrary): DvrLibrary {
        val flow = state(owner)
        val old = flow.value
        val next = transform(old)
        if (next == old) return old
        // A writer from a previous login must never resurrect a retired
        // schedule. A /me backfill within the same login keeps all handles valid.
        if (identity(owner) != owner || owner.supersededBy(identity(owner))) throw DvrFailure(DvrIssue.Authorization)
        val db = helper.writableDatabase
        db.transaction {
            if (old == DvrLibrary() || old.airings != next.airings || old.rules != next.rules || old.settings != next.settings) {
                db.writeSchedule(owner, next)
            }
            for ((id, item) in next.recordings) {
                if (old.recordings[id] == item) continue
                val values = ContentValues().apply {
                    put("owner", owner.key)
                    put("id", id)
                    put("payload", json.encodeToString(item).toByteArray())
                }
                check(db.insertWithOnConflict("media", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
            }
            for (id in old.recordings.keys - next.recordings.keys) {
                db.delete("media", "owner=? AND id=?", arrayOf(owner.key, id))
            }
        }
        flow.value = next
        return next
    }

    fun retainedTrees(): Set<String> = buildSet {
        for (owner in owners()) {
            val library = read(owner)
            library.settings.destination?.tree?.let(::add)
            library.airings.filter { it.pending || it.active || it.id in library.recordings }
                .mapNotNullTo(this) { it.destination.tree }
        }
    }
}

internal fun DvrLibrary.index(recording: DvrRecording) =
    copy(recordings = recordings + (recording.id to recording))
