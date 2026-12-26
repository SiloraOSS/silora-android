package org.siloserver.silo.tv.dvr

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream

internal const val DVR_PACKET = 188
internal const val DVR_SYNC = 0x47
private const val CLOCK = 90_000L
private const val WRAP = 1L shl 33
private const val MAX_EXTENT = 128L * 1024 * 1024
private const val UNBOUNDED = -1

private fun ByteArray.u(index: Int) = this[index].toInt() and 255
private fun ByteArray.pid(index: Int) = ((u(index) and 31) shl 8) or u(index + 1)
private fun ByteArray.offset(): Int {
    val flags = u(3)
    if (flags and 0xc0 != 0) throw DvrFailure(DvrIssue.Unsupported)
    // The transport error bit or a damaged packet after sync can be local
    // to this response. Never write it into the last playable extent.
    if (u(1) and 0x80 != 0 || flags and 0x30 == 0) throw DvrFailure(DvrIssue.Network)
    if (flags and 0x10 == 0) return DVR_PACKET
    return if (flags and 0x20 == 0) 4 else 5 + u(4)
}

private fun ByteArray.timestamp(offset: Int): Long {
    if (u(offset) and 1 == 0 || u(offset + 2) and 1 == 0 || u(offset + 4) and 1 == 0) {
        throw DvrFailure(DvrIssue.Network)
    }
    return ((u(offset).toLong() and 14) shl 29) or
        (u(offset + 1).toLong() shl 22) or ((u(offset + 2).toLong() ushr 1) shl 15) or
        (u(offset + 3).toLong() shl 7) or (u(offset + 4).toLong() ushr 1)
}

// Zero-length video PES packets have no byte count. A new PES on the same PID proves
// the old one ended. Muxers also fill a short final packet with adaptation stuffing.
// PCR, random-access flags and other metadata alone do not establish an end.
private fun ByteArray.stuffed(at: Int): Boolean {
    if (at == 4) return false
    if (at == 5) return true
    val flags = u(5)
    if (flags == 0) return true
    var end = 6
    if (flags and 0x10 != 0) end += 6 // PCR
    if (flags and 0x08 != 0) end += 6 // original PCR
    if (flags and 0x04 != 0) end++ // splice countdown
    if (flags and 0x02 != 0 && end < at) end += 1 + u(end) // private data
    if (flags and 0x01 != 0 && end < at) end += 1 + u(end) // extension
    return end < at && u(at - 1) == 0xff
}

/**
 * Index actual TS decode timestamps. A blocked socket must not add minutes to a file.
 * A seek extent starts at a program association table. The MPEG-TS packets themselves
 * remain byte-for-byte unchanged, including inter-frame dependencies across extents.
 */
internal class DvrTs(continuation: Boolean = false, previous: DvrTs? = null) {
    private val previousStep = previous?.frameTicks ?: 0L
    private val previousTime = previous?.last ?: -1L
    private var pmt = -1
    private var stream = -1
    private var videoType = 0
    private var ready = continuation
    private var last = -1L
    private var step = 0L
    private var elapsed = 0L
    private var loss = 0L
    // A TS packet can be whole while its video frame or interleaved audio PES is
    // incomplete. Snapshot the clock before the first still-open elementary packet.
    private val remaining = IntArray(8192) // Indexed by the 13-bit transport PID.
    private var pending = 0
    private var safeBytes = 0L
    private var safeReady = false
    private var safeTime = -1L
    private var safeStep = 0L
    private var safeElapsed = 0L
    private var safeLoss = 0L
    var bytes = 0L
        private set
    private val frameTicks: Long get() = if (step > 0) step else if (last >= 0) previousStep else 0L
    val durationMs get() = (elapsed + frameTicks + 45L) / 90L
    val missingMs get() = loss / 90L
    val playable get() = ready && durationMs > 0L

