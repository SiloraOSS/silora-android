package org.siloserver.silo.updates

import android.content.Context
import androidx.core.content.edit
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class InstallMethod { STANDARD, SHIZUKU }

enum class UpdateCheckInterval(val hours: Int) {
    OFF(0), ON_LAUNCH(0), EVERY_3_HOURS(3), EVERY_6_HOURS(6), EVERY_12_HOURS(12), EVERY_24_HOURS(24), CUSTOM(24);

    val enabled: Boolean get() = hours > 0

    internal fun shouldCheckOnLaunch(lastCheck: Long, lastAttempt: Long, now: Long): Boolean = when (this) {
        OFF -> false
        ON_LAUNCH -> lastAttempt <= 0L || now - lastAttempt !in 0L until LAUNCH_CHECK_COOLDOWN_MILLIS
        else -> now - lastCheck >= TimeUnit.HOURS.toMillis(hours.toLong())
    }

    companion object {
        internal val DEFAULT = EVERY_12_HOURS
        private val LAUNCH_CHECK_COOLDOWN_MILLIS = TimeUnit.HOURS.toMillis(1)

        internal fun fromSavedHours(hours: Int, checkOnLaunch: Boolean = false): UpdateCheckInterval =
            if (hours == 0) {
                if (checkOnLaunch) ON_LAUNCH else OFF
            } else {
                entries.firstOrNull { it != CUSTOM && it.hours == hours } ?: DEFAULT
            }
    }
}

private const val DEFAULT_CHECK_HOUR = 3
private const val DEFAULT_WAIT_UNTIL_PLAYBACK_STOPS = true
private const val DEFAULT_PLAYBACK_HOURS = 6
private const val DEFAULT_MAX_DEFERRALS = 3
private const val PENDING_INSTALL_NOTIFICATION = "pending-install-notification"
private const val SNOOZED_VERSION = "later-version"
private const val SNOOZE_UNTIL = "later-until"

data class UpdateSettings(
    val interval: UpdateCheckInterval = UpdateCheckInterval.DEFAULT,
    val automatic: Boolean = false,
    val method: InstallMethod = InstallMethod.STANDARD,
    val checkHour: Int = DEFAULT_CHECK_HOUR,
    val notifyOnAutomaticInstall: Boolean = false,
    val showWhatChanged: Boolean = true,
    val waitUntilPlaybackStops: Boolean = DEFAULT_WAIT_UNTIL_PLAYBACK_STOPS,
    val playbackLimitHours: Int = DEFAULT_PLAYBACK_HOURS,
    val maxPlaybackDeferrals: Int = DEFAULT_MAX_DEFERRALS,
) {
    internal val dailyCheckHour: Int? get() = checkHour.takeIf { interval == UpdateCheckInterval.CUSTOM }

    internal fun normalized(): UpdateSettings = copy(
        automatic = interval.enabled && automatic,
        playbackLimitHours = playbackLimitHours.takeIf { it in PLAYBACK_HOURS } ?: DEFAULT_PLAYBACK_HOURS,
        maxPlaybackDeferrals = maxPlaybackDeferrals.takeIf { it in DEFERRAL_LIMITS } ?: DEFAULT_MAX_DEFERRALS,
    )

    companion object {
        val PLAYBACK_HOURS = listOf(0, 2, 4, 6, 8, 12, 24)
        val DEFERRAL_LIMITS = listOf(1, 2, 3, 4, 5, 0)
    }
}

enum class UpdateStatus {
    IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, INSTALLING,
    WAITING_FOR_PLAYBACK, NEEDS_CONFIRMATION, NEEDS_INSTALL_PERMISSION, NEEDS_STORAGE, INSTALLED, ERROR,
}

enum class UpdatePrompt { UPDATE_AVAILABLE, STANDALONE_UPDATER, WHAT_CHANGED }

data class UpdateState(
    val settings: UpdateSettings,
    val currentVersion: String,
    val release: SiloraRelease? = null,
    val checkedAt: Long = 0,
    val status: UpdateStatus = UpdateStatus.IDLE,
    val detail: String? = null,
    val standaloneUpdaterNoticePending: Boolean = false,
    val whatChanged: String? = null,
    val playbackWarning: PlaybackWarning? = null,
    val playbackDeferrals: Int = 0,
) {
    val busy: Boolean
        get() = status in listOf(UpdateStatus.CHECKING, UpdateStatus.DOWNLOADING, UpdateStatus.INSTALLING)

    val canShowForegroundPrompt: Boolean
        get() = !busy || whatChanged != null && status == UpdateStatus.CHECKING

    /** Settings can still show and install [release] when automatic offers are suppressed. */
    val releaseForPrompt: SiloraRelease?
        get() = release?.takeUnless {
            settings.interval == UpdateCheckInterval.OFF || status == UpdateStatus.NEEDS_STORAGE
        }
}

