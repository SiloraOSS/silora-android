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
import org.koin.compose.koinInject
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
)

@Composable
internal fun LiveTvRoute(navigation: LiveNavigation, onExit: () -> Unit) {
    val liveTv: LiveTvExperiment = koinInject()
    val enabled by liveTv.enabled.collectAsState()
    if (!enabled) {
        LaunchedEffect(Unit) { onExit() }
        return
    }
    val shortcuts: TvRemoteShortcutsStore = koinInject()
    LiveTvAccount(onExit) { store ->
        val guide by liveTv.guide.collectAsState()
        TvLiveScreen(store, navigation, guide, onExit, liveShortcutFor = shortcuts::liveActionFor)
    }
}

@Composable
internal fun LiveTvAccount(onExit: () -> Unit, content: @Composable (LiveTvStore) -> Unit) {
    val serverRegistry: ServerRegistry = koinInject()
    val tokenManager: TokenManager = koinInject()
    val transitions: IdentityTransitionBarrier = koinInject()
    val prefs: SharedPreferences = koinInject()
    val context = LocalContext.current
    val account by serverRegistry.activeAccount.collectAsState()
    val generation by transitions.generation.collectAsState()
    val active = account
    key(active?.localAccountId, active?.serverId, active?.profileId, active?.needsSignIn, generation) {
        var store by remember { mutableStateOf<LiveTvStore?>(null) }
        LaunchedEffect(Unit) {
            val signedIn = transitions.withCurrentGeneration(generation) {
                val identity = tokenManager.snapshotCurrentScope()
                val profile = identity?.profileId
                if (active != null && !active.needsSignIn && !profile.isNullOrBlank() &&
                    identity.serverId == active.serverId && identity.accountId == active.localAccountId &&
                    identity.credentialGenerationId == null && !tokenManager.getAccessToken().isNullOrBlank()
                ) {
                    val profileName = active.cachedProfiles.firstOrNull { it.id == profile }?.name ?: active.username
                    store = LiveTvStore(prefs, context.filesDir, active.serverId, active.localAccountId, profile, transitions,
                        generation, profileName)
                    true
                } else false
            }
            if (signedIn == false) onExit()
        }
        store?.let { content(it) }
    }
}
