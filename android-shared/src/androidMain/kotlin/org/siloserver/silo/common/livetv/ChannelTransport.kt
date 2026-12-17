package org.siloserver.silo.common.livetv

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

interface PlaybackTransport {
    val reportedFailure: Boolean
    val retryableFailure: Boolean?
    fun cancel()
}

// The host decides whether diagnostics are enabled. Never retain provider
// exceptions or emit response headers, addresses or raw media in diagnostics.
interface TransportTrace {
    var audioOutput: String?
    fun rewind(event: String)
    fun request(position: Long, length: Long, elapsed: Long)
    fun readWait(elapsed: Long, bytes: Int, failed: Boolean = false)
    fun inspectContainer(buffer: ByteArray, offset: Int, count: Int)
    fun streamEnded()
    @UnstableApi fun transportFailure(error: IOException)
}

// Leave the app's identity and TLS configuration intact. Live TS can arrive
// in six-second bursts. One late burst can outlast a ten-second read timeout.
fun OkHttpClient.forLivePlayback(): OkHttpClient =
    newBuilder().readTimeout(20, TimeUnit.SECONDS).build()

// Media3 may log a failing MediaItem or DataSpec. Only the HTTP transport sees the real URL.
val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")

@UnstableApi
class ChannelTransport(
    private val http: OkHttpClient,
    private val url: HttpUrl,
    private val trace: TransportTrace?,
    private val live: Boolean = false,
    private val archive: ((DataSource, (HttpUrl) -> Unit) -> DataSource)? = null,
) : DataSource.Factory, PlaybackTransport {
    private var active: Call? = null
    @Volatile private var closed = false
    @Volatile var fullyRead = false
        private set
    @Volatile override var reportedFailure = false
        private set

    private fun reportFailure(error: IOException) {
        if (trace == null || closed || Thread.currentThread().isInterrupted) return
        trace.transportFailure(error)
        reportedFailure = true
    }

    @Volatile override var retryableFailure: Boolean? = null
        private set

    @Synchronized override fun cancel() {
        closed = true
        active?.cancel()
        active = null
    }

    override fun createDataSource(): DataSource {
        var address = url
        val data = OkHttpDataSource.Factory { request ->
            synchronized(this) {
                http.newCall(request.newBuilder().url(address).build()).also {
                    if (closed) it.cancel() else active = it
                }
            }
        }.createDataSource()
        // A growing archive can update the target for the next verified range.
        // Keep the actual HTTP address within this source, including on seeks.
        val source = archive?.invoke(data) { address = it } ?: data
        return object : DataSource by source {
            private var fromStart = false
            private var reachedEnd = false

            override fun getUri() = channelUri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun open(dataSpec: DataSpec) = protectAddress {
                fullyRead = false
                reachedEnd = false
                // Media3 also reads a short range at the tail to estimate TS duration.
                fromStart = dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()
                address = url
                val start = SystemClock.elapsedRealtime()
                var length = -1L
                try {
                    length = source.open(dataSpec)
                    reportedFailure = false
                    // Some live servers send Content-Length. A finite length makes
                    // the TS extractor open a second request to probe the end.
                    if (live) C.LENGTH_UNSET.toLong() else length
                } catch (error: IOException) {
                    reportFailure(error)
                    throw error
                } finally {
                    trace?.request(dataSpec.position, length, SystemClock.elapsedRealtime() - start)
                }
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                protectAddress {
                    val start = if (trace != null) SystemClock.elapsedRealtime() else 0L
                    try {
                        source.read(buffer, offset, length).also {
                            if (it == C.RESULT_END_OF_INPUT && fromStart) reachedEnd = true
                            if (live && it == C.RESULT_END_OF_INPUT) {
                                retryableFailure = true
                                if (!closed && !reportedFailure) {
                                    trace?.streamEnded()
                                    reportedFailure = true
                                }
                            }
                            trace?.inspectContainer(buffer, offset, it)
                            trace?.readWait(SystemClock.elapsedRealtime() - start, it)
                        }
                    } catch (error: IOException) {
                        if (!closed) trace?.readWait(SystemClock.elapsedRealtime() - start, 0, failed = true)
                        reportFailure(error)
                        // Let the decoder drain queued video before reopening the live edge.
                        if (live && error.canRetryLive()) {
                            retryableFailure = true
                            return@protectAddress C.RESULT_END_OF_INPUT
                        }
                        throw error
                    }
                }
            override fun close() = protectAddress {
                source.close()
                fullyRead = reachedEnd && !closed
            }
        }
    }

    private inline fun <T> protectAddress(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        if (live && retryableFailure == null) retryableFailure = error.canRetryLive()
        throw IOException("Live channel connection failed")
    }
}