    /** Null means wait for the next payload on the open video PID. When the last
     * packet was exactly full, its successor can prove a clean cut at the earlier PAT. */
    fun boundaryBefore(packet: ByteArray): Boolean? {
        if (pending == 0) return true
        if (pending != 1 || stream < 0 || remaining[stream] != UNBOUNDED) return false
        if (packet.pid(1) != stream || packet.u(3) and 0x10 == 0) return null
        return packet.u(1) and 0x40 != 0
    }

    companion object {
        fun pat(packet: ByteArray) = packet.pid(1) == 0 && packet.u(1) and 0x40 != 0

        /** Ignore a short leading prefix and incomplete trailing packets, never publish either. */
        fun packets(
            input: InputStream,
            stopped: () -> Boolean,
            skipPrefix: Boolean = true,
            write: (ByteArray) -> Unit,
        ) {
            val packet = ByteArray(DVR_PACKET)
            val data = DataInputStream(input.buffered(DVR_PACKET * 128))
            // An HTTP response may start halfway through a packet. Verify the next sync
            // byte before accepting a candidate. Never shift already indexed file offsets.
            if (skipPrefix) {
                var skipped = 0
                while (!stopped()) {
                    data.mark(DVR_PACKET + 1)
                    val candidate = data.read()
                    if (candidate < 0) return
                    if (candidate == DVR_SYNC) {
                        try {
                            data.readFully(packet, 1, DVR_PACKET - 1)
                        } catch (_: EOFException) {
                            return
                        }
                        val aligned = data.read() == DVR_SYNC
                        data.reset()
                        if (aligned) break
                        data.read()
                    }
                    if (++skipped > 4096) throw DvrFailure(DvrIssue.Unsupported)
                }
            }
            while (!stopped()) {
                try {
                    data.readFully(packet)
                } catch (_: EOFException) {
                    return
                }
                if (packet.u(0) != DVR_SYNC) throw DvrFailure(DvrIssue.Network)
                write(packet)
            }
        }

        fun recover(input: InputStream, continuation: Boolean = false): DvrTs? {
            val index = DvrTs(continuation)
            try {
                packets(input, { false }, skipPrefix = false) {
                    if (index.bytes == 0L && !pat(it)) throw DvrFailure(DvrIssue.Invalid)
                    index.accept(it)
                }
            } catch (_: DvrFailure) {
                // Discard a damaged tail, keeping the valid prefix.
            }
            index.finish()
            return index.takeIf { it.playable }
        }
    }

    fun accept(packet: ByteArray) {
        if (bytes > MAX_EXTENT || (!playable && bytes > 16L * 1024 * 1024)) throw DvrFailure(DvrIssue.Unsupported)
        val pid = packet.pid(1)
        val at = packet.offset()
        if (at > DVR_PACKET) throw DvrFailure(DvrIssue.Network)
        if (at < DVR_PACKET) trackPayload(packet, pid, at)
        if (packet.u(1) and 0x40 != 0 && at < DVR_PACKET) {
            if (pid == 0 || pid == pmt) {
                val section = at + packet.u(at) + 1
                if (section + 12 <= DVR_PACKET) {
                    if (pid == 0 && packet.u(section) == 0 && pmt < 0) {
                        // Ignore program number zero (network information).
                        var entry = section + 8
                        while (entry + 4 <= DVR_PACKET && packet.u(entry) == 0 && packet.u(entry + 1) == 0) entry += 4
                        if (entry + 4 <= DVR_PACKET) pmt = packet.pid(entry + 2)
                    } else if (pid == pmt && packet.u(section) == 2 && stream < 0) {
                        stream = elementaryStream(packet, section)
                    }
                }
            } else if (pid == stream && at + 14 <= DVR_PACKET && packet.u(at) == 0 &&
                packet.u(at + 1) == 0 && packet.u(at + 2) == 1
            ) {
                // Starting on an arbitrary inter frame produces a nonempty but often
                // unwatchable file. Ignore its clock until a random-access point arrives.
                if (!ready) ready = videoType == 0 || independent(packet, at)
                val timestamps = packet.u(at + 7) ushr 6
                val offset = if (timestamps == 3) at + 14 else at + 9
                if (ready && timestamps >= 2 && offset + 5 <= DVR_PACKET) time(packet.timestamp(offset))
            }
        }
        bytes += DVR_PACKET
    }

