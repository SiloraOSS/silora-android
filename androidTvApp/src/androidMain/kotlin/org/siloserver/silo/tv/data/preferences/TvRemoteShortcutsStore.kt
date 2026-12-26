package org.siloserver.silo.tv.data.preferences

import android.content.SharedPreferences
import androidx.annotation.StringRes
import kotlinx.coroutines.flow.StateFlow
import org.siloserver.silo.common.livetv.LiveTvPreferenceChange
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.tv.R

internal enum class TvRemoteButton(val id: String, val label: String) {
    Left("left", "Long press Left"),
    Right("right", "Long press Right"),
    Select("select", "Long press OK / Select"),
    Down("down", "Long press Down"),
    Up("up", "Long press Up"),
}

internal enum class TvRemoteShortcutAction(val id: String, val label: String, val description: String? = null) {
    Default("default", "Default behavior", "Keep the app's usual controls."),
    None("none", "No action", "Ignore the long press. Short presses still work."),
    ToggleSleepTimer("toggle_sleep_timer", "Toggle sleep timer", "Start with the saved duration, or cancel an active timer."),
    SleepTimerSettings("sleep_timer_settings", "Open sleep timer settings"),
    ToggleSubtitles("toggle_subtitles", "Turn subtitles on / off"),
    SubtitleSettings("subtitle_settings", "Open subtitle settings"),
    AudioSettings("audio_settings", "Open audio settings"),
    ToggleNightMode("toggle_night_mode", "Toggle Night Mode"),
    PlaybackOptions("playback_options", "Open playback options"),
    PlayerStats("player_stats", "Open player stats"),
    PlayPause("play_pause", "Play / pause"),
    SkipBack("skip_back", "Skip backward", "Use your video skip interval."),
    SkipForward("skip_forward", "Skip forward", "Use your video skip interval."),
    Restart("restart", "Restart playback"),
    NextEpisode("next_episode", "Next episode", "Available when there is a next episode, outside a Watch Party."),
    ;

    companion object {
        fun fromId(id: String?): TvRemoteShortcutAction = entries.firstOrNull { it.id == id } ?: Default
    }
}

internal enum class LiveTvShortcutAction(val id: String, @StringRes val label: Int) {
    Default("default", R.string.live_tv_shortcut_default),
    None("none", R.string.live_tv_shortcut_none),
    PreviousChannel("previous_channel", R.string.live_tv_shortcut_previous),
    ChannelUp("channel_up", R.string.live_tv_shortcut_channel_up),
    ChannelDown("channel_down", R.string.live_tv_shortcut_channel_down),
    ProgramDetails("program_details", R.string.live_tv_program_details),
    RecentChannels("recent_channels", R.string.live_tv_recent),
    PlayerTools("player_tools", R.string.live_tv_tools),
    NerdStatistics("nerd_statistics", R.string.live_tv_shortcut_nerd_statistics),
    PlayPause("play_pause", R.string.live_tv_shortcut_play_pause),
    ;

    fun resolve(button: TvRemoteButton): LiveTvShortcutAction? = when {
        this != Default -> this
        button == TvRemoteButton.Left -> ProgramDetails
        button == TvRemoteButton.Right -> PreviousChannel
        else -> null
    }

    companion object {
        fun fromId(id: String?): LiveTvShortcutAction = entries.firstOrNull { it.id == id } ?: Default
    }
}

/** Remote mappings belong to the active server/account/profile on this TV. */
internal class TvRemoteShortcutsStore(
    private val prefs: SharedPreferences,
    activeServer: StateFlow<ServerEntry?>,
    accounts: StateFlow<List<AccountEntry>>? = null,
) {
    private val preferences = TvProfilePreferences(
        prefs, activeServer, legacyKeys = TvRemoteButton.entries.map { it.id }.toSet(), accounts = accounts,
    )
    private val defaults = TvRemoteButton.entries.associateWith { TvRemoteShortcutAction.Default }
    private val readMappings: (SharedPreferences, String) -> Map<TvRemoteButton, TvRemoteShortcutAction> = { stored, prefix ->
        TvRemoteButton.entries.associateWith { button ->
            TvRemoteShortcutAction.fromId(stored.getString(prefix + button.id, null))
        }
    }
    val currentMappings get() = preferences.read(defaults, readMappings)
    val mappings = preferences.observe(defaults, readMappings)
    private val liveDefaults = TvRemoteButton.entries.associateWith { LiveTvShortcutAction.Default }
    private val readLiveMappings: (SharedPreferences, String) -> Map<TvRemoteButton, LiveTvShortcutAction> = { stored, prefix ->
        TvRemoteButton.entries.associateWith { button ->
            LiveTvShortcutAction.fromId(stored.getString(prefix + liveKey(button), null))
        }
    }
    val currentLiveMappings get() = preferences.read(liveDefaults, readLiveMappings)
    val liveMappings = preferences.observe(liveDefaults, readLiveMappings)

    fun actionFor(button: TvRemoteButton): TvRemoteShortcutAction = currentMappings.getValue(button)

    fun setAction(button: TvRemoteButton, action: TvRemoteShortcutAction) {
        preferences.edit { prefix -> putString(prefix + button.id, action.id) }
    }

    fun reset() {
        preferences.edit { prefix -> TvRemoteButton.entries.forEach { remove(prefix + it.id) } }
    }

    fun liveActionFor(button: TvRemoteButton): LiveTvShortcutAction = preferences.read(LiveTvShortcutAction.Default) { stored, prefix ->
        LiveTvShortcutAction.fromId(stored.getString(prefix + liveKey(button), null))
    }

    fun setLiveAction(button: TvRemoteButton, action: LiveTvShortcutAction) {
        preferences.edit { prefix -> putString(prefix + liveKey(button), action.id) }
    }

    internal fun backupMappings(account: AccountEntry): Map<String, String> = synchronized(prefs) {
        val prefix = preferences.backupPrefix(account)
        readLiveMappings(prefs, prefix).entries.associate { (button, action) -> button.id to action.id }
    }

    internal fun restoreChange(account: AccountEntry, mappings: Map<String, String>) = synchronized(prefs) {
        val prefix = preferences.backupPrefix(account)
        // Never use keys supplied by the file, or reset an unsupported action to Default.
        val values = buildMap {
            for (button in TvRemoteButton.entries) {
                val id = mappings[button.id] ?: continue
                val action = LiveTvShortcutAction.entries.firstOrNull { it.id == id } ?: continue
                put(prefix + liveKey(button), action.id)
            }
        }
        LiveTvPreferenceChange(prefs, values)
    }

    fun resetLive() {
        preferences.edit { prefix -> TvRemoteButton.entries.forEach { remove(prefix + liveKey(it)) } }
    }

    companion object {
        const val PREFS_NAME = "silo_tv_remote_shortcuts"
        private fun liveKey(button: TvRemoteButton) = "live.${button.id}"
    }
}
