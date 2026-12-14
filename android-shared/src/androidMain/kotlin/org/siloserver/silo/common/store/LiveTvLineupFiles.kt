package org.siloserver.silo.common.store

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Provider-scoped group, channel and artwork snapshots. */
class LiveTvLineupFiles(filesDir: File, serverId: String, accountId: String) {
    private val root = File(filesDir, ROOT)
    private val server = safePathSegment(serverId)
    private val account = File(File(root, server), AccountScopedKeys.token(safePathSegment(accountId)))

    private fun file(lineup: String, name: String): AtomicFile {
        val directory = File(account, safePathSegment(lineup))
        return AtomicFile(File(directory, "$name.json"))
    }

    private fun groupFile(groupId: String?) = groupId?.let { "channels-" + safePathSegment(it) } ?: "groups"

    fun removeLineup(lineup: String) {
        ServerScopedJsonAccess.withWriter(root, server) {
            val directory = File(account, safePathSegment(lineup))
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }

    fun readAllChannels(lineup: String) = readFile(lineup, "all-channels")

    fun writeAllChannels(lineup: String, rows: Map<String, String>) = writeFile(lineup, "all-channels", rows)

    fun readLogos(lineup: String) = readFile(lineup, "logos")

    fun writeLogos(lineup: String, logos: Map<String, String>) = writeFile(lineup, "logos", logos)

    fun read(lineup: String, groupId: String?) = readFile(lineup, groupFile(groupId))

    private fun readFile(lineup: String, name: String): Map<String, String>? =
        ServerScopedJsonAccess.withWriter(root, server) {
            try {
                val bytes = file(lineup, name).readFully()
                Json.decodeFromString<Map<String, String>>(bytes.toString(Charsets.UTF_8))
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            }
        }

    fun write(lineup: String, groupId: String?, rows: Map<String, String>) = writeFile(lineup, groupFile(groupId), rows)

    private fun writeFile(lineup: String, name: String, rows: Map<String, String>) {
        ServerScopedJsonAccess.withWriter(root, server) {
            val target = file(lineup, name)
            val bytes = Json.encodeToString(rows).toByteArray(Charsets.UTF_8)
            try {
                val output = target.startWrite()
                try {
                    output.write(bytes)
                    target.finishWrite(output)
                } catch (e: IOException) {
                    target.failWrite(output)
                }
            } catch (_: IOException) {
                // The new rows can still be displayed when the TV cannot cache them.
            }
        }
    }

    companion object {
        internal const val ROOT = "tv_live_lineups"
    }
}
