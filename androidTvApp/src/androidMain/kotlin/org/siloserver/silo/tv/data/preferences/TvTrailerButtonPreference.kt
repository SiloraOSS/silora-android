package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Device-local so the same TV can compare both paths across playback sessions. */
internal class TvTrailerButtonPreference(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, true))
    val enabled = state.asStateFlow()

    fun setEnabled(enabled: Boolean) {
        prefs.edit { putBoolean(KEY, enabled) }
        state.value = enabled
    }

    private companion object {
        const val KEY = "tv_show_trailer_button"
    }
}
