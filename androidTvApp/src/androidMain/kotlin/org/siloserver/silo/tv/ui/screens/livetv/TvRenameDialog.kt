package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveNameTarget
import org.siloserver.silo.common.livetv.rememberLiveNameEditor
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.components.tvShowImeOnSelect
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

@Composable
internal fun TvRenameDialog(target: LiveNameTarget, close: () -> Unit) {
    val editor = rememberLiveNameEditor(target, close)
    val field = remember { FocusRequester() }
    val save = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val title = if (target is LiveNameTarget.Channel) R.string.live_tv_rename_channel else R.string.live_tv_rename_group
    TvNavigationDialog(onDismissRequest = editor::dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(440.dp).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
                    .verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(title), style = MaterialTheme.typography.titleLarge, color = colors.onSurface)
                Text(stringResource(CommonR.string.live_default_name, editor.default), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                TvSelectToShowImeHost {
                    var focused by remember { mutableStateOf(false) }
                    val ink = if (focused) FocusedContent else colors.onSurface
                    val label = stringResource(CommonR.string.live_custom_name)
                    BasicTextField(
                        value = editor.input, onValueChange = { editor.input = it },
                        singleLine = true, enabled = !editor.busy,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = ink),
                        cursorBrush = SolidColor(ink),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, showKeyboardOnFocus = false,
                            autoCorrectEnabled = false),
                        keyboardActions = KeyboardActions(onDone = { if (editor.canSave) save.requestFocus() }),
                        modifier = Modifier.fillMaxWidth().focusRequester(field)
                            .onFocusChanged { focused = it.isFocused }.tvShowImeOnSelect()
                            .background(if (focused) FocusedContainer else colors.surfaceVariant, RoundedCornerShape(10.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp).semantics { contentDescription = label },
                        decorationBox = { inner ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Filled.Edit, null, Modifier.size(16.dp), tint = ink.copy(alpha = .7f))
                                Box(Modifier.weight(1f)) { inner() }
                            }
                        },
                    )
                }
                if (editor.failed || editor.invalid) {
                    Text(stringResource(if (editor.failed) R.string.live_tv_storage_error else CommonR.string.live_invalid_name),
                        color = colors.error, style = MaterialTheme.typography.bodyMedium)
                }
                SettingsActionRow(stringResource(R.string.live_tv_save), editor::save, focusRequester = save, enabled = editor.canSave)
                if (editor.canRestore) {
                    SettingsActionRow(stringResource(CommonR.string.live_restore_name), editor::restore, enabled = !editor.busy)
                }
                SettingsActionRow(stringResource(R.string.live_tv_cancel), editor::dismiss, enabled = !editor.busy)
            }
            LaunchedEffect(field) { field.requestFocus() }
        }
    }
}
