package org.siloserver.silo.android.ui.screens.livetv

import android.content.res.Configuration
import android.media.AudioManager
import android.os.Bundle
import android.view.KeyEvent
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
import androidx.core.view.allViews
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.koin.android.ext.android.getKoin
import org.koin.android.ext.android.inject
import org.siloserver.silo.android.ui.theme.SiloTheme
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.PlaylistCatalog
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface
import org.siloserver.silo.common.settings.PlayerSettingsStore
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind
import org.siloserver.silo.network.IdentityTransitionTarget

/** Separate install, loopback-only channels. The probe never reads a viewer's library or playlists. */
@androidx.annotation.OptIn(UnstableApi::class)
class MobileMultiviewProbe : ComponentActivity() {
    private val transitions = DefaultIdentityTransitionBarrier()
    private val pip by inject<SiloPictureInPictureCoordinator>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // This isolated process has no signed-in profile. Writes to the real
        // profile store would be ignored. Supply only this fixture preference.
        val settings = getKoin().get<PlayerSettingsStore>()
        val enabled = intent.getBooleanExtra("pip", true)
        getKoin().declare<PlayerSettingsStore>(object : PlayerSettingsStore by settings {
            override val pictureInPictureEnabledFlow = flowOf(enabled)
        }, allowOverride = true)
        if (intent.getBooleanExtra("metrics", false)) {
            lifecycleScope.launch {
                while (true) {
                    val active = visiblePlayers()
                    event("views=" + active.size + active.joinToString("") {
                        " [" + System.identityHashCode(it) + " " + it.metrics() + " playing=" + it.isPlaying + "]"
                    })
                    delay(1_000L)
                }
            }
        }
        val login = ProviderLogin("http://127.0.0.1:18761", "local", "local")
        val playlists = buildList {
            add(LivePlaylist(login, "Horizons"))
            if (intent.getBooleanExtra("mixed", false)) add(LivePlaylist(login.copy(username = "harbor"), "Harbor"))
            if (intent.getBooleanExtra("alias", false)) add(LivePlaylist(login.copy(address = login.address + "/mirror"), "Mirror"))
        }
        val prefs = getSharedPreferences("multiview-fixture", MODE_PRIVATE)
        // The app purges unregistered servers from filesDir on startup. Keep this
        // synthetic catalog separate so relaunches can reuse the fixture safely.
        val store = LiveTvStore(prefs, cacheDir.resolve("multiview-fixture"), "probe", "local", "local", transitions, 0)
        val catalog = PhoneLiveCatalog(store, PlaylistRefreshes(), cacheDir)
        val options = PhonePlaybackOptions(timeshift = intent.getBooleanExtra("rewind", false), statistics = true)
        val groups = intent.getBooleanExtra("groups", false)
        lifecycleScope.launch {
            try {
                prefs.edit().clear().apply()
                store.savePlaylists(emptyList(), playlists)
                catalog.reload()
                val channels = catalog.guides.values.flatMap { guide ->
                    val rows = guide.provider.guideLineup()
                    val lineup = if (intent.getBooleanExtra("long", false)) {
                        rows.copy(channels = rows.channels.map { it.copy(name = it.name + " International Sports and Entertainment Network") })
                    } else rows
                    // Exercise the same cached group index used by the phone's channel browser.
                    val source = if (groups) {
                        val categories = listOf(LiveGroup("1", "Outdoors"), LiveGroup("2", "Travel & Weather"))
                        val split = lineup.copy(channels = lineup.channels.map {
                            it.copy(groupId = if (it.id <= 2) "1" else "2")
                        })
                        store.saveCatalog(guide.playlist, PlaylistCatalog(categories, split))
                        split
                    } else lineup
                    val qualified = source.channels.map(guide.playlist::channel)
                    guide.catalogLoaded(source.copy(channels = qualified))
                    if (groups && intent.getBooleanExtra("ordered", false)) {
                        catalog.saveOrder(PhoneChannelOrder(guide.key, "group-2"),
                            qualified.filter { it.groupId == "2" }.reversed())
                    }
                    qualified
                }
                for (item in channels.asReversed()) {
                    catalog.recordChannel(item)
                    catalog.toggleFavorite(item)
                }
                val channel = channels.first()
                val guide = catalog.guides.getValue(channel.playlist)
                val initialGroup = channels.filter {
                    it.playlist == channel.playlist && (!groups || it.groupId == channel.groupId)
                }
                setContent {
                    if (groups) for (reader in catalog.readers.values) reader.ObserveUpdates()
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
                                        group = initialGroup,
                                        multiview = group, onPromoted = { event("promoted=" + it.id) })
                                }
                            }
                        }
                    }
                }
            } catch (failure: IOException) {
                Log.e("SiloraPhoneMV", "Loopback setup failed (${failure.javaClass.simpleName}). Check feeds.py and adb reverse.")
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
        val ui = remember { PhonePlaybackUi({}, {}) { sources } }
        val playback = remember {
            PhonePlayback(applicationContext, catalog.http, channels[0], guide, options, ui, multiview = group)
        }
        PhonePlaybackLifecycle(playback, catalog)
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

    // Keep measurement and fault injection outside the shipping app. Resolve
    // current views on demand so a diagnostic cannot extend a player's life.
    private fun visiblePlayers() = window.decorView.allViews.filterIsInstance<PlayerView>()
        .mapNotNull { it.player as? ExoPlayer }.filterNot { it.isReleased }.distinct().toList()

    private val interruption = AudioManager.OnAudioFocusChangeListener { }

    @Suppress("DEPRECATION")
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (event.repeatCount != 0) return super.onKeyDown(keyCode, event)
        val manager = getSystemService(AudioManager::class.java)
        when (keyCode) {
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F4 -> {
                val player = visiblePlayers().getOrNull(keyCode - KeyEvent.KEYCODE_F1) ?: return true
                val format = player.videoFormat ?: return true
                event("reclaim=" + System.identityHashCode(player))
                player.createMessage { _, _ ->
                    throw ExoPlaybackException.createForRenderer(
                        IllegalStateException("Simulated decoder reclamation"), "fixture", 0, format,
                        C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
                    )
                }.send()
            }
            KeyEvent.KEYCODE_F5 -> manager.requestAudioFocus(interruption,
                AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            KeyEvent.KEYCODE_F6 -> manager.abandonAudioFocus(interruption)
            KeyEvent.KEYCODE_F10 -> manager.requestAudioFocus(interruption,
                AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            KeyEvent.KEYCODE_F7 -> event("manualPiP=" + pip.enterPictureInPictureOnRequest(
                this, SiloPictureInPictureSurface.Mobile))
            KeyEvent.KEYCODE_F8, KeyEvent.KEYCODE_F9 -> lifecycleScope.launch {
                val kind = if (keyCode == KeyEvent.KEYCODE_F8) IdentityTransitionKind.PROFILE_SWITCH
                    else IdentityTransitionKind.SIGN_OUT
                transitions.changing(kind, { IdentityTransitionTarget() }) { event("identity=$kind") }
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pip.enterPictureInPictureIfEligible(this, SiloPictureInPictureSurface.Mobile)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip.setInPictureInPictureMode(isInPictureInPictureMode)
    }
}
