package org.siloserver.silo.android.ui.screens.livetv

import android.content.SharedPreferences
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.settings.SettingsNavigationRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideBrowsePosition
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.android.ui.navigation.SoloPlayer
import org.siloserver.silo.android.ui.navigation.closed
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.common.R as CommonR

internal val LocalOpenLiveTv = staticCompositionLocalOf<(() -> Unit)?> { null }

/** No provider client is constructed until both the device switch and persistent session pass. */
@Composable
internal fun PhoneLiveRoute(
    preferences: PhoneLivePreferences,
    documents: PhoneBackupDocuments,
    onPlayerVisible: (Boolean) -> Unit,
    onExit: () -> Unit,
) {
    val enabled by preferences.enabled.collectAsState()
    val registry: ServerRegistry = koinInject()
    val tokens: TokenManager = koinInject()
    val transitions: IdentityTransitionBarrier = koinInject()
    val encrypted: SharedPreferences = koinInject()
    val active by registry.activeAccount.collectAsState()
    val generation by transitions.generation.collectAsState()
    val account = active
    val files = LocalContext.current.filesDir
    if (!enabled || account == null || account.needsSignIn || account.profileId.isNullOrBlank()) {
        LaunchedEffect(Unit) { onExit() }
        return
    }

    key(account.serverId, account.localAccountId, account.profileId, generation) {
        var session by remember { mutableStateOf<Pair<LiveTvStore, GuideBrowseState>?>(null) }
        var failure by remember { mutableStateOf(false) }
        LaunchedEffect(failure) {
            if (failure) return@LaunchedEffect
            try {
                val store = LiveTvStore.open(encrypted, files, account, tokens, transitions, generation)
                if (preferences.legacyGenreColors) store?.migratePhoneGenreColors()
                if (store == null) onExit() else session = store to store.browseState()
            } catch (_: IOException) {
                failure = true
            }
        }
        val ready = session
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), Alignment.Center) {
            when {
                failure -> PhoneLiveMessage(R.string.phone_live_storage_error, action = CommonR.string.common_retry) {
                    failure = false
                }
                ready == null -> CircularProgressIndicator()
                else -> PhoneLiveContent(ready.first, ready.second, preferences, account, documents, onPlayerVisible)
            }
        }
    }
}

internal data class PhoneSelection(
    val channel: LiveChannel,
    val recording: GuideProgram?,
    val group: List<LiveChannel>,
    val fromSports: Boolean = false,
    // A restored selection may only attach to this owner. If Stop wins
    // between navigation and composition it must not trigger a new tune.
    val retained: PhonePlayback? = null,
)

internal class PhoneBrowse(initial: GuideBrowseState) {
    var state by mutableStateOf(initial)
        private set
    var browsing by mutableStateOf(false)
        private set
    var searchState by mutableStateOf<PhoneSearchState?>(null)
        private set
    private val sportsVisit by lazy(LazyThreadSafetyMode.NONE) { PhoneSportsVisit() }
    var sports by mutableStateOf<PhoneSportsVisit?>(null)
        private set
    var selection by mutableStateOf<PhoneSelection?>(null)
        private set
    val playlist get() = state.selected
    val position get() = state.position

    fun update(value: GuideBrowsePosition) { state = state.at(value) }

    fun select(key: String?) {
        state = state.copy(selected = key)
    }

    fun reconcile(catalog: PhoneLiveCatalog) {
        state = state.retaining(catalog.playlists.mapTo(mutableSetOf()) { it.key })
        val filter = searchState?.playlist
        if (filter != null && filter !in catalog.guides) searchState?.filter(null)
        val groupOwner = position.group?.substringBefore(':', missingDelimiterValue = "").orEmpty()
        val unavailable = playlist != null && playlist !in catalog.guides
        if (unavailable || catalog.guides.isEmpty() || (browsing &&
                (position.group == null || (groupOwner.isNotEmpty() && groupOwner !in catalog.guides)))) {
            if (unavailable) select(null)
            searchState = null
            closeSports()
            browsing = false
            selection = null
        }
        state = state.withoutHiddenGroups(catalog.groupLayouts)
        if (browsing && position.group == null) {
            browsing = false
            returned()
        }
    }

    fun open(group: String) {
        if (group != position.group) update(position.copy(group = group, channelIndex = 0, channelOffset = 0))
        browsing = true
    }

    fun search() { searchState = PhoneSearchState(playlist) }

    fun openSports() { sports = sportsVisit }

    private fun closeSports() {
        sports?.guide?.run {
            closeDetails()
            protectScores(false)
        }
        sports = null
    }