internal enum class InstallPhase { INSTALLING, AWAITING_CONFIRMATION, CONFIRMATION_OPENED }

internal data class InstallAttempt(
    val id: String,
    val version: Long,
    val background: Boolean,
    val startedAt: Long,
    val sessionId: Int? = null,
    val phase: InstallPhase = InstallPhase.INSTALLING,
) {
    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("code", version)
        put("background", background)
        put("time", startedAt)
        put("session", sessionId)
        put("phase", phase.name)
    }.toString()

    companion object {
        fun fromJson(text: String): InstallAttempt = JSONObject(text).let {
            InstallAttempt(
                it.getString("id"), it.getLong("code"), it.getBoolean("background"), it.getLong("time"),
                sessionId = it.optInt("session", -1).takeIf { id -> id >= 0 },
                phase = InstallPhase.entries.firstOrNull { phase -> phase.name == it.optString("phase") }
                    ?: InstallPhase.INSTALLING,
            )
        }
    }
}

internal class UpdateStore(context: Context) {
    private val prefs = context.getSharedPreferences("silora-updates", Context.MODE_PRIVATE)

    fun settings() = UpdateSettings(
        interval = if (prefs.getBoolean("custom-interval", false)) UpdateCheckInterval.CUSTOM
            else UpdateCheckInterval.fromSavedHours(
                prefs.getInt("interval", UpdateCheckInterval.DEFAULT.hours),
                prefs.getBoolean("check-on-launch", false),
            ),
        automatic = prefs.getBoolean("automatic", false),
        method = if (prefs.getBoolean("shizuku", false)) InstallMethod.SHIZUKU else InstallMethod.STANDARD,
        checkHour = prefs.getInt("check-hour", DEFAULT_CHECK_HOUR).coerceIn(0, 23),
        notifyOnAutomaticInstall = prefs.getBoolean("notify-on-automatic-install", false),
        showWhatChanged = prefs.getBoolean("show-what-changed", true),
        waitUntilPlaybackStops = prefs.getBoolean("wait-until-playback-stops", DEFAULT_WAIT_UNTIL_PLAYBACK_STOPS),
        playbackLimitHours = prefs.getInt("playback-limit-hours", DEFAULT_PLAYBACK_HOURS),
        maxPlaybackDeferrals = prefs.getInt("max-playback-deferrals", DEFAULT_MAX_DEFERRALS),
    ).normalized()

    fun save(settings: UpdateSettings) {
        prefs.edit()
            .putInt("interval", settings.interval.hours)
            .putBoolean("custom-interval", settings.interval == UpdateCheckInterval.CUSTOM)
            .putBoolean("check-on-launch", settings.interval == UpdateCheckInterval.ON_LAUNCH)
            .putInt("check-hour", settings.checkHour)
            .putBoolean("automatic", settings.automatic)
            .putBoolean("shizuku", settings.method == InstallMethod.SHIZUKU)
            .putBoolean("notify-on-automatic-install", settings.notifyOnAutomaticInstall)
            .putBoolean("show-what-changed", settings.showWhatChanged)
            .putBoolean("wait-until-playback-stops", settings.waitUntilPlaybackStops)
            .putInt("playback-limit-hours", settings.playbackLimitHours)
            .putInt("max-playback-deferrals", settings.maxPlaybackDeferrals)
            .also { if (!settings.notifyOnAutomaticInstall) it.remove(PENDING_INSTALL_NOTIFICATION) }
            .apply()
    }

    fun release(): SiloraRelease? = prefs.getString("release", null)?.let {
        runCatching { SiloraRelease.fromJson(it) }.getOrNull()
    }

    fun checkedAt(): Long = prefs.getLong("checked", 0)

    // Tie the budget to the installed build. A newer available release must not
    // give an always-on TV a fresh budget before it has installed anything.
    fun playbackDeferrals(installedCode: Long): PlaybackDeferrals {
        if (prefs.getLong("deferred-from-build", 0) != installedCode) return PlaybackDeferrals()
        return PlaybackDeferrals(
            count = prefs.getInt("playback-deferrals", 0),
            deferredThisCheck = prefs.getBoolean("deferred-this-check", false),
            keepWatching = prefs.getBoolean("keep-watching", false),
        )
    }

    fun startPlaybackCheck(installedCode: Long, retry: Boolean): PlaybackDeferrals {
        val saved = playbackDeferrals(installedCode)
        if (retry || !saved.deferredThisCheck) return saved
        prefs.edit {
            remove("deferred-this-check")
            remove("keep-watching")
        }
        return PlaybackDeferrals(saved.count)
    }

