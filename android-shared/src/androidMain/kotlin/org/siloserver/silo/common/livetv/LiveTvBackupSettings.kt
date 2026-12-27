package org.siloserver.silo.common.livetv

import kotlinx.serialization.Serializable

/** Portable settings only. The account, profile, storage path and grants always come from the destination. */
@Serializable
data class LiveTvBackupSettings(
    val guide: Guide,
    val playback: Playback,
    val shortcuts: Map<String, String>,
) {
    @Serializable
    data class Guide(
        val showPreview: Boolean,
        val showCombinedGroups: Boolean,
        val showLogos: Boolean,
        val showChannelNumbers: Boolean,
        val genreColors: Boolean,
        val genreColorStrength: Int,
        val genreColorDarkness: Int,
        val showCatchUp: Boolean,
        val twoLineNames: Boolean,
        val scrollNames: Boolean,
        val loopChannels: Boolean,
        val confirmExit: Boolean,
        val inactivityMinutes: Int,
        val showAudioCodec: Boolean,
        val reverseGuidePaging: Boolean = false,
        val onePlaylistAtATime: Boolean = false,
        val scrollGroupNames: Boolean = false,
        val previewGroupsOnFocus: Boolean = false,
        val solidFocus: Boolean = false,
        val genreMarkers: Boolean = true,
        val genreFills: Boolean = true,
        val plainOutline: Boolean = false,
        val classicPlayerOsd: Boolean = false,
    )

    @Serializable
    data class Playback(
        val bufferSeconds: Int,
        // Smart (-1) and fixed delays must remain distinct.
        val playbackDelay: Int,
        val adaptiveBuffering: Boolean,
        val preloadNextReplay: Boolean,
        val forwardSkipSeconds: Int,
        val preferSurroundSound: Boolean,
        val timeshift: Timeshift,
        val rewindMinutes: Int,
        // BR2 omits fields matching these original values. Keep them stable across app default changes.
        val adaptiveTargetMs: Int = AdaptiveBufferTarget.Standard.milliseconds,
        val adaptiveSlowdownPercent: Int = AdaptiveBufferSpeed.Speed0970.slowdownPercent,
    )

    @Serializable
    enum class Timeshift { Off, Memory, Storage }

    // TV writes every remote button, including unassigned ones. An empty map means only
    // portable controls are present. This keeps the strict v2–5 JSON schema unchanged.
    val includesTvControls get() = shortcuts.isNotEmpty()

    val needsRewindFolder get() = playback.timeshift == Timeshift.Storage

    fun validate() {
        require(!(guide.solidFocus && guide.plainOutline))
        require(guide.genreColorStrength in 0..100 step 5 && guide.genreColorDarkness in 0..50 step 5)
        require(guide.inactivityMinutes == 0 || guide.inactivityMinutes == 10)
        require(LiveBufferSize.entries.any { it.seconds == playback.bufferSeconds })
        require(LivePlaybackBuffer.entries.any { it.savedValue == playback.playbackDelay })
        require(AdaptiveBufferTarget.entries.any { it.milliseconds == playback.adaptiveTargetMs })
        require(AdaptiveBufferSpeed.entries.any { it.slowdownPercent == playback.adaptiveSlowdownPercent })
        require(LiveForwardSkip.entries.any { it.seconds == playback.forwardSkipSeconds })
        require(playback.rewindMinutes in RewindHistoryMinutes)
        // A newer remote may have more buttons or actions. Ignore unsupported IDs at restore.
        val id = Regex("[a-z][a-z0-9_]{0,63}")
        require(shortcuts.size <= 32 && shortcuts.all { (button, action) -> id.matches(button) && id.matches(action) })
    }
}

/** The store calls these on its IO dispatcher while holding the active account's identity barrier. */
interface LiveTvBackupDevice {
    val unsupportedCategories: Set<LiveTvBackupCategory> get() = emptySet()
    fun snapshot(): LiveTvBackupSettings
    fun prepare(settings: LiveTvBackupSettings, categories: Set<LiveTvBackupCategory>): LiveTvSettingsChange
}

/** Rollback includes partial writes, even if apply itself throws. */
interface LiveTvSettingsChange {
    fun apply()
    fun rollback()
}
