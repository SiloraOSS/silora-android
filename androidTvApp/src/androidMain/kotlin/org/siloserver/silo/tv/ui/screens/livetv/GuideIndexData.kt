package org.siloserver.silo.tv.ui.screens.livetv

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.Channels
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Keep the original row and search bytes in one immutable file. The small
// directory after them is all that stays in memory when a guide is reopened.
internal class GuideIndexData(val ids: Map<Long, String>) {
    class Block(val offset: Int, var size: Int = 0)

    val blocks = HashMap<String, MutableList<Block>>()
    val names = ArrayList<String>()
    val history = hashSetOf<String>()
    var titleCount = 0
    var searchOffset = 0L
        private set

    suspend fun write(rows: RandomAccessFile, titles: RandomAccessFile, target: FileOutputStream) {
        val payload = rows.length() + titles.length()
        checkGuide(payload in 1..MAX_BYTES && titleCount > 0 && ids.size in 1..MAX_CHANNELS)
        val checksum = CRC32()
        val out = DataOutputStream(CheckedOutputStream(BufferedOutputStream(target, BUFFER_SIZE), checksum))
        val buffer = ByteArray(BUFFER_SIZE)
        for (file in listOf(rows, titles)) {
            file.seek(0)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = file.read(buffer)
                if (count == -1) break
                out.write(buffer, 0, count)
            }
        }
        // Search records contain ordinals, not provider IDs. Never recreate
        // this order by iterating a hash set on the next launch.
        out.writeInt(titleCount)
        out.writeInt(names.size)
        for (name in names) {
            checkGuide(name.length in 1..1024)
            out.writeUTF(name)
            out.writeBoolean(name in history)
            val spans = blocks[name].orEmpty()
            out.writeInt(spans.size)
            for (block in spans) {
                out.writeInt(block.offset)
                out.writeInt(block.size)
            }
            checkGuide(out.size() - payload <= MAX_DIRECTORY)
        }
        val ordinals = names.withIndex().associate { it.value to it.index }
        out.writeInt(ids.size)
        for ((stream, name) in ids) {
            out.writeLong(stream)
            out.writeInt(ordinals.getValue(name))
        }
        checkGuide(out.size() - payload <= MAX_DIRECTORY && out.size() + FOOTER <= MAX_BYTES)
        out.writeInt(VERSION)
        out.writeInt(rows.length().toInt())
        out.writeInt(payload.toInt())
        out.writeLong(checksum.value)
        out.flush()
        target.fd.sync()
    }

    companion object {
        const val MAX_BYTES = 192L * 1024 * 1024
        const val MAX_DIRECTORY = 12L * 1024 * 1024
        private const val MAX_CHANNELS = 100_000
        private const val VERSION = 0x45504701 // EPG, format 1
        private const val FOOTER = 3 * Int.SIZE_BYTES + Long.SIZE_BYTES
        private const val BUFFER_SIZE = 128 * 1024

        private fun checkGuide(valid: Boolean) {
            if (!valid) throw IOException("Invalid guide cache")
        }

        suspend fun read(file: RandomAccessFile): GuideIndexData {
            val length = file.length()
            checkGuide(length in FOOTER.toLong()..MAX_BYTES)
            file.seek(length - FOOTER)
            checkGuide(file.readInt() == VERSION)
            val rows = file.readInt()
            val payload = file.readInt()
            val expected = file.readLong()
            checkGuide(rows in 1 until payload && length - FOOTER - payload in 1..MAX_DIRECTORY)

            // Validate the entire file in bounded sequential reads before
            // trusting any lengths or publishing a searchable index.
            file.seek(0)
            val checksum = CRC32()
            val buffer = ByteArray(BUFFER_SIZE)
            var left = length - Long.SIZE_BYTES
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val count = minOf(left.toInt(), buffer.size)
                file.readFully(buffer, 0, count)
                checksum.update(buffer, 0, count)
                left -= count
            }
            checkGuide(checksum.value == expected)

            file.seek(payload.toLong())
            val input = DataInputStream(BufferedInputStream(Channels.newInputStream(file.channel)))
            val ids = HashMap<Long, String>()
            val data = GuideIndexData(ids)
            data.searchOffset = rows.toLong()
            data.titleCount = input.readInt()
            checkGuide(data.titleCount in 1..(payload - rows) / 30)
            val names = input.readInt()
            checkGuide(names in 1..MAX_CHANNELS)
            var remainingBlocks = (MAX_DIRECTORY / 8).toInt()
            repeat(names) {
                val name = input.readUTF()
                checkGuide(name.length in 1..1024)
                data.names.add(name)
                if (input.readBoolean()) data.history.add(name)
                val count = input.readInt()
                checkGuide(count in 0..remainingBlocks)
                remainingBlocks -= count
                if (count > 0) {
                    val spans = mutableListOf<Block>()
                    repeat(count) {
                        val offset = input.readInt()
                        val size = input.readInt()
                        checkGuide(size in 1..(384 * 1024) && offset in 0..(rows - size))
                        spans.add(Block(offset, size))
                    }
                    data.blocks[name] = spans
                }
            }
            val streams = input.readInt()
            checkGuide(streams in 1..MAX_CHANNELS)
            repeat(streams) {
                val stream = input.readLong()
                val ordinal = input.readInt()
                checkGuide(ordinal in data.names.indices)
                ids[stream] = data.names[ordinal]
            }
            checkGuide(input.readInt() == VERSION)
            return data
        }
    }
}
