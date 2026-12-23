package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import okhttp3.Dispatcher
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.ByteString.Companion.encodeUtf8
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LocalLiveNames
import org.siloserver.silo.common.livetv.PlaylistGuide
import java.io.IOException
import java.util.concurrent.TimeUnit

private val LocalChannelLogos = staticCompositionLocalOf<ImageLoader?> { null }
private const val MaxLogoBytes = 2L * 1024 * 1024

/** Signed artwork can contain credentials. Keep the entire cache local to this Live TV visit. */
@Composable
internal fun ProvidePhoneChannelData(catalog: PhoneLiveCatalog, content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val loader = remember(catalog, context) {
        // Keep artwork from blocking schedule requests. Without a disk cache Coil buffers the
        // whole response, so limit body size even for chunked or compressed provider responses.
        val artwork = catalog.http.newBuilder()
            .dispatcher(Dispatcher().apply { maxRequests = 4 })
            .callTimeout(10, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val response = chain.proceed(chain.request())
                try {
                    if (response.isSuccessful && response.body?.source()?.request(MaxLogoBytes + 1) == true) {
                        throw IOException("Oversized channel logo")
                    }
                    response
                } catch (failure: IOException) {
                    response.close()
                    throw failure
                }
            }.build()
        ImageLoader.Builder(context)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { artwork })) }
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4L * 1024 * 1024).weakReferencesEnabled(false).build() }
            .diskCache(null)
            .diskCachePolicy(CachePolicy.DISABLED)
            .logger(null)
            .build()
    }
    DisposableEffect(loader) { onDispose { loader.shutdown() } }
    CompositionLocalProvider(LocalChannelLogos provides loader, LocalLiveNames provides catalog.customNames, content = content)
}

@Composable
internal fun PhoneChannelLogo(channel: LiveChannel, guide: PlaylistGuide, modifier: Modifier = Modifier) {
    val loader = LocalChannelLogos.current
    val logo = guide.logo(channel)
    val context = LocalContext.current
    val request = remember(logo, context) {
        // Treat cached catalog data as remote input. Never hand a file or content URI to Coil.
        val url = logo?.url?.toHttpUrlOrNull()
        if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null) null
        else ImageRequest.Builder(context)
            .data(url.toString())
            .memoryCacheKey(url.toString().encodeUtf8().sha256().hex())
            .build()
    }
    var failed by remember(loader, request) { mutableStateOf(false) }
    Box(modifier.size(32.dp), contentAlignment = Alignment.Center) {
        if (request != null && loader != null && !failed) {
            AsyncImage(
                model = request,
                imageLoader = loader,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
                onError = { failed = true },
            )
        } else {
            Icon(Icons.Rounded.LiveTv, null, Modifier.fillMaxSize(.64f), MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
