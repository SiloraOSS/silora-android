package org.siloserver.silo.android.ui.screens.livetv

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun MobilePlaylistForm(
    catalog: PhoneLiveCatalog,
    item: LivePlaylist?,
    onBack: () -> Unit,
    onSaved: (LivePlaylist) -> Unit,
) {
    // Never place these fields in saved state or insert a stored password into the editor.
    val previous = item?.login
    var name by remember { mutableStateOf(item?.name.orEmpty()) }
    var address by remember { mutableStateOf(previous?.address.orEmpty()) }
    var username by remember { mutableStateOf(previous?.username.orEmpty()) }
    var password by remember { mutableStateOf("") }
    val changes = rememberPlaylistChanges()
    val reusable = previous?.takeIf { it.address == address.trim() && it.username == username.trim() }
    val ready = username.isNotBlank() && address.isNotBlank() && (password.isNotEmpty() || reusable != null)
    val saved = reusable?.takeIf { password.isEmpty() }
    // Revealing one credential never grants visibility to a replacement or the saved one.
    var revealed by remember(previous, address, username, saved != null) { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { revealed = false }

    PlaylistPage(if (item == null) R.string.phone_live_playlist_add else R.string.phone_live_playlist_edit, onBack) {
        PlaylistHint(R.string.phone_live_playlist_setup)
        PlaylistEditor(
            changes = changes,
            ready = ready,
            submitLabel = if (item == null) R.string.phone_live_playlist_connect else CommonR.string.common_save,
            replace = item != null && reusable == null,
            insecure = (reusable == null || password.isNotEmpty()) && address.trim().startsWith("http://", ignoreCase = true),
            onSubmitAttempt = { revealed = false },
            onSubmit = {
                if ("://" in name || name.any { it.isISOControl() }) {
                    changes.error = R.string.phone_live_playlist_invalid_name
                } else {
                    val credential = password.ifEmpty { reusable?.password.orEmpty() }
                    val login = ProviderLogin(address, username, credential)
                    changes.run { onSaved(catalog.save(item, login, name)) }
                }
            },
        ) { submit ->
            PlaylistField(R.string.phone_live_playlist_name, name, changes) { name = it }
            PlaylistField(
                R.string.phone_live_playlist_address, address, changes,
                keyboard = KeyboardType.Uri,
                hint = R.string.phone_live_playlist_address_hint,
            ) { address = it }
            PlaylistField(R.string.phone_live_playlist_username, username, changes) { username = it }
            PlaylistField(
                R.string.phone_live_playlist_password, password, changes,
                keyboard = KeyboardType.Password,
                hint = if (reusable != null) R.string.phone_live_playlist_reuse_password else null,
                onDone = submit,
                passwordVisible = revealed && saved == null,
                trailingIcon = {
                    val action = when {
                        saved != null && revealed -> R.string.phone_live_playlist_hide_saved_password
                        saved != null -> R.string.phone_live_playlist_show_saved_password
                        revealed -> CommonR.string.signIn_hidePassword
                        else -> CommonR.string.signIn_showPassword
                    }
                    IconButton(enabled = !changes.busy, onClick = { revealed = !revealed }) {
                        Icon(
                            imageVector = if (revealed) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = stringResource(action),
                        )
                    }
                },
            ) { password = it }
            if (revealed && saved != null) {
                Column {
                    Text(
                        stringResource(R.string.phone_live_playlist_saved_password),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(saved.password, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
internal fun PlaylistEditor(
    changes: PlaylistChanges,
    ready: Boolean,
    @StringRes submitLabel: Int,
    insecure: Boolean,
    replace: Boolean = false,
    onSubmitAttempt: () -> Unit = {},
    onSubmit: () -> Unit,
    fields: @Composable (submit: () -> Unit) -> Unit,
) {
    // Keep provider details out of Recents and screen captures while the editor is visible.
    val window = LocalActivity.current?.window
    DisposableEffect(window) {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && window.attributes.flags and secure == 0
        if (added) window?.addFlags(secure)
        onDispose { if (added) window?.clearFlags(secure) }
    }

    val focus = LocalFocusManager.current
    var confirming by remember { mutableStateOf(false) }
    fun submit() {
        onSubmitAttempt()
        focus.clearFocus()
        if (!ready || changes.busy) return
        if (replace || insecure) confirming = true else onSubmit()
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // Text editors can register their own saveable state independently of the field values.
        CompositionLocalProvider(LocalSaveableStateRegistry provides null) { fields(::submit) }
        changes.error?.let { PlaylistError(it) }
    }
    PlaylistButton(
        label = if (changes.busy) CommonR.string.common_loading else submitLabel,
        enabled = ready && !changes.busy,
        onClick = ::submit,
    )
    if (confirming) {
        val replacement = if (replace) stringResource(R.string.phone_live_playlist_replace_detail) else ""
        val warning = if (insecure) stringResource(R.string.phone_live_playlist_http_detail) else ""
        SiloConfirmDialog(
            title = stringResource(if (replace) R.string.phone_live_playlist_replace else R.string.phone_live_playlist_http),
            body = listOf(replacement, warning).filter { it.isNotEmpty() }.joinToString("\n\n"),
            confirmLabel = stringResource(R.string.phone_live_playlist_continue),
            onConfirm = {
                confirming = false
                onSubmit()
            },
            onDismiss = { confirming = false },
            destructive = replace,
        )
    }
}

@Composable
internal fun PlaylistField(
    @StringRes label: Int,
    value: String,
    changes: PlaylistChanges,
    keyboard: KeyboardType = KeyboardType.Text,
    @StringRes hint: Int? = null,
    onDone: (() -> Unit)? = null,
    passwordVisible: Boolean = false,
    trailingIcon: (@Composable () -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    val hidden = keyboard == KeyboardType.Password && !passwordVisible
    OutlinedTextField(
        value = value,
        onValueChange = {
            changes.error = null
            onChange(it)
        },
        label = { Text(stringResource(label)) },
        supportingText = hint?.let { { Text(stringResource(it)) } },
        enabled = !changes.busy,
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
            unfocusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .35f),
        ),
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboard,
            autoCorrectEnabled = false,
            imeAction = if (onDone == null) ImeAction.Next else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailingIcon,
    )
}
