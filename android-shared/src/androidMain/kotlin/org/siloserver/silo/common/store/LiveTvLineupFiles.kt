package org.siloserver.silo.common.store

import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.CheckedOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.siloserver.silo.common.livetv.GUIDE_PREVIEW_LIMIT
import org.siloserver.silo.common.livetv.TV_GUIDE_SPAN

/** Provider-scoped group, channel, schedule and artwork snapshots. */
class LiveTvLineupFiles(filesDir: File, serverId: String, accountId: String) {
    private val root = File(filesDir, ROOT)
    private val server = safePathSegment(serverId)
    private val account = File(File(root, server), AccountScopedKeys.token(safePathSegment(accountId)))

    private fun directory(lineup: String) = File(account, safePathSegment(lineup))

    private fun file(lineup: String, name: String) = AtomicFile(File(directory(lineup), "$name.json"))

    private fun groupFile(groupId: String?) = groupId?.let { "channels-" + safePathSegment(it) } ?: "groups"

    fun removeLineup(lineup: String) {
        ServerScopedJsonAccess.withWriter(root, server) {
            val directory = directory(lineup)
            directory.listFiles()?.forEach { it.delete() }
            directory.delete()
        }
    }

    @Serializable
    data class Schedule(val refreshed: Long, val programs: List<Program>, val partial: Boolean = false)

    @Serializable
    data class Program(
        val start: Long,
        val end: Long,
        val title: String,
        val description: String,
        val archiveStart: String?,
        val hasArchive: Boolean,
        val genreId: Int? = null,
    )

    fun readSchedule(lineup: String, streamId: Long): Schedule? = readFile(lineup, "schedule-$streamId")

    private fun guideTitles(lineup: String) = AtomicFile(File(directory(lineup), "schedule-titles.bin"))

    private fun guideName(source: String) = "epg-${safePathSegment(source)}.bin"

    // Open descriptors and publish under the same lock as removal. Parsing,
    // copying and syncing either snapshot happens outside this critical section.
    private fun <T> withSnapshot(lineup: String, name: String, block: (File) -> T): T? =
        ServerScopedJsonAccess.withWriter(root, server) {
            val dir = directory(lineup)
            // A killed process may leave an unfinished download. Other instances
            // (including another profile) can still be writing in this directory.
            dir.listFiles { _, file -> file.startsWith(".epg-") && file.endsWith(".tmp") }
                ?.forEach { if (!writes.containsKey(it)) it.delete() }
            block(File(dir, name))
        }

    fun <T> withGuideFile(lineup: String, source: String, block: (File) -> T): T? =
        withSnapshot(lineup, guideName(source), block)

    private fun beginWrite(target: File): File? {
        val dir = checkNotNull(target.parentFile)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val staged = File.createTempFile(".epg-", ".tmp", dir)
        // Only the most recently started write for this target may publish.
        writes.values.forEach { if (it.target == target) it.superseded = true }
        writes[staged] = SnapshotWrite(target)
        return staged
    }

    /** Publish only the latest complete file. A failed rename leaves the old one intact. */
    private fun publish(lineup: String, name: String, staged: File): Boolean =
        withSnapshot(lineup, name) { target ->
            val write = writes[staged] ?: return@withSnapshot false
            if (write.target != target || write.superseded || staged.length() == 0L) return@withSnapshot false
            if (!staged.renameTo(target)) return@withSnapshot false
            writes.remove(staged)
            true
        } == true

    fun beginGuideWrite(lineup: String, source: String): File? = withGuideFile(lineup, source, ::beginWrite)

    fun commitGuideWrite(lineup: String, source: String, staged: File): Boolean =
        publish(lineup, guideName(source), staged)

    /** Always call in finally, even when the account was removed while building. */
    fun abortGuideWrite(staged: File) = abortWrite(staged)

    private fun abortWrite(staged: File) {
        if (staged.parentFile?.parentFile == account && writes.remove(staged) != null) staged.delete()
    }

    private class SnapshotWrite(val target: File, var superseded: Boolean = false)

    internal fun <T> readCatalog(lineup: String, decode: (DataInputStream) -> T): T? = try {
        val input = withSnapshot(lineup, CATALOG) { file ->
            if (file.length() in 1..MAX_CATALOG_BYTES.toLong()) FileInputStream(file) else null
        }
        input?.use {
            val crc = CRC32()
            val data = DataInputStream(CheckedInputStream(it.buffered(), crc))
            val catalog = decode(data)
            if (crc.value == data.readLong() && data.read() == -1) catalog else null
        }
    } catch (_: IOException) {
        null
    }

    internal fun writeCatalog(lineup: String, encode: (DataOutputStream) -> Unit): Boolean {
        var staged: File? = null
        try {
            val output = withSnapshot(lineup, CATALOG) { target ->
                val path = beginWrite(target) ?: return@withSnapshot null
                staged = path
                FileOutputStream(path)
            } ?: return false
            output.use {
                val crc = CRC32()
                val data = DataOutputStream(CheckedOutputStream(it.buffered(), crc))
                encode(data)
                if (data.size() !in 1..(MAX_CATALOG_BYTES - Long.SIZE_BYTES)) return false
                data.writeLong(crc.value)
                data.flush()
                it.fd.sync()
            }
            return publish(lineup, CATALOG, checkNotNull(staged))
        } catch (_: IOException) {
            return false
        } finally {
            staged?.let(::abortWrite)
        }
    }

    data class UpdateTimes(val channelsMillis: Long?, val guideMillis: Long?)

