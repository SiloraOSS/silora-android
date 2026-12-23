package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveNameTarget
import org.siloserver.silo.common.livetv.rememberLiveNameEditor

@Composable
internal fun PhoneRenameDialog(target: LiveNameTarget, close: () -> Unit) {
    val editor = rememberLiveNameEditor(target, close)
    val focus = remember { FocusRequester() }
    val title = if (target is LiveNameTarget.Channel) R.string.phone_live_rename_channel else R.string.phone_live_rename_group
    AlertDialog(
        onDismissRequest = editor::dismiss,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = editor.input,
                onValueChange = { editor.input = it },
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).focusRequester(focus),
                enabled = !editor.busy,
                label = { Text(stringResource(CommonR.string.live_custom_name)) },
                singleLine = true,
                isError = editor.invalid || editor.failed,
                supportingText = {
                    val hint = when {
                        editor.failed -> stringResource(R.string.phone_live_save_error)
                        editor.invalid -> stringResource(CommonR.string.live_invalid_name)
                        else -> stringResource(CommonR.string.live_default_name, editor.default)
                    }
                    Text(hint, maxLines = 2, overflow = TextOverflow.Ellipsis)
                },
                trailingIcon = {
                    if (editor.input.text.isNotEmpty()) {
                        IconButton(onClick = { editor.input = TextFieldValue() }, enabled = !editor.busy) {
                            Icon(Icons.Rounded.Close, stringResource(CommonR.string.search_clear))
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { editor.save() }),
            )
            LaunchedEffect(focus) { focus.requestFocus() }
        },
        dismissButton = {
            if (editor.canRestore) {
                TextButton(onClick = editor::restore, enabled = !editor.busy) {
                    Text(stringResource(CommonR.string.live_restore_name))
                }
            }
            TextButton(onClick = editor::dismiss, enabled = !editor.busy) {
                Text(stringResource(CommonR.string.common_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = editor::save, enabled = editor.canSave) {
                Text(stringResource(CommonR.string.common_save))
            }
        },
    )
}