    fun watch(
        channel: LiveChannel,
        recording: GuideProgram? = null,
        group: List<LiveChannel> = emptyList(),
        fromSports: Boolean = false,
    ) {
        selection = PhoneSelection(channel, recording, group, fromSports)
    }

    fun resume(playback: PhonePlayback) {
        position.group?.let(::open)
        selection = PhoneSelection(playback.channel, playback.session?.replay?.program,
            emptyList(), playback.fromSports, retained = playback)
    }

    var returnTo by mutableStateOf<ChannelKey?>(null)
        private set

    // The old group can be a combined list or a search result. Preserve
    // it if possible, otherwise return to a visible group in the survivor's playlist.
    fun promote(channel: LiveChannel, fromSports: Boolean = false, fallbackGroup: String? = AllChannels) {
        val rows = selection?.group.orEmpty()
        val index = rows.indexOfFirst { it.key == channel.key }
        searchState = null
        closeSports()
        if (!browsing || index < 0 || (playlist != null && playlist != channel.playlist)) {
            select(channel.playlist)
            watch(channel, fromSports = fromSports)
            if (fallbackGroup == null) {
                browsing = false
                returned()
                return
            }
            open(fallbackGroup)
        } else {
            watch(channel, group = rows, fromSports = fromSports)
        }
        update(position.copy(channelIndex = index.coerceAtLeast(0), channelOffset = 0))
        returnTo = channel.key
    }

    fun returned() { returnTo = null }

    fun playlistUnavailable() {
        selection = null
        searchState = null
        browsing = false
        returned()
        closeSports()
    }

    fun back() {
        when {
            selection != null -> selection = null
            sports != null -> closeSports()
            searchState != null -> searchState = null
            else -> { returned(); browsing = false }
        }
    }
}

private data class PlaylistPageMode(val adding: Boolean = false, val playlist: String? = null)

