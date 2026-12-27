package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.launch
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions
import org.siloserver.silo.tv.ui.shell.TvAccountState
import org.siloserver.silo.tv.ui.shell.TvRootDestination
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

/** Run the actual guide, player and D-pad controls with loopback channels only. */
class MultiviewControlsProbe : ComponentActivity() {
    private var metrics: MultiviewMetrics? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        metrics?.key(event)
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("metrics", false)) metrics = MultiviewMetrics(this)
        val login = ProviderLogin("http://127.0.0.1:18761", "local", "local")
        val verified = intent.getIntExtra("verified", 0).takeIf { it > 0 }
        val playlists = buildList {
            add(LivePlaylist(login, "Horizons", verifiedConnections = verified))
            if (intent.getBooleanExtra("mixed", false)) {
                add(LivePlaylist(login.copy(username = "harbor"), "Harbor"))
            }
            if (intent.getBooleanExtra("alias", false)) {
                add(LivePlaylist(login.copy(address = "${login.address}/mirror"), "Horizons Mirror"))
            }
        }.map { it.copy(genreColors = true) }
        val guide = LiveGuideOptions(
            showPreview = intent.getBooleanExtra("preview", true),
            localTimeshift = intent.getBooleanExtra("rewind", false),
            adaptiveBuffering = intent.getBooleanExtra("adaptive", false),
            keepMultiviewPlaying = intent.getBooleanExtra("keepPlaying", true),
            showChannelNumbers = true,
            showLogos = false,
            debugLogging = true,
        )
        val navigation = LiveNavigation(
            roots = listOf(TvRootDestination.Home),
            account = TvAccountState(displayName = "Viewer"),
            profileOpen = false,
            onProfile = ::finish,
            onSettings = ::finish,
            onRoot = { finish() },
        )
        val prefs = getSharedPreferences("controls_fixture", MODE_PRIVATE)
        val persist = intent.getBooleanExtra("persist", false)
        val profile = if (persist && intent.getIntExtra("profile", 1) == 2) "second" else "local"
        val store = LiveTvStore(prefs, filesDir, "mv3", "local", profile, DefaultIdentityTransitionBarrier(), 0)
        lifecycleScope.launch {
            try {
                // Keep the same account and preference file for both test profiles.
                // An ordinary launch resets the fixture just as before.
                if (!persist) prefs.edit().clear().apply()
                val saved = store.playlists()
                if (saved.isEmpty()) {
                    store.savePlaylists(emptyList(), playlists)
                } else if (saved.map { it.login } != playlists.map { it.login }) {
                    Log.e("SiloraMV3", "Unexpected lineup. Relaunch without persist to reset the probe.")
                    finish()
                    return@launch
                }
                if (!store.guideHelpDismissed()) {
                    val channels = playlists.flatMap { playlist ->
                        playlist.login.provider().guideLineup().channels.map { it.copy(playlist = playlist.key) }
                    }
                    store.saveGuideCategory("global:all")
                    val favorites = store.favorites(playlists.mapTo(mutableSetOf()) { it.key })
                    for (channel in channels.drop(1)) if (channel.key !in favorites) store.toggle(channel)
                    for (channel in channels.asReversed()) store.recordChannel(channel)
                    store.dismissGuideHelp()
                }
                val limit = (saved.ifEmpty { playlists }).first().verifiedConnections
                Log.i("SiloraMV3", "Guide ready preview=${guide.showPreview} verified=$limit profile=$profile persist=$persist")
            } catch (failure: IOException) {
                Log.e("SiloraMV3", "Cannot seed loopback guide. Check feeds.py and adb reverse.", failure)
                finish()
                return@launch
            }
            setContent {
                SiloTvTheme {
                    TvLiveScreen(store, navigation, guide, onExit = ::finish)
                }
            }
        }
    }
}
