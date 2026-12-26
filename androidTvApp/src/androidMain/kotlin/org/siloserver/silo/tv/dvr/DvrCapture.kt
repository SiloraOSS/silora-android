package org.siloserver.silo.tv.dvr

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

private const val MANIFEST_LIMIT = 1024L * 1024
private val manifestTimeout = TimeUnit.SECONDS.toNanos(8)
private const val EXTENT_MS = 4_000L
private const val LOOK_AHEAD_PACKETS = 2048
private const val MAX_UNUSABLE_SEGMENTS = 6

/**
 * One blocking attempt on the recording service's I/O worker. The service owns reservation,
 * retry and the monotonic deadline. Cancellation also interrupts a stalled read or HLS wait.
 */
internal class DvrCapture(private val storage: DvrStorage, http: OkHttpClient) {
    // Only the recording service may reconnect a continuous live reader.
    private val streamClient = http.newBuilder()
        .retryOnConnectionFailure(false)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    // Independent HLS GETs can encounter a pooled socket closed by the server.
    // Let OkHttp recover before it hands us a response, within one call budget.
    private val hlsClient = streamClient.newBuilder()
        .retryOnConnectionFailure(true)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    private val hls = DvrHls(::manifest)
    private val stopped = CountDownLatch(1)
    @Volatile private var cancelled = false
    private var active: Call? = null
    private var probeDeadline: Long? = null

    fun cancel() {
        synchronized(this) {
            cancelled = true
            active?.cancel()
            stopped.countDown()
        }
    }

    private fun <T> fetch(
        client: OkHttpClient,
        url: HttpUrl,
        playlist: Boolean = false,
        consume: (Response) -> T,
    ): T {
        val call = client.newCall(Request.Builder().url(url).build())
        if (playlist) {
            val budget = probeDeadline?.minus(System.nanoTime()) ?: manifestTimeout
            if (budget <= 0L) throw IOException()
            call.timeout().timeout(budget, TimeUnit.NANOSECONDS)
        }
        synchronized(this) {
            if (cancelled) throw IOException()
            active = call
        }
        try {
            call.execute().use { response ->
                if (response.code == 401 || response.code == 403) throw DvrFailure(DvrIssue.Login)
                return consume(response)
            }
        } finally {
            synchronized(this) { active = null }
        }
    }

    private fun manifest(url: HttpUrl): Pair<HttpUrl, String> = fetch(hlsClient, url, playlist = true) { response ->
        if (!response.isSuccessful) throw IOException()
        val source = response.body.source()
        val bytes = Buffer()
        while (source.read(bytes, 8192L) != -1L) {
            if (bytes.size > MANIFEST_LIMIT) throw DvrFailure(DvrIssue.Unsupported)
        }
        response.request.url to bytes.readUtf8()
    }

    fun assessHls(url: HttpUrl): DvrIssue = try {
        // The master and chosen playlist share a single preflight time budget.
        probeDeadline = System.nanoTime() + manifestTimeout
        if (hls.load(url).ended) DvrIssue.Unsupported else DvrIssue.None
    } catch (failure: DvrFailure) {
        failure.issue
    } catch (_: IOException) {
        if (cancelled) DvrIssue.Interrupted else DvrIssue.Network
    } finally {
        probeDeadline = null
    }

    fun run(
        airing: DvrAiring,
        recording: DvrRecording,
        url: HttpUrl,
        publish: (DvrRecording) -> Unit,
    ): DvrIssue {
        if (airing.id != recording.id) return DvrIssue.Invalid
        if (cancelled) return DvrIssue.None
        return try {
            storage.authorize(airing.destination, recording)
            val playlist = airing.program.channel.hls
            val writer = storage.Writer(airing.destination, recording.id, playlist)
            CaptureIndex(recording, writer, publish, hls = playlist).use { index ->
                if (playlist) {
                    captureHls(url, index)
                } else {
                    fetch(streamClient, url) { response ->
                        if (!response.isSuccessful) throw IOException()
                        val source = response.body.source()
                        if (source.exhausted() || source.buffer[0].toInt() == DVR_SYNC &&
                            !source.request(DVR_PACKET.toLong())) throw IOException()
                        captureTs(source.inputStream(), index)
                    }
                }
            }
            // EOF on a live stream before cancellation calls for bounded recovery.
            if (cancelled) DvrIssue.None else DvrIssue.Network
        } catch (failure: DvrFailure) {
            failure.issue
        } catch (_: IOException) {
            if (cancelled) DvrIssue.None else DvrIssue.Network
        }
    }

