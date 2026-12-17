package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.tv.R

internal enum class LivePlaybackBuffer(
    val seconds: Int,
    val label: Int = R.string.live_tv_playback_seconds,
    val savedValue: Int = seconds,
) {
    None(0, R.string.live_tv_playback_none),
    Smart(4, R.string.live_tv_playback_smart, savedValue = -1),
    One(1, R.string.live_tv_playback_second),
    Two(2),
    Default(3, R.string.live_tv_playback_default),
    Four(4),
    Five(5),
    Ten(10),
    Fifteen(15),
    Twenty(20),
}

internal enum class LiveBufferSize(val seconds: Int, val label: Int) {
    Small(30, R.string.live_tv_buffer_small),
    Default(50, R.string.live_tv_buffer_default),
    Large(70, R.string.live_tv_buffer_large),
    ExtraLarge(90, R.string.live_tv_buffer_extra_large);

    val durationMs get() = seconds * 1000
}

internal enum class LiveForwardSkip(val seconds: Int) {
    Fifteen(15), Thirty(30), Sixty(60);

    val durationMs get() = seconds * 1_000L
}

internal enum class TvStartupScreen(val label: Int) {
    Home(R.string.live_tv_startup_home),
    Guide(R.string.live_tv_startup_guide),
}

internal enum class LiveGuideInactivityTimeout(val minutes: Int, val label: Int) {
    TenMinutes(10, R.string.live_tv_guide_inactivity_ten_minutes),
    Off(0, R.string.live_tv_guide_inactivity_off);

    val durationMs get() = minutes * 60_000L
}

internal val RewindHistoryMinutes = listOf(30, 60, 120)
internal val GenreColorStrengths = 0..100 step 5
internal val GenreColorDarknesses = 0..50 step 5

internal data class LiveGuideOptions(
    val showPreview: Boolean = true,
    val showLogos: Boolean = true,
    val showChannelNumbers: Boolean = false,
    val genreColors: Boolean = false,
    val genreColorStrength: Int = 50,
    val genreColorDarkness: Int = 20,
    val showCatchUp: Boolean = true,
    val twoLineNames: Boolean = false,
    val scrollNames: Boolean = false,
    val loopChannels: Boolean = true,
    val localTimeshift: Boolean = false,
    val storageRewind: Boolean = false,
    val rewindFolder: String? = null,
    val rewindMinutes: Int = 30,
    val bufferSize: LiveBufferSize = LiveBufferSize.Default,
    val playbackBuffer: LivePlaybackBuffer = LivePlaybackBuffer.Default,
    val adaptiveBuffering: Boolean = false,
    val preloadNextReplay: Boolean = false,
    val forwardSkip: LiveForwardSkip = LiveForwardSkip.Thirty,
    val confirmExit: Boolean = true,
    val inactivityTimeout: LiveGuideInactivityTimeout = LiveGuideInactivityTimeout.TenMinutes,
    val preferSurroundSound: Boolean = false,
    val showAudioCodec: Boolean = false,
    val debugLogging: Boolean = false,
    val nerdStatistics: Boolean = false,
)

