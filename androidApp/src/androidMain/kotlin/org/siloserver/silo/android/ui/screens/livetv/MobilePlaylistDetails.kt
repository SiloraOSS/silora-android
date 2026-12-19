package org.siloserver.silo.android.ui.screens.livetv

import android.text.format.DateUtils
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.components.SiloConfirmDialog
import org.siloserver.silo.android.ui.screens.settings.SettingsDestructiveRow
import org.siloserver.silo.android.ui.screens.settings.SettingsIndexedDropdownRow
import org.siloserver.silo.android.ui.screens.settings.SettingsNavigationRow
import org.siloserver.silo.android.ui.screens.settings.SettingsRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.common.livetv.ChannelNames
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.PlaylistUpdateReport
import org.siloserver.silo.common.livetv.PlaylistUpdateStatus
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.SubscriptionStatus
import org.siloserver.silo.common.livetv.XtreamSubscription
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun MobilePlaylistDetails(
    catalog: PhoneLiveCatalog,
    item: LivePlaylist,
    onSaved: (LivePlaylist) -> Unit,
    onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    var editing by rememberSaveable { mutableStateOf(false) }
    var editingNames by rememberSaveable { mutableStateOf(false) }
    var managingSources by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var policy by remember(item.enabled) { mutableStateOf<PlaylistUpdatePolicy?>(null) }
    var sources by remember(item.enabled) { mutableStateOf<List<EpgSource>?>(null) }
    val changes = rememberPlaylistChanges()
    val channels = catalog.report(item, PlaylistUpdate.Channels)
    val guide = catalog.report(item, PlaylistUpdate.Guide)
    val failed = catalog.failedSources(item)
    var times by remember { mutableStateOf<LiveTvLineupFiles.UpdateTimes?>(null) }

    LaunchedEffect(item, channels.status, guide.status, sources) {
        try {
            times = catalog.updateTimes(item)
        } catch (_: IOException) {
            changes.error = R.string.phone_live_playlist_storage_error
        }
    }
    LaunchedEffect(item) {
        if (item.enabled) {
            try {
                policy = catalog.policy(item)
                sources = catalog.sources(item)
            } catch (_: IOException) {
                changes.error = R.string.phone_live_playlist_storage_error
            }
        }
    }

    if (editingNames) {
        var prefixes by rememberSaveable { mutableStateOf(item.channelNames.prefixes) }
        var suffixes by rememberSaveable { mutableStateOf(item.channelNames.suffixes) }
        fun close() {
            editingNames = false
            changes.error = null
        }
        fun save() = changes.run {
            val names = ChannelNames(prefixes, suffixes)
            if (names != item.channelNames) catalog.setChannelNames(item, names)
            close()
        }
        PlaylistPage(CommonR.string.playlist_channel_names, { if (!changes.busy) close() }, error = changes.error) {
            PlaylistHint(CommonR.string.playlist_names_hint)
            PlaylistField(CommonR.string.playlist_hide_prefixes, prefixes, changes) { prefixes = it }
            PlaylistField(CommonR.string.playlist_hide_suffixes, suffixes, changes, onDone = ::save) { suffixes = it }
            PlaylistHint(CommonR.string.playlist_names_reset)
            PlaylistButton(CommonR.string.common_save, !changes.busy, ::save)
        }
        return
    }
    if (editing) {
        MobilePlaylistForm(catalog, item, onBack = { editing = false }) {
            editing = false
            onSaved(it)
        }
        return
    }
    val sourceList = sources
    if (managingSources && sourceList != null) {
        MobileEpgSources(
            sources = sourceList,
            failed = failed,
            genreColors = item.genreColors,
            onGenreColors = { catalog.setGenreColors(item, it) },
            onSave = { next ->
                catalog.saveSources(item, sourceList, next)
                sources = next
            },
            onBack = { managingSources = false },
        )
        return
    }

    // Leaving the details page detaches only this caller from each shared download.
    val manual = remember { mutableStateMapOf<PlaylistUpdate, Job>() }
    val scope = rememberCoroutineScope()
    fun refresh(kind: PlaylistUpdate) {
        val running = manual[kind]
        if (running != null) {
            running.cancel()
            return
        }
        val job = scope.launch {
            try {
                catalog.refresh(item, kind)
            } catch (_: IOException) {
                // PlaylistRefreshes records the result, including partial guide updates.
            }
        }
        manual[kind] = job
        job.invokeOnCompletion { manual.remove(kind) }
    }
    fun back() {
        if (manual.isNotEmpty()) manual.values.toList().forEach { it.cancel() }
        else onBack()
    }

    PlaylistPage(R.string.phone_live_playlist_details, ::back, scroll, changes.error) {
        val available = !changes.busy
        val position = catalog.playlists.indexOf(item)
        SettingsSection(
            title = if (catalog.playlists.size > 1) {
                stringResource(R.string.phone_live_playlist_ordered_row, position + 1, item.name)
            } else item.name,
            footer = if (item.transport == LiveTransport.Hls) stringResource(R.string.phone_live_playlist_transport_hint) else null,
        ) {
            SettingsSwitchRow(
                label = stringResource(R.string.phone_live_playlist_enable),
                checked = item.enabled,
                enabled = available,
                onCheckedChange = { changes.run { catalog.setEnabled(item, it) } },
            )
            SettingsNavigationRow(
                label = stringResource(R.string.phone_live_playlist_edit),
                enabled = available,
                onClick = { editing = true },
            )
            val transports = LiveTransport.entries.map {
                when (it) {
                    LiveTransport.MpegTs -> stringResource(R.string.phone_live_playlist_transport_ts)
                    LiveTransport.Hls -> stringResource(R.string.phone_live_playlist_transport_hls)
                }
            }
            SettingsIndexedDropdownRow(
                label = stringResource(R.string.phone_live_playlist_transport),
                value = transports[item.transport.ordinal],
                options = transports,
                selectedIndex = item.transport.ordinal,
                enabled = available,
                onIndexSelected = {
                    val selected = LiveTransport.entries[it]
                    if (selected != item.transport) changes.run { catalog.setTransport(item, selected) }
                },
            )
            SettingsNavigationRow(
                label = stringResource(CommonR.string.playlist_channel_names),
                enabled = available,
                onClick = { changes.error = null; editingNames = true },
            )
            if (position > 0) {
                SettingsRow(stringResource(R.string.phone_live_playlist_move_up), enabled = available, onClick = {
                    changes.run { catalog.move(item, position - 1) }
                })
            }
            if (position < catalog.playlists.lastIndex) {
                SettingsRow(stringResource(R.string.phone_live_playlist_move_down), enabled = available, onClick = {
                    changes.run { catalog.move(item, position + 1) }
                })
            }
        }
        if (item.enabled) {
            SettingsSection(stringResource(R.string.phone_live_playlist_subscription)) {
                SubscriptionRows(catalog, item)
                UpdateSummary(channels, guide, sourceList?.count { it.enabled } ?: 0, failed.size)
            }
            policy?.let { current ->
                for (kind in PlaylistUpdate.entries) {
                    val playlist = kind == PlaylistUpdate.Channels
                    UpdateSection(
                        kind = kind,
                        policy = current,
                        last = if (playlist) times?.channelsMillis else times?.guideMillis,
                        status = if (playlist) channels.status else guide.status,
                        manual = kind in manual,
                        sources = sourceList,
                        available = available,
                        onRefresh = { refresh(kind) },
                        onSources = { managingSources = true },
                        onPolicy = { updated ->
                            if (updated != current) changes.run {
                                catalog.savePolicy(item, updated)
                                policy = updated
                            }
                        },
                    )
                }
            }
        } else {
            SettingsSection(title = null, footer = stringResource(R.string.phone_live_playlist_disabled_hint)) {
                SettingsRow(stringResource(R.string.phone_live_playlist_updates), description = lastUpdate(times?.channelsMillis))
                SettingsRow(stringResource(R.string.phone_live_playlist_epg_updates), description = lastUpdate(times?.guideMillis))
            }
        }
        SettingsSection(title = null) {
            SettingsDestructiveRow(
                label = stringResource(R.string.phone_live_playlist_remove),
                enabled = available,
                onClick = { removing = true },
            )
        }
    }

    if (removing) {
        SiloConfirmDialog(
            title = stringResource(R.string.phone_live_playlist_remove_title, item.name),
            body = stringResource(R.string.phone_live_playlist_remove_detail),
            confirmLabel = stringResource(R.string.phone_live_playlist_remove),
            onDismiss = { removing = false },
            onConfirm = {
                removing = false
                changes.run {
                    catalog.remove(item)
                    onBack()
                }
            },
        )
    }
}

