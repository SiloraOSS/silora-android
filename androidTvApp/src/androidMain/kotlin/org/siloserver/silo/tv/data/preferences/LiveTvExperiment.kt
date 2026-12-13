package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class LiveTvExperiment(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, false))
    val enabled = state.asStateFlow()

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
        state.value = value
    }

    private companion object {
        const val KEY = "live_tv"
    }
}
