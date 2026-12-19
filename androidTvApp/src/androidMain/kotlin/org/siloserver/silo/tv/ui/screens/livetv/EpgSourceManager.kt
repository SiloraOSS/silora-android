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
import androidx.compose.material.icons.filled.Link
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsToggleRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow

private enum class SourcePage { List, Actions, Add, Remove }

@Composable
internal fun EpgSourceManager(
    sources: List<EpgSource>,
    genreColors: Boolean,
    failed: Set<String>,
    busy: Boolean,
    message: Int?,
    onGenreColors: (Boolean) -> Unit,
    onSave: (List<EpgSource>, () -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var page by remember { mutableStateOf(SourcePage.List) }
    var selected by remember { mutableIntStateOf(0) }
    val provider = stringResource(R.string.live_tv_epg_provider)
    fun EpgSource.label() = if (isProvider) provider else name
    fun back() {
        if (busy) return
        when (page) {
            SourcePage.List -> onDismiss()
            SourcePage.Actions, SourcePage.Add -> page = SourcePage.List
            SourcePage.Remove -> page = SourcePage.Actions
        }
    }
    fun save(changed: List<EpgSource>, focus: Int) {
        onSave(changed) {
            selected = focus.coerceIn(changed.indices)
            page = SourcePage.List
        }
    }
    fun move(to: Int) {
        val changed = sources.toMutableList()
        changed.add(to, changed.removeAt(selected))
        save(changed, to)
    }

    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            key(page) {
                val first = remember { FocusRequester() }
                val colors = MaterialTheme.colorScheme
                Column(
                    Modifier.width(496.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                        .verticalScroll(rememberScrollState()).padding(22.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val title = when (page) {
                        SourcePage.List -> stringResource(R.string.live_tv_epg_sources)
                        SourcePage.Actions -> sources[selected].label()
                        SourcePage.Add -> stringResource(R.string.live_tv_epg_add)
                        SourcePage.Remove -> stringResource(R.string.live_tv_epg_remove)
                    }
                    Text(title, style = MaterialTheme.typography.titleLarge, color = colors.onSurface,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (message != null) Text(stringResource(message), color = colors.error)
                    when (page) {
                        SourcePage.List -> {
                            SourceHint(stringResource(R.string.live_tv_epg_priority))
                            sources.forEachIndexed { index, source ->
                                val status = when {
                                    !source.enabled -> CommonR.string.settings_off
                                    source.id in failed -> R.string.live_tv_epg_failed
                                    else -> CommonR.string.settings_on
                                }
                                SettingsValueRow(
                                    stringResource(R.string.live_tv_epg_source_row, index + 1, source.label()),
                                    stringResource(status),
                                    onClick = { selected = index; page = SourcePage.Actions },
                                    focusRequester = first.takeIf { selected == index },
                                )
                            }
                            SettingsActionRow(stringResource(R.string.live_tv_epg_add),
                                onClick = { selected = sources.size; page = SourcePage.Add },
                                focusRequester = first.takeIf { selected == sources.size })
                            SourceHint(stringResource(R.string.live_tv_epg_when))
                            SettingsToggleRow(stringResource(R.string.live_tv_genre_colors), genreColors, onGenreColors)
                            SourceHint(stringResource(R.string.live_tv_genre_colors_footer))
                        }
                        SourcePage.Actions -> {
                            val source = sources[selected]
                            SettingsToggleRow(stringResource(R.string.live_tv_epg_source_enabled), source.enabled,
                                onCheckedChange = { enabled ->
                                    save(sources.toMutableList().apply { set(selected, source.copy(enabled = enabled)) }, selected)
                                }, focusRequester = first)
                            if (selected > 0) SettingsActionRow(stringResource(R.string.live_tv_move_up), { move(selected - 1) })
                            if (selected < sources.lastIndex) {
                                SettingsActionRow(stringResource(R.string.live_tv_move_down), { move(selected + 1) })
                            }
                            if (!source.isProvider) {
                                SettingsActionRow(stringResource(R.string.live_tv_epg_remove),
                                    onClick = { page = SourcePage.Remove }, destructive = true)
                            }
                        }
                        SourcePage.Add -> AddSource(first, sources, provider) { save(sources + it, sources.size) }
                        SourcePage.Remove -> {
                            SourceHint(stringResource(R.string.live_tv_epg_remove_confirm, sources[selected].label()))
                            SettingsActionRow(stringResource(R.string.live_tv_cancel), ::back, focusRequester = first)
                            SettingsActionRow(stringResource(R.string.live_tv_epg_remove),
                                onClick = { save(sources.toMutableList().apply { removeAt(selected) }, selected) },
                                destructive = true)
                        }
                    }
                }
                LaunchedEffect(first) { first.requestFocus() }
            }
        }
    }
}

@Composable
private fun SourceHint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(vertical = 4.dp))
}

@Composable
private fun AddSource(first: FocusRequester, sources: List<EpgSource>, provider: String, onAdd: (EpgSource) -> Unit) {
    // Keep the address only in this form, never in saved UI state or a row label.
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Int?>(null) }
    val address = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    SourceHint(stringResource(R.string.live_tv_epg_add_hint))
    TvSelectToShowImeHost {
        TvMarqueeField(name, { name = it; problem = null }, Icons.AutoMirrored.Filled.List,
            stringResource(R.string.live_tv_epg_source_name), focusRequester = first,
            onImeAction = { address.requestFocus() })
        TvMarqueeField(url, { url = it; problem = null }, Icons.Filled.Link,
            stringResource(R.string.live_tv_epg_source_url), isSecure = true, focusRequester = address,
            imeAction = ImeAction.Done, onImeAction = { save.requestFocus() })
    }
    SettingsActionRow(stringResource(R.string.live_tv_save), focusRequester = save, onClick = {
        val source = EpgSource.external(name, url)
        when {
            source == null || "://" in name -> problem = R.string.live_tv_epg_invalid
            provider.equals(source.name, true) || sources.any { it.name.equals(source.name, true) || it.url == source.url } ->
                problem = R.string.live_tv_epg_duplicate
            else -> onAdd(source)
        }
    })
    problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
}
