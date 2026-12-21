package org.siloserver.silo.common.livetv

import android.util.LruCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import org.siloserver.silo.common.store.LiveTvLineupFiles.Companion.MAX_TITLE_BYTES

// Keep titles, times and one genre byte for the first day and the elapsed
// part of the TV page. Decode just the requested row while reopening XMLTV.
class GuideTitleSnapshot private constructor(
    private val bytes: ByteArray,
    private val offsets: Map<String, Int>,
    val streams: Map<Long, String>,
    private val hasGenres: Boolean,
) {
    private val recent = LruCache<String, List<GuideProgram>>(32)

    fun recentIds() = recent.snapshot().keys

    fun programs(stream: Long, guideId: String?, now: Long): List<GuideProgram> =
        row(stream, guideId).dropWhile { it.end <= now }

    internal fun gridRow(stream: Long, guideId: String?, now: Long): XmlGuideRow {
        val titles = row(stream, guideId)
        val recent = titles.takeWhile { it.end <= now }.dropWhile { it.end <= now - TV_GUIDE_SPAN }
        return XmlGuideRow(titles.dropWhile { it.end <= now }, recent = recent)
    }

    // Cache the whole bounded row. A lookup for Now (including a sports scan)
    // must not erase earlier titles needed by a subsequent grid lookup.
    private fun row(stream: Long, guideId: String?): List<GuideProgram> {
        val id = guideId ?: streams[stream] ?: return emptyList()
        val offset = offsets[id] ?: return emptyList()
        recent.get(id)?.let { return it }
        val input = DataInputStream(ByteArrayInputStream(bytes, offset, bytes.size - offset))
        val length = input.readInt()
        val stop = input.available() - length
        return try {
            val programs = buildList {
                while (input.available() > stop && size < MAX_PROGRAMS) {
                    val start = input.readLong()
                    val end = input.readLong()
                    val title = input.readUTF()
                    val genre = if (hasGenres) GuideGenre.fromId(input.readUnsignedByte()) else null
                    if (start < end) add(GuideProgram(start, end, title, "", genre = genre))
                }
            }
            if (input.available() < stop) emptyList() else normalizedPrograms(programs).also { recent.put(id, it) }
        } catch (_: IOException) {
            emptyList()
        }
    }

    class Builder(private val now: Long) {
        private class Row(private val now: Long) : ByteArrayOutputStream() {
            private val output = DataOutputStream(this)
            private var programs = 0
            private var hasRecent = false

            fun append(start: Long, end: Long, title: String, genreId: Int) {
                // Protect the current and near-future shows on a dense feed,
                // but do not evict the left edge to fit tomorrow's titles.
                if (programs >= MAX_PROGRAMS && hasRecent && end > now && start < now + MIN_HORIZON) {
                    trim(Long.MAX_VALUE, false)
                }
                if (programs >= MAX_PROGRAMS) return
                if (end <= now) hasRecent = true
                output.writeLong(start)
                output.writeLong(end)
                output.writeUTF(title.take(240))
                output.writeByte(genreId)
                programs++
            }

            fun trim(cutoff: Long, keepRecent: Boolean) {
                val input = DataInputStream(ByteArrayInputStream(toByteArray()))
                reset()
                programs = 0
                hasRecent = false
                while (input.available() > 0) {
                    val start = input.readLong()
                    val end = input.readLong()
                    val title = input.readUTF()
                    val genreId = input.readUnsignedByte()
                    if (start < cutoff && (keepRecent || end > now)) append(start, end, title, genreId)
                }
            }
        }
        private val rows = linkedMapOf<String, Row>()
        private var size = Long.SIZE_BYTES + Int.SIZE_BYTES
        private var horizon = DAY
        private var keepRecent = true

        fun add(id: String, start: Long, end: Long, title: String, genre: GuideGenre? = null) {
            if (end <= now - TV_GUIDE_SPAN || start >= now + horizon || title.isBlank() || id.length > 512) return
            // In a large feed keep nearer shows across the lineup before
            // spending the budget on tomorrow's shows for the first channels.
            while (size >= ROW_BUDGET && (horizon > MIN_HORIZON || keepRecent)) {
                if (horizon > MIN_HORIZON) horizon /= 2 else keepRecent = false
                for (row in rows.values) {
                    val before = row.size()
                    row.trim(now + horizon, keepRecent)
                    size -= before - row.size()
                }
            }
            if (end <= now && !keepRecent) return
            if (start >= now + horizon || size >= ROW_BUDGET || (rows.size >= MAX_ROWS && id !in rows)) return
            val row = rows.getOrPut(id) { Row(now).also { size += 6 + id.length * 3 } }
            val before = row.size()
            row.append(start, end, title, genre?.id ?: 0)
            size += row.size() - before
        }

        fun encode(ids: Map<Long, String>): ByteArray {
            val bytes = ByteArrayOutputStream()
            val output = DataOutputStream(bytes)
            output.writeLong(now)
            // A negative row count distinguishes these records from older title-only snapshots.
            output.writeInt(-rows.values.count { it.size() > 0 })
            val ordinals = HashMap<String, Int>()
            for ((id, row) in rows) {
                if (row.size() == 0) continue
                ordinals[id] = ordinals.size
                output.writeUTF(id)
                output.writeInt(row.size())
                row.writeTo(output)
            }
            for ((stream, id) in ids) {
                val ordinal = ordinals[id] ?: continue
                if (bytes.size() + 12 > MAX_TITLE_BYTES) break
                output.writeLong(stream)
                output.writeInt(ordinal)
            }
            return bytes.toByteArray()
        }
    }

    companion object {
        private const val DAY = 86_400L
        private const val MIN_HORIZON = 3 * 3600L
        private const val MAX_ROWS = 32_768
        private const val MAX_PROGRAMS = 64
        // Reserve space for stream mappings and the final bounded record.
        private const val ROW_BUDGET = MAX_TITLE_BYTES - 512 * 1024

        fun decode(bytes: ByteArray, now: Long): GuideTitleSnapshot? {
            if (bytes.size > MAX_TITLE_BYTES) return null
            val input = DataInputStream(ByteArrayInputStream(bytes))
            try {
                if (now - input.readLong() !in 0 until DAY) return null
                val encodedCount = input.readInt()
                val hasGenres = encodedCount < 0
                val count = if (hasGenres) -encodedCount else encodedCount
                if (count !in 1..MAX_ROWS) return null
                val names = ArrayList<String>(count)
                val offsets = HashMap<String, Int>(count)
                repeat(count) {
                    val id = input.readUTF()
                    names.add(id)
                    offsets[id] = bytes.size - input.available()
                    val length = input.readInt()
                    if (length !in 1..input.available() || input.skipBytes(length) != length) return null
                }
                val streams = HashMap<Long, String>()
                while (input.available() > 0) {
                    val stream = input.readLong()
                    streams[stream] = names.getOrNull(input.readInt()) ?: return null
                }
                return GuideTitleSnapshot(bytes, offsets, streams, hasGenres)
            } catch (_: IOException) {
                return null
            }
        }
    }
}
