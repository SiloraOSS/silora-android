package org.siloserver.silo.tv.dvr

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// Tiny generated transport headers with a 10 fps PES timebase. No provider or media fixture.
internal fun dvrPackets(
    samples: Int = 10,
    start: Long = 0,
    randomAccess: Boolean = true,
): ByteArray {
    val bytes = ByteArrayOutputStream()
    fun packet(pid: Int, fill: ByteArray.() -> Unit) {
        val packet = ByteArray(DVR_PACKET)
        packet[0] = 0x47
        packet[1] = (0x40 or (pid ushr 8)).toByte()
        packet[2] = pid.toByte()
        packet[3] = 0x10
        packet.fill()
        bytes.write(packet)
    }
    packet(0) { this[14] = 1; this[16] = 100 } // PAT
    packet(100) { this[5] = 2; this[7] = 18; this[17] = 0x1b; this[19] = 110 } // PMT
    repeat(samples) { index ->
        packet(110) {
            this[3] = 0x30
            this[4] = 1
            if (randomAccess && index == 0) this[5] = 0x40
            this[8] = 1
            this[9] = 0xe0.toByte()
            this[11] = (DVR_PACKET - 6 - 6).toByte() // complete one-packet PES
            this[13] = 0x80.toByte()
            this[14] = 5
            val pts = (start + index * 9_000L) % (1L shl 33)
            this[15] = (0x21L or ((pts ushr 29) and 14)).toByte()
            this[16] = (pts ushr 22).toByte()
            this[17] = ((pts ushr 14) or 1L).toByte()
            this[18] = (pts ushr 7).toByte()
            this[19] = ((pts shl 1) or 1L).toByte()
        }
    }
    return bytes.toByteArray()
}

class DvrMediaTest {
    @get:Rule val temporary = TemporaryFolder()
    private val internal = DvrDestination()
    private val storage by lazy { DvrStorage(temporary.root) { 4_000_000_000L } }
    private val url = "https://fixture.invalid/master.m3u8".toHttpUrl()
    private val program = DvrProgram(DvrChannel("local", 1, "Channel", "Source"), 100, 200, "Show")
    private val timer = DvrAiring(program, internal, 90)
    private val hls = timer.copy(program = program.copy(channel = program.channel.copy(hls = true)))

