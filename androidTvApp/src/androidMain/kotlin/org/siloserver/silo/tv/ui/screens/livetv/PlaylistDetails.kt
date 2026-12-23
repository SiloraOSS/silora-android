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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.PlaylistUpdateReport
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.common.livetv.SubscriptionStatus
import org.siloserver.silo.common.livetv.XtreamSubscription
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.screens.settings.PickerOption
import org.siloserver.silo.tv.ui.screens.settings.SettingsActionRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsBackground
import org.siloserver.silo.tv.ui.screens.settings.SettingsFooterText
import org.siloserver.silo.tv.ui.screens.settings.SettingsGroup
import org.siloserver.silo.tv.ui.screens.settings.SettingsInfoRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsToggleRow
import org.siloserver.silo.tv.ui.screens.settings.SettingsValueRow
import org.siloserver.silo.tv.ui.screens.settings.TvSettingsPickerSheet

@Composable
internal fun PlaylistDetails(
    store: LiveTvStore,
    playlist: LivePlaylist,
    policy: PlaylistUpdatePolicy?,
    sources: List<EpgSource>?,
    failedSources: Set<String>,
    onSources: () -> Unit,
    channels: PlaylistUpdateReport,
    guide: PlaylistUpdateReport,
    manual: Set<PlaylistUpdate>,
    message: Int?,
    onEdit: () -> Unit,
    onNames: () -> Unit,
    onEnable: (Boolean) -> Unit,
    onGenreColors: (Boolean) -> Unit,
    onTransport: (LiveTransport) -> Unit,
    onRefresh: (PlaylistUpdate) -> Unit,
    onPolicy: (PlaylistUpdatePolicy) -> Unit,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(first) { first.requestFocus() }

    var updates by remember(playlist.key) { mutableStateOf<LiveTvLineupFiles.UpdateTimes?>(null) }
    LaunchedEffect(store, playlist.key, channels.status, guide.status, manual, sources) {
        updates = store.updateTimes(playlist.key)
    }
    var subscription by remember(playlist.login, playlist.enabled) { mutableStateOf<XtreamSubscription?>(null) }
    LaunchedEffect(store, playlist.login, playlist.enabled, channels.status) {
        if (playlist.enabled) subscription = store.cachedSubscription(playlist)
    }

    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(SettingsBackground), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 1024.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 48.dp, vertical = 16.dp)) {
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
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SettingsGroup(stringResource(R.string.live_tv_manage_playlist)) {
                        SettingsActionRow(stringResource(R.string.live_tv_edit_playlist), onEdit, focusRequester = first)
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            SettingsToggleRow(
                                label = stringResource(R.string.live_tv_playlist_enabled),
                                checked = playlist.enabled,
                                onCheckedChange = onEnable,
                                modifier = Modifier.weight(1f),
                            )
                            SettingsToggleRow(
                                label = stringResource(R.string.live_tv_genre_colors),
                                checked = playlist.genreColors,
                                onCheckedChange = { if (playlist.enabled) onGenreColors(it) },
                                enabled = playlist.enabled,
                                modifier = Modifier.weight(1f).focusProperties { canFocus = playlist.enabled },
                            )
                        }
                        TransportRow(playlist.transport, onTransport)
                        SettingsActionRow(stringResource(CommonR.string.playlist_channel_names), onNames)
                        // Leave room for both update results below a middle playlist.
                        if (onMoveUp != null || onMoveDown != null) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (onMoveUp != null) SettingsActionRow(stringResource(R.string.live_tv_move_up),
                                    onMoveUp, modifier = Modifier.weight(1f))
                                if (onMoveDown != null) SettingsActionRow(stringResource(R.string.live_tv_move_down),
                                    onMoveDown, modifier = Modifier.weight(1f))
                            }
                        }
                        SettingsActionRow(stringResource(R.string.live_tv_remove_playlist), onRemove, destructive = true)
                    }
                    SettingsGroup(stringResource(R.string.live_tv_subscription)) {
                        if (playlist.enabled) {
                            SubscriptionInfo(subscription)
                            // The subscription section can extend below the screen. Keep the
                            // running EPG count beside its action and the last result here.
                            PlaylistUpdateSummary(channels, guide, sources, failedSources, showGuideProgress = false)
                        } else {
                            Text(stringResource(R.string.live_tv_subscription_disabled), Modifier.padding(12.dp),
                                color = colors.onSurfaceVariant)
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    if (playlist.enabled) {
                        UpdateGroup(PlaylistUpdate.Channels, policy, updates?.channelsMillis, channels,
                            PlaylistUpdate.Channels in manual, onRefresh, onPolicy)
                        UpdateGroup(PlaylistUpdate.Guide, policy, updates?.guideMillis, guide,
                            PlaylistUpdate.Guide in manual, onRefresh, onPolicy,
                            sources, failedSources, onSources)
                    } else SettingsGroup(stringResource(R.string.live_tv_last_updated)) {
                        val none = stringResource(R.string.live_tv_not_recorded_yet)
                        SettingsInfoRow(stringResource(R.string.live_tv_search_channels),
                            localDateTime(updates?.channelsMillis) ?: none, singleLine = false)
                        SettingsInfoRow(stringResource(R.string.live_tv_guide_settings),
                            localDateTime(updates?.guideMillis) ?: none, singleLine = false)
                    }
                }
            }
            if (message != null) {
                Text(stringResource(message), Modifier.padding(top = 12.dp), color = colors.onBackground,
                    style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun UpdateGroup(
    kind: PlaylistUpdate,
    policy: PlaylistUpdatePolicy?,
    lastUpdate: Long?,
    report: PlaylistUpdateReport,
    manual: Boolean,
    onRefresh: (PlaylistUpdate) -> Unit,
    onPolicy: (PlaylistUpdatePolicy) -> Unit,
    sources: List<EpgSource>? = null,
    failedSources: Set<String> = emptySet(),
    onSources: (() -> Unit)? = null,
) {
    val channels = kind == PlaylistUpdate.Channels
    val title = if (channels) R.string.live_tv_playlist_updates else R.string.live_tv_epg_updates
    val update = if (channels) R.string.live_tv_update_playlist else R.string.live_tv_update_epg
    val noSources = sources?.none { it.enabled } == true
    val partial = failedSources.isNotEmpty() && sources?.any { it.enabled && it.id !in failedSources } == true
    val progress = if (noSources) stringResource(R.string.live_tv_epg_none) else when (report.status) {
        PlaylistUpdateStatus.Idle -> ""
        PlaylistUpdateStatus.Updating -> when {
            channels -> stringResource(if (manual) R.string.live_tv_updating_manual else R.string.live_tv_updating)
            manual -> stringResource(R.string.live_tv_epg_cancel_hint)
            else -> ""
        }
        PlaylistUpdateStatus.Updated -> stringResource(R.string.live_tv_updated)
        PlaylistUpdateStatus.Failed -> stringResource(
            if (partial) R.string.live_tv_epg_partial else R.string.live_tv_update_failed)
    }
    var choosing by remember { mutableStateOf(false) }
    SettingsGroup(stringResource(title)) {
        SettingsValueRow(stringResource(update), progress, onClick = { onRefresh(kind) }, enabled = !noSources)
        if (!channels && !noSources && report.status == PlaylistUpdateStatus.Updating) EpgProgressLine(report)
        if (policy != null) {
            val hours = policy.hours(kind)
            SettingsValueRow(stringResource(R.string.live_tv_update_interval), intervalLabel(hours),
                onClick = { choosing = true })
            SettingsToggleRow(stringResource(R.string.live_tv_update_on_start), policy.onStart(kind), { checked ->
                onPolicy(if (channels) policy.copy(channelsOnStart = checked) else policy.copy(guideOnStart = checked))
            })
            if (!channels) {
                GuideDaysRow(stringResource(R.string.live_tv_guide_days), PlaylistUpdatePolicy.guideDayOptions,
                    policy.guideDays, stringResource(R.string.live_tv_guide_days_all)) {
                    onPolicy(policy.copy(guideDays = it))
                }
                GuideDaysRow(stringResource(CommonR.string.playlist_past_days), PlaylistUpdatePolicy.pastDayOptions,
                    policy.pastDays, stringResource(CommonR.string.playlist_past_auto)) {
                    onPolicy(policy.copy(pastDays = it))
                }
            }
            if (choosing) {
                TvSettingsPickerSheet(
                    title = stringResource(if (channels) R.string.live_tv_playlist_interval else R.string.live_tv_epg_interval),
                    options = kind.intervals.map { PickerOption(it.toString(), intervalLabel(it)) },
                    selectedId = hours.toString(),
                    onSelect = {
                        choosing = false
                        val selected = it.toInt()
                        onPolicy(if (channels) policy.copy(channelsHours = selected) else policy.copy(guideHours = selected))
                    },
                    onDismiss = { choosing = false },
                )
            }
        }
        if (onSources != null) {
            SettingsActionRow(stringResource(R.string.live_tv_epg_sources), onSources, enabled = sources != null)
        }
        SettingsFooterText(stringResource(R.string.live_tv_last_update_time,
            localDateTime(lastUpdate) ?: stringResource(R.string.live_tv_not_recorded_yet)))
    }
}

@Composable
private fun TransportRow(transport: LiveTransport, onTransport: (LiveTransport) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val title = stringResource(R.string.live_tv_transport_method)
    val mpegTs = stringResource(R.string.live_tv_transport_mpeg_ts)
    val hls = stringResource(R.string.live_tv_transport_hls)
    SettingsValueRow(title, if (transport == LiveTransport.Hls) hls else mpegTs, onClick = { choosing = true })
    if (choosing) {
        TvSettingsPickerSheet(
            title = title,
            options = listOf(
                PickerOption(LiveTransport.MpegTs.name, mpegTs, stringResource(R.string.live_tv_transport_mpeg_ts_detail)),
                PickerOption(LiveTransport.Hls.name, hls, stringResource(R.string.live_tv_transport_hls_detail)),
            ),
            selectedId = transport.name,
            onSelect = {
                choosing = false
                if (it != transport.name) onTransport(LiveTransport.valueOf(it))
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
private fun GuideDaysRow(title: String, days: List<Int>, selected: Int, defaultLabel: String, onSelect: (Int) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val options = days.map { day ->
        val label = if (day == 0) defaultLabel else pluralStringResource(R.plurals.live_tv_guide_days_count, day, day)
        PickerOption(day.toString(), label)
    }
    SettingsValueRow(title, options[days.indexOf(selected)].label, onClick = { choosing = true })
    if (choosing) {
        TvSettingsPickerSheet(
            title = title,
            options = options,
            selectedId = selected.toString(),
            onSelect = {
                choosing = false
                onSelect(it.toInt())
            },
            onDismiss = { choosing = false },
        )
    }
}

@Composable
internal fun PlaylistUpdateSummary(
    channels: PlaylistUpdateReport,
    guide: PlaylistUpdateReport,
    sources: List<EpgSource>?,
    failedSources: Set<String>,
    showGuideProgress: Boolean = true,
) {
    if (channels.status != PlaylistUpdateStatus.Idle) {
        UpdateLine(channels.status, when (channels.status) {
            PlaylistUpdateStatus.Updating -> stringResource(R.string.live_tv_playlist_updating)
            PlaylistUpdateStatus.Updated -> pluralStringResource(R.plurals.live_tv_playlist_updated,
                channels.channels, channels.channels)
            else -> stringResource(R.string.live_tv_playlist_failed)
        })
    }
    val enabled = sources?.count { it.enabled } ?: 0
    if (enabled == 0) return
    when (guide.status) {
        PlaylistUpdateStatus.Idle -> Unit
        PlaylistUpdateStatus.Updating -> if (showGuideProgress) EpgProgressLine(guide)
        PlaylistUpdateStatus.Updated -> UpdateLine(guide.status,
            stringResource(R.string.live_tv_epg_updated, listingCount(guide.listings), sourceCount(guide.sources)))
        PlaylistUpdateStatus.Failed -> UpdateLine(guide.status, if (failedSources.size in 1 until enabled)
            stringResource(R.string.live_tv_epg_partial_status, failedSources.size, sourceCount(enabled))
            else stringResource(R.string.live_tv_epg_update_failed))
    }
}

@Composable
private fun EpgProgressLine(guide: PlaylistUpdateReport) {
    val listings = listingCount(guide.listings)
    val text = if (guide.sources > 1) {
        stringResource(R.string.live_tv_epg_progress, listings, guide.checked, sourceCount(guide.sources))
    } else stringResource(R.string.live_tv_epg_updating, listings)
    UpdateLine(guide.status, text)
}

@Composable
private fun listingCount(count: Int) = pluralStringResource(R.plurals.live_tv_epg_listings, count, count)

@Composable
private fun sourceCount(count: Int) = pluralStringResource(R.plurals.live_tv_epg_source_count, count, count)

@Composable
private fun UpdateLine(status: PlaylistUpdateStatus, text: String) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(start = 12.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val icon = Modifier.size(16.dp)
        when (status) {
            PlaylistUpdateStatus.Updating -> CircularProgressIndicator(icon, color = colors.primary, strokeWidth = 2.dp)
            PlaylistUpdateStatus.Updated -> Icon(Icons.Filled.Check, null, icon, tint = colors.primary)
            PlaylistUpdateStatus.Failed -> Icon(Icons.Filled.Warning, null, icon, tint = colors.error)
            PlaylistUpdateStatus.Idle -> return
        }
        Text(text, color = colors.onBackground, style = MaterialTheme.typography.bodyMedium.copy(
            fontSize = 14.sp, lineHeight = 18.sp))
    }
}

@Composable
private fun intervalLabel(hours: Int) = if (hours == 0) stringResource(CommonR.string.settings_off)
    else pluralStringResource(R.plurals.live_tv_update_hours, hours, hours)

@Composable
private fun SubscriptionInfo(subscription: XtreamSubscription?) {
    val unknown = stringResource(R.string.live_tv_subscription_unknown)
    val status = when (subscription?.status) {
        SubscriptionStatus.ACTIVE -> R.string.live_tv_subscription_active
        SubscriptionStatus.EXPIRED -> R.string.live_tv_subscription_expired
        SubscriptionStatus.DISABLED -> R.string.live_tv_disabled
        SubscriptionStatus.BANNED -> R.string.live_tv_subscription_banned
        SubscriptionStatus.UNKNOWN -> R.string.live_tv_subscription_unknown
        SubscriptionStatus.REJECTED -> R.string.live_tv_subscription_rejected
        null -> R.string.live_tv_subscription_not_checked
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
