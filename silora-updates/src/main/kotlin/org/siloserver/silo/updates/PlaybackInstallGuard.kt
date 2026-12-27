package org.siloserver.silo.updates

import java.util.concurrent.TimeUnit

internal data class PlaybackDeferrals(
    val count: Int = 0,
    val deferredThisCheck: Boolean = false,
    val keepWatching: Boolean = false,
)

internal enum class InstallStage { BEFORE_DOWNLOAD, VERIFIED, COMMIT }

/** One automatic install attempt, including all three eligibility checks and both installer paths. */
internal class PlaybackInstallGuard(
    private val reader: SiloraPlaybackReader,
    private val method: InstallMethod,
    private val readSettings: () -> UpdateSettings,
    private val canUseStandard: () -> Boolean,
    private val isSnoozed: () -> Boolean,
    private val deferrals: PlaybackDeferrals,
    private val recordDeferral: (PlaybackDeferrals) -> Unit,
    private val warnings: PlaybackWarningController,
) {
    private var approvedSession: Long? = null
    private var keepWatching = deferrals.keepWatching

    fun shouldRetry(block: UpdateStatus): Boolean =
        block == UpdateStatus.WAITING_FOR_PLAYBACK && !keepWatching

    suspend fun block(stage: InstallStage): UpdateStatus? {
        if (keepWatching) return UpdateStatus.WAITING_FOR_PLAYBACK
        return reader.automaticInstallBlock(method, readSettings, canUseStandard, isSnoozed) { playback, settings ->
            duringPlayback(stage, playback, settings)
        }
    }

    private suspend fun duringPlayback(
        stage: InstallStage,
        playback: PlaybackSnapshot,
        settings: UpdateSettings,
    ): UpdateStatus? {
        // Early retries can still install when idle, including after the last silent deferral.
        if (deferrals.deferredThisCheck) return UpdateStatus.WAITING_FOR_PLAYBACK
        val remaining = settings.maxPlaybackDeferrals.takeIf { it > 0 }?.let { (it - deferrals.count).coerceAtLeast(0) }
        val hours = settings.playbackLimitHours
        val longSession = hours > 0 && playback.durationMillis >= TimeUnit.HOURS.toMillis(hours.toLong())
        val updatedCount = if (remaining == null) deferrals.count else deferrals.count + 1
        if (!longSession && remaining != 0) {
            recordDeferral(PlaybackDeferrals(updatedCount, deferredThisCheck = true))
            return UpdateStatus.WAITING_FOR_PLAYBACK
        }
        // Never wait for a dialog inside a PackageInstaller session or a Shizuku Binder callback.
        // A new viewer appearing during the write gets a fresh warning on a subsequent retry.
        when (stage) {
            InstallStage.BEFORE_DOWNLOAD -> return null
            InstallStage.COMMIT -> return if (approvedSession == playback.sessionId) null else UpdateStatus.WAITING_FOR_PLAYBACK
            InstallStage.VERIFIED -> Unit
        }
        val choice = warnings.await(remaining) {
            val current = readSettings()
            current.automatic && current.waitUntilPlaybackStops && current.method == method &&
                current.playbackLimitHours == hours && current.maxPlaybackDeferrals == settings.maxPlaybackDeferrals &&
                !isSnoozed() && !reader.isRecording()
        }
        when (choice) {
            WarningChoice.INSTALL -> {
                approvedSession = playback.sessionId
                return null
            }
            WarningChoice.DEFER -> {
                keepWatching = true
                recordDeferral(PlaybackDeferrals(updatedCount, deferredThisCheck = true, keepWatching = true))
            }
            WarningChoice.INTERRUPTED -> Unit
        }
        return UpdateStatus.WAITING_FOR_PLAYBACK
    }
}
