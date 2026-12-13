package org.siloserver.silo.common.store

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One small index and one file per visited group. Only provider IDs and display names are stored. */
class LiveTvLineupFiles(filesDir: File, serverId: String, accountId: String) {
    private val root = File(filesDir, ROOT)
    private val server = safePathSegment(serverId)
    private val account = File(File(root, server), AccountScopedKeys.token(safePathSegment(accountId)))

    private fun file(lineup: String, groupId: String?): AtomicFile {
        val directory = File(account, safePathSegment(lineup))
        val name = groupId?.let { "channels-" + safePathSegment(it) } ?: "groups"
        return AtomicFile(File(directory, "$name.json"))
    }

    fun read(lineup: String, groupId: String?): Map<String, String>? =
        ServerScopedJsonAccess.withWriter(root, server) {
            try {
                val bytes = file(lineup, groupId).readFully()
                Json.decodeFromString<Map<String, String>>(bytes.toString(Charsets.UTF_8))
            } catch (_: IOException) {
                null
            } catch (_: SerializationException) {
                null
            }
        }

    fun write(lineup: String, groupId: String?, rows: Map<String, String>) {
        ServerScopedJsonAccess.withWriter(root, server) {
            val target = file(lineup, groupId)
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
