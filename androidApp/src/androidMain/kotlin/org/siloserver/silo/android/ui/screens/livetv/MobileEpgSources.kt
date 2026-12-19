package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.android.ui.components.SiloDropdownMenu
import org.siloserver.silo.android.ui.components.SiloMenuItem
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun MobileEpgSources(
    sources: List<EpgSource>,
    failed: Set<String>,
    genreColors: Boolean,
    onGenreColors: suspend (Boolean) -> Unit,
    onSave: suspend (List<EpgSource>) -> Unit,
    onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    val changes = rememberPlaylistChanges()
    var editing by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<EpgSource?>(null) }
    val providerName = stringResource(R.string.phone_live_playlist_source_provider)

    if (editing != null) {
        val existing = sources.find { it.id == editing }
        EpgSourceForm(sources, existing, providerName, onBack = { editing = null }) { updated ->
            onSave(if (existing == null) sources + updated else sources.map { if (it.id == existing.id) updated else it })
            editing = null
        }
        return
    }

    fun move(from: Int, to: Int) = changes.run {
        val updated = sources.toMutableList()
        updated.add(to, updated.removeAt(from))
        onSave(updated)
    }

    PlaylistPage(R.string.phone_live_playlist_sources, onBack, scroll, changes.error) {
        SettingsSection(title = null, footer = stringResource(R.string.phone_live_playlist_source_order)) {
            sources.forEachIndexed { index, source ->
                key(source.id) {
                    val name = if (source.isProvider) providerName else source.name
                    val label = stringResource(R.string.phone_live_playlist_ordered_row, index + 1, name)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SettingsSwitchRow(
                            label = label,
                            checked = source.enabled,
                            enabled = !changes.busy,
                            description = if (source.id in failed && source.enabled) {
                                stringResource(R.string.phone_live_playlist_source_failed)
                            } else null,
                            modifier = Modifier.weight(1f),
                            onCheckedChange = { enabled ->
                                changes.run {
                                    onSave(sources.toMutableList().apply { set(index, source.copy(enabled = enabled)) })
                                }
                            },
                        )
                        if (!source.isProvider || sources.size > 1) {
                            var expanded by remember { mutableStateOf(false) }
                            Box {
                                IconButton(enabled = !changes.busy, onClick = { expanded = true }) {
                                    Icon(
                                        Icons.Filled.MoreVert,
                                        contentDescription = stringResource(R.string.phone_live_playlist_source_options, name),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                SiloDropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                                    if (!source.isProvider) {
                                        SiloMenuItem(stringResource(R.string.phone_live_playlist_source_edit), onClick = {
                                            expanded = false
                                            editing = source.id
                                        })
                                    }
                                    if (index > 0) {
                                        SiloMenuItem(stringResource(R.string.phone_live_playlist_move_up), onClick = {
                                            expanded = false
                                            move(index, index - 1)
                                        })
                                    }
                                    if (index < sources.lastIndex) {
                                        SiloMenuItem(stringResource(R.string.phone_live_playlist_move_down), onClick = {
                                            expanded = false
                                            move(index, index + 1)
                                        })
                                    }
                                    if (!source.isProvider) {
                                        SiloMenuItem(
                                            label = stringResource(R.string.phone_live_playlist_source_remove),
                                            destructive = true,
                                            onClick = {
                                                expanded = false
                                                removing = source
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        PlaylistButton(R.string.phone_live_playlist_source_add, !changes.busy) { editing = "" }
        SettingsSection(title = null) {
            SettingsSwitchRow(
                label = stringResource(R.string.phone_live_genres),
                description = stringResource(R.string.phone_live_genres_hint),
                checked = genreColors,
                enabled = !changes.busy,
                onCheckedChange = { enabled -> changes.run { onGenreColors(enabled) } },
            )
        }
    }

    removing?.let { source ->
        SiloConfirmDialog(
            title = stringResource(R.string.phone_live_playlist_remove_title, source.name),
            body = stringResource(R.string.phone_live_playlist_source_remove_detail),
            confirmLabel = stringResource(R.string.phone_live_playlist_source_remove),
            onConfirm = {
                removing = null
                changes.run { onSave(sources - source) }
            },
            onDismiss = { removing = null },
        )
    }
}

@Composable
private fun EpgSourceForm(
    sources: List<EpgSource>,
    existing: EpgSource?,
    providerName: String,
    onBack: () -> Unit,
    onSave: suspend (EpgSource) -> Unit,
) {
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var address by remember { mutableStateOf("") }
    val changes = rememberPlaylistChanges()
    PlaylistPage(
        if (existing == null) R.string.phone_live_playlist_source_add else R.string.phone_live_playlist_source_edit,
        onBack,
    ) {
        PlaylistHint(R.string.phone_live_playlist_source_help)
        PlaylistEditor(
            changes = changes,
            ready = name.isNotBlank() && (address.isNotBlank() || existing != null),
            submitLabel = CommonR.string.common_save,
            insecure = address.trim().startsWith("http://", ignoreCase = true),
            onSubmit = {
                val source = EpgSource.external(name, address.ifBlank { existing?.url.orEmpty() })
                when {
                    source == null || "://" in name -> changes.error = R.string.phone_live_playlist_source_invalid
                    providerName.equals(source.name, true) || sources.any {
                        it.id != existing?.id && (it.name.equals(source.name, true) || it.url == source.url)
                    } -> changes.error = R.string.phone_live_playlist_source_duplicate
                    else -> changes.run {
                        onSave(if (existing == null) source else existing.copy(name = source.name, url = source.url))
                    }
                }
            },
        ) { submit ->
            PlaylistField(R.string.phone_live_playlist_source_name, name, changes) { name = it }
            PlaylistField(
                R.string.phone_live_playlist_source_address, address, changes,
                keyboard = KeyboardType.Password,
                hint = if (existing == null) null else R.string.phone_live_playlist_source_keep,
                onDone = submit,
            ) { address = it }
        }
    }
}
