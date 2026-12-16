package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import android.util.Xml
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.xmlpull.v1.XmlPullParser

// Past listings still come from Xtream. Retain only the XMLTV tags needed
// to color matching archive cells, without creating new replay candidates.
internal data class XmlGuideRow(
    val programs: List<GuideProgram>,
    val pastGenres: Map<Long, GuideGenre> = emptyMap(),
)

/** An anonymous session file holds the guide. Keep a small working set of decoded rows per index. */
internal class XmlGuideIndex(
    private val directory: File,
    private val ids: Map<Long, String>,
    private val historyDays: Int = 0,
) : Closeable {
    private class Block(val offset: Int, var size: Int = 0)
    private val blocks = HashMap<String, MutableList<Block>>()
    // One visible page and its neighbors. The UI can look up a row without
    // taking the file lock while a background read is in progress.
    private val rows = LruCache<String, XmlGuideRow>(32)
    private fun anonymousFile() = File.createTempFile("live-guide-", ".tmp", directory).let { path ->
        val handle = RandomAccessFile(path, "rw")
        if (!path.delete()) {
            handle.close()
            throw IOException("Guide storage unavailable")
        }
        handle
    }
    private val file = anonymousFile()
    private var titles: RandomAccessFile? = null
    private val titleLock = Mutex()
    private val guideNames = ArrayList<String>()
    private val history = hashSetOf<String>()
    fun hasHistory(id: String) = id in history
    private var titleCount = 0

    fun build(input: InputStream, now: Long): ByteArray {
        val snapshot = GuideTitleSnapshot.Builder(now)
        val channels = ids.values.toHashSet()
        guideNames.addAll(channels)
        val ordinals = guideNames.withIndex().associate { it.value to it.index }
        val earliest = now - historyDays * 86_400L
        val parser = Xml.newPullParser()
        // Bound expanded input as well as the index, including gzip feeds.
        val bounded = object : FilterInputStream(input) {
            var remaining = 512L * 1024 * 1024
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) throw IOException("Guide exceeds size limit")
                val count = super.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
                if (count > 0) remaining -= count
                return count
            }
            override fun read(): Int {
                if (remaining-- <= 0) throw IOException("Guide exceeds size limit")
                return super.read()
            }
        }
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(bounded, null)
        val timestamps = LruCache<String, Long>(4096)
        val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss xx", Locale.ROOT)
        fun seconds(raw: String?): Long {
            if (raw == null) return 0
            timestamps.get(raw)?.let { return it }
            val value = try {
                OffsetDateTime.parse(if (' ' in raw) raw.trim() else "$raw +0000", format).toEpochSecond()
            } catch (_: DateTimeParseException) {
                0L
            }
            timestamps.put(raw, value)
            return value
        }

        val output = DataOutputStream(BufferedOutputStream(FileOutputStream(file.fd)))
        // Scan just titles and times in order, independently of the guide's random reads.
        val searchFile = anonymousFile().also { titles = it }
        val search = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(searchFile.channel), 65536))
        var lastId: String? = null
        var block: Block? = null
        var id: String? = null
        var start = 0L
        var end = 0L
        var title = ""
        var description = ""
        var genre: GuideGenre? = null
        var programDepth = 0
        val categories = HashMap<String, Int>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "programme" -> {
                        id = parser.getAttributeValue(null, "channel")?.trim()?.takeIf(channels::contains)
                        if (id != null) {
                            start = seconds(parser.getAttributeValue(null, "start"))
                            end = seconds(parser.getAttributeValue(null, "stop"))
                            if (start <= 0 || end <= start || (end <= now && start < earliest)) id = null
                        }
                        title = ""
                        description = ""
                        genre = null
                        programDepth = parser.depth
                    }
                    "title" -> if (id != null && title.isEmpty()) title = parser.nextText()
                    "desc" -> if (id != null && end > now && description.isEmpty()) description = parser.nextText()
                    "category", "genre" -> if (id != null && parser.depth == programDepth + 1) {
                        // Only immediate program tags count. Ignore nested metadata
                        // and cap the dictionary even for feeds with unique tags.
                        if (parser.next() == XmlPullParser.TEXT) {
                            val tag = parser.text
                            if (tag.length <= 256) {
                                val code = categories[tag] ?: (GuideGenre.parse(tag)?.id ?: 0).also {
                                    if (categories.size < 512) categories[tag] = it
                                }
                                genre = genre.including(GuideGenre.fromId(code))
                            }
                        }
                    }
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "programme") {
                val channel = id ?: continue
                if (title.isNotBlank()) {
                    val text = title.take(20_000)
                    val bytes = text.toByteArray()
                    search.writeLong(titleMask(text))
                    search.writeShort(bytes.size)
                    search.writeInt(ordinals.getValue(channel))
                    search.writeLong(start)
                    search.writeLong(end)
                    search.write(bytes)
                    titleCount++
                }
                if (end <= now) {
                    history.add(channel)
                    if (genre == null) {
                        id = null
                        continue
                    }
                }
                if (lastId != channel || block == null || block.size >= 256 * 1024) {
                    block = Block(output.size())
                    blocks.getOrPut(channel) { mutableListOf() }.add(block)
                    lastId = channel
                }
                // Start timestamps are positive. A negative one marks a history
                // tag with no title, description or timing authority.
                output.writeLong(if (end <= now) -start else start)
                output.writeByte(genre?.id ?: 0)
                if (end > now) {
                    snapshot.add(channel, start, end, title, genre)
                    output.writeLong(end)
                    // Modified UTF-8 needs at most three bytes per UTF-16 code unit.
                    output.writeUTF(title.take(20_000))
                    output.writeUTF(description.take(20_000))
                }
                block.size = output.size() - block.offset
                id = null
            }
        }
        output.flush()
        search.flush()
        return snapshot.encode(ids)
    }

    // The session owns the descriptor. Closing an old index during a refresh
    // can interrupt a search, but must never wait for a scan on the UI thread.
    suspend fun searchTitles(query: LiveSearchQuery, hit: (String, Long, Long, String) -> Unit) {
        titleLock.withLock {
            val channel = titles?.channel ?: return
            channel.position(0)
            val input = DataInputStream(BufferedInputStream(Channels.newInputStream(channel), 65536))
            val context = currentCoroutineContext()
            val text = ByteArray(60_000)
            repeat(titleCount) { i ->
                if (i % 256 == 0) context.ensureActive()
                val mask = input.readLong()
                val length = input.readUnsignedShort()
                if (mask and query.mask != query.mask) {
                    val skip = Int.SIZE_BYTES + 2 * Long.SIZE_BYTES + length
                    if (input.skipBytes(skip) != skip) throw IOException("Truncated title index")
                    return@repeat
                }
                val id = guideNames[input.readInt()]
                val start = input.readLong()
                val end = input.readLong()
                input.readFully(text, 0, length)
                val title = String(text, 0, length, Charsets.UTF_8)
                if (query.matches(title)) hit(id, start, end, title)
            }
        }
    }

    fun cachedRow(streamId: Long, guideId: String? = null): XmlGuideRow? =
        (guideId ?: ids[streamId])?.let { rows.get(it) }

    fun cachedPrograms(streamId: Long, guideId: String? = null) = cachedRow(streamId, guideId)?.programs

    fun programs(streamId: Long, guideId: String? = null): List<GuideProgram> =
        row(streamId, guideId).programs

    fun programs(id: String): List<GuideProgram> = row(id).programs

    fun row(streamId: Long, guideId: String? = null): XmlGuideRow =
        (guideId ?: ids[streamId])?.let { row(it) } ?: XmlGuideRow(emptyList())

    @Synchronized private fun row(id: String): XmlGuideRow {
        rows.get(id)?.let { return it }
        val locations = blocks[id] ?: return XmlGuideRow(emptyList())
        if (!file.channel.isOpen) return XmlGuideRow(emptyList())
        val pastGenres = mutableMapOf<Long, GuideGenre>()
        val programs = buildList {
            for (block in locations) {
                file.seek(block.offset.toLong())
                val bytes = ByteArray(block.size)
                file.readFully(bytes)
                val input = DataInputStream(ByteArrayInputStream(bytes))
                while (input.available() > 0) {
                    val start = input.readLong()
                    val genre = GuideGenre.fromId(input.readUnsignedByte())
                    if (start < 0L) {
                        if (genre != null) pastGenres[-start] = genre
                    } else {
                        add(GuideProgram(start, input.readLong(), input.readUTF(), input.readUTF(), genre = genre))
                    }
                }
            }
        }
        return XmlGuideRow(programs, pastGenres).also { rows.put(id, it) }
    }

    @Synchronized override fun close() {
        rows.evictAll()
        try {
            titles?.close()
        } finally {
            file.close()
        }
    }
}
