package org.siloserver.silo.android.ui.screens.livetv

import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.siloserver.silo.android.ui.theme.SiloTheme
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface
import org.siloserver.silo.common.settings.PlayerSettingsStore
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

/** Separate install, loopback-only channels. The probe never reads a viewer's library or playlists. */
@androidx.annotation.OptIn(UnstableApi::class)
class MobileMultiviewProbe : ComponentActivity() {
    private val pip by inject<SiloPictureInPictureCoordinator>()
    private val settings by inject<PlayerSettingsStore>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val login = ProviderLogin("http://127.0.0.1:18761", "local", "local")
        val playlists = buildList {
            add(LivePlaylist(login, "Horizons"))
            if (intent.getBooleanExtra("mixed", false)) add(LivePlaylist(login.copy(username = "harbor"), "Harbor"))
            if (intent.getBooleanExtra("alias", false)) add(LivePlaylist(login.copy(address = login.address + "/mirror"), "Mirror"))
        }
        val prefs = getSharedPreferences("multiview-fixture", MODE_PRIVATE)
        val store = LiveTvStore(prefs, filesDir, "probe", "local", "local", DefaultIdentityTransitionBarrier(), 0)
        val catalog = PhoneLiveCatalog(store, PlaylistRefreshes(), cacheDir)
        val options = PhonePlaybackOptions(timeshift = intent.getBooleanExtra("rewind", false), statistics = true)
        lifecycleScope.launch {
            try {
                settings.setPictureInPictureEnabled(intent.getBooleanExtra("pip", true))
                prefs.edit().clear().apply()
                store.savePlaylists(emptyList(), playlists)
                catalog.reload()
                val channels = catalog.guides.values.flatMap { guide ->
                    val rows = guide.provider.guideLineup()
                    val lineup = if (intent.getBooleanExtra("long", false)) {
                        rows.copy(channels = rows.channels.map { it.copy(name = it.name + " International Sports and Entertainment Network") })
                    } else rows
                    guide.catalogLoaded(lineup)
                    lineup.channels.map(guide.playlist::channel)
                }
                for (item in channels.asReversed()) {
                    catalog.recordChannel(item)
                    catalog.toggleFavorite(item)
                }
                val channel = channels.first()
                val guide = catalog.guides.getValue(channel.playlist)
                setContent {
                    SiloTheme {
                        Surface {
                            ProvidePhoneChannelLogos(catalog) {
                                if (intent.getBooleanExtra("pair", false)) {
                                    PairCheck(catalog, guide, channels, options)
                                } else {
                                    val scope = rememberCoroutineScope()
                                    val group = remember { LiveMultiview<LiveTile>(scope) }
                                    PhoneChannelScreen(catalog, channel, guide, options, {},
                                        onFavorite = { scope.launch { catalog.toggleFavorite(it) } },
                                        onWatched = { scope.launch { catalog.recordChannel(it) } },
                                        onBack = ::finish,
                                        group = channels.filter { it.playlist == channel.playlist },
                                        multiview = group, onPromoted = { event("promoted=" + it.id) })
                                }
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                Log.e("SiloraPhoneMV", "Loopback setup failed. Check feeds.py and adb reverse.")
                finish()
            }
        }
    }

    @Composable
    private fun PairCheck(
        catalog: PhoneLiveCatalog,
        guide: PlaylistGuide,
        channels: List<LiveChannel>,
        options: PhonePlaybackOptions,
    ) {
        val scope = rememberCoroutineScope()
        val group = remember { LiveMultiview<LiveTile>(scope) }
        val sources = remember { catalog.multiviewSources(channels) }
        val playback = remember {
            PhonePlayback(applicationContext, catalog.http, channels[0], guide, options, {}, {}, multiview = group) { sources }
        }
        PhonePlaybackLifecycle(playback)
        val first = playback.session?.engine
        val second = group.extra
        BackHandler(group.reserved != null) { group.remove() }
        LaunchedEffect(group.problem) { group.problem?.let { event("failure=$it") } }
        LaunchedEffect(first, second) {
            while (first != null && !first.isReleased) {
                event("A " + first.metrics() + (second?.let { " B " + it.player.metrics() }.orEmpty()))
                delay(1_000L)
            }
        }
        fun choose(extra: Boolean) {
            when {
                second != null -> {
                    event("select=" + if (extra) "B" else "A")
                    second.select(extra)
                }
                group.reserved == null -> {
                    event("add")
                    group.add(channels[1])
                }
            }
        }
        Row {
            Picture(first, "A", Modifier.weight(1f)) { choose(false) }
            if (second != null) Picture(second.player, "B", Modifier.weight(1f)) { choose(true) }
        }
    }

    @Composable
    private fun Picture(player: ExoPlayer?, name: String, modifier: Modifier, onTap: () -> Unit) {
        DisposableEffect(player) {
            val metrics = object : AnalyticsListener {
                override fun onRenderedFirstFrame(time: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
                    event("first=$name")
                }

                override fun onAudioPositionAdvancing(time: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
                    event("audio=$name")
                }
            }
            player?.addAnalyticsListener(metrics)
            onDispose { player?.removeAnalyticsListener(metrics) }
        }
        PhoneVideoSurface(player, false, onTap, { false }, {}, modifier.fillMaxHeight())
    }

    private fun ExoPlayer.metrics() = "pos=$currentPosition frames=${videoDecoderCounters?.renderedOutputBufferCount} " +
        "dropped=${videoDecoderCounters?.droppedBufferCount} audio=${audioFormat != null} speed=${playbackParameters.speed}"

    private fun event(message: String) = Log.i("SiloraPhoneMV", message)

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.enterPictureInPictureIfEligible(this, SiloPictureInPictureSurface.Mobile)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.setInPictureInPictureMode(isInPictureInPictureMode)
    }
}
