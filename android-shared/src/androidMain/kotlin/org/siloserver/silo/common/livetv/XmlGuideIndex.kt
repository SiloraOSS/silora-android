package org.siloserver.silo.common.livetv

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
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.BufferedSource
import okio.ByteString.Companion.toByteString
import org.xmlpull.v1.XmlPullParser

// Use the high bit of the existing genre byte for a title outside the configured
// history. The record layout and all previously written genre IDs stay readable.
private const val GRID_TITLE_ONLY = 0x80

private val gzipSignature = byteArrayOf(0x1f, 0x8b.toByte()).toByteString()

fun GuideLineup.newIndex(directory: File, retainPast: Boolean = false, guideDays: Int = 0, pastDays: Int = 0) =
    XmlGuideIndex(directory, guideIds, channels.maxOfOrNull { it.archiveDays } ?: 0, retainPast, guideDays, pastDays)

// The TV grid can fill the elapsed part of its page from recent titles.
// Keep this separate from the schedule used for playback, search and phones.
data class XmlGuideRow(
    val programs: List<GuideProgram>,
    val pastGenres: Map<Long, GuideGenre> = emptyMap(),
    val recent: List<GuideProgram> = emptyList(),
) {
    internal fun withGridTitles(listings: List<GuideProgram>, forGrid: Boolean, startup: Boolean = false): List<GuideProgram> {
        if (!forGrid) return listings
        // A show in the initial preview may have ended while the row stayed
        // on screen. The arriving detailed schedule can start at its successor.
        val titles = if (startup) recent + programs else recent
        if (titles.isEmpty()) return listings
        // Resolve native timing and rights first. A title must never split an
        // authorized listing or inherit playback rights for a clipped fragment.
        // GuideTrack clips against the animated window. Keep adjacent titles
        // available to both the outgoing page and the next Left press.
        return fillGuideGaps(listings, titles)
    }

    fun mergeSchedule(api: List<GuideProgram>, startup: Boolean): List<GuideProgram> {
        // The startup snapshot has no descriptions. Preserve the detailed schedule
        // and its original times, including its priority over overlapping titles.
        val useTitles = startup && api.isNotEmpty() && programs.isNotEmpty()
        val genres = if (useTitles) programs.associate { it.start to it.genre } else pastGenres
        val detailed = if (genres.isEmpty()) api else api.map { listing ->
            val genre = genres[listing.start]
            if (genre == null || genre == listing.genre) listing else listing.copy(genre = genre)
        }
        return if (useTitles) detailed + programs.dropWhile { it.start < detailed.last().end }
        else combinedPrograms(programs, detailed)
    }
}

