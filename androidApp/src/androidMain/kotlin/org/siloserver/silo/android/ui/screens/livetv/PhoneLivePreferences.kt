package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer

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
internal class PhoneLivePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("silora_phone_live_tv", Context.MODE_PRIVATE)
    private val isEnabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled = isEnabled.asStateFlow()
    // Keep this read-only until each local account has migrated its existing playlists.
    val legacyGenreColors get() = prefs.getBoolean("genres", false)
    private val guideOptions = MutableStateFlow(PhoneGuideOptions(
        numbers = prefs.getBoolean("numbers", false),
    ))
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

    fun setPlayback(options: PhonePlaybackOptions) {
        prefs.edit {
            // Save the choice, since Smart can share a deadline with a fixed delay.
            putInt("playback_buffer", options.buffer.savedValue)
            putBoolean("adaptive", options.adaptive)
            putInt("adaptive_target_ms", options.adaptiveTarget.milliseconds)
            putInt("adaptive_slowdown_percent", options.adaptiveSpeed.slowdownPercent)
            putBoolean("prefer_surround", options.preferSurround)
            putInt("forward_seconds", options.forward.seconds)
            putBoolean("statistics", options.statistics)
            putBoolean("timeshift", options.timeshift)
            putBoolean("background_audio", options.backgroundAudio)
        }
        playbackOptions.value = options
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("enabled", enabled) }
        isEnabled.value = enabled
    }

    fun setGuide(options: PhoneGuideOptions) {
        prefs.edit { putBoolean("numbers", options.numbers) }
        guideOptions.value = options
    }
}
