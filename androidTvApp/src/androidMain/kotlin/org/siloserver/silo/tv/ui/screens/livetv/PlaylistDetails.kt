package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsBackground
import org.siloserver.silo.tv.ui.screens.settings.SettingsGroup
import org.siloserver.silo.tv.ui.screens.settings.SettingsInfoRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsToggleRow

@Composable
internal fun PlaylistDetails(
    store: LiveTvStore,
    playlist: LivePlaylist,
    refreshing: Boolean,
    message: Int?,
    checkSubscription: suspend () -> XtreamSubscription,
    onEdit: () -> Unit,
    onEnable: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(first) { first.requestFocus() }

    var updates by remember(playlist.key) { mutableStateOf<LiveTvLineupFiles.UpdateTimes?>(null) }
    // A failed or cancelled guide refresh may still have saved a new channel list.
    LaunchedEffect(store, playlist.key, refreshing) {
        if (!refreshing) updates = store.updateTimes(playlist.key)
    }
    var retry by remember { mutableIntStateOf(0) }
    var subscription by remember(playlist, retry) { mutableStateOf<XtreamSubscription?>(null) }
    var problem by remember(playlist, retry) { mutableStateOf<ProviderProblem?>(null) }
    LaunchedEffect(playlist, retry) {
        if (!playlist.enabled) return@LaunchedEffect
        try {
            subscription = checkSubscription()
        } catch (failure: ProviderFailure) {
            problem = failure.problem
        }
    }

    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(SettingsBackground), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 1024.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 48.dp, vertical = 36.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(Icons.Outlined.Tv, contentDescription = null, tint = colors.primary,
                    modifier = Modifier.size(50.dp).background(colors.primary.copy(alpha = .14f), RoundedCornerShape(12.dp))
                        .padding(12.dp))
                Column {
                    Text(stringResource(R.string.live_tv_playlists), style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurfaceVariant)
                    Text(playlist.name, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                        color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SettingsGroup(stringResource(R.string.live_tv_subscription)) {
                        if (playlist.enabled) {
                            SubscriptionInfo(subscription, problem)
                        } else {
                            Text(stringResource(R.string.live_tv_subscription_disabled), Modifier.padding(12.dp),
                                color = colors.onSurfaceVariant)
                        }
                    }
                    SettingsGroup(stringResource(R.string.live_tv_last_updated)) {
                        val none = stringResource(R.string.live_tv_not_recorded_yet)
                        SettingsInfoRow(stringResource(R.string.live_tv_search_channels),
                            localDateTime(updates?.channelsMillis) ?: none, singleLine = false)
                        SettingsInfoRow(stringResource(R.string.live_tv_guide_settings),
                            localDateTime(updates?.guideMillis) ?: none, singleLine = false)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SettingsGroup(stringResource(R.string.live_tv_playlist)) {
                        SettingsActionRow(stringResource(R.string.live_tv_edit_playlist), onEdit, focusRequester = first)
                        SettingsToggleRow(stringResource(R.string.live_tv_playlist_enabled), playlist.enabled, onEnable)
                        if (playlist.enabled) {
                            SettingsActionRow(stringResource(R.string.live_tv_refresh_playlist), onRefresh)
                            if (problem != null) {
                                SettingsActionRow(stringResource(R.string.live_tv_subscription_retry), onClick = {
                                    first.requestFocus()
                                    retry++
                                })
                            }
                        }
                    }
                    SettingsGroup(stringResource(R.string.live_tv_manage_playlist)) {
                        if (onMoveUp != null) SettingsActionRow(stringResource(R.string.live_tv_move_up), onMoveUp)
                        if (onMoveDown != null) SettingsActionRow(stringResource(R.string.live_tv_move_down), onMoveDown)
                        SettingsActionRow(stringResource(R.string.live_tv_remove_playlist), onRemove, destructive = true)
                    }
                }
            }
            val notice = if (refreshing) R.string.live_tv_refreshing else message
            if (notice != null) {
                Text(stringResource(notice), Modifier.padding(top = 16.dp), color = colors.onBackground,
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun SubscriptionInfo(subscription: XtreamSubscription?, problem: ProviderProblem?) {
    val unknown = stringResource(R.string.live_tv_subscription_unknown)
    val status = when (subscription?.status) {
        SubscriptionStatus.ACTIVE -> R.string.live_tv_subscription_active
        SubscriptionStatus.EXPIRED -> R.string.live_tv_subscription_expired
        SubscriptionStatus.DISABLED -> R.string.live_tv_disabled
        SubscriptionStatus.BANNED -> R.string.live_tv_subscription_banned
        SubscriptionStatus.UNKNOWN -> R.string.live_tv_subscription_unknown
        null -> when (problem) {
            null -> R.string.live_tv_subscription_checking
            ProviderProblem.LOGIN -> R.string.live_tv_subscription_rejected
            else -> R.string.live_tv_stats_unavailable
        }
    }
    val expires = if (subscription?.status == SubscriptionStatus.EXPIRED) R.string.live_tv_subscription_expired_date
        else R.string.live_tv_subscription_expires
    SettingsInfoRow(stringResource(R.string.live_tv_subscription_status), stringResource(status))
    SettingsInfoRow(stringResource(expires), localDateTime(subscription?.expiresAtSeconds?.times(1000)) ?: unknown,
        singleLine = false)
    SettingsInfoRow(stringResource(R.string.live_tv_subscription_limit), subscription?.limit?.toString() ?: unknown,
        singleLine = false)
}

@Composable
private fun localDateTime(millis: Long?): String? = millis?.let {
    DateUtils.formatDateTime(LocalContext.current, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or
        DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME)
}