@Composable
private fun PhoneLiveContent(
    store: LiveTvStore,
    initial: GuideBrowseState,
    preferences: PhoneLivePreferences,
    account: AccountEntry,
    documents: PhoneBackupDocuments,
    onPlayerVisible: (Boolean) -> Unit,
) {
    val catalog = rememberPhoneLiveCatalog(store)
    val audio = koinInject<PhoneLiveAudio>()
    val browse = remember(store) { PhoneBrowse(initial) }
    val scope = rememberCoroutineScope()
    // Keep the shared release wait when leaving the player and immediately
    // tuning again from the browser. Each phone profile owns a separate group.
    val multiview = remember(store) {
        // Only the short connection drain delay uses this scope. A retained
        // tune must not keep a Compose coroutine context or Activity alive.
        audio.returning(store)?.multiview ?: LiveMultiview<LiveTile>(CoroutineScope(Dispatchers.Main.immediate))
    }
    LaunchedEffect(store, catalog.loading) {
        if (catalog.loading || browse.selection != null) return@LaunchedEffect
        val returning = audio.returning(store) ?: return@LaunchedEffect
        if (catalog.guides[returning.channel.playlist]?.playlist?.login == returning.guide.login) {
            browse.resume(returning)
        } else {
            audio.release(returning)
            returning.end()
        }
    }
    val messages = remember { SnackbarHostState() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val strings = LocalResources.current
    LaunchedEffect(lifecycle, audio, store, strings) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            audio.failure.filterNotNull().collect { failure ->
                val title = audio.takeFailure(store, failure) ?: return@collect
                if (title == R.string.phone_live_playlist_unavailable) {
                    browse.playlistUnavailable()
                    catalog.reload()
                }
                messages.showSnackbar(strings.getString(title))
            }
        }
    }
    val saveFailure = stringResource(R.string.phone_live_save_error)
    var settings by remember { mutableStateOf(false) }
    var playlists by remember { mutableStateOf<PlaylistPageMode?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<Uri?>(null) }
    val target = PhoneBackupTarget(account.serverId, account.localAccountId, requireNotNull(account.profileId))
    LaunchedEffect(documents.selected, store) {
        val request = documents.selected ?: return@LaunchedEffect
        documents.consume()
        if (request.target == target && target.matches(store)) {
            settings = true
            restoring = request.file
        }
    }
    val options by preferences.guide.collectAsState()
    val toggleFavorite: (LiveChannel) -> Unit = { channel ->
        scope.launch {
            try {
                catalog.toggleFavorite(channel)
            } catch (_: IOException) {
                messages.showSnackbar(saveFailure)
            }
        }
    }
    LaunchedEffect(catalog.playlists, catalog.loading, catalog.groupLayouts) {
        if (!catalog.loading && !catalog.storageError) browse.reconcile(catalog)
    }
    LaunchedEffect(browse) {
        var saved = initial
        snapshotFlow { browse.state }.collect { next ->
            if (next != saved) {
                try {
                    store.saveBrowseState(next)
                    saved = next
                } catch (_: IOException) {
                    messages.showSnackbar(saveFailure)
                }
            }
        }
    }

    ProvidePhoneChannelData(catalog) {
        val channel = browse.selection?.channel
        val guide = channel?.let { catalog.guides[it.playlist] }
        val sports = browse.sports
        val page = playlists
        val insets = if (channel != null && guide != null) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        Box(Modifier.fillMaxSize().then(insets), contentAlignment = Alignment.Center) {
            when {
                page != null -> MobilePlaylists(catalog, { playlists = null }, startAdding = page.adding, startAt = page.playlist)
                exporting || restoring != null -> PhoneBackupPage(
                    catalog, preferences, account, restoring, documents.save,
                    onBack = { exporting = false; restoring = null },
                )
                settings -> PhoneLiveSettings(
                    preferences, hasPlaylists = catalog.playlists.isNotEmpty(),
                    onBack = { settings = false }, onManage = { playlists = PlaylistPageMode() },
                    onBackup = { exporting = true }, onRestore = { documents.open(target) },
                )
                catalog.storageError -> PhoneLiveMessage(R.string.phone_live_storage_error, action = CommonR.string.common_retry) {
                    scope.launch { catalog.reload() }
                }
                catalog.loading -> CircularProgressIndicator()
                channel != null && guide != null -> {
                    // Browsing can leave a solo video playing. Tuning replaces it.
                    if (!koinInject<SoloPlayer>().closed()) return@Box
                    val playback by preferences.playback.collectAsState()
                    PhoneChannelScreen(catalog, channel, guide, playback, onPlayerVisible,
                        retained = browse.selection?.retained,
                        onDelayedPlayback = { delayed -> sports?.guide?.protectScores(delayed) },
                        onFavorite = toggleFavorite,
                        onWatched = { watched ->
                            scope.launch {
                                try {
                                    catalog.recordChannel(watched)
                                } catch (_: IOException) {
                                    messages.showSnackbar(saveFailure)
                                }
                            }
                        },
                        onBack = browse::back, initialRecording = browse.selection?.recording,
                        group = browse.selection?.group.orEmpty(), multiview = multiview,
                        fromSports = browse.selection?.fromSports == true,
                        onPromoted = {
                            browse.promote(it, fromSports = multiview.promotingSport == it.key,
                                fallbackGroup = catalog.channelGroups.returnGroup(it))
                        })
                }
                sports != null -> PhoneSportsGuide(sports, catalog.guides, onBack = browse::back) {
                    browse.watch(it, fromSports = true)
                }
                browse.browsing || browse.searchState != null -> {
                    BackHandler(onBack = browse::back)
                    PhoneChannelBrowser(catalog, browse, options, toggleFavorite,
                        onSettings = { settings = true },
                        onManage = { playlists = PlaylistPageMode(playlist = it) })
                }
                else -> PhoneLiveHome(
                    catalog, browse, onSettings = { settings = true },
                    onManage = { playlists = PlaylistPageMode(adding = catalog.playlists.isEmpty()) },
                )
            }
            val coordinator = LocalLivePictureInPicture.current
            val inPip by coordinator.isInPictureInPictureMode.collectAsState()
            if (!inPip) SnackbarHost(messages, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun PhoneLiveSettings(
    preferences: PhoneLivePreferences,
    hasPlaylists: Boolean,
    onBack: () -> Unit,
    onManage: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
) {
    val options by preferences.guide.collectAsState()
    PlaylistPage(R.string.phone_live_settings, onBack) {
        SettingsSection(title = null) {
            SettingsNavigationRow(
                label = stringResource(R.string.phone_live_playlist_title),
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                onClick = onManage,
            )
            SettingsNavigationRow(
                label = stringResource(R.string.phone_backup),
                icon = Icons.Rounded.SaveAlt,
                enabled = hasPlaylists,
                description = if (hasPlaylists) null else stringResource(R.string.phone_backup_empty),
                onClick = onBackup,
            )
            SettingsNavigationRow(
                label = stringResource(R.string.phone_restore),
                icon = Icons.Rounded.Restore,
                onClick = onRestore,
            )
        }
        PhonePlaybackSettings(preferences)
        SettingsSection(title = stringResource(R.string.phone_live_guide_options)) {
            SettingsSwitchRow(
                label = stringResource(R.string.phone_live_numbers),
                description = stringResource(R.string.phone_live_numbers_hint),
                checked = options.numbers,
                onCheckedChange = { preferences.setGuide(options.copy(numbers = it)) },
            )
        }
    }
}
