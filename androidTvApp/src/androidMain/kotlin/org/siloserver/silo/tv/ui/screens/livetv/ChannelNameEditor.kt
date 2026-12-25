package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelNames
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow

@Composable
internal fun ChannelNameEditor(
    names: ChannelNames,
    busy: Boolean,
    message: Int?,
    onSave: (ChannelNames) -> Unit,
    onDismiss: () -> Unit,
) {
    var prefixes by remember { mutableStateOf(names.prefixes) }
    var suffixes by remember { mutableStateOf(names.suffixes) }
    val first = remember { FocusRequester() }
    val second = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    TvNavigationDialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(496.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                    .verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(CommonR.string.playlist_channel_names), style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface)
                Text(stringResource(CommonR.string.playlist_names_hint), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
                TvSelectToShowImeHost {
                    TvMarqueeField(prefixes, { prefixes = it }, Icons.AutoMirrored.Filled.List,
                        stringResource(CommonR.string.playlist_hide_prefixes), focusRequester = first,
                        onImeAction = { second.requestFocus() })
                    TvMarqueeField(suffixes, { suffixes = it }, Icons.AutoMirrored.Filled.List,
                        stringResource(CommonR.string.playlist_hide_suffixes), focusRequester = second,
                        imeAction = ImeAction.Done, onImeAction = { save.requestFocus() })
                }
                Text(stringResource(CommonR.string.playlist_names_reset), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
                if (message != null) Text(stringResource(message), color = colors.error)
                SettingsActionRow(stringResource(R.string.live_tv_save), focusRequester = save, onClick = {
                    if (!busy) onSave(ChannelNames(prefixes, suffixes))
                })
                SettingsActionRow(stringResource(R.string.live_tv_cancel), { if (!busy) onDismiss() })
            }
            LaunchedEffect(first) { first.requestFocus() }
        }
    }
}