    // Legacy files can supply a date for playlist details, but they cannot
    // satisfy a scheduled refresh. Individual row and group reads never count.
    fun updateTimes(lineup: String, guideSource: String = "xtream") = times(lineup, guideSource, legacy = true)

    fun fullUpdateTimes(lineup: String, guideSource: String = "xtream") = times(lineup, guideSource, legacy = false)

    private fun times(lineup: String, source: String, legacy: Boolean): UpdateTimes? =
        ServerScopedJsonAccess.withWriter(root, server) {
            val dir = directory(lineup)
            fun savedAt(name: String) = File(dir, name).lastModified().takeIf { it > 0 }
            UpdateTimes(
                savedAt(CATALOG) ?: if (legacy) savedAt("$ALL_CHANNELS.json") else null,
                savedAt(guideName(source)) ?: if (legacy) savedAt("schedule-titles.bin") else null,
            )
        }

    fun readGuideTitles(lineup: String): ByteArray? = ServerScopedJsonAccess.withWriter(root, server) {
        try {
            guideTitles(lineup).openRead().use { input ->
                if (input.channel.size() in 1..MAX_TITLE_BYTES) input.readBytes() else null
            }
        } catch (_: IOException) {
            null
        }
    }

    fun writeGuideTitles(lineup: String, bytes: ByteArray) {
        if (bytes.size > MAX_TITLE_BYTES) return
        ServerScopedJsonAccess.withWriter(root, server) { save(guideTitles(lineup), bytes) }
    }

    fun writeSchedule(lineup: String, streamId: Long, schedule: Schedule) {
        // Large archives still get a small preview while the full row reloads.
        val full = Json.encodeToString(schedule).toByteArray(Charsets.UTF_8)
        val bytes = if (full.size <= MAX_SCHEDULE_BYTES) full else {
            // Protect the current and next visible cells before spending the
            // same 48 slots on recent titles and then more distant programs.
            val now = schedule.refreshed
            val upcoming = schedule.programs.asSequence().filter { it.end > now }.take(GUIDE_PREVIEW_LIMIT).toList()
            val room = GUIDE_PREVIEW_LIMIT - upcoming.count { it.start < now + TV_GUIDE_SPAN }
            val ended = schedule.programs.asReversed().asSequence()
                .filter { it.end > now - TV_GUIDE_SPAN && it.end <= now }.take(room)
                .map { it.copy(archiveStart = null, hasArchive = false) }.toList().asReversed()
            val preview = (ended + upcoming.take(GUIDE_PREVIEW_LIMIT - ended.size))
                .map { it.copy(description = "", title = it.title.take(240)) }
            Json.encodeToString(Schedule(now, preview, partial = true)).toByteArray(Charsets.UTF_8)
        }
        ServerScopedJsonAccess.withWriter(root, server) {
            val target = file(lineup, "schedule-$streamId")
            if (bytes.size > MAX_SCHEDULE_BYTES || schedule.programs.isEmpty()) {
                target.delete()
                return@withWriter
            }
            save(target, bytes)
            val rows = directory(lineup).listFiles { _, name ->
                name.startsWith("schedule-") && name.endsWith(".json")
            } ?: return@withWriter
            if (rows.size > MAX_SCHEDULES) {
                rows.associateWith { it.lastModified() }.entries.sortedBy { it.value }
                    .take(rows.size - MAX_SCHEDULES).forEach { it.key.delete() }
            }
        }
    }

    fun clearSchedules(lineup: String, keepTitles: Boolean = false) {
        ServerScopedJsonAccess.withWriter(root, server) {
            directory(lineup).listFiles()?.forEach {
                if (it.name.startsWith("schedule-") && !(keepTitles && it.name.startsWith("schedule-titles."))) it.delete()
            }
        }
    }

    fun readAllChannels(lineup: String): Map<String, String>? = readFile(lineup, ALL_CHANNELS)

    fun writeAllChannels(lineup: String, rows: Map<String, String>) = writeFile(lineup, ALL_CHANNELS, rows)

    fun readLogos(lineup: String): Map<String, String>? = readFile(lineup, "logos")

    fun writeLogos(lineup: String, logos: Map<String, String>) = writeFile(lineup, "logos", logos)

    fun read(lineup: String, groupId: String?): Map<String, String>? = readFile(lineup, groupFile(groupId))

    // Only needed for providers whose full lineup omits category membership.
    fun groupNeedsUpdate(lineup: String, groupId: String) = ServerScopedJsonAccess.withWriter(root, server) {
        file(lineup, groupFile(groupId)).baseFile.lastModified() < File(directory(lineup), CATALOG).lastModified()
    } == true

    private inline fun <reified T> readFile(lineup: String, name: String): T? =
        ServerScopedJsonAccess.withWriter(root, server) {
            try {
                val bytes = file(lineup, name).readFully()
                Json.decodeFromString<T>(bytes.toString(Charsets.UTF_8))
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
            save(target, bytes)
        }
    }

    private fun save(target: AtomicFile, bytes: ByteArray) {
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

    companion object {
        private val writes = ConcurrentHashMap<File, SnapshotWrite>()
        private const val CATALOG = "catalog.bin"
        internal const val MAX_CATALOG_BYTES = 24 * 1024 * 1024
        private const val ALL_CHANNELS = "all-channels"
        private const val MAX_SCHEDULES = 256
        const val MAX_TITLE_BYTES = 4 * 1024 * 1024
        private const val MAX_SCHEDULE_BYTES = 128 * 1024
        internal const val ROOT = "tv_live_lineups"
    }
}
