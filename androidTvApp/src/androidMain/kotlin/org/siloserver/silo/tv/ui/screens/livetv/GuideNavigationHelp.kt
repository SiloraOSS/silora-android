package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveGuideOptions

@Composable
internal fun GuideNavigationHelp(guide: LiveGuideOptions, dismiss: () -> Unit, modifier: Modifier = Modifier) {
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 28.dp)
            .background(colors.surfaceVariant.copy(alpha = .96f), shape)
            .border(1.dp, colors.onSurfaceVariant.copy(alpha = .28f), shape)
            .focusRequester(focus)
            .onPreviewKeyEvent {
                when (it.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> true
                    else -> false
                }
            }
            .clickable(role = Role.Button, onClick = dismiss)
            .padding(horizontal = 22.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.live_tv_navigation_help), Modifier.weight(1f),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.live_tv_help_dismiss),
                Modifier.background(colors.secondary, RoundedCornerShape(24.dp)).padding(horizontal = 14.dp, vertical = 6.dp),
                color = colors.onSecondary, style = MaterialTheme.typography.labelLarge)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HelpLine(R.string.live_tv_help_vertical, R.string.live_tv_help_channels)
                HelpLine(
                    R.string.live_tv_help_page_keys,
                    if (guide.reverseGuidePaging) R.string.live_tv_help_page_channels_reversed
                    else R.string.live_tv_help_page_channels,
                )
                HelpLine(R.string.live_tv_help_horizontal, R.string.live_tv_help_programs)
                HelpLine(R.string.live_tv_help_ok, if (guide.showPreview) R.string.live_tv_help_preview else R.string.live_tv_help_watch)
                HelpLine(R.string.live_tv_help_hold_ok, R.string.live_tv_help_options)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                HelpLine(R.string.live_tv_help_left, R.string.live_tv_help_groups)
                HelpLine(R.string.live_tv_help_hold_ok, R.string.live_tv_help_playlist_updates)
                HelpLine(R.string.live_tv_help_hold_left, R.string.live_tv_help_history)
                HelpLine(R.string.live_tv_help_back, if (guide.confirmExit) R.string.live_tv_help_confirm_exit else R.string.live_tv_help_now)
                if (guide.showPreview) HelpLine(R.string.live_tv_help_hold_back, R.string.live_tv_help_expand)
            }
        }
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun HelpLine(key: Int, action: Int) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(key), color = colors.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(action), color = colors.onSurfaceVariant.copy(alpha = .9f), style = MaterialTheme.typography.bodyMedium)
    }
}
