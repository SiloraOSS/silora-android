package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LiveGuideOptions(
    val showPreview: Boolean = true,
    val showLogos: Boolean = true,
    val showCatchUp: Boolean = true,
    val twoLineNames: Boolean = false,
    val scrollNames: Boolean = false,
    val loopChannels: Boolean = true,
    val localTimeshift: Boolean = false,
)

internal class LiveTvExperiment(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, false))
    val enabled = state.asStateFlow()

    private val guideState = MutableStateFlow(readGuide())
    val guide = guideState.asStateFlow()

    private fun readGuide(): LiveGuideOptions {
        val defaults = LiveGuideOptions()
        return LiveGuideOptions(
            showPreview = prefs.getBoolean(PREVIEW, defaults.showPreview),
            showLogos = prefs.getBoolean(LOGOS, defaults.showLogos),
            showCatchUp = prefs.getBoolean(CATCH_UP, defaults.showCatchUp),
            twoLineNames = prefs.getBoolean(TWO_LINES, defaults.twoLineNames),
            scrollNames = prefs.getBoolean(SCROLL, defaults.scrollNames),
            loopChannels = prefs.getBoolean(LOOP, defaults.loopChannels),
            localTimeshift = prefs.getBoolean(TIMESHIFT, defaults.localTimeshift),
        )
    }

    fun setGuide(options: LiveGuideOptions) {
        prefs.edit()
            .putBoolean(PREVIEW, options.showPreview)
            .putBoolean(LOGOS, options.showLogos)
            .putBoolean(CATCH_UP, options.showCatchUp)
            .putBoolean(TWO_LINES, options.twoLineNames)
            .putBoolean(SCROLL, options.scrollNames)
            .putBoolean(LOOP, options.loopChannels)
            .putBoolean(TIMESHIFT, options.localTimeshift)
            .apply()
        guideState.value = options
    }

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
        state.value = value
    }

    private companion object {
        const val KEY = "live_tv"
        const val PREVIEW = "live_tv_guide_preview"
        const val LOGOS = "live_tv_guide_logos"
        const val CATCH_UP = "live_tv_guide_catch_up"
        const val TWO_LINES = "live_tv_guide_two_lines"
        const val SCROLL = "live_tv_guide_scroll"
        const val LOOP = "live_tv_guide_loop"
        const val TIMESHIFT = "live_tv_local_timeshift"
    }
}