    private fun captureTs(input: InputStream, index: CaptureIndex) {
        var ts = DvrTs()
        var skipped = 0
        var lookAhead: MutableList<ByteArray>? = null
        fun append(packet: ByteArray) {
            ts.accept(packet)
            index.append(packet)
        }
        try {
            DvrTs.packets(input, { cancelled }) { packet ->
                val held = lookAhead
                if (held != null || DvrTs.pat(packet) && ts.durationMs >= EXTENT_MS) {
                    // Keep a PAT immediately before a keyframe even when the preceding
                    // unbounded PES ended on a full packet. A constant-rate stream may
                    // interpose many null packets. Bound the queue to 376 KiB of payload.
                    val boundary = ts.boundaryBefore(packet)
                    if (boundary == null && (held?.size ?: 0) < LOOK_AHEAD_PACKETS) {
                        val queue = held ?: mutableListOf<ByteArray>().also { lookAhead = it }
                        queue.add(packet.copyOf())
                        return@packets
                    }
                    if (boundary == true) {
                        index.commit(ts)
                        ts = DvrTs(continuation = true, previous = ts)
                    }
                    lookAhead = null
                    held?.forEach { append(it) }
                }
                if (ts.bytes == 0L && !DvrTs.pat(packet)) {
                    if (++skipped > 50_000) throw DvrFailure(DvrIssue.Unsupported)
                } else {
                    append(packet)
                }
            }
        } finally {
            // Flush the playable prefix even when a stop races a blocked read. A failed
            // append can leave fewer bytes on disk than the in-memory TS index describes.
            index.commit(ts, interrupted = true)
        }
        if (!cancelled && !index.current.playable) throw DvrFailure(DvrIssue.Unsupported)
    }

    private fun captureHls(url: HttpUrl, index: CaptureIndex) {
        var playlist = hls.load(url)
        if (playlist.ended) throw DvrFailure(DvrIssue.Unsupported)
        // A recording begins at the live edge, never at the oldest buffered listing.
        var next = index.current.sequence?.plus(1) ?: playlist.segments.last().sequence
        var previous: HttpUrl? = null
        var previousTs: DvrTs? = null
        var lastProgress = System.nanoTime()
        var unusable = 0
        while (!cancelled) {
            for (segment in playlist.segments) {
                if (cancelled) return
                if (segment.sequence < next) continue
                val before = index.current.parts.size
                if (segment.sequence > next) {
                    val count = (segment.sequence - next).coerceAtMost(86_400L)
                    index.missing(count * playlist.targetMs, segment.sequence - 1)
                }
                if (segment.gap || previous == segment.url) {
                    index.missing(segment.durationMs, segment.sequence)
                } else {
                    // The same filename may be reused legitimately after playlist rollover.
                    previous = segment.url
                    fetch(hlsClient, segment.url) { response ->
                        if (response.code == 404 || response.code == 410) {
                            index.missing(segment.durationMs, segment.sequence)
                            return@fetch
                        }
                        if (!response.isSuccessful) throw IOException()
                        if (response.body.source().exhausted()) {
                            index.missing(segment.durationMs, segment.sequence)
                            return@fetch
                        }
                        // A clear TS playlist may rely on a keyframe in a preceding
                        // segment, except at the start, after a hole or at a discontinuity.
                        val continues = index.continuous && !segment.discontinuity
                        val ts = DvrTs(continues, if (continues) previousTs else null)
                        var skipped = 0
                        try {
                            DvrTs.packets(response.body.byteStream(), { cancelled }) { packet ->
                                if (ts.bytes > 0 || DvrTs.pat(packet)) {
                                    ts.accept(packet)
                                    index.append(packet)
                                } else if (++skipped > 50_000) {
                                    throw DvrFailure(DvrIssue.Unsupported)
                                }
                            }
                        } catch (failure: IOException) {
                            // A user stop keeps the readable prefix. On network failure the
                            // service retries this sequence, so discard the incomplete copy.
                            if (cancelled || failure is DvrFailure && failure.issue == DvrIssue.NoSpace) {
                                index.commit(ts, segment, interrupted = true)
                            } else if (failure is DvrFailure && failure.issue == DvrIssue.Network) {
                                // The segment body itself is damaged. Keep the surrounding
                                // segments and advance once, just as for a missing sequence.
                                index.discard()
                                index.missing(segment.durationMs, segment.sequence)
                                return@fetch
                            } else if (failure !is DvrFailure || failure.issue == DvrIssue.Unsupported) {
                                index.discard()
                            }
                            throw failure
                        }
                        if (!cancelled && !ts.playable) {
                            index.discard()
                            if (!index.current.playable) throw DvrFailure(DvrIssue.Unsupported)
                            // After losing part of a clear stream, a dependent
                            // segment may need a keyframe from the missing one.
                            // Wait for the next independent segment. Explicit
                            // format and scrambling failures still propagate.
                            index.missing(segment.durationMs, segment.sequence)
                            return@fetch
                        }
                        index.commit(ts, segment, interrupted = cancelled)
                        previousTs = ts
                    }
                }
                next = segment.sequence + 1
                // A rolling playlist can advance indefinitely without saving
                // video. Give the service its normal bounded retry path.
                if (index.current.parts.size > before) {
                    lastProgress = System.nanoTime()
                    unusable = 0
                } else if (++unusable >= MAX_UNUSABLE_SEGMENTS) {
                    throw IOException()
                }
            }
            if (playlist.ended) return
            val idle = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lastProgress)
            if (idle > maxOf(20_000L, 3 * playlist.targetMs)) throw IOException()
            try {
                if (stopped.await((playlist.targetMs / 2).coerceIn(500L, 5_000L), TimeUnit.MILLISECONDS)) return
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw DvrFailure(DvrIssue.Interrupted)
            }
            if (!cancelled) playlist = hls.load(playlist.url, master = false)
        }
    }
}

