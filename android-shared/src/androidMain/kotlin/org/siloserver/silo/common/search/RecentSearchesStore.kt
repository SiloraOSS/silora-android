package org.siloserver.silo.common.search

import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.siloserver.silo.common.store.AccountScopedKeys
import org.siloserver.silo.network.ServerRegistry

/**
 * Recent search queries on this device, newest first, scoped to the server,
 * account and profile. Nothing is sent to the server.
 */
class RecentSearchesStore(
    private val prefs: SharedPreferences,
    private val registry: ServerRegistry,
) {
    val recent: Flow<List<String>> = callbackFlow {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            trySend(current())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val profileChanges = launch {
            registry.activeEntry.collect { trySend(current()) }
        }
        awaitClose {
            profileChanges.cancel()
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }.distinctUntilChanged()

    fun current(): List<String> {
        val key = key() ?: return emptyList()
        return synchronized(prefs) { decode(prefs.getString(key, null)) }
    }

    /** Moves [query] to the front, keeping at most [MAX_ENTRIES]. Blank queries are ignored. */
    fun record(query: String) {
        val key = key() ?: return
        synchronized(prefs) {
            val updated = withRecent(decode(prefs.getString(key, null)), query)
            prefs.edit().putString(key, json.encodeToString(serializer, updated)).apply()
        }
    }

    fun clear() {
        val key = key() ?: return
        prefs.edit().remove(key).apply()
    }

    private fun key(): String? {
        val server = registry.activeEntry.value ?: return null
        val profileId = server.profileId?.takeIf(String::isNotBlank) ?: return null
        val accountId = server.accountId?.takeIf(String::isNotBlank) ?: return null
        return AccountScopedKeys.identity(server.id, accountId, profileId) + RECENT_SUFFIX
    }

    private fun decode(stored: String?): List<String> =
        stored?.let { runCatching { json.decodeFromString(serializer, it) }.getOrNull() }.orEmpty()

    companion object {
        const val PREFS_NAME = "silo_recent_searches"
        const val MAX_ENTRIES = 10
        const val MAX_QUERY_LENGTH = 100
        private const val RECENT_SUFFIX = ".recent_searches"
        private val json = Json { ignoreUnknownKeys = true }
        private val serializer = ListSerializer(String.serializer())

        /**
         * [existing] with [query] at the front: whitespace collapsed, a
         * case-insensitive duplicate replaced, and the list capped.
         */
        fun withRecent(existing: List<String>, query: String): List<String> {
            val normalized = query.trim().replace(Regex("\\s+"), " ").take(MAX_QUERY_LENGTH)
            if (normalized.isEmpty()) return existing
            return (listOf(normalized) + existing.filterNot { it.equals(normalized, ignoreCase = true) })
                .take(MAX_ENTRIES)
        }
    }
}
