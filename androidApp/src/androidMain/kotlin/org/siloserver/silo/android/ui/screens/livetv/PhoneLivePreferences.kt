package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.DEFAULT_REWIND_HISTORY_MINUTES
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupDevice
import org.siloserver.silo.common.livetv.LiveTvBackupSettings
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Playback
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Timeshift
import org.siloserver.silo.common.livetv.LiveTvPreferenceChange
import org.siloserver.silo.common.livetv.putLiveValues

internal data class PhoneGuideOptions(val numbers: Boolean = false)

internal data class PhonePlaybackOptions(
    val buffer: LivePlaybackBuffer = LivePlaybackBuffer.Smart,
    val adaptive: Boolean = true,
    val adaptiveTarget: AdaptiveBufferTarget = AdaptiveBufferTarget.Default,
    val adaptiveSpeed: AdaptiveBufferSpeed = AdaptiveBufferSpeed.Default,
    val preferSurround: Boolean = false,
    val forward: LiveForwardSkip = LiveForwardSkip.Thirty,
    val statistics: Boolean = false,
    val timeshift: Boolean = false,
    val backgroundAudio: Boolean = false,
)

/** Device preferences only. All provider and viewing state belongs in LiveTvStore. */
internal class PhoneLivePreferences(context: Context) : LiveTvBackupDevice {
    private val prefs = context.getSharedPreferences("silora_phone_live_tv", Context.MODE_PRIVATE)
    private val isEnabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled = isEnabled.asStateFlow()
    // Keep this read-only until each local account has migrated its existing playlists.
    val legacyGenreColors get() = prefs.getBoolean("genres", false)
    private fun readGuide() = PhoneGuideOptions(numbers = prefs.getBoolean("numbers", false))
    private val guideOptions = MutableStateFlow(readGuide())
    val guide = guideOptions.asStateFlow()
    private val playbackOptions = MutableStateFlow(readPlayback())
    val playback = playbackOptions.asStateFlow()

    private fun readPlayback(): PhonePlaybackOptions {
        val defaults = PhonePlaybackOptions()
        val saved = prefs.all
        val bufferValue = saved["playback_buffer"] as? Int
        val targetMs = saved["adaptive_target_ms"] as? Int
        val slowdownPercent = saved["adaptive_slowdown_percent"] as? Int
        val forwardSeconds = saved["forward_seconds"] as? Int
        return PhonePlaybackOptions(
            buffer = LivePlaybackBuffer.entries.firstOrNull { it.savedValue == bufferValue } ?: defaults.buffer,
            adaptive = saved["adaptive"] as? Boolean ?: defaults.adaptive,
            adaptiveTarget = AdaptiveBufferTarget.entries.firstOrNull { it.milliseconds == targetMs }
                ?: defaults.adaptiveTarget,
            adaptiveSpeed = AdaptiveBufferSpeed.entries.firstOrNull { it.slowdownPercent == slowdownPercent }
                ?: defaults.adaptiveSpeed,
            preferSurround = saved["prefer_surround"] as? Boolean ?: defaults.preferSurround,
            forward = LiveForwardSkip.entries.firstOrNull { it.seconds == forwardSeconds } ?: defaults.forward,
            statistics = saved["statistics"] as? Boolean ?: defaults.statistics,
            timeshift = saved["timeshift"] as? Boolean ?: defaults.timeshift,
            backgroundAudio = saved["background_audio"] as? Boolean ?: defaults.backgroundAudio,
        )
    }

    private fun PhonePlaybackOptions.toBackup() = Playback(
        bufferSeconds = LiveBufferSize.Default.seconds,
        playbackDelay = buffer.savedValue,
        adaptiveBuffering = adaptive,
        adaptiveTargetMs = adaptiveTarget.milliseconds,
        adaptiveSlowdownPercent = adaptiveSpeed.slowdownPercent,
        preloadNextReplay = false,
        forwardSkipSeconds = forward.seconds,
        preferSurroundSound = preferSurround,
        timeshift = if (timeshift) Timeshift.Memory else Timeshift.Off,
        rewindMinutes = DEFAULT_REWIND_HISTORY_MINUTES,
    )

    private fun Playback.phoneValues() = buildMap<String, Any> {
        // Smart can have the same deadline as a fixed delay. Preserve its saved value.
        put("playback_buffer", playbackDelay)
        put("adaptive", adaptiveBuffering)
        put("adaptive_target_ms", adaptiveTargetMs)
        put("adaptive_slowdown_percent", adaptiveSlowdownPercent)
        put("prefer_surround", preferSurroundSound)
        put("forward_seconds", forwardSkipSeconds)
        // Storage rewind has no mobile equivalent. Leave the local memory switch alone.
        if (timeshift != Timeshift.Storage) put("timeshift", timeshift == Timeshift.Memory)
    }

    fun setPlayback(options: PhonePlaybackOptions) = synchronized(prefs) {
        prefs.edit {
            putLiveValues(options.toBackup().phoneValues())
            putBoolean("statistics", options.statistics)
            putBoolean("background_audio", options.backgroundAudio)
        }
        playbackOptions.value = options
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("enabled", enabled) }
        isEnabled.value = enabled
    }

    fun setGuide(options: PhoneGuideOptions) = synchronized(prefs) {
        prefs.edit { putBoolean("numbers", options.numbers) }
        guideOptions.value = options
    }

    override val unsupportedCategories = setOf(LiveTvBackupCategory.Shortcuts, LiveTvBackupCategory.HiddenChannels)

    override fun snapshot() = synchronized(prefs) {
        // Older TV decoders require the complete Guide and Playback records. The empty
        // button map tells a receiving TV to leave its TV-only controls untouched.
        LiveTvBackupSettings(
            guide = LiveTvBackupSettings.Guide(
                showChannelNumbers = guideOptions.value.numbers,
                showPreview = true, showCombinedGroups = true, showLogos = true,
                genreColors = false, genreColorStrength = 25, genreColorDarkness = 20,
                showCatchUp = true, twoLineNames = false, scrollNames = false, loopChannels = true,
                confirmExit = true, inactivityMinutes = 10, showAudioCodec = false,
                onePlaylistAtATime = true, plainOutline = true,
            ),
            playback = playbackOptions.value.toBackup(),
            shortcuts = emptyMap(),
        )
    }

    override fun prepare(settings: LiveTvBackupSettings, categories: Set<LiveTvBackupCategory>) = synchronized(prefs) {
        settings.validate()
        val values = buildMap {
            if (LiveTvBackupCategory.Guide in categories) put("numbers", settings.guide.showChannelNumbers)
            if (LiveTvBackupCategory.Playback in categories) putAll(settings.playback.phoneValues())
        }
        LiveTvPreferenceChange(prefs, values) {
            guideOptions.value = readGuide()
            playbackOptions.value = readPlayback()
        }
    }
}
