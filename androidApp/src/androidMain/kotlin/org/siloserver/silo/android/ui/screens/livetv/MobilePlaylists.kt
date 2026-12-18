package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SiloTopBar
import org.siloserver.silo.android.ui.screens.settings.SettingsNavigationRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.theme.SettingsDimens
import org.siloserver.silo.android.ui.theme.SiloSettingsBackground
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.ui.theme.uiStyleSettingsBackdrop
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun MobilePlaylists(
    catalog: PhoneLiveCatalog,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    startAdding: Boolean = false,
    startAt: String? = null,
) {
    var adding by rememberSaveable { mutableStateOf(startAdding) }
    var selected by rememberSaveable { mutableStateOf(startAt) }
    val scroll = rememberScrollState()
    val playlists = catalog.playlists
    val item = playlists.firstOrNull { it.key == selected }
    val changes = rememberPlaylistChanges()

    // The Live TV host already accounts for system bars. Only the keyboard can obscure this page.
    Box(modifier.fillMaxSize().imePadding()) {
        when {
            catalog.loading || catalog.storageError -> PlaylistPage(R.string.phone_live_playlist_title, onBack) {
                if (catalog.storageError && !catalog.loading) {
                    PlaylistError(R.string.phone_live_playlist_storage_error)
                    PlaylistButton(CommonR.string.common_retry, !changes.busy) { changes.run { catalog.reload() } }
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            adding -> MobilePlaylistForm(
                catalog = catalog,
                item = null,
                onBack = { if (startAdding) onBack() else adding = false },
                onSaved = {
                    if (startAdding) {
                        onBack()
                    } else {
                        selected = it.key
                        adding = false
                    }
                },
            )
            item != null -> key(item.key) {
                MobilePlaylistDetails(catalog, item, onSaved = { selected = it.key }, onBack = {
                    if (startAt != null) onBack() else selected = null
                })
            }
            else -> PlaylistPage(R.string.phone_live_playlist_title, onBack, scroll) {
                if (playlists.isEmpty()) {
                    PlaylistHint(R.string.phone_live_playlist_empty)
                } else {
                    SettingsSection(title = null, footer = stringResource(R.string.phone_live_playlist_explainer)) {
                        playlists.forEach { playlist ->
                            SettingsNavigationRow(
                                label = playlist.name,
                                value = stringResource(
                                    if (playlist.enabled) R.string.phone_live_playlist_enabled
                                    else R.string.phone_live_playlist_disabled,
                                ),
                                onClick = { selected = playlist.key },
                            )
                        }
                    }
                }
                PlaylistButton(R.string.phone_live_playlist_add) { adding = true }
            }
        }
    }
}

@Composable
internal fun PlaylistPage(
    @StringRes title: Int,
    onBack: () -> Unit,
    scroll: ScrollState = rememberScrollState(),
    @StringRes error: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onBack)
    LaunchedEffect(error) { if (error != null) scroll.animateScrollTo(0) }
    BoxWithConstraints(Modifier.fillMaxSize().background(SiloSettingsBackground).uiStyleSettingsBackdrop()) {
        // Keep the focused field visible above a landscape keyboard.
        val showToolbar = maxHeight >= 180.dp
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxSize()) {
            if (showToolbar) {
                SiloTopBar(
                    title = stringResource(title),
                    onBackClick = onBack,
                    centerTitle = true,
                    containerColor = SiloSettingsBackground,
                )
            }
            Column(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(
                        start = SettingsDimens.pageGutter,
                        end = SettingsDimens.pageGutter,
                        top = SettingsDimens.pageTopPadding,
                        bottom = SettingsDimens.pageBottomSpacer,
                    ),
                verticalArrangement = Arrangement.spacedBy(SettingsDimens.sectionGap),
            ) {
                if (error != null) PlaylistError(error)
                content()
            }
        }
    }
}

@Composable
internal fun PlaylistHint(@StringRes label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun PlaylistError(@StringRes error: Int) {
    Text(
        stringResource(error),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onErrorContainer,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
internal fun PlaylistButton(@StringRes label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(label))
    }
}

@Composable
internal fun rememberPlaylistChanges(): PlaylistChanges {
    val scope = rememberCoroutineScope()
    return remember(scope) { PlaylistChanges(scope) }
}

/** Serialize edits on this page and never display the text of provider or storage exceptions. */
internal class PlaylistChanges(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<Int?>(null)

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (_: DuplicatePlaylist) {
                error = R.string.phone_live_playlist_duplicate
            } catch (failure: ProviderFailure) {
                error = when (failure.problem) {
                    ProviderProblem.ADDRESS -> R.string.phone_live_playlist_invalid_address
                    ProviderProblem.LOGIN -> R.string.phone_live_playlist_login_error
                    ProviderProblem.FORMAT -> R.string.phone_live_playlist_format_error
                    ProviderProblem.PROVIDER -> R.string.phone_live_playlist_connection_error
                }
            } catch (_: IOException) {
                error = R.string.phone_live_playlist_storage_error
            } finally {
                busy = false
            }
        }
    }
}