internal class LiveTvExperiment(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(prefs.getBoolean(KEY, false))
    val enabled = state.asStateFlow()

    private val startupState = MutableStateFlow(
        TvStartupScreen.entries.firstOrNull { it.name == prefs.getString(STARTUP_SCREEN, null) }
            ?: TvStartupScreen.Home,
    )
    val startupScreen = startupState.asStateFlow()

    fun setStartupScreen(screen: TvStartupScreen) {
        prefs.edit().putString(STARTUP_SCREEN, screen.name).apply()
        startupState.value = screen
    }

    private val guideState = MutableStateFlow(readGuide())
    val guide = guideState.asStateFlow()

    // Other accounts on this TV can still have playlists saved without a transport.
    internal val legacyLiveHls get() = prefs.getBoolean(LIVE_HLS, false)

    private fun readGuide(): LiveGuideOptions {
        val defaults = LiveGuideOptions()
        val playbackValue = prefs.getInt(PLAYBACK_SECONDS, defaults.playbackBuffer.savedValue)
        val maximumSeconds = prefs.getInt(BUFFER_SECONDS, defaults.bufferSize.seconds)
        val forwardSeconds = prefs.getInt(FORWARD_SKIP_SECONDS, defaults.forwardSkip.seconds)
        val inactivityMinutes = prefs.getInt(INACTIVITY_MINUTES, defaults.inactivityTimeout.minutes)
        return LiveGuideOptions(
            showPreview = prefs.getBoolean(PREVIEW, defaults.showPreview),
            confirmExit = prefs.getBoolean(CONFIRM_EXIT, defaults.confirmExit),
            showLogos = prefs.getBoolean(LOGOS, defaults.showLogos),
            showChannelNumbers = prefs.getBoolean(CHANNEL_NUMBERS, defaults.showChannelNumbers),
            genreColors = prefs.getBoolean(GENRE_COLORS, defaults.genreColors),
            genreColorStrength = prefs.getInt(GENRE_COLOR_STRENGTH, defaults.genreColorStrength)
                .takeIf { it in GenreColorStrengths } ?: defaults.genreColorStrength,
            genreColorDarkness = prefs.getInt(GENRE_COLOR_DARKNESS, defaults.genreColorDarkness)
                .takeIf { it in GenreColorDarknesses } ?: defaults.genreColorDarkness,
            preferSurroundSound = prefs.getBoolean(PREFER_SURROUND_SOUND, defaults.preferSurroundSound),
            showAudioCodec = prefs.getBoolean(SHOW_AUDIO_CODEC, defaults.showAudioCodec),
            debugLogging = prefs.getBoolean(DEBUG_LOGGING, defaults.debugLogging),
            nerdStatistics = prefs.getBoolean(NERD_STATISTICS, defaults.nerdStatistics),
            showCatchUp = prefs.getBoolean(CATCH_UP, defaults.showCatchUp),
            twoLineNames = prefs.getBoolean(TWO_LINES, defaults.twoLineNames),
            scrollNames = prefs.getBoolean(SCROLL, defaults.scrollNames),
            loopChannels = prefs.getBoolean(LOOP, defaults.loopChannels),
            adaptiveBuffering = prefs.getBoolean(ADAPTIVE_BUFFERING, defaults.adaptiveBuffering),
            preloadNextReplay = prefs.getBoolean(PRELOAD_NEXT_REPLAY, defaults.preloadNextReplay),
            localTimeshift = prefs.getBoolean(TIMESHIFT, defaults.localTimeshift),
            storageRewind = prefs.getBoolean(STORAGE_REWIND, defaults.storageRewind),
            rewindFolder = prefs.getString(REWIND_FOLDER, null),
            rewindMinutes = prefs.getInt(REWIND_MINUTES, defaults.rewindMinutes)
                .takeIf { it in RewindHistoryMinutes } ?: defaults.rewindMinutes,
            bufferSize = LiveBufferSize.entries.firstOrNull { it.seconds == maximumSeconds }
                ?: defaults.bufferSize,
            playbackBuffer = LivePlaybackBuffer.entries.firstOrNull { it.savedValue == playbackValue }
                ?: defaults.playbackBuffer,
            forwardSkip = LiveForwardSkip.entries.firstOrNull { it.seconds == forwardSeconds }
                ?: defaults.forwardSkip,
            inactivityTimeout = LiveGuideInactivityTimeout.entries.firstOrNull { it.minutes == inactivityMinutes }
                ?: defaults.inactivityTimeout,
        )
    }

    fun setGuide(options: LiveGuideOptions) {
        prefs.edit()
            .putBoolean(PREVIEW, options.showPreview)
            .putBoolean(CONFIRM_EXIT, options.confirmExit)
            .putBoolean(LOGOS, options.showLogos)
            .putBoolean(CHANNEL_NUMBERS, options.showChannelNumbers)
            .putBoolean(GENRE_COLORS, options.genreColors)
            .putInt(GENRE_COLOR_STRENGTH, options.genreColorStrength)
            .putInt(GENRE_COLOR_DARKNESS, options.genreColorDarkness)
            .putBoolean(PREFER_SURROUND_SOUND, options.preferSurroundSound)
            .putBoolean(SHOW_AUDIO_CODEC, options.showAudioCodec)
            .putBoolean(DEBUG_LOGGING, options.debugLogging)
            .putBoolean(NERD_STATISTICS, options.nerdStatistics)
            .putBoolean(CATCH_UP, options.showCatchUp)
            .putBoolean(TWO_LINES, options.twoLineNames)
            .putBoolean(SCROLL, options.scrollNames)
            .putBoolean(LOOP, options.loopChannels)
            .putBoolean(ADAPTIVE_BUFFERING, options.adaptiveBuffering)
            .putBoolean(PRELOAD_NEXT_REPLAY, options.preloadNextReplay)
            .putBoolean(TIMESHIFT, options.localTimeshift)
            .putBoolean(STORAGE_REWIND, options.storageRewind)
            .putString(REWIND_FOLDER, options.rewindFolder)
            .putInt(REWIND_MINUTES, options.rewindMinutes)
            .putInt(BUFFER_SECONDS, options.bufferSize.seconds)
            .putInt(PLAYBACK_SECONDS, options.playbackBuffer.savedValue)
            .putInt(FORWARD_SKIP_SECONDS, options.forwardSkip.seconds)
            .putInt(INACTIVITY_MINUTES, options.inactivityTimeout.minutes)
            .apply()
        guideState.value = options
    }

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
        state.value = value
    }

    private companion object {
        const val KEY = "live_tv"
        const val STARTUP_SCREEN = "live_tv_startup_screen"
        const val PREVIEW = "live_tv_guide_preview"
        const val CONFIRM_EXIT = "live_tv_confirm_exit"
        const val LOGOS = "live_tv_guide_logos"
        const val CHANNEL_NUMBERS = "live_tv_guide_channel_numbers"
        const val GENRE_COLORS = "live_tv_guide_genre_colors"
        const val GENRE_COLOR_STRENGTH = "live_tv_guide_genre_color_strength"
        const val GENRE_COLOR_DARKNESS = "live_tv_guide_genre_color_darkness"
        const val PREFER_SURROUND_SOUND = "live_tv_prefer_surround_sound"
        const val SHOW_AUDIO_CODEC = "live_tv_show_audio_codec"
        const val DEBUG_LOGGING = "live_tv_debug_logging"
        const val NERD_STATISTICS = "live_tv_nerd_statistics"
        const val CATCH_UP = "live_tv_guide_catch_up"
        const val TWO_LINES = "live_tv_guide_two_lines"
        const val SCROLL = "live_tv_guide_scroll"
        const val LOOP = "live_tv_guide_loop"
        const val ADAPTIVE_BUFFERING = "live_tv_adaptive_buffering"
        const val PRELOAD_NEXT_REPLAY = "live_tv_preload_next_replay"
        const val LIVE_HLS = "live_tv_hls"
        const val TIMESHIFT = "live_tv_local_timeshift"
        const val STORAGE_REWIND = "live_tv_storage_rewind"
        const val REWIND_FOLDER = "live_tv_rewind_folder"
        const val REWIND_MINUTES = "live_tv_rewind_minutes"
        const val BUFFER_SECONDS = "live_tv_buffer_seconds"
        const val PLAYBACK_SECONDS = "live_tv_playback_buffer_seconds"
        const val FORWARD_SKIP_SECONDS = "live_tv_forward_skip_seconds"
        const val INACTIVITY_MINUTES = "live_tv_guide_inactivity_minutes"
    }
}