@Composable
private fun SubscriptionRows(catalog: PhoneLiveCatalog, item: LivePlaylist) {
    var retry by remember { mutableIntStateOf(0) }
    var subscription by remember(item.login, retry) { mutableStateOf<XtreamSubscription?>(null) }
    var problem by remember(item.login, retry) { mutableStateOf<ProviderProblem?>(null) }
    LaunchedEffect(item.login, retry) {
        try {
            subscription = catalog.subscription(item)
        } catch (failure: IOException) {
            problem = (failure as? ProviderFailure)?.problem ?: ProviderProblem.PROVIDER
        }
    }
    val unknown = stringResource(R.string.phone_live_playlist_unknown)
    val status = when (subscription?.status) {
        SubscriptionStatus.ACTIVE -> R.string.phone_live_playlist_active
        SubscriptionStatus.EXPIRED -> R.string.phone_live_playlist_expired
        SubscriptionStatus.DISABLED -> R.string.phone_live_playlist_disabled
        SubscriptionStatus.BANNED -> R.string.phone_live_playlist_banned
        SubscriptionStatus.UNKNOWN -> R.string.phone_live_playlist_unknown
        null -> when (problem) {
            null -> R.string.phone_live_playlist_checking
            ProviderProblem.LOGIN -> R.string.phone_live_playlist_rejected
            else -> R.string.phone_live_playlist_check_failed
        }
    }
    SettingsRow(stringResource(R.string.phone_live_playlist_provider_status), value = stringResource(status))
    SettingsRow(
        label = stringResource(
            if (subscription?.status == SubscriptionStatus.EXPIRED) R.string.phone_live_playlist_expired
            else R.string.phone_live_playlist_expires,
        ),
        description = localDateTime(subscription?.expiresAtSeconds?.times(1000)) ?: unknown,
    )
    SettingsRow(
        label = stringResource(R.string.phone_live_playlist_connection_limit),
        value = subscription?.limit?.toString() ?: unknown,
    )
    if (problem != null) {
        SettingsRow(
            label = stringResource(R.string.phone_live_playlist_recheck),
            onClick = { retry++ },
            labelColor = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun localDateTime(millis: Long?): String? = millis?.let {
    DateUtils.formatDateTime(
        LocalContext.current, it,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_TIME,
    )
}

@Composable
private fun lastUpdate(millis: Long?): String = stringResource(
    R.string.phone_live_playlist_last_update,
    localDateTime(millis) ?: stringResource(R.string.phone_live_playlist_not_recorded),
)

@Composable
private fun UpdateSection(
    kind: PlaylistUpdate,
    policy: PlaylistUpdatePolicy,
    last: Long?,
    status: PlaylistUpdateStatus,
    manual: Boolean,
    sources: List<EpgSource>?,
    available: Boolean,
    onRefresh: () -> Unit,
    onSources: () -> Unit,
    onPolicy: (PlaylistUpdatePolicy) -> Unit,
) {
    val channels = kind == PlaylistUpdate.Channels
    val title = if (channels) R.string.phone_live_playlist_updates else R.string.phone_live_playlist_epg_updates
    val haveSource = channels || sources?.any { it.enabled } == true
    SettingsSection(title = stringResource(title), footer = lastUpdate(last)) {
        SettingsRow(
            label = stringResource(
                when {
                    manual -> if (channels) R.string.phone_live_playlist_cancel_channels else R.string.phone_live_playlist_cancel_guide
                    status == PlaylistUpdateStatus.Updating ->
                        if (channels) R.string.phone_live_playlist_updating else R.string.phone_live_playlist_epg_updating
                    channels -> R.string.phone_live_playlist_update_channels
                    else -> R.string.phone_live_playlist_update_guide
                },
            ),
            description = if (status == PlaylistUpdateStatus.Failed) {
                stringResource(if (channels) R.string.phone_live_playlist_channels_failed else R.string.phone_live_playlist_epg_failed)
            } else null,
            enabled = available && haveSource && (manual || status != PlaylistUpdateStatus.Updating),
            labelColor = MaterialTheme.colorScheme.primary,
            onClick = onRefresh,
        )
        val intervals = kind.intervals.map { hours ->
            if (hours == 0) stringResource(CommonR.string.settings_off)
            else pluralStringResource(R.plurals.phone_live_playlist_hours, hours, hours)
        }
        val index = kind.intervals.indexOf(policy.hours(kind))
        SettingsIndexedDropdownRow(
            label = stringResource(R.string.phone_live_playlist_interval),
            value = intervals[index],
            options = intervals,
            selectedIndex = index,
            enabled = available,
            onIndexSelected = {
                val hours = kind.intervals[it]
                onPolicy(if (channels) policy.copy(channelsHours = hours) else policy.copy(guideHours = hours))
            },
        )
        SettingsSwitchRow(
            label = stringResource(R.string.phone_live_playlist_startup),
            checked = policy.onStart(kind),
            enabled = available,
            onCheckedChange = {
                onPolicy(if (channels) policy.copy(channelsOnStart = it) else policy.copy(guideOnStart = it))
            },
        )
        if (!channels) {
            val options = PlaylistUpdatePolicy.guideDayOptions
            val days = options.map {
                if (it == 0) stringResource(R.string.phone_live_playlist_guide_all)
                else pluralStringResource(R.plurals.phone_live_playlist_days, it, it)
            }
            val selected = options.indexOf(policy.guideDays)
            SettingsIndexedDropdownRow(
                label = stringResource(R.string.phone_live_playlist_guide_days),
                value = days[selected],
                options = days,
                selectedIndex = selected,
                enabled = available,
                onIndexSelected = { onPolicy(policy.copy(guideDays = options[it])) },
            )
            val pastOptions = PlaylistUpdatePolicy.pastDayOptions
            val pastLabels = pastOptions.map {
                if (it == 0) stringResource(CommonR.string.playlist_past_auto)
                else pluralStringResource(R.plurals.phone_live_playlist_days, it, it)
            }
            val pastIndex = pastOptions.indexOf(policy.pastDays)
            SettingsIndexedDropdownRow(
                label = stringResource(CommonR.string.playlist_past_days),
                value = pastLabels[pastIndex],
                options = pastLabels,
                selectedIndex = pastIndex,
                enabled = available,
                onIndexSelected = { onPolicy(policy.copy(pastDays = pastOptions[it])) },
            )
            SettingsNavigationRow(
                label = stringResource(R.string.phone_live_playlist_sources),
                description = if (haveSource) null else stringResource(R.string.phone_live_playlist_source_none),
                enabled = available && sources != null,
                onClick = onSources,
            )
        }
    }
}

@Composable
private fun UpdateSummary(
    channels: PlaylistUpdateReport,
    guide: PlaylistUpdateReport,
    enabled: Int,
    failed: Int,
) {
    val playlistStatus = when (channels.status) {
        PlaylistUpdateStatus.Idle -> null
        PlaylistUpdateStatus.Updating -> stringResource(R.string.phone_live_playlist_updating)
        PlaylistUpdateStatus.Failed -> stringResource(R.string.phone_live_playlist_channels_failed)
        PlaylistUpdateStatus.Updated -> pluralStringResource(
            R.plurals.phone_live_playlist_channels_updated, channels.channels, channels.channels,
        )
    }
    val guideStatus = when (guide.status) {
        PlaylistUpdateStatus.Idle -> null
        PlaylistUpdateStatus.Updating -> if (guide.sources > 1) {
            stringResource(R.string.phone_live_playlist_epg_progress, guide.checked, guide.sources)
        } else stringResource(R.string.phone_live_playlist_epg_updating)
        PlaylistUpdateStatus.Updated -> pluralStringResource(R.plurals.phone_live_playlist_epg_updated, guide.sources, guide.sources)
        PlaylistUpdateStatus.Failed -> if (failed in 1 until enabled) {
            stringResource(R.string.phone_live_playlist_epg_partial, failed, enabled)
        } else stringResource(R.string.phone_live_playlist_epg_failed)
    }
    if (playlistStatus != null) SettingsRow(playlistStatus)
    if (guideStatus != null && enabled > 0) SettingsRow(guideStatus)
}
