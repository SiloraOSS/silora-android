package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvDialogDefaults

@Composable
internal fun GuideChannelMenu(
    channel: String,
    category: String,
    favorite: Boolean,
    dismiss: () -> Unit,
    // Null where the action doesn't apply: House Tuner keeps order and its other lists on the server.
    toggle: (() -> Unit)?,
    manage: (() -> Unit)?,
    reorder: (() -> Unit)?,
    assign: (() -> Unit)?,
    details: (() -> Unit)?,
    jump: () -> Unit,
    restart: (() -> Unit)?,
    help: () -> Unit,
) {
    val first = remember { FocusRequester() }
    var pressedKey by remember { mutableIntStateOf(KeyEvent.KEYCODE_UNKNOWN) }
    val colors = MaterialTheme.colorScheme
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim), contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(320.dp).background(colors.surfaceVariant, TvDialogDefaults.Shape)
                    .dismissGuideDialogOnBack(dismiss)
                    .onPreviewKeyEvent { event ->
                        // The dialog can gain focus mid-hold. Only pass a complete new
                        // press to the focused action, even if Android repeats OK.
                        val key = event.nativeKeyEvent
                        when (key.keyCode) {
                            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> {
                                if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                                    pressedKey = key.keyCode
                                    false
                                } else if (key.action == KeyEvent.ACTION_UP && pressedKey == key.keyCode) {
                                    pressedKey = KeyEvent.KEYCODE_UNKNOWN
                                    key.isCanceled
                                } else true
                            }
                            else -> false
                        }
                    }
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Column(Modifier.padding(start = 12.dp, top = 4.dp, bottom = 10.dp)) {
                    Text(channel, color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(category, color = colors.onSurfaceVariant.copy(alpha = .72f),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // Start on the first action that can take focus.
                fun Modifier.startsHere(action: (() -> Unit)?, earlier: List<(() -> Unit)?>) =
                    if (action != null && earlier.all { it == null }) focusRequester(first) else this
                MenuAction(
                    if (favorite) R.string.live_tv_remove_favorite else R.string.live_tv_add_favorite,
                    if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    toggle, Modifier.startsHere(toggle, emptyList()),
                )
                MenuAction(R.string.live_tv_manage_favorites, Icons.AutoMirrored.Filled.PlaylistAddCheck, manage)
                MenuAction(R.string.live_tv_reorder, Icons.Filled.SwapVert, reorder)
                MenuAction(R.string.live_tv_assign_epg, Icons.Filled.Search, assign, Modifier.startsHere(assign, listOf(toggle)))
                MenuAction(R.string.live_tv_program_details, Icons.Filled.Info, details,
                    Modifier.startsHere(details, listOf(toggle, assign)))
                MenuAction(R.string.live_tv_jump_now, Icons.Filled.Schedule, jump,
                    Modifier.startsHere(jump, listOf(toggle, assign, details)))
                MenuAction(R.string.live_tv_restart, Icons.Filled.Replay, restart)
                MenuAction(R.string.live_tv_navigation_help, Icons.AutoMirrored.Filled.HelpOutline, help)
            }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
private fun MenuAction(label: Int, icon: ImageVector, action: (() -> Unit)?, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val content = if (focused) colors.onSecondary else colors.onSurfaceVariant
    Row(
        modifier.fillMaxWidth().height(41.dp)
            .background(if (focused) colors.secondary else Color.Transparent, RoundedCornerShape(8.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(enabled = action != null, role = Role.Button) { action?.invoke() }
            .alpha(if (action == null) .42f else 1f).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(20.dp))
        Text(stringResource(label), color = content, style = MaterialTheme.typography.bodyLarge)
    }
}
