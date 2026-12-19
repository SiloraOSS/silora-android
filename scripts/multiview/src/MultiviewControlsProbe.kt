package org.siloserver.silo.tv.ui.screens.livetv

import android.os.Bundle
import android.util.Log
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
        val store = LiveTvStore(prefs, filesDir, "mv3", "local", "local", DefaultIdentityTransitionBarrier(), 0)
        lifecycleScope.launch {
            try {
                // Reset only this probe's profile. Start on Horizons 1 and seed each
                // playlist separately so matching stream IDs exercise the real guide.
                prefs.edit().clear().apply()
                store.savePlaylists(emptyList(), playlists)
                store.dismissGuideHelp()
                store.saveGuideCategory("global:all")
                val channels = playlists.flatMap { playlist ->
                    playlist.login.provider().guideLineup().channels.map { it.copy(playlist = playlist.key) }
                }
                for (channel in channels.drop(1)) store.toggle(channel)
                for (channel in channels.asReversed()) store.recordChannel(channel)
            } catch (failure: IOException) {
                Log.e("SiloraMV3", "Cannot seed loopback guide. Check feeds.py and adb reverse.", failure)
                finish()
                return@launch
            }
            Log.i("SiloraMV3", "Guide ready preview=${guide.showPreview} verified=$verified")
            setContent {
                SiloTvTheme {
                    TvLiveScreen(store, navigation, guide, onExit = ::finish)
                }
            }
        }
    }
}