    fun recordPlaybackDeferral(installedCode: Long, deferrals: PlaybackDeferrals) {
        prefs.edit {
            putLong("deferred-from-build", installedCode)
            putInt("playback-deferrals", deferrals.count)
            putBoolean("deferred-this-check", deferrals.deferredThisCheck)
            putBoolean("keep-watching", deferrals.keepWatching)
        }
    }

    fun checkAttemptedAt(): Long = prefs.getLong("check-attempted", checkedAt())

    fun recordCheckAttempt(time: Long) {
        prefs.edit().putLong("check-attempted", time).apply()
    }

    fun githubRetryAt(host: String): Long = prefs.getLong("github-retry-at-$host", 0)

    fun deferGithubRequests(host: String, until: Long) {
        if (until > githubRetryAt(host)) prefs.edit().putLong("github-retry-at-$host", until).apply()
    }

    fun storageBlocked(version: Long, usableBytes: Long): Boolean =
        prefs.getLong("storage-block-version", 0) == version &&
            usableBytes <= prefs.getLong("storage-block-usable-bytes", -1)

    fun blockForStorage(version: Long, usableBytes: Long) {
        prefs.edit().putLong("storage-block-version", version)
            .putLong("storage-block-usable-bytes", usableBytes).apply()
    }

    fun standaloneUpdaterNoticeDismissed(): Boolean = prefs.getBoolean("standalone-updater-notice-dismissed", false)

    fun dismissStandaloneUpdaterNotice() {
        prefs.edit().putBoolean("standalone-updater-notice-dismissed", true).apply()
    }

    fun whatChangedHandledThrough(): Long = prefs.getLong("what-changed-handled-through", 0)

    fun markWhatChangedHandled(version: Long) {
        if (version > whatChangedHandledThrough()) {
            prefs.edit().putLong("what-changed-handled-through", version).apply()
        }
    }

    fun recordCheck(release: SiloraRelease?, time: Long) {
        prefs.edit().putString("release", release?.toJson()).putLong("checked", time).apply()
    }

    fun attempt(): InstallAttempt? = prefs.getString("attempt", null)?.let {
        runCatching { InstallAttempt.fromJson(it) }.getOrNull()
    }

    fun begin(attempt: InstallAttempt) {
        check(saveAttempt(attempt)) { "Could not save the installation attempt." }
    }

    fun saveAttempt(attempt: InstallAttempt): Boolean =
        prefs.edit().putString("attempt", attempt.toJson()).commit()

    fun finish(confirmationVersion: Long = 0, installedVersion: Long = 0, notify: Boolean = false): Boolean =
        prefs.edit().remove("attempt").putLong("confirmation", confirmationVersion)
            .putLong("installed", installedVersion)
            .also {
                if (installedVersion > 0) it.remove("deferred-from-build").remove("playback-deferrals")
                    .remove("deferred-this-check").remove("keep-watching")
            }
            .also { if (notify) it.putLong(PENDING_INSTALL_NOTIFICATION, installedVersion) }
            .commit()

    fun flush(): Boolean = prefs.edit().commit()

    fun pendingInstallNotification(): Long? =
        prefs.getLong(PENDING_INSTALL_NOTIFICATION, 0).takeIf { it > 0 }

    fun clearPendingInstallNotification() {
        prefs.edit().remove(PENDING_INSTALL_NOTIFICATION).commit()
    }

    fun confirmationVersion(): Long = prefs.getLong("confirmation", 0)
    fun recordedInstall(): Long = prefs.getLong("installed", 0)

    @Synchronized
    fun isSnoozed(version: Long, now: Long): Boolean =
        prefs.getLong(SNOOZED_VERSION, 0) == version && now < prefs.getLong(SNOOZE_UNTIL, 0)

    @Synchronized
    fun snooze(version: Long, until: Long) {
        prefs.edit().putLong(SNOOZED_VERSION, version).putLong(SNOOZE_UNTIL, until).apply()
    }

    @Synchronized
    fun clearSnooze(version: Long) {
        if (prefs.getLong(SNOOZED_VERSION, 0) == version) {
            prefs.edit().remove(SNOOZED_VERSION).remove(SNOOZE_UNTIL).apply()
        }
    }
}

/** A launcher return clears launch suppression; a refresh interval can clear it in place. */
internal class UpdateOfferPolicy {
    private var dismissedVersion: Long? = null
    private var dismissedAt = 0L

    fun launch() {
        dismissedVersion = null
    }

    fun dismiss(version: Long, now: Long) {
        dismissedVersion = version
        dismissedAt = now
    }

    fun visible(version: Long, interval: Int, now: Long): Boolean =
        version != dismissedVersion || interval > 0 && now - dismissedAt >= TimeUnit.HOURS.toMillis(interval.toLong())
}
