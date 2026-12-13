package org.siloserver.silo.tv.ui.screens.livetv

import android.net.Uri
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import java.io.IOException
import kotlinx.coroutines.delay
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.siloserver.silo.tv.R

// Media3 may log a failing MediaItem or DataSpec. Only the HTTP transport sees the real URL.
private val channelUri: Uri = Uri.parse("https://live.invalid/channel.ts")

@UnstableApi
private class ChannelTransport(http: OkHttpClient, url: HttpUrl) : DataSource.Factory {
    private var active: Call? = null
    private var closed = false
    private val upstream = OkHttpDataSource.Factory { request ->
        synchronized(this) {
            http.newCall(request.newBuilder().url(url).build()).also {
                if (closed) it.cancel() else active = it
            }
        }
    }

    @Synchronized fun cancel() {
        closed = true
        active?.cancel()
        active = null
    }

    override fun createDataSource(): DataSource {
        val source = upstream.createDataSource()
        return object : DataSource by source {
            override fun getUri() = channelUri
            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
            override fun open(dataSpec: DataSpec) = protectAddress { source.open(dataSpec) }
            override fun read(buffer: ByteArray, offset: Int, length: Int) =
                protectAddress { source.read(buffer, offset, length) }
            override fun close() = protectAddress { source.close() }
        }
    }

    private inline fun <T> protectAddress(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        throw IOException("Live channel connection failed")
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LiveChannelPlayer(
    provider: XtreamProvider,
    channel: LiveChannel,
    fullscreen: Boolean,
    modifier: Modifier,
    onStep: (Int) -> Unit,
) {
    val context = LocalContext.current
    val http = remember { OkHttpClient() }
    val focus = remember { FocusRequester() }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var status by remember(channel) { mutableStateOf<Int?>(R.string.live_tv_tuning) }
    var showName by remember(channel) { mutableStateOf(true) }
    LifecycleResumeEffect(provider, channel.id) {
        val transport = ChannelTransport(http, provider.streamUrl(channel))
        val engine = ExoPlayer.Builder(context).build()
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                when (state) {
                    Player.STATE_READY -> status = null
                    Player.STATE_BUFFERING -> status = R.string.live_tv_tuning
                    Player.STATE_ENDED -> status = R.string.live_tv_unavailable
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                status = R.string.live_tv_unavailable
            }
        }
        engine.addListener(listener)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        engine.setMediaSource(ProgressiveMediaSource.Factory(transport).createMediaSource(MediaItem.fromUri(channelUri)))
        engine.prepare()
        engine.play()
        player = engine
        onPauseOrDispose {
            engine.removeListener(listener)
            transport.cancel()
            engine.release()
            player = null
        }
    }
    LaunchedEffect(channel.id, status, fullscreen) {
        showName = true
        if (status == null) {
            delay(3500)
            showName = false
        }
    }
    val remote = if (fullscreen) Modifier.focusRequester(focus)
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val step = when (key.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_CHANNEL_UP -> 1
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> -1
                    else -> return@onPreviewKeyEvent false
                }
                if (key.action == AndroidKeyEvent.ACTION_DOWN && key.repeatCount == 0) onStep(step)
                true
            }.focusable() else Modifier
    Box(modifier.background(Color.Black).then(remote)) {
        AndroidView(
            factory = {
                PlayerView(it).apply {
                    useController = false
                    isFocusable = false
                    descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    keepScreenOn = true
                }
            },
            update = { it.player = player },
            modifier = Modifier.fillMaxSize(),
        )
        if (!fullscreen) {
            val caption = when (status) {
                R.string.live_tv_unavailable -> stringResource(R.string.live_tv_preview_unavailable, channel.name)
                R.string.live_tv_tuning -> stringResource(R.string.live_tv_preview_tuning, channel.name)
                else -> stringResource(R.string.live_tv_preview_channel, channel.name)
            }
            Text(caption, color = Color.White, maxLines = 1, style = androidx.tv.material3.MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .72f)).padding(horizontal = 5.dp))
        } else if (showName || status != null) {
            val message = status?.let { stringResource(it) } ?: stringResource(R.string.live_tv_switch_hint)
            Text(
                "${channel.name}   $message", color = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = .8f)).padding(20.dp),
            )
        }
    }
    LaunchedEffect(fullscreen) { if (fullscreen) focus.requestFocus() }
}
