package org.siloserver.silo.common.store

import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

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

    // Open descriptors and publish under the same lock as removal. Parsing,
    // copying and syncing a guide must happen outside this short critical section.
    fun <T> withGuideFile(lineup: String, source: String, block: (File) -> T): T? =
        ServerScopedJsonAccess.withWriter(root, server) {
            val dir = directory(lineup)
            val target = File(dir, "epg-${safePathSegment(source)}.bin")
            // A killed process may leave an unfinished download. Other instances
            // (including another profile) can still be writing in this directory.
            dir.listFiles { _, name -> name.startsWith(".epg-") && name.endsWith(".tmp") }
                ?.forEach { if (!guideWrites.containsKey(it)) it.delete() }
            block(target)
        }

    fun beginGuideWrite(lineup: String, source: String): File? = withGuideFile(lineup, source) { target ->
        val dir = checkNotNull(target.parentFile)
        if (!dir.isDirectory && !dir.mkdirs()) return@withGuideFile null
        val staged = File.createTempFile(".epg-", ".tmp", dir)
        // Only the most recently started write for this target may publish.
        guideWrites.values.forEach { if (it.target == target) it.superseded = true }
        guideWrites[staged] = GuideWrite(target)
        staged
    }

    /** Publish only the latest validated file. A failed rename leaves the old guide intact. */
    fun commitGuideWrite(lineup: String, source: String, staged: File): Boolean =
        withGuideFile(lineup, source) { target ->
            val write = guideWrites[staged] ?: return@withGuideFile false
            if (write.target != target || write.superseded || staged.length() == 0L) return@withGuideFile false
            if (!staged.renameTo(target)) return@withGuideFile false
            guideWrites.remove(staged)
            true
        } == true

    /** Always call in finally, even when the account was removed while building. */
    fun abortGuideWrite(staged: File) {
        if (staged.parentFile?.parentFile == account && guideWrites.remove(staged) != null) staged.delete()
    }

    private class GuideWrite(val target: File, var superseded: Boolean = false)

    data class UpdateTimes(val channelsMillis: Long?, val guideMillis: Long?)

    // Read the committed snapshots, including those written before the details
    // page existed. Group requests and individual channel schedules use other files.
    fun updateTimes(lineup: String): UpdateTimes? = ServerScopedJsonAccess.withWriter(root, server) {
        fun savedAt(file: AtomicFile) = file.baseFile.lastModified().takeIf { it > 0 }
        UpdateTimes(savedAt(file(lineup, ALL_CHANNELS)), savedAt(guideTitles(lineup)))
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
            val upcoming = schedule.programs.asSequence().filter { it.end > schedule.refreshed }
                .take(48).map { it.copy(description = "", title = it.title.take(240)) }.toList()
            Json.encodeToString(Schedule(schedule.refreshed, upcoming, partial = true)).toByteArray(Charsets.UTF_8)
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
        private val guideWrites = ConcurrentHashMap<File, GuideWrite>()
        private const val ALL_CHANNELS = "all-channels"
        private const val MAX_SCHEDULES = 256
        const val MAX_TITLE_BYTES = 4 * 1024 * 1024
        private const val MAX_SCHEDULE_BYTES = 128 * 1024
        internal const val ROOT = "tv_live_lineups"
    }
}
