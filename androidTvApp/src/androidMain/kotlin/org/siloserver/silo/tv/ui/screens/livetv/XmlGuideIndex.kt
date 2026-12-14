package org.siloserver.silo.tv.ui.screens.livetv

import android.util.LruCache
import android.util.Xml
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
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import org.xmlpull.v1.XmlPullParser

/** An anonymous session file holds program text. Only offsets and provider identifiers stay in RAM. */
internal class XmlGuideIndex(directory: File, private val ids: Map<Long, String>) : Closeable {
    private class Block(val offset: Int, var size: Int = 0)
    private val blocks = HashMap<String, MutableList<Block>>()
    private val file = File.createTempFile("live-guide-", ".tmp", directory).let { path ->
        val handle = RandomAccessFile(path, "rw")
        if (!path.delete()) {
            handle.close()
            throw IOException("Guide storage unavailable")
        }
        handle
    }

    fun build(input: InputStream, now: Long) {
        val channels = ids.values.toHashSet()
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
        var lastId: String? = null
        var block: Block? = null
        var id: String? = null
        var start = 0L
        var end = 0L
        var title = ""
        var description = ""
        while (parser.next() != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "programme" -> {
                        id = parser.getAttributeValue(null, "channel")?.trim()?.takeIf(channels::contains)
                        if (id != null) {
                            start = seconds(parser.getAttributeValue(null, "start"))
                            end = seconds(parser.getAttributeValue(null, "stop"))
                            if (start <= 0 || end <= start || end <= now) id = null
                        }
                        title = ""
                        description = ""
                    }
                    "title" -> if (id != null && title.isEmpty()) title = parser.nextText()
                    "desc" -> if (id != null && description.isEmpty()) description = parser.nextText()
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && parser.name == "programme") {
                val channel = id ?: continue
                if (lastId != channel || block == null || block.size >= 256 * 1024) {
                    block = Block(output.size())
                    blocks.getOrPut(channel) { mutableListOf() }.add(block)
                    lastId = channel
                }
                output.writeLong(start)
                output.writeLong(end)
                // Modified UTF-8 needs at most three bytes per UTF-16 code unit.
                output.writeUTF(title.take(20_000))
                output.writeUTF(description.take(20_000))
                block.size = output.size() - block.offset
                id = null
            }
        }
        output.flush()
    }

    @Synchronized fun programs(streamId: Long, guideId: String? = null): List<GuideProgram> {
        val locations = blocks[guideId ?: ids[streamId]] ?: return emptyList()
        if (!file.channel.isOpen) return emptyList()
        return buildList {
            for (block in locations) {
                file.seek(block.offset.toLong())
                val bytes = ByteArray(block.size)
                file.readFully(bytes)
                val input = DataInputStream(ByteArrayInputStream(bytes))
                while (input.available() > 0) {
                    add(GuideProgram(input.readLong(), input.readLong(), input.readUTF(), input.readUTF()))
                }
            }
        }
    }

    @Synchronized override fun close() = file.close()
}
