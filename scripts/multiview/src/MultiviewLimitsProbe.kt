package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

/** Drive the production player and connection checks against the loopback fixture. */
@UnstableApi
class MultiviewLimitsProbe : ComponentActivity() {
    private val login = ProviderLogin("http://127.0.0.1:18761", "local", "local")
    private val lineup = login.lineupKey()
    private val session = LiveMultiview<LiveTile>()
    private val banner = LiveBannerState().apply { hide() }
    private var fullscreen by mutableStateOf(true)
    private var primary by mutableStateOf(channel(1))

    private fun channel(id: Long) = LiveChannel(id, "Local $id", playlist = lineup)
    private fun event(value: String) = Log.i("SiloraMV2", value)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = LiveTvStore(getSharedPreferences("fixture", 0), filesDir,
            "local", "local", "local", DefaultIdentityTransitionBarrier(), 0)
        val provider = login.provider()
        val schedules = GuideSchedules(provider, store)
        val verified = intent.getIntExtra("verified", 0).takeIf { it > 0 }
        val rewind = intent.getBooleanExtra("rewind", true)
        val adaptive = intent.getBooleanExtra("adaptive", false)
        event("start rewind=$rewind verified=$verified adaptive=$adaptive")
        setContent {
            SiloTvTheme {
                val tile = session.extra
                val state = "primary=${primary.id} fullscreen=$fullscreen reserved=${session.reserved?.id} " +
                    "tile=${tile?.channel?.id} problem=${session.problem}"
                LaunchedEffect(state) { event(state) }
                LaunchedEffect(tile) {
                    if (tile != null) while (true) {
                        delay(1_000)
                        val player = tile.player
                        event("sample ${tile.channel.id} pos=${player.currentPosition} " +
                            "frames=${player.videoDecoderCounters?.renderedOutputBufferCount} audio=${player.audioFormat != null}")
                    }
                }
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LiveChannelPlayer(
                            provider, primary, null, schedules, fullscreen, banner, emptyList(),
                            { event("playing ${primary.id}") }, {}, Modifier.weight(1f).aspectRatio(16f / 9f),
                            0, rewind, LiveBufferSize.Default, LivePlaybackBuffer.Three, adaptive, null, {}, {},
                            debugLogging = true, verifiedConnections = verified, multiview = session, onStep = {},
                        )
                        if (tile != null) AndroidView(
                            factory = { PlayerView(it).apply { useController = false } },
                            update = { it.player = tile.player },
                            onRelease = { it.player = null },
                            modifier = Modifier.weight(1f).aspectRatio(16f / 9f),
                        )
                    }
                    Text("MV2   /   $state", color = Color.White,
                        modifier = Modifier.align(Alignment.TopCenter).padding(16.dp).background(Color.Black))
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode !in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9) return super.dispatchKeyEvent(event)
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return true
        when (val digit = event.keyCode - KeyEvent.KEYCODE_0) {
            0 -> session.remove()
            1, 2, 3 -> session.add(channel(digit.toLong()))
            4 -> session.add(channel(2).copy(playlist = "other"))
            5 -> session.add(channel(3), replaceKey = session.reserved)
            6 -> session.add(channel(2), replaceKey = session.reserved)
            8 -> primary = channel(if (primary.id == 1L) 3 else 1)
            9 -> fullscreen = !fullscreen
        }
        return true
    }
}
