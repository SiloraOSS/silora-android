package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.DEFAULT_REWIND_HISTORY_MINUTES
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LiveTvBackupSettings
import org.siloserver.silo.common.livetv.LiveTvPreferenceChange
import org.siloserver.silo.common.livetv.RewindHistoryMinutes
import org.siloserver.silo.common.livetv.putLiveValues
import org.siloserver.silo.tv.R

internal enum class TvStartupScreen(val label: Int) {
    Home(R.string.live_tv_startup_home),
    Guide(R.string.live_tv_startup_guide),
    Fullscreen(R.string.live_tv_startup_fullscreen),
}

internal enum class GuideFocusStyle(val label: Int) {
    OutlinePlus(R.string.live_tv_focus_outline_plus),
    Outline(R.string.live_tv_focus_outline),
    Solid(R.string.live_tv_focus_solid);

    val usesOutline get() = this != Solid
}

internal enum class PlayerOsdStyle(val label: Int, val detail: Int) {
    Refined(R.string.live_tv_player_osd_refined, R.string.live_tv_player_osd_refined_detail),
    Classic(R.string.live_tv_player_osd_classic, R.string.live_tv_player_osd_classic_detail),
}

internal enum class PlaylistLayout(val label: Int) {
    Stacked(R.string.live_tv_playlist_layout_stacked),
    OneAtATime(R.string.live_tv_playlist_layout_one),
}

internal enum class LiveGuideInactivityTimeout(val minutes: Int, val label: Int) {
    TenMinutes(10, R.string.live_tv_guide_inactivity_ten_minutes),
    Off(0, R.string.live_tv_guide_inactivity_off);

    val durationMs get() = minutes * 60_000L
}

internal val GenreColorStrengths = 0..100 step 5
internal val GenreColorDarknesses = 0..50 step 5
internal const val DEFAULT_PRELOAD_NEXT_REPLAY = true

