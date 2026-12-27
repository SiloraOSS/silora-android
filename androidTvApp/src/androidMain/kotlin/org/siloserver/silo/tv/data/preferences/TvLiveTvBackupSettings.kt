package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupDevice
import org.siloserver.silo.common.livetv.LiveTvBackupSettings
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Guide
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Playback
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Timeshift
import org.siloserver.silo.common.livetv.LiveTvSettingsChange
import org.siloserver.silo.model.server.AccountEntry

internal class TvLiveTvBackupSettings(
    private val live: LiveTvExperiment,
    private val shortcuts: TvRemoteShortcutsStore,
    private val account: AccountEntry,
) : LiveTvBackupDevice {
    override fun snapshot(): LiveTvBackupSettings = with(live.guide.value) {
        LiveTvBackupSettings(
            Guide(
                showPreview = showPreview,
                showCombinedGroups = showCombinedGroups,
                onePlaylistAtATime = playlistLayout == PlaylistLayout.OneAtATime,
                previewGroupsOnFocus = changeGroupsOnFocus,
                showLogos = showLogos,
                showChannelNumbers = showChannelNumbers,
                // The store supplies the BR2 fallback from the account's playlists on export.
                genreColors = false,
                solidFocus = focusStyle == GuideFocusStyle.Solid,
                plainOutline = focusStyle == GuideFocusStyle.Outline,
                genreMarkers = genreMarkers,
                genreFills = genreFills,
                genreColorStrength = genreColorStrength,
                genreColorDarkness = genreColorDarkness,
                // Earlier TV builds require this field when reading a Guide backup.
                showCatchUp = true,
                twoLineNames = twoLineNames,
                scrollNames = scrollNames,
                scrollGroupNames = scrollGroupNames,
                loopChannels = loopChannels,
                reverseGuidePaging = reverseGuidePaging,
                confirmExit = confirmExit,
                inactivityMinutes = inactivityTimeout.minutes,
                showAudioCodec = showAudioCodec,
                classicPlayerOsd = playerOsdStyle == PlayerOsdStyle.Classic,
            ),
            Playback(
                bufferSeconds = bufferSize.seconds,
                playbackDelay = playbackBuffer.savedValue,
                adaptiveBuffering = adaptiveBuffering,
                adaptiveTargetMs = adaptiveTarget.milliseconds,
                adaptiveSlowdownPercent = adaptiveSpeed.slowdownPercent,
                preloadNextReplay = preloadNextReplay,
                forwardSkipSeconds = forwardSkip.seconds,
                preferSurroundSound = preferSurroundSound,
                timeshift = when {
                    !localTimeshift -> Timeshift.Off
                    storageRewind -> Timeshift.Storage
                    else -> Timeshift.Memory
                },
                rewindMinutes = rewindMinutes,
            ),
            shortcuts.backupMappings(account),
        )
    }

    override fun prepare(settings: LiveTvBackupSettings, categories: Set<LiveTvBackupCategory>): LiveTvSettingsChange {
        settings.validate()
        val device = live.restoreChange(
            settings.guide.takeIf { LiveTvBackupCategory.Guide in categories },
            settings.playback.takeIf { LiveTvBackupCategory.Playback in categories },
        )
        val remote = if (LiveTvBackupCategory.Shortcuts in categories) {
            shortcuts.restoreChange(account, settings.shortcuts)
        } else null
        return object : LiveTvSettingsChange {
            override fun apply() {
                device.apply()
                remote?.apply()
            }

            override fun rollback() {
                try {
                    remote?.rollback()
                } finally {
                    device.rollback()
                }
            }
        }
    }
}

internal fun LiveGuideOptions.withGuide(settings: Guide) = copy(
    showPreview = settings.showPreview,
    showCombinedGroups = settings.showCombinedGroups,
    playlistLayout = if (settings.onePlaylistAtATime) PlaylistLayout.OneAtATime else PlaylistLayout.Stacked,
    changeGroupsOnFocus = settings.previewGroupsOnFocus,
    showLogos = settings.showLogos,
    showChannelNumbers = settings.showChannelNumbers,
    focusStyle = when {
        settings.solidFocus -> GuideFocusStyle.Solid
        settings.plainOutline -> GuideFocusStyle.Outline
        else -> GuideFocusStyle.OutlinePlus
    },
    genreMarkers = settings.genreMarkers,
    genreFills = settings.genreFills,
    genreColorStrength = settings.genreColorStrength,
    genreColorDarkness = settings.genreColorDarkness,
    twoLineNames = settings.twoLineNames,
    scrollNames = settings.scrollNames,
    scrollGroupNames = settings.scrollGroupNames,
    loopChannels = settings.loopChannels,
    reverseGuidePaging = settings.reverseGuidePaging,
    confirmExit = settings.confirmExit,
    inactivityTimeout = LiveGuideInactivityTimeout.entries.first { it.minutes == settings.inactivityMinutes },
    showAudioCodec = settings.showAudioCodec,
    playerOsdStyle = if (settings.classicPlayerOsd) PlayerOsdStyle.Classic else PlayerOsdStyle.Refined,
)

internal fun LiveGuideOptions.withPlayback(settings: Playback) = copy(
    bufferSize = LiveBufferSize.entries.first { it.seconds == settings.bufferSeconds },
    playbackBuffer = LivePlaybackBuffer.entries.first { it.savedValue == settings.playbackDelay },
    adaptiveBuffering = settings.adaptiveBuffering,
    adaptiveTarget = AdaptiveBufferTarget.entries.first { it.milliseconds == settings.adaptiveTargetMs },
    adaptiveSpeed = AdaptiveBufferSpeed.entries.first { it.slowdownPercent == settings.adaptiveSlowdownPercent },
    preloadNextReplay = settings.preloadNextReplay,
    forwardSkip = LiveForwardSkip.entries.first { it.seconds == settings.forwardSkipSeconds },
    preferSurroundSound = settings.preferSurroundSound,
    rewindMinutes = settings.rewindMinutes,
    // Restoring storage Timeshift requires a fresh selection even if this TV holds an older grant.
    localTimeshift = settings.timeshift == Timeshift.Memory,
    storageRewind = false,
    rewindFolderNeedsSelection = rewindFolderNeedsSelection || settings.timeshift == Timeshift.Storage,
)

/** Only the locally generated keys of a selected category participate in a checked write or rollback. */
internal class LiveTvPreferenceChange(
    private val prefs: SharedPreferences,
    private val values: Map<String, Any>,
    private val refresh: () -> Unit = {},
) : LiveTvSettingsChange {
    private val before = snapshot()
    private var attempted = false

    private fun snapshot() = prefs.all.filterKeys { it in values }

    override fun apply() = synchronized(prefs) {
        if (values.isEmpty()) return@synchronized
        check(snapshot() == before)
        attempted = true
        check(prefs.edit().putLiveValues(values).commit())
        refresh()
    }

    override fun rollback() = synchronized(prefs) {
        if (!attempted) return@synchronized
        // A failed commit can still change the in-memory preference values.
        val edit = prefs.edit()
        for (key in values.keys - before.keys) edit.remove(key)
        try {
            check(edit.putLiveValues(before).commit())
        } finally {
            refresh()
        }
        attempted = false
    }
}

internal fun SharedPreferences.Editor.putLiveValues(values: Map<String, *>) = apply {
    for ((key, value) in values) {
        when (value) {
            is String -> putString(key, value)
            is Boolean -> putBoolean(key, value)
            is Int -> putInt(key, value)
            else -> error("Invalid Live TV setting")
        }
    }
}