private class CaptureIndex(
    recording: DvrRecording,
    private val writer: DvrStorage.Writer,
    private val publish: (DvrRecording) -> Unit,
    hls: Boolean,
) : Closeable {
    var current = recording
        private set
    private var discontinuity = recording.playable
    val continuous get() = !discontinuity && current.parts.isNotEmpty()
    private var last = 0L
    // A delayed HLS download can still supply every sample. Sequence numbers,
    // missing media and TS timestamps establish its gaps independently of wall time.
    private var previousWrite = if (hls) null else recording.lastWrite

    fun append(packet: ByteArray) {
        last = System.currentTimeMillis() / 1000
        previousWrite?.let { previous ->
            previousWrite = null
            if (last > previous + 1) addGap(previous, last)
        }
        writer.append(packet, last)
    }

    private fun addGap(start: Long, end: Long) {
        val gaps = current.gaps
        val merged = if (gaps.isNotEmpty() && gaps.last().end >= start) {
            gaps.dropLast(1) + DvrGap(minOf(start, gaps.last().start), maxOf(end, gaps.last().end))
        } else gaps + DvrGap(start, end)
        current = current.copy(gaps = merged)
        discontinuity = true
    }

    fun missing(durationMs: Long, sequence: Long) {
        val start = maxOf(current.lastWrite ?: (System.currentTimeMillis() / 1000), current.gaps.lastOrNull()?.end ?: 0L)
        addGap(start, start + (durationMs + 999) / 1000)
        current = current.copy(sequence = sequence)
        publish(current)
    }

    fun discard() = writer.retain(0L)

    fun commit(ts: DvrTs, segment: DvrSegment? = null, interrupted: Boolean = false) {
        if (writer.bytes != ts.bytes) return
        if (interrupted) {
            ts.finish()
            writer.retain(if (ts.playable) ts.bytes else 0L)
        }
        if (!ts.playable) return
        if (ts.missingMs > 0) addGap(last - (ts.missingMs + 999) / 1000, last)
        val part = writer.commit(ts.durationMs, discontinuity || segment?.discontinuity == true)
        current = current.copy(
            parts = current.parts + part,
            firstWrite = current.firstWrite ?: part.start,
            lastWrite = last,
            sequence = segment?.sequence ?: current.sequence,
        )
        discontinuity = false
        publish(current)
    }

    override fun close() = writer.close()
}