/** Build into private scratch files, or serve an immutable full guide from disk. */
class XmlGuideIndex private constructor(
    private var data: GuideIndexData,
    private var file: RandomAccessFile,
    private val directory: File?,
    private val historyDays: Int,
    private var restoredAt: Long,
    private val retainPast: Boolean,
    internal val range: GuideRange = GuideRange(),
) : Closeable {
    constructor(
        directory: File,
        ids: Map<Long, String>,
        historyDays: Int = 0,
        retainPast: Boolean = false,
        guideDays: Int = 0,
        pastDays: Int = 0,
    ) : this(GuideIndexData(ids), anonymousFile(directory), directory, historyDays, 0, retainPast, GuideRange(guideDays, pastDays))

    companion object {
        private fun anonymousFile(directory: File) = File.createTempFile("live-guide-", ".tmp", directory).let { path ->
            val handle = RandomAccessFile(path, "rw")
            if (!path.delete()) {
                handle.close()
                throw IOException("Guide storage unavailable")
            }
            handle
        }

        suspend fun reopen(file: RandomAccessFile, now: Long, retainPast: Boolean = false): XmlGuideIndex =
            XmlGuideIndex(GuideIndexData.read(file), file, null, 0, now, retainPast)
    }

    val ids get() = data.ids
    private var complete = false

    // Include the directory written after the row and title payloads.
    fun fitsOnDisk(usableBytes: Long, reserveBytes: Long): Boolean {
        val size = file.length() + (titles?.length() ?: 0)
        return size <= GuideIndexData.MAX_BYTES && usableBytes > size + GuideIndexData.MAX_DIRECTORY + reserveBytes
    }

    // Only the builder calls this, before handing the index to the UI.
    suspend fun writeTo(target: FileOutputStream, staged: File) {
        if (!complete) throw IOException("Incomplete guide")
        data.write(file, checkNotNull(titles), target)
        // Validate the bytes that will actually be published. Use the same
        // descriptor across the atomic rename and release both scratch files.
        val saved = RandomAccessFile(staged, "r")
        val verified = try {
            GuideIndexData.read(saved)
        } catch (failure: Throwable) {
            saved.close()
            throw failure
        }
        val oldRows = file
        val oldTitles = titles
        file = saved
        data = verified
        titles = null
        complete = false
        try {
            oldTitles?.close()
        } finally {
            oldRows.close()
        }
    }

    // One visible page and its neighbors. The UI can look up a row without
    // taking the file lock while a background read is in progress.
    private val rows = LruCache<String, XmlGuideRow>(32)
    fun recentIds() = rows.snapshot().keys
    private var titles: RandomAccessFile? = null
    private val titleLock = Mutex()
    fun hasHistory(id: String) = id in data.history

    // HTTP can already have decoded Content-Encoding. Detect bare gzip files
    // by their bytes and apply the same size limit after decompression.
    fun build(source: BufferedSource, now: Long, onListing: (() -> Unit)? = null): ByteArray {
        val stream = if (source.rangeEquals(0, gzipSignature)) GZIPInputStream(source.inputStream()) else source.inputStream()
        return stream.use { build(it, now, onListing) }
    }

    fun build(input: InputStream, now: Long, onListing: (() -> Unit)? = null): ByteArray {
        val snapshot = GuideTitleSnapshot.Builder(now)
        val channels = ids.values.toHashSet()
        data.names.addAll(channels)
        val ordinals = data.names.withIndex().associate { it.value to it.index }
        val window = range.window(now, automaticPast = historyDays)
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
        val searchFile = anonymousFile(checkNotNull(directory)).also { titles = it }
        val search = DataOutputStream(BufferedOutputStream(Channels.newOutputStream(searchFile.channel), 65536))
        var lastId: String? = null
        var block: GuideIndexData.Block? = null
        var id: String? = null
        var start = 0L
        var end = 0L
        var inRange = false
        var titleOnly = false
        var title = ""
        var description = ""
        var genre: GuideGenre? = null
        var programDepth = 0
        var hasListings = false
        var closedGuide = false
        val categories = HashMap<String, Int>()
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "programme" -> {
                        id = parser.getAttributeValue(null, "channel")?.trim()?.takeIf(channels::contains)
                        if (id != null) {
                            start = seconds(parser.getAttributeValue(null, "start"))
                            end = seconds(parser.getAttributeValue(null, "stop"))
                            inRange = window.includes(start, end)
                            // A provider without catch-up can still name a show
                            // that ended inside the current TV page.
                            titleOnly = (!retainPast || !inRange) && end <= now && end > now - TV_GUIDE_SPAN
                            if (start <= 0 || end <= start || (!inRange && !titleOnly)) id = null
                        }
                        title = ""
                        description = ""
                        genre = null
                        programDepth = parser.depth
                    }
                    "title" -> if (id != null && title.isEmpty()) title = parser.nextText()
                    "desc" -> if (id != null && !titleOnly && (end > now || retainPast) && description.isEmpty()) {
                        description = parser.nextText()
                    }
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
                // Count complete entries as they arrive, including channels and dates outside this guide.
                onListing?.invoke()
                val channel = id ?: continue
                if (inRange && title.isNotBlank()) {
                    val text = title.take(20_000)
                    val bytes = text.toByteArray()
                    search.writeLong(titleMask(text))
                    search.writeShort(bytes.size)
                    search.writeInt(ordinals.getValue(channel))
                    search.writeLong(start)
                    search.writeLong(end)
                    search.write(bytes)
                    data.titleCount++
                    if (end > now) hasListings = true
                }
                val recent = titleOnly && title.isNotBlank()
                if (end <= now) {
                    if (inRange) data.history.add(channel)
                    if (!recent && (!inRange || (!retainPast && genre == null))) {
                        id = null
                        continue
                    }
                }
                if (lastId != channel || block == null || block.size >= 256 * 1024) {
                    block = GuideIndexData.Block(output.size())
                    data.blocks.getOrPut(channel) { mutableListOf() }.add(block)
                    lastId = channel
                }
                // Start timestamps are positive. A negative one marks a history
                // tag with no title, description or timing authority.
                val full = end > now || retainPast || recent
                output.writeLong(if (full) start else -start)
                output.writeByte((genre?.id ?: 0) or (if (inRange) 0 else GRID_TITLE_ONLY))
                if (full) {
                    if (!retainPast) snapshot.add(channel, start, end, title, genre)
                    output.writeLong(end)
                    // Modified UTF-8 needs at most three bytes per UTF-16 code unit.
                    output.writeUTF(title.take(if (recent) 240 else 20_000))
                    output.writeUTF(description.take(20_000))
                }
                block.size = output.size() - block.offset
                id = null
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.depth == 1 && parser.name == "tv") {
                closedGuide = true
            }
        }
        if (!closedGuide || !hasListings) throw IOException("No usable XMLTV listings")
        output.flush()
        search.flush()
        val startup = if (retainPast) ByteArray(0) else snapshot.encode(ids)
        restoredAt = now
        complete = true
        return startup
    }

    // The session owns the descriptor. Closing an old index during a refresh
    // can interrupt a search, but must never wait for a scan on the UI thread.
    suspend fun searchTitles(query: LiveSearchQuery, hit: (String, Long, Long, String) -> Unit) {
        scanTitles(requiredMask = query.mask) { id, start, end, title ->
            if (query.matches(title)) hit(id, start, end, title)
        }
    }

    internal suspend fun scanTitles(
        requiredMask: Long = 0L,
        from: Long = Long.MIN_VALUE,
        until: Long = Long.MAX_VALUE,
        visit: (String, Long, Long, String) -> Unit,
    ) {
        titleLock.withLock {
            val channel = (titles ?: file).channel
            channel.position(data.searchOffset)
            val input = DataInputStream(BufferedInputStream(Channels.newInputStream(channel), 65536))
            val context = currentCoroutineContext()
            val text = ByteArray(60_000)
            repeat(data.titleCount) { i ->
                if (i % 256 == 0) context.ensureActive()
                val mask = input.readLong()
                val length = input.readUnsignedShort()
                if (length > text.size) throw IOException("Invalid title size")
                if (mask and requiredMask != requiredMask) {
                    val skip = Int.SIZE_BYTES + 2 * Long.SIZE_BYTES + length
                    if (input.skipBytes(skip) != skip) throw IOException("Truncated title index")
                    return@repeat
                }
                val id = data.names.getOrNull(input.readInt()) ?: throw IOException("Invalid title channel")
                val start = input.readLong()
                val end = input.readLong()
                if (end <= from || start >= until) {
                    if (input.skipBytes(length) != length) throw IOException("Truncated title index")
                    return@repeat
                }
                input.readFully(text, 0, length)
                visit(id, start, end, String(text, 0, length, Charsets.UTF_8))
            }
        }
    }

    fun cachedRow(id: String): XmlGuideRow? = rows.get(id)

    fun cachedRow(streamId: Long, guideId: String? = null): XmlGuideRow? =
        (guideId ?: ids[streamId])?.let { rows.get(it) }

    fun cachedPrograms(streamId: Long, guideId: String? = null) = cachedRow(streamId, guideId)?.programs

    fun programs(streamId: Long, guideId: String? = null): List<GuideProgram> =
        row(streamId, guideId).programs

    fun programs(id: String): List<GuideProgram> = row(id).programs

    fun row(streamId: Long, guideId: String? = null): XmlGuideRow =
        (guideId ?: ids[streamId])?.let { row(it) } ?: XmlGuideRow(emptyList())

    @Synchronized fun row(id: String): XmlGuideRow {
        rows.get(id)?.let { return it }
        val locations = data.blocks[id] ?: return XmlGuideRow(emptyList())
        if (!file.channel.isOpen) return XmlGuideRow(emptyList())
        val pastGenres = mutableMapOf<Long, GuideGenre>()
        val recent = mutableListOf<GuideProgram>()
        val programs = buildList {
            for (block in locations) {
                val bytes = ByteArray(block.size)
                // Positional reads leave the title scan's cursor untouched.
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    if (file.channel.read(buffer, block.offset.toLong() + buffer.position()) <= 0) {
                        throw IOException("Truncated guide row")
                    }
                }
                val input = DataInputStream(ByteArrayInputStream(bytes))
                while (input.available() > 0) {
                    val start = input.readLong()
                    val tag = input.readUnsignedByte()
                    val gridOnly = tag and GRID_TITLE_ONLY != 0
                    val genre = GuideGenre.fromId(tag and GRID_TITLE_ONLY.inv())
                    if (start < 0L) {
                        if (genre != null) pastGenres[-start] = genre
                    } else {
                        val end = input.readLong()
                        val title = input.readUTF()
                        val description = input.readUTF()
                        // Also applies when an airing in a v1 guide ended
                        // between writing the index and reopening it.
                        if (gridOnly || (!retainPast && end <= restoredAt)) {
                            if (!gridOnly && genre != null) pastGenres[start] = genre
                            if (end > restoredAt - TV_GUIDE_SPAN && title.isNotBlank()) {
                                recent.add(GuideProgram(start, end, title, "", genre = genre))
                            }
                        } else add(GuideProgram(start, end, title, description, genre = genre))
                    }
                }
            }
        }
        val history = if (recent.isEmpty()) emptyList() else normalizedPrograms(recent)
        return XmlGuideRow(programs, pastGenres, history).also { rows.put(id, it) }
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
