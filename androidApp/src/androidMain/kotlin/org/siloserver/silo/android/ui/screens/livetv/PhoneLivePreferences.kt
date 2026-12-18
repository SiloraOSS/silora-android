package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class PhoneGuideOptions(val numbers: Boolean = false, val genres: Boolean = false)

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
