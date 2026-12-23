package org.siloserver.silo.common.livetv

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.encodeUtf8

data class ProviderLogin(val address: String, val username: String, val password: String) {
    override fun toString() = "ProviderLogin(redacted)"

    // Stream ids belong to a lineup. A password rotation keeps favorites, while a
    // different endpoint or subscription can reuse those same numeric ids.
    fun lineupKey(): String {
        val endpoint = address.trim().toHttpUrl().toString().trimEnd('/').removeSuffix("/player_api.php")
        return Json.encodeToString(listOf(endpoint, username)).encodeUtf8().sha256().hex()
    }
}

/** Literal, case-sensitive boundaries. Keep spaces in the rules, including before a semicolon. */
data class ChannelNames(val prefixes: String = "", val suffixes: String = "") {
    private fun rules(value: String) = value.split(';').filter(String::isNotEmpty).distinct().sortedByDescending { it.length }
    private val starts = rules(prefixes)
    private val ends = rules(suffixes)
    val active get() = starts.isNotEmpty() || ends.isNotEmpty()

    fun display(name: String): String {
        if (!active) return name
        val start = starts.firstOrNull { name.startsWith(it) }?.length ?: 0
        val end = name.length - (ends.firstOrNull { name.endsWith(it) }?.length ?: 0)
        if (start >= end || (start == 0 && end == name.length)) return name
        return name.substring(start, end).ifBlank { name }
    }

    override fun toString() = "ChannelNames(redacted)"
}

enum class LiveTransport { MpegTs, Hls }

data class LivePlaylist(
    val login: ProviderLogin,
    val name: String = login.address.toHttpUrl().host,
    val enabled: Boolean = true,
    // Only an explicit viewer confirmation belongs here. Provider counts can change.
    val verifiedConnections: Int? = null,
    val transport: LiveTransport = LiveTransport.MpegTs,
    val channelNames: ChannelNames = ChannelNames(),
    val genreColors: Boolean = false,
) {
    init {
        require(verifiedConnections == null || verifiedConnections > 0)
    }

    val key = login.lineupKey()

    fun channel(row: LiveChannel): LiveChannel {
        val raw = row.providerName
        val label = channelNames.display(raw)
        if (row.playlist == key && row.name == label) return row
        return row.copy(playlist = key, name = label, originalName = raw.takeIf { label != raw })
    }

    override fun toString() = "LivePlaylist(redacted)"

    companion object {
        fun fromForm(
            login: ProviderLogin,
            name: String,
            previous: LivePlaylist?,
            defaultGenreColors: Boolean = false,
        ): LivePlaylist {
            val updated = LivePlaylist(login, enabled = previous?.enabled ?: true)
            val sameLineup = previous?.takeIf { it.key == updated.key }
            return updated.copy(
                name = name.trim().ifBlank { updated.name },
                verifiedConnections = sameLineup?.verifiedConnections,
                transport = sameLineup?.transport ?: updated.transport,
                channelNames = sameLineup?.channelNames ?: updated.channelNames,
                genreColors = sameLineup?.genreColors ?: defaultGenreColors,
            )
        }
    }
}
