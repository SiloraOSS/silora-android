package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.settings.SettingsIndexedDropdownRow
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun PhonePlaybackSettings(preferences: PhoneLivePreferences) {
    val options by preferences.playback.collectAsState()
    SettingsSection(title = stringResource(CommonR.string.settings_playback)) {
        val buffers = LivePlaybackBuffer.entries.map { buffer ->
            when (buffer) {
                LivePlaybackBuffer.None -> stringResource(R.string.phone_live_playback_none)
                LivePlaybackBuffer.Smart -> stringResource(R.string.phone_live_playback_smart)
                else -> playbackSeconds(buffer.seconds)
            }
        }
        SettingsIndexedDropdownRow(
            label = stringResource(R.string.phone_live_playback_buffer),
            description = when (options.buffer) {
                LivePlaybackBuffer.None -> null
                LivePlaybackBuffer.Smart -> stringResource(R.string.phone_live_playback_smart_hint)
                else -> stringResource(R.string.phone_live_playback_fixed_hint)
            },
            value = buffers[options.buffer.ordinal],
            options = buffers,
            selectedIndex = options.buffer.ordinal,
            onIndexSelected = { preferences.setPlayback(options.copy(buffer = LivePlaybackBuffer.entries[it])) },
        )
        SettingsSwitchRow(
            label = stringResource(R.string.phone_live_playback_adaptive),
            description = stringResource(R.string.phone_live_playback_adaptive_hint),
            checked = options.adaptive,
            onCheckedChange = { preferences.setPlayback(options.copy(adaptive = it)) },
        )
        SettingsSwitchRow(
            label = stringResource(R.string.phone_live_playback_surround),
            description = stringResource(R.string.phone_live_playback_surround_hint),
            checked = options.preferSurround,
            onCheckedChange = { preferences.setPlayback(options.copy(preferSurround = it)) },
        )
        val intervals = LiveForwardSkip.entries.map { playbackSeconds(it.seconds) }
        SettingsIndexedDropdownRow(
            label = stringResource(R.string.phone_live_playback_forward),
            value = intervals[options.forward.ordinal],
            options = intervals,
            selectedIndex = options.forward.ordinal,
            onIndexSelected = { preferences.setPlayback(options.copy(forward = LiveForwardSkip.entries[it])) },
        )
        SettingsSwitchRow(
            label = stringResource(R.string.phone_live_playback_timeshift),
            description = stringResource(R.string.phone_live_playback_timeshift_hint),
            checked = options.timeshift,
            onCheckedChange = { preferences.setPlayback(options.copy(timeshift = it)) },
        )
        SettingsSwitchRow(
            label = stringResource(R.string.phone_live_playback_statistics),
            description = stringResource(R.string.phone_live_playback_statistics_hint),
            checked = options.statistics,
            onCheckedChange = { preferences.setPlayback(options.copy(statistics = it)) },
        )
    }
}

@Composable
private fun playbackSeconds(seconds: Int) =
    pluralStringResource(R.plurals.phone_live_playback_seconds, seconds, seconds)