    private fun capture(target: DvrStorage = storage, response: (String) -> Pair<Int, ByteArray>): DvrCapture {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val (status, body) = response(request.url.encodedPath)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("Fixture").body(body.toResponseBody()).build()
        }.build()
        return DvrCapture(target, client)
    }

    @Test fun signedClockWrapPreservesActualDurationAndDiscardsATornPacket() {
        val bytes = dvrPackets(start = (1L shl 33) - 18_000)
        val ts = assertNotNull(DvrTs.recover((bytes + byteArrayOf(0x47, 1)).inputStream()))
        assertEquals(bytes.size.toLong(), ts.bytes)
        assertEquals(1_000L, ts.durationMs)
        assertEquals(0, ts.missingMs)
    }

    // First 188 bytes of an unbounded video PES. No stuffing or following payload.
    private fun unfinishedVideo() = dvrPackets(1, 90_000).takeLast(DVR_PACKET).toByteArray().apply {
        this[11] = 0
        copyInto(this, destinationOffset = 4, startIndex = 6)
        this[3] = 0x10
    }

    @Test fun recoveryDropsAWholeTransportPacketThatStartedAnIncompleteFrame() {
        val complete = dvrPackets()
        val interrupted = complete + unfinishedVideo() + byteArrayOf(0x47, 0, 0)
        val ts = assertNotNull(DvrTs.recover(interrupted.inputStream()))
        assertEquals(complete.size.toLong(), ts.bytes)
        assertEquals(1_000, ts.durationMs)
        storage.Writer(internal, timer.id, false).use { writer ->
            DvrTs.packets(interrupted.inputStream(), { false }) { writer.append(it, 100) }
            // Process death before publication. Recovery may only index the complete prefix.
        }
        val saved = storage.recover(internal, DvrRecording(timer.id))
        assertEquals(complete.size.toLong(), saved.bytes)
        assertEquals(1_000, saved.durationMs)
        assertEquals(saved, storage.recover(internal, saved))
    }

    @Test fun anExactlyFullVideoPacketCanStillSplitBeforeTheNextProgramTable() {
        val first = dvrPackets(40).apply {
            this[size - DVR_PACKET + 11] = 0 // Unbounded PES with no final stuffing.
            this[size - DVR_PACKET + 5] = 0x40 // Metadata alone cannot prove completion.
        }
        val padding = ByteArray(1_054 * DVR_PACKET)
        for (i in padding.indices step DVR_PACKET) {
            padding[i] = DVR_SYNC.toByte()
            padding[i + 1] = 0x1f
            padding[i + 2] = 0xff.toByte()
            padding[i + 3] = 0x10
        }
        val body = dvrPackets(10, 360_000)
        val second = body.copyOf(2 * DVR_PACKET) + padding + body.copyOfRange(2 * DVR_PACKET, body.size)
        var media = DvrRecording(timer.id)
        capture { 200 to first + second }.run(timer, media, url) { media = it }
        assertEquals(listOf(4_000L, 1_000L), media.parts.map { it.durationMs })
        assertEquals(first.size.toLong(), media.parts.last().offset)
        assertEquals((first.size + second.size).toLong(), media.bytes)
    }

    @Test fun finalBoundaryWaitsForAudioAndAcceptsTheNextVideoStartAsProofOfCompletion() {
        val complete = dvrPackets()
        val audio = ByteArray(DVR_PACKET).apply {
            this[0] = DVR_SYNC.toByte()
            this[1] = 0x40
            this[2] = 111
            this[3] = 0x10
            this[6] = 1
            this[7] = 0xc0.toByte()
            this[8] = 2
            this[9] = 34 // 546 bytes beyond the header, three 184-byte payloads.
        }
        val next = dvrPackets(1, 99_000).takeLast(DVR_PACKET).toByteArray()
        val partial = complete + unfinishedVideo() + audio + next
        val tail = audio.copyOf().apply { this[1] = 0 }
        val incomplete = assertNotNull(DvrTs.recover((partial + tail).inputStream()))
        assertEquals(complete.size.toLong(), incomplete.bytes)
        assertEquals(1_000, incomplete.durationMs)
        val all = partial + tail + tail
        val full = assertNotNull(DvrTs.recover(all.inputStream()))
        assertEquals(all.size.toLong(), full.bytes)
        assertEquals(1_200, full.durationMs)
    }

    @Test fun cancelledTsAndHlsPhysicallyEndOnTheLastCompleteSample() {
        val complete = dvrPackets()
        for (row in listOf(timer, hls.copy(id = dvrId()))) {
            lateinit var probe: DvrCapture
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val body = if (row.program.channel.hls && request.url == url) {
                    "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\npart.ts".toResponseBody()
                } else {
                    object : ByteArrayInputStream(complete + unfinishedVideo()) {
                        override fun read(target: ByteArray, offset: Int, length: Int): Int {
                            val size = super.read(target, offset, length)
                            if (size >= 0) return size
                            probe.cancel()
                            throw IOException("Interrupted read")
                        }
                    }.source().buffer().asResponseBody()
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200)
                    .message("Fixture").body(body).build()
            }.build()
            probe = DvrCapture(storage, client)
            var media = DvrRecording(row.id)
            assertEquals(DvrIssue.None, probe.run(row, media, url) { media = it })
            assertEquals(1_000L, media.durationMs)
            assertEquals(complete.size.toLong(), media.bytes)
            storage.open(internal, row.id, media.parts.single()).use {
                assertContentEquals(complete, it.readBytes())
            }
            assertEquals(media, storage.recover(internal, media))
        }
    }

    @Test fun interFramesAloneAndProgramsWithoutSamplesAreNotPlayable() {
        assertNull(DvrTs.recover(dvrPackets(randomAccess = false).inputStream()))
        assertNull(DvrTs.recover(dvrPackets(samples = 0).inputStream()))
        assertNull(DvrTs.recover(ByteArray(0).inputStream()))
        assertNull(DvrTs.recover("not media".byteInputStream()))
    }

    @Test fun earlyDisconnectCheckpointsEvenAShortLastExtentAndReopeningUsesANewFile() {
        val ts = dvrPackets(40) + dvrPackets(1, 360_000)
        val output = mutableListOf<DvrRecording>()
        val issue = capture { 200 to ts }.run(timer, DvrRecording(timer.id), url, output::add)
        assertEquals(DvrIssue.Network, issue)
        val first = output.first()
        val last = output.last()
        assertEquals(4_000L, first.durationMs)
        assertEquals(4_100L, last.durationMs)
        assertEquals(ts.size.toLong(), last.bytes)
        assertEquals(last.parts[0].location, last.parts[1].location)
        assertEquals(first.bytes, last.parts[1].offset)
        assertFalse(first.playlist(true).contains("1.ts"))
        assertFalse(last.playlist(true).contains("ENDLIST"))
        assertTrue(last.playlist(false).endsWith("#EXT-X-ENDLIST\n"))
        assertFalse(last.playlist(false).contains(last.parts[1].location))
        assertEquals(DvrIssue.None, storage.validate(internal, last))
        val overlap = last.copy(parts = listOf(last.parts[0], last.parts[1].copy(offset = 0)))
        assertEquals(DvrIssue.Invalid, storage.validate(internal, overlap))
        val invalid = capture { error("An overlapping index must stop a new recording attempt") }
        assertEquals(DvrIssue.Invalid, invalid.run(timer, overlap, url) {})
        val copy = ByteArrayOutputStream()
        for (part in last.parts) {
            storage.open(internal, last.id, part).use { file ->
                val segment = ByteArray(part.bytes.toInt())
                DataInputStream(file).readFully(segment)
                copy.write(segment)
            }
        }
        assertContentEquals(ts, copy.toByteArray())
        capture { 200 to dvrPackets() }.run(timer, last.copy(lastWrite = 1), url, output::add)
        val restarted = output.last()
        assertTrue(restarted.parts.last().discontinuity)
        assertTrue(restarted.parts.last().location != last.parts.last().location)
        assertEquals(5_100L, restarted.durationMs)
        assertEquals(1, restarted.gaps.size)
    }

    @Test fun requestCancelledBeforeDispatchNeverOpensAnUpstream() {
        val capture = capture { error("Cancelled before dispatch") }
        capture.cancel()
        assertEquals(DvrIssue.None, capture.run(timer, DvrRecording(timer.id), url) { error("No publish") })
        assertEquals(DvrIssue.Interrupted, capture.assessHls(url))
    }

    @Test fun missingTimeAtAnIndexBoundaryDoesNotInflatePlayableDuration() {
        val ts = dvrPackets(40) + dvrPackets(10, 7 * 90_000L)
        var recording = DvrRecording(timer.id)
        val issue = capture { 200 to ts }.run(timer, recording, url) { recording = it }
        assertEquals(DvrIssue.Network, issue)
        assertEquals(5_000L, recording.durationMs)
        assertEquals(3L, recording.gaps.single().let { it.end - it.start })
        assertTrue(recording.parts.last().discontinuity)
    }

    @Test fun rejectedIdentityUnavailableDriveAndFullDiskNeverOpenAnUpstream() {
        val probe = capture { error("Invalid destination opened a provider") }
        val fake = timer.copy(id = "../other")
        val media = DvrRecording(timer.id)
        val orphan = media.copy(parts = listOf(DvrPart(dvrId(), 188, 100, 0)))
        assertEquals(DvrIssue.Invalid, probe.run(fake, DvrRecording(fake.id), url) {})
        assertEquals(DvrIssue.Storage, probe.run(timer, orphan, url) {})
        val usb = timer.copy(destination = DvrDestination("content://other/tree/private"))
        assertEquals(DvrIssue.Drive, probe.run(usb, media, url) {})
        val full = capture(DvrStorage(temporary.root) { 0L }) { error("Disk already full") }
        assertEquals(DvrIssue.NoSpace, full.run(timer, media, url) {})
        assertTrue(temporary.root.walk().none { it.isFile })
    }

    @Test fun responsesThatCannotBeSavedNeverBecomePlayable() {
        fun attempt(code: Int, bytes: ByteArray) = capture { code to bytes }
            .run(timer, DvrRecording(timer.id), url) { error("No frames") }
        assertEquals(DvrIssue.Login, attempt(403, ByteArray(0)))
        assertEquals(DvrIssue.Network, attempt(503, ByteArray(0)))
        assertEquals(DvrIssue.Network, attempt(200, ByteArray(0)))
        assertEquals(DvrIssue.Network, attempt(200, dvrPackets().copyOf(90)))
        assertEquals(DvrIssue.Unsupported, attempt(200, "<html>".toByteArray()))
        val scrambled = dvrPackets().apply { this[2 * DVR_PACKET + 3] = 0xb0.toByte() }
        assertEquals(DvrIssue.Unsupported, attempt(200, scrambled))
        assertEquals(DvrIssue.Unsupported, attempt(200, dvrPackets(samples = 0)))
        val empty = DvrRecording(timer.id)
        assertEquals(empty, storage.recover(internal, empty))
        assertTrue(storage.delete(internal, empty))
        assertTrue(temporary.root.walk().none { it.isFile })
    }

    @Test fun setupFollowsOneClearVariantAndDoesNotFetchAnyMedia() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=8000000,AUDIO="separate"
            no.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4000000
            muxed/index.m3u8
        """.trimIndent()
        val requests = mutableListOf<String>()
        val probe = capture {
            requests += it
            200 to when (it) {
                "/master.m3u8" -> master
                "/muxed/index.m3u8" -> "#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\nvideo.ts"
                else -> error("Unexpected segment request")
            }.toByteArray()
        }
        assertEquals(DvrIssue.None, probe.assessHls(url))
        assertEquals(listOf("/master.m3u8", "/muxed/index.m3u8"), requests)
    }

    @Test fun http10RetriesStaleHlsConnectionsWithoutReopeningDirectTsOrRepeatingSegments() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000\nmux/index.m3u8".toByteArray()
        val live = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:1,\n7.ts"
        val refreshed = "$live\n#EXTINF:1,\n8.ts"
        val replies = listOf(null, master, live.toByteArray(), master, live.toByteArray(),
            dvrPackets(), refreshed.toByteArray(), dvrPackets(start = 90_000))
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            // Like Python's BaseHTTPRequestHandler, send a known content length and
            // close every HTTP/1.0 connection without an explicit Connection header.
            val requests = FutureTask {
                replies.map { body ->
                    server.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val reader = socket.getInputStream().bufferedReader()
                        val path = reader.readLine().split(' ')[1]
                        while (!reader.readLine().isNullOrEmpty()) {
                            // Consume request headers through the blank line.
                        }
                        val status = if (body == null) "408 Request Timeout" else "200 OK"
                        val header = "HTTP/1.0 $status\r\nContent-Length: ${body?.size ?: 0}\r\n\r\n"
                        socket.getOutputStream().apply {
                            write(header.toByteArray())
                            if (body != null) write(body)
                            flush()
                        }
                        path
                    }
                }
            }
            thread(isDaemon = true) { requests.run() }
            val source = "http://127.0.0.1:${server.localPort}/master.m3u8".toHttpUrl()
            val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build()
            // OkHttp can retry 408. The service alone controls reconnects on direct TS.
            val stream = checkNotNull(source.resolve("live.ts"))
            assertEquals(DvrIssue.Network, DvrCapture(storage, client).run(timer, DvrRecording(timer.id), stream) {
                error("A timed-out stream must not produce media")
            })
            val capture = DvrCapture(storage, client)
            assertEquals(DvrIssue.None, capture.assessHls(source))
            val committed = mutableListOf<Long?>()
            var media = DvrRecording(hls.id)
            assertEquals(DvrIssue.None, capture.run(hls, media, source) {
                media = it
                committed += it.sequence
                if (it.sequence == 8L) capture.cancel()
            })
            assertEquals(listOf<Long?>(7, 8), committed)
            assertEquals(2_000L, media.durationMs)
            assertTrue(media.gaps.isEmpty())
            assertEquals(listOf("/live.ts", "/master.m3u8", "/mux/index.m3u8", "/master.m3u8", "/mux/index.m3u8",
                "/mux/7.ts", "/mux/index.m3u8", "/mux/8.ts"), requests.get(3, TimeUnit.SECONDS))
        }
    }

    @Test fun transportDamageKeepsTheValidPrefixAndAllowsADirectRetry() {
        val good = dvrPackets()
        for (damaged in listOf(
            dvrPackets().apply { this[0] = 0 },
            dvrPackets().apply { this[1] = 0xc0.toByte() },
        )) {
            val row = timer.copy(id = dvrId())
            var saved = DvrRecording(row.id)
            val probe = capture { 200 to good + damaged }
            assertEquals(DvrIssue.Network, probe.run(row, saved, url) { saved = it })
            assertEquals(good.size.toLong(), saved.bytes)
            assertEquals(1_000L, saved.durationMs)
            assertEquals(DvrIssue.None, storage.validate(internal, saved))
        }
    }

    @Test fun damagedEmptyTruncatedAndDependentHlsSegmentsDoNotHideTheNextPlayableOne() {
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:7\n" +
            (7..12).joinToString("\n") { "#EXTINF:1,\n$it.ts" }
        val requests = mutableListOf<String>()
        val probe = capture { path ->
            requests.add(path)
            200 to when (path) {
                "/master.m3u8" -> manifest.toByteArray()
                "/7.ts", "/12.ts" -> dvrPackets()
                "/8.ts" -> dvrPackets().apply { this[4 * DVR_PACKET] = 0 }
                "/9.ts" -> ByteArray(0)
                "/10.ts" -> dvrPackets().copyOf(100)
                "/11.ts" -> dvrPackets(randomAccess = false)
                else -> error("Unexpected segment")
            }
        }
        var result = DvrRecording(hls.id, sequence = 6)
        assertEquals(DvrIssue.None, probe.run(hls, result, url) {
            result = it
            if (it.sequence == 12L) probe.cancel()
        })
        assertEquals(listOf("/master.m3u8") + (7..12).map { "/$it.ts" }, requests)
        assertEquals(2_000L, result.durationMs)
        assertEquals(4L, result.gaps.single().let { it.end - it.start })
        assertTrue(result.parts.last().discontinuity)
        assertEquals(DvrIssue.None, storage.validate(internal, result))
    }

    @Test fun aPlaylistAdvancingWithoutMediaReturnsToTheBoundedNetworkRetry() {
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:7\n" +
            (7..13).joinToString("\n") { "#EXTINF:1,\n$it.ts" }
        var count = 0
        val probe = capture { path ->
            if (path == "/master.m3u8") 200 to manifest.toByteArray()
            else {
                check(++count <= 6)
                (if (count % 2 == 0) 404 else 200) to ByteArray(0)
            }
        }
        var result = DvrRecording(hls.id, sequence = 6)
        assertEquals(DvrIssue.Network, probe.run(hls, result, url) { result = it })
        assertEquals(6, count)
        assertEquals(12L, result.sequence)
        assertFalse(result.playable)
        assertEquals(6L, result.gaps.single().let { it.end - it.start })
    }

    @Test fun anUnsupportedFirstSegmentOrScrambledContinuationStillStopsTheReader() {
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:7\n" +
            (7..9).joinToString("\n") { "#EXTINF:1,\n$it.ts" }
        for (first in listOf(true, false)) {
            val row = hls.copy(id = dvrId())
            val probe = capture { path ->
                200 to when (path) {
                    "/master.m3u8" -> manifest.toByteArray()
                    "/7.ts" -> dvrPackets(randomAccess = !first)
                    "/8.ts" -> dvrPackets().apply { this[2 * DVR_PACKET + 3] = 0xb0.toByte() }
                    else -> error("Unsupported HLS should stop")
                }
            }
            var result = DvrRecording(row.id, sequence = 6)
            assertEquals(DvrIssue.Unsupported, probe.run(row, result, url) { result = it })
            assertEquals(if (first) 0L else 1_000L, result.durationMs)
        }
    }

    @Test fun acceptsInBandAudioAndContiguousDependentSegments() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="avc1.4d001f,mp4a.40.2",AUDIO="main"
            index.m3u8
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="main",NAME="English",DEFAULT=YES
        """.trimIndent()
        val media = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXT-X-MEDIA-SEQUENCE:7
            #EXTINF:1.0,
            a.ts
            #EXTINF:1.0,
            b.ts
        """.trimIndent()
        val probe = capture {
            200 to when (it) {
                "/master.m3u8" -> master.toByteArray()
                "/index.m3u8" -> media.toByteArray()
                "/a.ts" -> dvrPackets()
                "/b.ts" -> dvrPackets(start = 90_000, randomAccess = false)
                else -> error("Wrong rendition")
            }
        }
        assertEquals(DvrIssue.None, probe.assessHls(url))
        var result = DvrRecording(hls.id, sequence = 6)
        assertEquals(DvrIssue.None, probe.run(hls, result, url) {
            result = it
            if (it.sequence == 8L) probe.cancel()
        })
        assertEquals(2_000L, result.durationMs)
        assertFalse(result.parts.last().discontinuity)
    }

    @Test fun malformedMastersAndExternalAudioCannotTriggerSegmentRequestsAtSetup() {
        for (body in listOf(
            "#EXT-X-STREAM-INF:BANDWIDTH=1000000\nmovie.ts?session=opaque",
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",NAME=\"main\",URI=\"audio.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=500000,AUDIO=\"a\"\nvideo.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=1000000\n#EXT-X-STREAM-INF:BANDWIDTH=500000\nvideo.m3u8",
        )) {
            val probe = capture {
                assertEquals("/master.m3u8", it)
                200 to "#EXTM3U\n$body".toByteArray()
            }
            assertEquals(DvrIssue.Unsupported, probe.assessHls(url))
        }
    }

    @Test fun manifestRefusesEncryptedFragmentedByteRangeAndNonLiveSources() {
        val prefix = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n"
        val segment = "#EXTINF:4,\nsegment.ts"
        for (rule in listOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key\"", "#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES",
            "#EXT-X-MAP:URI=\"init.mp4\"", "#EXT-X-BYTERANGE:188@0", "#EXT-X-PLAYLIST-TYPE:VOD",
            "#EXT-X-I-FRAMES-ONLY", "#EXT-X-SKIP:SKIPPED-SEGMENTS=2",
        )) {
            val probe = capture { 200 to "$prefix$rule\n$segment".toByteArray() }
            assertEquals(DvrIssue.Unsupported, probe.assessHls(url), rule)
        }
        for (entry in listOf("segment.m4s", "file:///local.ts", "https://user:pass@fixture.invalid/a.ts",
                "a.ts\n#EXT-X-ENDLIST")) {
            val probe = capture { 200 to "${prefix}#EXTINF:4,\n$entry".toByteArray() }
            assertEquals(DvrIssue.Unsupported, probe.assessHls(url), entry)
        }
    }

    @Test fun hlsHonorsCommittedSequenceRolloverAndGapsWithoutRepeatingMedia() {
        val manifest = """
            #EXTM3U
            #EXT-X-TARGETDURATION:1
            #EXT-X-MEDIA-SEQUENCE:100
            #EXTINF:1,
            old.ts
            #EXTINF:1,
            a.ts
            #EXTINF:1,
            a.ts
            #EXT-X-GAP
            #EXTINF:1,
            absent.ts
            #EXTINF:1,
            lost.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:1,
            b.ts
        """.trimIndent()
        val requests = mutableListOf<String>()
        val probe = capture {
            requests += it
            when (it) {
                "/master.m3u8" -> 200 to manifest.toByteArray()
                "/a.ts", "/b.ts" -> 200 to dvrPackets()
                "/lost.ts" -> 404 to ByteArray(0)
                else -> error("Unexpected request")
            }
        }
        var output = DvrRecording(hls.id, sequence = 100)
        val issue = probe.run(hls, output, url) {
            output = it
            if (it.sequence == 105L) probe.cancel()
        }
        assertEquals(DvrIssue.None, issue)
        assertEquals(listOf("/master.m3u8", "/a.ts", "/lost.ts", "/b.ts"), requests)
        assertEquals(2, output.parts.size)
        assertEquals(2_000L, output.durationMs)
        assertEquals(3L, output.gaps.single().let { it.end - it.start })
        assertTrue(output.parts.last().discontinuity)
        assertTrue(output.playlist(false).contains("#EXT-X-DISCONTINUITY"))
        assertEquals(105L, output.sequence)
    }

    @Test fun hlsLiveStartIgnoresBufferedHistoryAndMissingSequencesAreReported() {
        val first = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:7\n#EXTINF:1,\nold.ts\n#EXTINF:1,\nlive.ts"
        val moved = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:11\n#EXTINF:1,\nnew.ts\n#EXT-X-ENDLIST"
        var requests = 0
        val probe = capture {
            when (it) {
                "/master.m3u8" -> 200 to (if (++requests == 1) first else moved).toByteArray()
                "/live.ts", "/new.ts" -> 200 to dvrPackets()
                else -> error("Playback history should not be requested")
            }
        }
        var result = DvrRecording(hls.id)
        assertEquals(DvrIssue.Network, probe.run(hls, result, url) { result = it })
        assertEquals(11, result.sequence)
        assertEquals(2_000L, result.durationMs)
        assertEquals(2L, result.gaps.single().let { it.end - it.start })
        assertEquals(2, requests)
    }

    @Test fun hlsReconnectUsesMissingMediaRatherThanElapsedTimeBetweenDownloads() {
        fun resume(previous: DvrRecording, sequence: Long, bytes: ByteArray): DvrRecording {
            val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-MEDIA-SEQUENCE:$sequence\n#EXTINF:10,\nlive.ts"
            val probe = capture {
                when (it) {
                    "/master.m3u8" -> 200 to manifest.toByteArray()
                    "/live.ts" -> 200 to bytes
                    else -> error("Unexpected request")
                }
            }
            var saved = previous
            assertEquals(DvrIssue.None, probe.run(hls, previous, url) {
                saved = it
                if (it.sequence == sequence) probe.cancel()
            })
            return saved
        }
        val first = resume(DvrRecording(hls.id), 7, dvrPackets(100))
        val delayed = first.copy(lastWrite = System.currentTimeMillis() / 1000 - 12)
        val continuous = resume(delayed, 8, dvrPackets(100, 900_000))
        assertEquals(20_000L, continuous.durationMs)
        assertTrue(continuous.gaps.isEmpty())
        val skipped = resume(delayed, 9, dvrPackets(100, 1_800_000))
        assertEquals(10L, skipped.gaps.single().let { it.end - it.start })
        val damaged = resume(delayed, 8, dvrPackets(50) + dvrPackets(50, 8 * 90_000L))
        assertEquals(3L, damaged.gaps.single().let { it.end - it.start })
    }

    @Test fun recoveredTailIsIdempotentAndNeverAdoptsAFilename() {
        val recording = DvrRecording(dvrId())
        val writer = storage.Writer(internal, recording.id, false)
        fun write(ts: ByteArray) = DvrTs.packets(ts.inputStream(), { false }) { writer.append(it, 100) }
        write(dvrPackets())
        val first = writer.commit(1000, false)
        write(dvrPackets(5, 90_000L))
        writer.close() // Process lost before the second index commit.
        val unrelated = temporary.root.resolve("media/Silora-${recording.id}/${dvrId()}.ts")
        unrelated.writeBytes(dvrPackets())
        val saved = storage.recover(internal, recording.copy(parts = listOf(first), firstWrite = 100))
        assertEquals(1500, saved.durationMs)
        assertEquals(2, saved.parts.size)
        assertEquals(saved, storage.recover(internal, saved))
        assertTrue(storage.delete(internal, saved))
        assertTrue(unrelated.exists())
    }

    @Test fun storageChecksReserveWithoutOverflowOrSpillAndAlwaysRemoveTheirProbe() {
        var free: Long? = null
        val storage = DvrStorage(temporary.root) { free }
        assertEquals(DvrSpace(null), storage.check(internal))
        free = 512L shl 20
        assertEquals(DvrIssue.NoSpace, storage.check(internal).issue)
        free = 1L shl 30
        assertEquals(DvrIssue.NoSpace, storage.check(internal, Long.MAX_VALUE).issue)
        assertEquals(DvrIssue.None, storage.check(internal, 512L shl 20).issue)
        assertEquals(DvrIssue.Drive, storage.check(DvrDestination("content://other/provider")).issue)
        assertTrue(temporary.root.walk().none { it.isFile })
    }

    @Test fun reserveCheckStopsAtTheNextBlockAndRetainsThePreviousReadableRange() {
        var free = 1L shl 30
        val storage = DvrStorage(temporary.root) { free }
        val writer = storage.Writer(internal, timer.id, false)
        val packet = dvrPackets().copyOf(DVR_PACKET)
        writer.append(packet, 100)
        val committed = writer.commit(100, false)
        free = 0L
        val failure = assertFailsWith<DvrFailure> { repeat(12_000) { writer.append(packet, 100) } }
        assertEquals(DvrIssue.NoSpace, failure.issue)
        writer.close()
        assertEquals(DVR_SYNC, storage.open(internal, timer.id, committed).use { it.read() })
    }

    @Test fun shortFileOffersOnlyWholeExtentsAndRestoringItRestoresTheFullTimeline() {
        val parts = storage.Writer(internal, timer.id, false).use { writer ->
            List(3) { i ->
                DvrTs.packets(dvrPackets(start = i * 90_000L).inputStream(), { false }) { writer.append(it, 100 + i.toLong()) }
                writer.commit(1000, false)
            }
        }
        val media = DvrRecording(timer.id, parts, resumeMs = 2300)
        val file = temporary.root.resolve("media/Silora-${media.id}/${parts.first().location}.ts")
        val original = file.readBytes()
        file.writeBytes(original.copyOf(original.size - 1))
        assertEquals(DvrInspection(DvrIssue.Storage, 2), storage.inspect(internal, media))
        assertEquals(media, storage.recover(internal, media))
        assertEquals(DVR_SYNC, storage.open(internal, media.id, parts[1]).use { it.read() })
        assertFailsWith<IOException> { storage.open(internal, media.id, parts[2]) }
        file.writeBytes(original.clone().apply { this[size - DVR_PACKET] = 0 })
        assertEquals(DvrInspection(DvrIssue.Invalid, 2), storage.inspect(internal, media))
        file.writeBytes(original)
        assertEquals(DvrInspection(DvrIssue.None, 3), storage.inspect(internal, media))
        file.writeBytes(original.copyOf(parts[0].bytes.toInt()))
        assertEquals(DvrInspection(DvrIssue.Storage, 1), storage.inspect(internal, media))
        assertTrue(storage.delete(internal, media))
        assertFalse(file.exists())
    }

    @Test fun aReplacedDocumentIsNeitherPlayedNorRemovedAndDeletionCanBeRetried() {
        val storage = DvrStorage(temporary.root, rotateAfter = 1) { 1L shl 30 }
        val parts = storage.Writer(internal, timer.id, false).use { writer ->
            List(2) {
                DvrTs.packets(dvrPackets().inputStream(), { false }) { writer.append(it, 100) }
                writer.commit(1000, false)
            }
        }
        assertTrue(parts[0].location != parts[1].location)
        val recording = DvrRecording(timer.id, parts)
        val path = temporary.root.resolve("media/Silora-${timer.id}/${parts[1].location}.ts")
        val bytes = path.readBytes()
        val previous = path.resolveSibling("${parts[0].location}.ts")
        // Same association table, different payload. A PAT alone cannot prove ownership.
        val replacement = dvrPackets(start = 90_000)
        path.writeBytes(replacement)
        assertEquals(DvrIssue.Storage, storage.validate(internal, recording))
        assertEquals(DvrInspection(DvrIssue.Storage, 1), storage.inspect(internal, recording))
        assertFalse(storage.delete(internal, recording))
        assertContentEquals(replacement, path.readBytes())
        assertTrue(previous.exists())
        assertTrue(path.delete())
        assertEquals(DvrInspection(DvrIssue.Storage, 1), storage.inspect(internal, recording))
        path.writeBytes(bytes)
        assertEquals(DvrInspection(DvrIssue.None, 2), storage.inspect(internal, recording))
        assertTrue(previous.delete()) // Simulate a previous attempt interrupted after one removal.
        assertTrue(storage.delete(internal, recording))
        assertFalse(path.exists())
    }

    @Test fun receiptAndRecordingIdsCannotEscapeThePrivateDirectory() {
        val fake = DvrRecording("../../escape", listOf(DvrPart("../outside", 188, 100, 0)))
        assertFalse(storage.delete(internal, fake))
        assertFailsWith<IOException> { storage.open(internal, fake.id, fake.parts.single()) }
    }

    @Test fun symlinkedDataAndReceiptsCannotMoveOwnership() {
        val part = storage.Writer(internal, timer.id, false).use { writer ->
            DvrTs.packets(dvrPackets().inputStream(), { false }) { writer.append(it, 100) }
            writer.commit(1000, false)
        }
        val recording = DvrRecording(timer.id, listOf(part))
        for (path in listOf(
            temporary.root.resolve("index/${timer.id}/${part.location}"),
            temporary.root.resolve("media/Silora-${timer.id}/${part.location}.ts"),
        )) {
            val moved = temporary.root.resolve(path.name)
            assertTrue(path.renameTo(moved))
            Files.createSymbolicLink(path.toPath(), moved.toPath())
            assertFailsWith<IOException> { storage.open(internal, timer.id, part) }
            assertFalse(storage.delete(internal, recording))
            assertTrue(moved.isFile)
            assertTrue(path.delete())
            assertTrue(moved.renameTo(path))
        }
        assertTrue(storage.delete(internal, recording))
    }
}
