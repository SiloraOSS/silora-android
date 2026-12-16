package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSourceInputStream
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveHlsTest {
    @Test fun playlistRefreshAndSegmentsKeepRealAddressesInsideTheTransport() {
        val root = "https://provider.invalid/live/private/user/channel.m3u8".toHttpUrl()
        val redirected = "https://cdn.invalid/area/playlist.m3u8".toHttpUrl()
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests.add(request.url.toString())
            val playlist = request.url == root || request.url == redirected
            val body = if (playlist) """
                #EXTM3U
                #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.invalid/private/key"
                #EXTINF:10,
                part.ts?token=private
            """.trimIndent() else "data"
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .request(if (playlist) request.newBuilder().url(redirected).build() else request)
                .body(body.toResponseBody()).build()
        }.build()
        val hls = LiveHls(client, root, null)
        fun read(type: Int, address: String): String {
            val source = hls.createDataSource(type)
            return DataSourceInputStream(source, DataSpec(Uri.parse(address))).use {
                val result = it.readBytes().decodeToString()
                assertEquals(address, source.uri.toString())
                result
            }
        }
        val url = "https://live.invalid/channel.m3u8"
        val manifest = read(C.DATA_TYPE_MANIFEST, url)
        assertFalse("private" in manifest || "cdn.invalid" in manifest)
        assertEquals(manifest, read(C.DATA_TYPE_MANIFEST, url))
        val key = manifest.substringAfter("URI=\"").substringBefore('"')
        assertEquals("data", read(C.DATA_TYPE_DRM, key))
        val segment = manifest.lines().last()
        assertEquals("data", read(C.DATA_TYPE_MEDIA, segment))
        assertEquals(listOf(root.toString(), redirected.toString(), "https://cdn.invalid/private/key",
            "https://cdn.invalid/area/part.ts?token=private"), requests)
        hls.cancel()
        val failure = assertFailsWith<IOException> { read(C.DATA_TYPE_MEDIA, segment) }
        assertFalse("private" in failure.stackTraceToString())
        assertEquals(4, requests.size)
    }
}