internal data class LiveGuideOptions(
    val showPreview: Boolean = true,
    val muteNavigationDuringPlayback: Boolean = false,
    val showCombinedGroups: Boolean = true,
    val playlistLayout: PlaylistLayout = PlaylistLayout.OneAtATime,
    val changeGroupsOnFocus: Boolean = false,
    val showLogos: Boolean = true,
    val showChannelNumbers: Boolean = true,
    val focusStyle: GuideFocusStyle = GuideFocusStyle.Outline,
    val genreMarkers: Boolean = true,
    val genreFills: Boolean = true,
    val genreColorStrength: Int = 25,
    val genreColorDarkness: Int = 20,
    val twoLineNames: Boolean = false,
    val scrollNames: Boolean = false,
    val scrollGroupNames: Boolean = false,
    val loopChannels: Boolean = true,
    val reverseGuidePaging: Boolean = false,
    val localTimeshift: Boolean = false,
    val storageRewind: Boolean = false,
    val rewindFolder: String? = null,
    val rewindFolderNeedsSelection: Boolean = false,
    val rewindMinutes: Int = DEFAULT_REWIND_HISTORY_MINUTES,
    val bufferSize: LiveBufferSize = LiveBufferSize.Default,
    val playbackBuffer: LivePlaybackBuffer = LivePlaybackBuffer.Smart,
    val adaptiveBuffering: Boolean = true,
    val adaptiveTarget: AdaptiveBufferTarget = AdaptiveBufferTarget.Default,
    val adaptiveSpeed: AdaptiveBufferSpeed = AdaptiveBufferSpeed.Default,
    val preloadNextReplay: Boolean = DEFAULT_PRELOAD_NEXT_REPLAY,
    val keepMultiviewPlaying: Boolean = true,
    val forwardSkip: LiveForwardSkip = LiveForwardSkip.Thirty,
    val confirmExit: Boolean = true,
    val inactivityTimeout: LiveGuideInactivityTimeout = LiveGuideInactivityTimeout.TenMinutes,
    val preferSurroundSound: Boolean = false,
    val playerOsdStyle: PlayerOsdStyle = PlayerOsdStyle.Refined,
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

    // Other accounts on this TV can still have playlists saved before these switches moved.
    internal val legacyLiveHls get() = prefs.getBoolean(LIVE_HLS, false)
    internal val legacyGenreColors get() = prefs.getBoolean(GENRE_COLORS, false)

    private fun readGuide(): LiveGuideOptions {
        val defaults = LiveGuideOptions()
        val playbackValue = prefs.getInt(PLAYBACK_SECONDS, defaults.playbackBuffer.savedValue)
        val maximumSeconds = prefs.getInt(BUFFER_SECONDS, defaults.bufferSize.seconds)
        val targetMs = prefs.getInt(ADAPTIVE_TARGET_MS, defaults.adaptiveTarget.milliseconds)
        val slowdownPercent = prefs.getInt(ADAPTIVE_SLOWDOWN_PERCENT, defaults.adaptiveSpeed.slowdownPercent)
        val forwardSeconds = prefs.getInt(FORWARD_SKIP_SECONDS, defaults.forwardSkip.seconds)
        val inactivityMinutes = prefs.getInt(INACTIVITY_MINUTES, defaults.inactivityTimeout.minutes)
        val osdStyle = prefs.getString(PLAYER_OSD_STYLE, null)
        return LiveGuideOptions(
            showPreview = prefs.getBoolean(PREVIEW, defaults.showPreview),
            muteNavigationDuringPlayback = prefs.getBoolean(MUTE_NAVIGATION, defaults.muteNavigationDuringPlayback),
            showCombinedGroups = prefs.getBoolean(COMBINED_GROUPS, defaults.showCombinedGroups),
            playlistLayout = PlaylistLayout.entries.firstOrNull { it.name == prefs.getString(PLAYLIST_LAYOUT, null) }
                ?: defaults.playlistLayout,
            changeGroupsOnFocus = prefs.getBoolean(CHANGE_GROUPS_ON_FOCUS, defaults.changeGroupsOnFocus),
            confirmExit = prefs.getBoolean(CONFIRM_EXIT, defaults.confirmExit),
            showLogos = prefs.getBoolean(LOGOS, defaults.showLogos),
            showChannelNumbers = prefs.getBoolean(CHANNEL_NUMBERS, defaults.showChannelNumbers),
            focusStyle = GuideFocusStyle.entries.firstOrNull { it.name == prefs.getString(GUIDE_FOCUS_STYLE, null) }
                ?: defaults.focusStyle,
            genreMarkers = prefs.getBoolean(GENRE_MARKERS, defaults.genreMarkers),
            genreFills = prefs.getBoolean(GENRE_FILLS, defaults.genreFills),
            genreColorStrength = prefs.getInt(GENRE_COLOR_STRENGTH, defaults.genreColorStrength)
                .takeIf { it in GenreColorStrengths } ?: defaults.genreColorStrength,
            genreColorDarkness = prefs.getInt(GENRE_COLOR_DARKNESS, defaults.genreColorDarkness)
                .takeIf { it in GenreColorDarknesses } ?: defaults.genreColorDarkness,
            preferSurroundSound = prefs.getBoolean(PREFER_SURROUND_SOUND, defaults.preferSurroundSound),
            playerOsdStyle = PlayerOsdStyle.entries.firstOrNull { it.name == osdStyle } ?: defaults.playerOsdStyle,
            showAudioCodec = prefs.getBoolean(SHOW_AUDIO_CODEC, defaults.showAudioCodec),
            debugLogging = prefs.getBoolean(DEBUG_LOGGING, defaults.debugLogging),
            nerdStatistics = prefs.getBoolean(NERD_STATISTICS, defaults.nerdStatistics),
            twoLineNames = prefs.getBoolean(TWO_LINES, defaults.twoLineNames),
            scrollNames = prefs.getBoolean(SCROLL, defaults.scrollNames),
            scrollGroupNames = prefs.getBoolean(SCROLL_GROUP_NAMES, defaults.scrollGroupNames),
            loopChannels = prefs.getBoolean(LOOP, defaults.loopChannels),
            reverseGuidePaging = prefs.getBoolean(REVERSE_GUIDE_PAGING, defaults.reverseGuidePaging),
            adaptiveBuffering = prefs.getBoolean(ADAPTIVE_BUFFERING, defaults.adaptiveBuffering),
            adaptiveTarget = AdaptiveBufferTarget.entries.firstOrNull { it.milliseconds == targetMs }
                ?: defaults.adaptiveTarget,
            adaptiveSpeed = AdaptiveBufferSpeed.entries.firstOrNull { it.slowdownPercent == slowdownPercent }
                ?: defaults.adaptiveSpeed,
            preloadNextReplay = prefs.getBoolean(PRELOAD_NEXT_REPLAY, defaults.preloadNextReplay),
            keepMultiviewPlaying = prefs.getBoolean(KEEP_MULTIVIEW_PLAYING, defaults.keepMultiviewPlaying),
            localTimeshift = prefs.getBoolean(TIMESHIFT, defaults.localTimeshift),
            storageRewind = prefs.getBoolean(STORAGE_REWIND, defaults.storageRewind),
            rewindFolder = prefs.getString(REWIND_FOLDER, null),
            rewindFolderNeedsSelection = prefs.getBoolean(REWIND_FOLDER_NEEDS_SELECTION, false),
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

    private fun LiveGuideOptions.guideValues() = mapOf(
        PREVIEW to showPreview,
        COMBINED_GROUPS to showCombinedGroups,
        PLAYLIST_LAYOUT to playlistLayout.name,
        CHANGE_GROUPS_ON_FOCUS to changeGroupsOnFocus,
        CONFIRM_EXIT to confirmExit,
        LOGOS to showLogos,
        CHANNEL_NUMBERS to showChannelNumbers,
        GUIDE_FOCUS_STYLE to focusStyle.name,
        GENRE_MARKERS to genreMarkers,
        GENRE_FILLS to genreFills,
        GENRE_COLOR_STRENGTH to genreColorStrength,
        GENRE_COLOR_DARKNESS to genreColorDarkness,
        PLAYER_OSD_STYLE to playerOsdStyle.name,
        SHOW_AUDIO_CODEC to showAudioCodec,
        TWO_LINES to twoLineNames,
        SCROLL to scrollNames,
        SCROLL_GROUP_NAMES to scrollGroupNames,
        LOOP to loopChannels,
        REVERSE_GUIDE_PAGING to reverseGuidePaging,
        INACTIVITY_MINUTES to inactivityTimeout.minutes,
    )

    private fun LiveGuideOptions.playbackValues(
        includeTvControls: Boolean = true,
        includeTimeshift: Boolean = true,
    ) = buildMap<String, Any> {
        put(PREFER_SURROUND_SOUND, preferSurroundSound)
        put(ADAPTIVE_BUFFERING, adaptiveBuffering)
        put(ADAPTIVE_TARGET_MS, adaptiveTarget.milliseconds)
        put(ADAPTIVE_SLOWDOWN_PERCENT, adaptiveSpeed.slowdownPercent)
        put(PLAYBACK_SECONDS, playbackBuffer.savedValue)
        put(FORWARD_SKIP_SECONDS, forwardSkip.seconds)
        if (includeTimeshift) put(TIMESHIFT, localTimeshift)
        if (includeTvControls) {
            put(PRELOAD_NEXT_REPLAY, preloadNextReplay)
            put(STORAGE_REWIND, storageRewind)
            put(REWIND_MINUTES, rewindMinutes)
            put(BUFFER_SECONDS, bufferSize.seconds)
            put(REWIND_FOLDER_NEEDS_SELECTION, rewindFolderNeedsSelection)
        }
    }

    fun setGuide(options: LiveGuideOptions) = synchronized(prefs) {
        prefs.edit()
            .putLiveValues(options.guideValues())
            .putLiveValues(options.playbackValues())
            .putBoolean(KEEP_MULTIVIEW_PLAYING, options.keepMultiviewPlaying)
            .putBoolean(MUTE_NAVIGATION, options.muteNavigationDuringPlayback)
            .putBoolean(DEBUG_LOGGING, options.debugLogging)
            .putBoolean(NERD_STATISTICS, options.nerdStatistics)
            .putString(REWIND_FOLDER, options.rewindFolder)
            .apply()
        guideState.value = options
    }

    internal fun restoreChange(
        guide: LiveTvBackupSettings.Guide?,
        playback: LiveTvBackupSettings.Playback?,
        includeTvControls: Boolean,
        keepMultiviewPlaying: Boolean?,
    ) = synchronized(prefs) {
        val current = guideState.value
        val values = buildMap {
            if (guide != null) {
                if (includeTvControls) putAll(current.withGuide(guide).guideValues())
                else put(CHANNEL_NUMBERS, guide.showChannelNumbers)
            }
            if (playback != null) {
                if (keepMultiviewPlaying != null) put(KEEP_MULTIVIEW_PLAYING, keepMultiviewPlaying)
                // A phone cannot replace an active or pending TV storage mode.
                val storage = current.storageRewind || current.rewindFolderNeedsSelection
                putAll(current.withPlayback(playback).playbackValues(
                    includeTvControls = includeTvControls,
                    includeTimeshift = includeTvControls || !storage,
                ))
            }
        }
        LiveTvPreferenceChange(prefs, values) { guideState.value = readGuide() }
    }

    fun setEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY, value).apply()
        state.value = value
    }

    private companion object {
        const val KEY = "live_tv"
        const val STARTUP_SCREEN = "live_tv_startup_screen"
        const val PREVIEW = "live_tv_guide_preview"
        const val MUTE_NAVIGATION = "live_tv_mute_navigation_during_playback"
        const val COMBINED_GROUPS = "live_tv_guide_combined_groups"
        const val PLAYLIST_LAYOUT = "live_tv_guide_playlist_layout"
        // Keep the original preference key for TVs that enabled group previews.
        const val CHANGE_GROUPS_ON_FOCUS = "live_tv_guide_preview_groups_on_focus"
        const val CONFIRM_EXIT = "live_tv_confirm_exit"
        const val LOGOS = "live_tv_guide_logos"
        const val CHANNEL_NUMBERS = "live_tv_guide_channel_numbers"
        const val GENRE_COLORS = "live_tv_guide_genre_colors"
        const val GUIDE_FOCUS_STYLE = "live_tv_guide_focus_style"
        const val GENRE_MARKERS = "live_tv_guide_genre_markers"
        const val GENRE_FILLS = "live_tv_guide_genre_fills"
        const val GENRE_COLOR_STRENGTH = "live_tv_guide_genre_color_strength"
        const val GENRE_COLOR_DARKNESS = "live_tv_guide_genre_color_darkness"
        const val PREFER_SURROUND_SOUND = "live_tv_prefer_surround_sound"
        const val PLAYER_OSD_STYLE = "live_tv_player_osd_style"
        const val SHOW_AUDIO_CODEC = "live_tv_show_audio_codec"
        const val DEBUG_LOGGING = "live_tv_debug_logging"
        const val NERD_STATISTICS = "live_tv_nerd_statistics"
        const val TWO_LINES = "live_tv_guide_two_lines"
        const val SCROLL = "live_tv_guide_scroll"
        const val SCROLL_GROUP_NAMES = "live_tv_guide_scroll_group_names"
        const val LOOP = "live_tv_guide_loop"
        const val REVERSE_GUIDE_PAGING = "live_tv_guide_reverse_paging"
        const val ADAPTIVE_BUFFERING = "live_tv_adaptive_buffering"
        const val ADAPTIVE_TARGET_MS = "live_tv_adaptive_target_ms"
        const val ADAPTIVE_SLOWDOWN_PERCENT = "live_tv_adaptive_slowdown_percent"
        const val PRELOAD_NEXT_REPLAY = "live_tv_preload_next_replay"
        const val KEEP_MULTIVIEW_PLAYING = "live_tv_keep_multiview_playing"
        const val LIVE_HLS = "live_tv_hls"
        const val TIMESHIFT = "live_tv_local_timeshift"
        const val STORAGE_REWIND = "live_tv_storage_rewind"
        const val REWIND_FOLDER = "live_tv_rewind_folder"
        const val REWIND_FOLDER_NEEDS_SELECTION = "live_tv_rewind_folder_needs_selection"
        const val REWIND_MINUTES = "live_tv_rewind_minutes"
        const val BUFFER_SECONDS = "live_tv_buffer_seconds"
        const val PLAYBACK_SECONDS = "live_tv_playback_buffer_seconds"
        const val FORWARD_SKIP_SECONDS = "live_tv_forward_skip_seconds"
        const val INACTIVITY_MINUTES = "live_tv_guide_inactivity_minutes"
    }
}
