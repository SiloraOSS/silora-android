package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer

internal data class PhoneGuideOptions(val numbers: Boolean = false, val genres: Boolean = false)

internal data class PhonePlaybackOptions(
    val buffer: LivePlaybackBuffer = LivePlaybackBuffer.Smart,
    val adaptive: Boolean = false,
    val preferSurround: Boolean = false,
    val forward: LiveForwardSkip = LiveForwardSkip.Thirty,
    val statistics: Boolean = false,
    val timeshift: Boolean = false,
)

/** Device preferences only. All provider and viewing state belongs in LiveTvStore. */
internal class PhoneLivePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("silora_phone_live_tv", Context.MODE_PRIVATE)
    private val isEnabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled = isEnabled.asStateFlow()
    private val guideOptions = MutableStateFlow(PhoneGuideOptions(
        numbers = prefs.getBoolean("numbers", false),
        genres = prefs.getBoolean("genres", false),
    ))
    val guide = guideOptions.asStateFlow()
    private val playbackOptions = MutableStateFlow(readPlayback())
    val playback = playbackOptions.asStateFlow()

    private fun readPlayback(): PhonePlaybackOptions {
        val defaults = PhonePlaybackOptions()
        val saved = prefs.all
        val bufferValue = saved["playback_buffer"] as? Int
        val forwardSeconds = saved["forward_seconds"] as? Int
        return PhonePlaybackOptions(
            buffer = LivePlaybackBuffer.entries.firstOrNull { it.savedValue == bufferValue } ?: defaults.buffer,
            adaptive = saved["adaptive"] as? Boolean ?: defaults.adaptive,
            preferSurround = saved["prefer_surround"] as? Boolean ?: defaults.preferSurround,
            forward = LiveForwardSkip.entries.firstOrNull { it.seconds == forwardSeconds } ?: defaults.forward,
            statistics = saved["statistics"] as? Boolean ?: defaults.statistics,
            timeshift = saved["timeshift"] as? Boolean ?: defaults.timeshift,
        )
    }

    fun setPlayback(options: PhonePlaybackOptions) {
        prefs.edit {
            // Smart and the fixed four-second delay share a deadline, but have different start rules.
            putInt("playback_buffer", options.buffer.savedValue)
            putBoolean("adaptive", options.adaptive)
            putBoolean("prefer_surround", options.preferSurround)
            putInt("forward_seconds", options.forward.seconds)
            putBoolean("statistics", options.statistics)
            putBoolean("timeshift", options.timeshift)
        }
        playbackOptions.value = options
    }

    fun setEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("enabled", enabled) }
        isEnabled.value = enabled
    }

    fun setGuide(options: PhoneGuideOptions) {
        prefs.edit {
            putBoolean("numbers", options.numbers)
            putBoolean("genres", options.genres)
        }
        guideOptions.value = options
    }
}
