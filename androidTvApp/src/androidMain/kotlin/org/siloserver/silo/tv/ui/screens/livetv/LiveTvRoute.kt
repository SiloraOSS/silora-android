package org.siloserver.silo.tv.ui.screens.livetv

import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.StateFlow
import org.koin.compose.koinInject
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutsStore
import org.siloserver.silo.tv.ui.shell.TvAccountState
import org.siloserver.silo.tv.ui.shell.TvRootDestination

internal class LiveNavigation(
    val roots: List<TvRootDestination>,
    val account: TvAccountState,
    val profileOpen: Boolean,
    val onProfile: () -> Unit,
    val onSettings: () -> Unit,
    val onRoot: (TvRootDestination) -> Unit,
    val profileSelectionRequired: StateFlow<Boolean>? = null,
    val wake: LiveWakeSession? = null,
    val onRecordingSettings: (() -> Unit)? = null,
)

internal class LiveTvStartup(val profile: String, val fullscreen: Boolean)

/** Owned by the shell, never the background service. Only the current
 * browser can tell whether its retained tune already fits the destination. */
internal class LiveWakeSession(val awaitingDestination: () -> Boolean) {
    var matches: ((LiveTvStartup) -> Boolean)? = null
}

@Composable
internal fun LiveTvRoute(navigation: LiveNavigation, startup: LiveTvStartup?, onExit: () -> Unit) {
    val liveTv: LiveTvExperiment = koinInject()
    val enabled by liveTv.enabled.collectAsState()
    if (!enabled) {
        LaunchedEffect(Unit) { onExit() }
        return
    }
    val shortcuts: TvRemoteShortcutsStore = koinInject()
    LiveTvAccount(onExit) { store ->
        if (startup != null && startup.profile != store.profileVisitKey) {
            LaunchedEffect(Unit) { onExit() }
            return@LiveTvAccount
        }
        val guide by liveTv.guide.collectAsState()
        val mappings by shortcuts.liveMappings.collectAsState(initial = remember(shortcuts) { shortcuts.currentLiveMappings })
        TvLiveScreen(store, navigation, guide, onExit, liveShortcutFor = mappings::getValue,
            startFullscreen = startup?.fullscreen == true)
    }
}

@Composable
internal fun LiveTvAccount(onExit: () -> Unit, content: @Composable (LiveTvStore) -> Unit) {
    rememberLiveTvStore(onExit)?.let { content(it) }
}

/** Settings can stay visible while the current account's store is unavailable. */
@Composable
internal fun rememberLiveTvStore(onExit: () -> Unit = {}): LiveTvStore? {
    val serverRegistry: ServerRegistry = koinInject()
    val tokenManager: TokenManager = koinInject()
    val transitions: IdentityTransitionBarrier = koinInject()
    val prefs: SharedPreferences = koinInject()
    val liveTv: LiveTvExperiment = koinInject()
    val context = LocalContext.current
    val account by serverRegistry.activeAccount.collectAsState()
    val generation by transitions.generation.collectAsState()
    val active = account
    return key(active?.localAccountId, active?.serverId, active?.profileId, active?.needsSignIn, generation) {
        var store by remember { mutableStateOf<LiveTvStore?>(null) }
        LaunchedEffect(Unit) {
            store = LiveTvStore.open(prefs, context.filesDir, active, tokenManager, transitions, generation,
                legacyLiveHls = liveTv.legacyLiveHls, legacyGenreColors = liveTv.legacyGenreColors)
            if (store == null) onExit()
        }
        store
    }
}
