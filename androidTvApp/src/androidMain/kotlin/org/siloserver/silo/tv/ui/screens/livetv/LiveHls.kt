package org.siloserver.silo.tv.ui.screens.livetv

import android.net.Uri
import android.os.SystemClock
import android.util.LruCache
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import java.io.ByteArrayInputStream
import java.io.IOException
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8

internal interface PlaybackTransport {
    val reportedFailure: Boolean
    val retryableFailure: Boolean?
    fun cancel()
}

private const val PLAYLIST = "https://live.invalid/channel.m3u8"
private const val MAX_MANIFEST_BYTES = 1024 * 1024
private val uriAttribute = Regex("""\bURI="([^"]+)"""")

// Media3 includes playlist lines and DataSpecs in some errors. Keep real addresses
// (including signed segment and key URLs) inside this tune's HTTP boundary.
@UnstableApi
internal class LiveHls(
    private val http: OkHttpClient,
    private val root: HttpUrl,
    private val trace: ChannelTrace?,
) : HlsDataSourceFactory, PlaybackTransport {
    private val addresses = LruCache<String, HttpUrl>(1024)
    private val calls = mutableSetOf<Call>()
    @Volatile private var closed = false
    @Volatile override var retryableFailure: Boolean? = null
        private set
    override val reportedFailure get() = retryableFailure != null

    fun source(): HlsMediaSource {
        val live = MediaItem.LiveConfiguration.Builder()
            .setTargetOffsetMs(30_000L)
            .setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
            .build()
        val item = MediaItem.Builder().setUri(PLAYLIST).setLiveConfiguration(live).build()
        return HlsMediaSource.Factory(this).createMediaSource(item)
    }

    override fun cancel() {
        synchronized(calls) {
            closed = true
            calls.forEach { it.cancel() }
            calls.clear()
        }
        addresses.evictAll()
    }

    private fun mask(base: HttpUrl, reference: String): String {
        val url = base.resolve(reference) ?: throw IOException()
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw IOException()
        val id = url.toString().encodeUtf8().sha256().hex()
        val extension = url.pathSegments.last().substringAfterLast('.', "").lowercase()
        val suffix = when (extension) {
            "m3u8", "ts", "mp4", "m4s", "aac", "ac3", "vtt" -> ".$extension"
            else -> ""
        }
        val alias = "https://live.invalid/$id$suffix"
        addresses.put(alias, url)
        return alias
    }

    private fun playlist(source: DataSource, key: String): ByteArray {
        // Resolve relative references at the final URL after any provider redirect.
        val base = source.uri?.toString()?.toHttpUrlOrNull() ?: throw IOException()
        // The synthetic playlist URI stays stable across refreshes. Pin its redirect
        // so a load balancer cannot move a playing channel to another timeline.
        addresses.put(key, base)
        val body = Buffer()
        val block = ByteArray(8192)
        while (true) {
            val count = source.read(block, 0, block.size)
            if (count == C.RESULT_END_OF_INPUT) break
            body.write(block, 0, count)
            if (body.size > MAX_MANIFEST_BYTES) throw IOException()
        }
        val text = body.readUtf8().removePrefix("\uFEFF").trim()
        if (!text.startsWith("#EXTM3U")) throw IOException()
        return text.lineSequence().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> ""
                line.startsWith("#EXT") -> uriAttribute.replace(line) {
                    "URI=\"${mask(base, it.groupValues[1])}\""
                }
                line.startsWith('#') -> ""
                else -> mask(base, line)
            }
        }.toByteArray()
    }

    override fun createDataSource(dataType: Int): DataSource {
        // Keep even Media3 transfer listeners on synthetic DataSpecs.
        var address = root
        var call: Call? = null
        val upstream = OkHttpDataSource.Factory { request ->
            synchronized(calls) {
                http.newCall(request.newBuilder().url(address).build()).also {
                    call = it
                    if (closed) it.cancel() else calls.add(it)
                }
            }
        }.createDataSource()
        return object : DataSource by upstream {
            private var uri: Uri? = null
            private var manifest: ByteArrayInputStream? = null

            override fun getUri() = uri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

            override fun open(dataSpec: DataSpec): Long = protect {
                val start = SystemClock.elapsedRealtime()
                uri = dataSpec.uri
                val key = dataSpec.uri.buildUpon().clearQuery().build().toString()
                val url = addresses.get(key) ?: root.takeIf { key == PLAYLIST } ?: throw IOException()
                // Forward playlist reload parameters without losing the provider's signature.
                address = if (dataSpec.uri.query == null) url else url.newBuilder().apply {
                    for (name in dataSpec.uri.queryParameterNames) {
                        if (name.startsWith("_HLS_")) setQueryParameter(name, dataSpec.uri.getQueryParameter(name))
                    }
                }.build()
                val length = upstream.open(dataSpec)
                retryableFailure = null
                trace?.request(dataSpec.position, length, SystemClock.elapsedRealtime() - start)
                if (dataType == C.DATA_TYPE_MANIFEST) {
                    val bytes = playlist(upstream, key)
                    manifest = ByteArrayInputStream(bytes)
                    bytes.size.toLong()
                } else length
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = protect {
                val start = SystemClock.elapsedRealtime()
                manifest?.read(buffer, offset, length) ?: upstream.read(buffer, offset, length).also {
                    if (dataType == C.DATA_TYPE_MEDIA) {
                        trace?.inspectContainer(buffer, offset, it)
                        trace?.readWait(SystemClock.elapsedRealtime() - start, it)
                    }
                }
            }

            override fun close() {
                try {
                    protect { upstream.close() }
                } finally {
                    synchronized(calls) { call?.let { calls.remove(it) } }
                    call = null
                    uri = null
                    manifest = null
                }
            }
        }
    }

    private inline fun <T> protect(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        if (!closed && !Thread.currentThread().isInterrupted) {
            trace?.transportFailure(error)
            retryableFailure = error.canRetryLive()
        }
        throw IOException("Live HLS request failed")
    }
}
