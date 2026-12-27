package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.material.icons.filled.FiberManualRecord

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.PlaylistAddCheck
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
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
    toggle: () -> Unit,
    manage: () -> Unit,
    reorder: () -> Unit,
    manageChannels: () -> Unit,
    rename: () -> Unit,
    assign: () -> Unit,
    details: (() -> Unit)?,
    hide: () -> Unit,
    restart: (() -> Unit)?,
    help: () -> Unit,
    recording: Pair<Int, () -> Unit>? = null,
) {
    GuideActionMenu(channel, category, dismiss, verticalMargin = 24.dp) { first ->
        // Fit all actions below the title without shrinking only the final row.
        val row = Modifier.weight(1f, fill = false)
        GuideMenuAction(
            if (favorite) R.string.live_tv_remove_favorite else R.string.live_tv_add_favorite,
            if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            toggle, row.focusRequester(first),
        )
        if (recording != null) GuideMenuAction(recording.first, Icons.Filled.FiberManualRecord, recording.second, row)
        GuideMenuAction(R.string.live_tv_manage_favorites, Icons.AutoMirrored.Filled.PlaylistAddCheck, manage, row)
        GuideMenuAction(R.string.live_tv_reorder, Icons.Filled.SwapVert, reorder, row)
        GuideMenuAction(R.string.live_tv_channels_manage, Icons.Outlined.Visibility, manageChannels, row)
        GuideMenuAction(R.string.live_tv_rename_channel, Icons.Filled.Edit, rename, row)
        GuideMenuAction(R.string.live_tv_assign_epg, Icons.Filled.Search, assign, row)
        GuideMenuAction(R.string.live_tv_program_details, Icons.Filled.Info, details, row)
        GuideMenuAction(R.string.live_tv_channel_hide, Icons.Outlined.VisibilityOff, hide, row)
        GuideMenuAction(R.string.live_tv_restart, Icons.Filled.Replay, restart, row)
        GuideMenuAction(R.string.live_tv_navigation_help, Icons.AutoMirrored.Filled.HelpOutline, help, row)
    }
}

@Composable
internal fun GuideActionMenu(
    title: String,
    subtitle: String?,
    dismiss: () -> Unit,
    width: Dp = 320.dp,
    verticalMargin: Dp = 0.dp,
    actions: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    var pressedKey by remember { mutableIntStateOf(KeyEvent.KEYCODE_UNKNOWN) }
    val colors = MaterialTheme.colorScheme
    TvNavigationDialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(TvDialogDefaults.Scrim).padding(vertical = verticalMargin),
            contentAlignment = Alignment.Center) {
            Column(
                Modifier.width(width).background(colors.surfaceVariant, TvDialogDefaults.Shape)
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
                    Text(title, color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (subtitle != null) Text(subtitle, color = colors.onSurfaceVariant.copy(alpha = .72f),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                actions(first)
            }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
internal fun GuideMenuAction(label: Int, icon: ImageVector, action: (() -> Unit)?, modifier: Modifier = Modifier) {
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