    private fun trackPayload(packet: ByteArray, pid: Int, at: Int) {
        if (packet.u(1) and 0x40 != 0) {
            if (remaining[pid] > 0) throw DvrFailure(DvrIssue.Network)
            if (remaining[pid] == UNBOUNDED) {
                remaining[pid] = 0
                pending--
            }
            if (at + 6 > DVR_PACKET || packet.u(at) != 0 || packet.u(at + 1) != 0 ||
                packet.u(at + 2) != 1 || packet.u(at + 3) < 0xbc
            ) return
            if (pending == 0) {
                safeBytes = bytes
                safeReady = ready
                safeTime = last
                safeStep = step
                safeElapsed = elapsed
                safeLoss = loss
            }
            val size = (packet.u(at + 4) shl 8) or packet.u(at + 5)
            remaining[pid] = if (size == 0) UNBOUNDED else size + 6
            pending++
        }
        val left = remaining[pid]
        if (left == 0) return
        if (left == UNBOUNDED) {
            if (!packet.stuffed(at)) return
        } else if (left > DVR_PACKET - at) {
            remaining[pid] = left - (DVR_PACKET - at)
            return
        }
        remaining[pid] = 0
        pending--
    }

    /** Seal this extent at the last boundary shared by every in-flight stream. */
    fun finish() {
        if (pending == 0) return
        bytes = safeBytes
        ready = safeReady
        last = safeTime
        step = safeStep
        elapsed = safeElapsed
        loss = safeLoss
    }

    private fun elementaryStream(packet: ByteArray, section: Int): Int {
        fun length(at: Int) = ((packet.u(at) and 15) shl 8) or packet.u(at + 1)
        val end = minOf(DVR_PACKET, section + 3 + length(section + 1) - 4)
        var position = section + 12 + length(section + 10)
        var audio = -1
        while (position + 5 <= end) {
            when (packet.u(position)) {
                0x01, 0x02, 0x10, 0x1b, 0x24 -> {
                    videoType = packet.u(position)
                    return packet.pid(position + 1)
                }
                0x03, 0x04, 0x0f, 0x11, 0x81, 0x87 -> if (audio < 0) audio = packet.pid(position + 1)
            }
            position += 5 + length(position + 3)
        }
        return audio
    }

    private fun independent(packet: ByteArray, at: Int): Boolean {
        if (at > 5 && packet.u(5) and 0x40 != 0) return true
        // Some muxers omit random_access_indicator. Recognize a video sequence or an
        // H.264/HEVC access unit carrying its own parameter sets in the PES header packet.
        val start = at + 9 + packet.u(at + 8)
        for (i in start until DVR_PACKET - 3) {
            if (packet.u(i) != 0 || packet.u(i + 1) != 0 || packet.u(i + 2) != 1) continue
            val type = packet.u(i + 3)
            val sync = when (videoType) {
                0x1b -> when (type and 31) { 5, 7 -> true; else -> false }
                0x24 -> when ((type ushr 1) and 63) { 19, 20, 32, 33 -> true; else -> false }
                else -> type == 0xb3 || type == 0xb0
            }
            if (sync) return true
        }
        return false
    }

    private fun time(value: Long) {
        if (last < 0L && previousTime >= 0L) {
            // A dropped group of pictures may coincide exactly with a file or index cut.
            val distance = (value - previousTime + WRAP) % WRAP
            if (distance > 2 * CLOCK && distance < WRAP / 2) loss += distance - previousStep
        } else if (last >= 0L) {
            val distance = (value - last + WRAP) % WRAP
            when {
                distance == 0L -> return
                distance > WRAP - CLOCK -> return // Reordered presentation time without DTS.
                distance > 2 * CLOCK -> {
                    elapsed += step
                    if (distance < WRAP / 2) loss += distance - step
                }
                else -> {
                    elapsed += distance
                    step = distance
                }
            }
        }
        last = value
    }
}
