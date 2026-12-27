package org.siloserver.silo.updates

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.media3.common.Player
import androidx.work.Operation
import androidx.work.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class InstallConfirmation internal constructor(
    val intent: Intent,
    internal val session: Int,
    internal val attemptId: String,
)

class SiloraUpdates private constructor(private val context: Context) {
    private val store = UpdateStore(context)
    private val initialCode = installedCode(context)
    private val source = SiloraReleaseSource(
        isTv = initialCode % 2 == 1L,
        http = UpdateHttp(store::githubRetryAt, store::deferGithubRequests),
    )
    private val shizuku = ShizukuManager(context)
    private val installer = UpdateInstaller(context, shizuku)
    private val playback = SiloraMediaSession(context)
    private val apk = File(context.cacheDir, "silora-update.apk")
    private val gate = Mutex()
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val offerPolicy = UpdateOfferPolicy()

    private val _state = MutableStateFlow(UpdateState(
        settings = store.settings(),
        currentVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
        release = store.release()?.takeIf { it.versionCode > initialCode },
        checkedAt = store.checkedAt(),
        playbackDeferrals = store.playbackDeferrals(initialCode).count,
        status = when {
            store.recordedInstall() == initialCode -> UpdateStatus.INSTALLED
            store.release()?.takeIf { it.versionCode > initialCode }?.let(::isBlockedForStorage) == true ->
                UpdateStatus.NEEDS_STORAGE
            store.release()?.versionCode == store.confirmationVersion() -> UpdateStatus.NEEDS_CONFIRMATION
            else -> UpdateStatus.IDLE
        },
    ))
    val state = _state.asStateFlow()
    private val warnings = PlaybackWarningController(publish = { warning ->
        _state.update { it.copy(playbackWarning = warning) }
    })
    val shizukuState = shizuku.state
    private val _confirmation = MutableStateFlow<InstallConfirmation?>(null)
    val confirmation = _confirmation.asStateFlow()
    private var recoveryJob: Job? = null
    private val restoredAttemptId = store.attempt()?.id
    private var liveConfirmationId: String? = null
    private var cleanupNeedsFlush = false
    private val _manualActionPending = MutableStateFlow(false)
    val manualActionPending = _manualActionPending.asStateFlow()

    fun launch() {
        offerPolicy.launch()
        shizuku.refresh()
        scope.launch {
            refreshWhatChanged()
            gate.withLock {
                reconcile()
                try {
                    restoreSchedule()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w("SiloraUpdates", "Could not restore update scheduling.", error)
                }
                val current = state.value
                val now = System.currentTimeMillis()
                if (current.settings.interval.shouldCheckOnLaunch(current.checkedAt, store.checkAttemptedAt(), now)) {
                    checkRelease(reportError = false)
                }
            }
            refreshStandaloneUpdaterNotice()
        }
    }

    fun checkNow(): Boolean = enqueueManualAction { checkRelease(reportError = true) }

    fun attachPlaybackWarningHost(): Closeable = warnings.attach()

    fun respondToPlaybackWarning(id: Long, defer: Boolean) = warnings.respond(id, defer)

    @Synchronized
    fun setSettings(settings: UpdateSettings) {
        require(settings.checkHour in 0..23)
        val old = state.value.settings
        val next = settings.normalized()
        if (old == next) return
        store.save(next)
        if (!next.showWhatChanged) store.markWhatChangedHandled(initialCode)
        _state.update {
            it.copy(
                settings = next,
                whatChanged = it.whatChanged.takeIf { next.showWhatChanged },
                status = it.status.withPlaybackPreference(next),
            )
        }
        if (old.interval != next.interval || old.dailyCheckHour != next.dailyCheckHour) {
            UpdateSchedule.configure(context, next, restart = true)
        }
        if (old.method != next.method) shizuku.refresh()
    }

    @Synchronized
    fun setWaitUntilPlaybackStops(enabled: Boolean) {
        setSettings(state.value.settings.copy(waitUntilPlaybackStops = enabled))
    }

    @Synchronized
    fun setNotifyOnAutomaticInstall(enabled: Boolean) {
        setSettings(state.value.settings.copy(notifyOnAutomaticInstall = enabled))
    }

    @Synchronized
    fun setShowWhatChanged(enabled: Boolean) {
        setSettings(state.value.settings.copy(showWhatChanged = enabled))
    }

    fun canUseStandard(): Boolean =
        Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    fun requestShizukuPermission(): String? = shizuku.requestPermission()

    fun later(version: Long) {
        val now = System.currentTimeMillis()
        offerPolicy.dismiss(version, now)
        store.snooze(version, now + TimeUnit.HOURS.toMillis(state.value.settings.interval.hours.toLong()))
    }

    fun dismissUpdateOffer(version: Long) {
        offerPolicy.dismiss(version, System.currentTimeMillis())
    }

    @androidx.annotation.MainThread
    fun foregroundPrompt(showing: UpdatePrompt?, player: Player?): UpdatePrompt? {
        val current = state.value
        if (!current.canShowForegroundPrompt) return null

        val release = current.releaseForPrompt?.takeUnless {
            current.settings.automatic && store.playbackDeferrals(initialCode).keepWatching
        }
        val prompt = when {
            current.whatChanged != null -> UpdatePrompt.WHAT_CHANGED
            release != null && offerPolicy.visible(
                release.versionCode, current.settings.interval.hours, System.currentTimeMillis(),
            ) -> UpdatePrompt.UPDATE_AVAILABLE
            current.standaloneUpdaterNoticePending -> UpdatePrompt.STANDALONE_UPDATER
            else -> return null
        }
        // Both clients hold the service's actual player in this process. Sampling it
        // here avoids binding a new MediaController every second while an offer is open.
        val playbackStatus = SiloraMediaSession.status(player?.playbackState ?: Player.STATE_IDLE, player?.playWhenReady == true)
        return prompt.forPlayback(showing, playbackStatus)
    }

    @Synchronized
    fun dismissStandaloneUpdaterNotice() {
        store.dismissStandaloneUpdaterNotice()
        _state.update { it.copy(standaloneUpdaterNoticePending = false) }
    }

    @Synchronized
    fun dismissWhatChanged() {
        store.markWhatChangedHandled(initialCode)
        _state.update { it.copy(whatChanged = null) }
    }

    @Synchronized
    private fun refreshWhatChanged() {
        if (initialCode <= store.whatChangedHandledThrough() || state.value.whatChanged != null) return
        val installed = context.packageManager.getPackageInfo(context.packageName, 0)
        if (!state.value.settings.showWhatChanged || installed.firstInstallTime == installed.lastUpdateTime) {
            store.markWhatChangedHandled(initialCode)
            return
        }
        val highlights = try {
            context.assets.open("silora-release-highlights.md").bufferedReader().use { it.readText() }
        } catch (_: FileNotFoundException) {
            ""
        } catch (error: IOException) {
            Log.w("SiloraUpdates", "Could not read the bundled release highlights.", error)
            return
        }
        if (highlights.lineSequence().none { it.startsWith("- ") }) store.markWhatChangedHandled(initialCode)
        else _state.update { it.copy(whatChanged = highlights) }
    }

    private fun refreshStandaloneUpdaterNotice() {
        if (store.standaloneUpdaterNoticeDismissed()) return
        val installed = try {
            context.packageManager.getPackageInfo(STANDALONE_UPDATER_PACKAGE, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        synchronized(this) {
            if (!store.standaloneUpdaterNoticeDismissed()) {
                _state.update { it.copy(standaloneUpdaterNoticePending = installed) }
            }
        }
    }

    fun installNow(activityContext: Context, @StringRes permissionHelp: Int): Boolean {
        when (state.value.settings.method) {
            InstallMethod.STANDARD -> if (!canUseStandard()) {
                return openInstallPermissionSettings(activityContext).also { opened ->
                    if (!opened) Toast.makeText(activityContext, permissionHelp, Toast.LENGTH_LONG).show()
                }
            }
            InstallMethod.SHIZUKU -> if (!shizukuState.value.ready) {
                val error = requestShizukuPermission()
                if (error != null) {
                    Toast.makeText(activityContext, error, Toast.LENGTH_LONG).show()
                    return false
                }
                if (!shizukuState.value.ready) return true
            }
        }
        return enqueueManualAction { install() }
    }

    private fun enqueueManualAction(action: suspend () -> Unit): Boolean {
        if (!_manualActionPending.compareAndSet(false, true)) return false
        scope.launch {
            try {
                gate.withLock {
                    reconcile()
                    action()
                }
            } finally {
                _manualActionPending.value = false
            }
        }
        return true
    }

    fun takeConfirmation(): InstallConfirmation? = _confirmation.getAndUpdate { null }

    fun confirmationOpened(confirmation: InstallConfirmation) {
        scope.launch {
            gate.withLock {
                val attempt = store.attempt()?.takeIf {
                    it.id == confirmation.attemptId && it.phase == InstallPhase.AWAITING_CONFIRMATION
                } ?: return@withLock
                if (!store.saveAttempt(attempt.copy(phase = InstallPhase.CONFIRMATION_OPENED))) {
                    Log.w("SiloraUpdates", "Could not save that Android opened install confirmation.")
                }
            }
        }
    }

    fun unavailableConfirmation(confirmation: InstallConfirmation) {
        scope.launch {
            gate.withLock {
                val attempt = store.attempt()?.takeIf { it.id == confirmation.attemptId } ?: return@withLock
                installer.abandon(confirmation.session)
                finishAttempt(confirmationVersion = attempt.version)
                status(UpdateStatus.NEEDS_CONFIRMATION)
            }
        }
    }

    internal suspend fun scheduledCheck(runAttemptCount: Int): Boolean = gate.withLock {
        reconcile()
        if (!state.value.settings.interval.enabled) return@withLock true
        val deferrals = store.startPlaybackCheck(initialCode, retry = runAttemptCount > 0)
        val checked = checkRelease(reportError = true)
        // Persist the next daily run before a self-update can stop this process.
        refreshDailySchedule()?.await()
        val settings = state.value.settings
        val retryable = !checked || settings.automatic && settings.interval.enabled && install(deferrals)
        val latestSettings = state.value.settings
        val retry = runAttemptCount < MAX_UPDATE_RETRIES && retryable &&
            latestSettings.interval.enabled && (!checked || latestSettings.automatic)
        if (retry) scheduleRetry(source.earliestCheckAt(), runAttemptCount)?.await()
        !retry
    }

    internal suspend fun afterReplacement() = gate.withLock {
        reconcile()
        restoreSchedule()
    }

    internal suspend fun afterClockChange() {
        refreshDailySchedule()?.await()
    }

    private suspend fun restoreSchedule() {
        val hour = state.value.settings.dailyCheckHour
        val outdated = hour != null && UpdateSchedule.hasOutdatedDailyWork(context, hour)
        synchronized(this) {
            val settings = state.value.settings
            // Recover if the process stopped after saving the hour and before enqueuing it.
            UpdateSchedule.configure(context, settings, restart = outdated && hour == settings.dailyCheckHour)
        }.await()
    }

    @Synchronized
    private fun refreshDailySchedule(): Operation? {
        val settings = state.value.settings
        val hour = settings.dailyCheckHour ?: return null
        return UpdateSchedule.configure(context, settings, nextRunAt = nextDailyCheck(hour, System.currentTimeMillis()))
    }

    @Synchronized
    private fun scheduleRetry(notBefore: Long, runAttemptCount: Int): Operation? {
        val settings = state.value.settings
        if (!settings.interval.enabled) return null
        val now = System.currentTimeMillis()
        val retryDelay = TimeUnit.MINUTES.toMillis(UPDATE_RETRY_MINUTES)
        val retryAt = settings.dailyCheckHour?.let { minOf(nextDailyCheck(it, now), now + retryDelay) }
        val fixedBackoffEnds = now + retryDelay * (runAttemptCount + 1)
        // Leave fixed intervals on WorkManager's linear backoff unless GitHub requires a longer wait.
        if (retryAt == null && notBefore <= fixedBackoffEnds) return null
        return UpdateSchedule.configure(context, settings, nextRunAt = maxOf(retryAt ?: fixedBackoffEnds, notBefore))
    }

    private suspend fun checkRelease(reportError: Boolean): Boolean {
        if (store.attempt() != null) return true
        val previous = state.value
        status(UpdateStatus.CHECKING)
        return try {
            val startedAt = System.currentTimeMillis()
            // GitHub's saved backoff can defer a check before it makes a request.
            if (startedAt >= source.earliestCheckAt()) store.recordCheckAttempt(startedAt)
            val latest = source.latest().takeIf { it.versionCode > installedCode(context) }
            val now = System.currentTimeMillis()
            store.recordCheck(latest, now)
            val result = when {
                latest == null -> UpdateStatus.UP_TO_DATE
                isBlockedForStorage(latest) -> UpdateStatus.NEEDS_STORAGE
                store.confirmationVersion() == latest.versionCode && state.value.settings.method == InstallMethod.STANDARD ->
                    UpdateStatus.NEEDS_CONFIRMATION
                else -> UpdateStatus.AVAILABLE
            }
            _state.update { current ->
                // A metadata refresh for the same build does not clear its playback deferral.
                val keepPlaybackWait = result == UpdateStatus.AVAILABLE && latest != null &&
                    previous.status == UpdateStatus.WAITING_FOR_PLAYBACK &&
                    previous.release?.versionCode == latest.versionCode &&
                    previous.settings.automatic && current.settings.automatic &&
                    current.settings.waitUntilPlaybackStops && !store.isSnoozed(latest.versionCode, now)
                current.copy(
                    release = latest,
                    checkedAt = now,
                    status = if (keepPlaybackWait) UpdateStatus.WAITING_FOR_PLAYBACK else result,
                    detail = null,
                )
            }
            true
        } catch (error: CancellationException) {
            status(previous.status, previous.detail)
            throw error
        } catch (error: Exception) {
            if (reportError) status(UpdateStatus.ERROR, error.message)
            else status(if (state.value.release == null) UpdateStatus.IDLE else UpdateStatus.AVAILABLE)
            false
        }
    }

    private fun isBlockedForStorage(release: SiloraRelease): Boolean =
        store.storageBlocked(release.versionCode, updateRetryFreeBytes(context.cacheDir))

    private fun storageFailure(version: Long) {
        apk.delete()
        store.blockForStorage(version, updateRetryFreeBytes(context.cacheDir))
        status(UpdateStatus.NEEDS_STORAGE)
    }

    /** Returns true if a scheduled worker should retry before its next regular run. */
    private suspend fun install(deferrals: PlaybackDeferrals? = null): Boolean {
        val current = state.value
        val release = current.release ?: return false
        if (store.attempt() != null || release.versionCode <= installedCode(context)) return false
        val background = deferrals != null
        val guard = deferrals?.let {
            PlaybackInstallGuard(
                reader = playback,
                method = current.settings.method,
                readSettings = { state.value.settings },
                canUseStandard = ::canUseStandard,
                isSnoozed = { store.isSnoozed(release.versionCode, System.currentTimeMillis()) },
                deferrals = it,
                recordDeferral = { updated ->
                    store.recordPlaybackDeferral(initialCode, updated)
                    _state.update { it.copy(playbackDeferrals = updated.count) }
                },
                warnings = warnings,
            )
        }
        if (background && isBlockedForStorage(release)) {
            status(UpdateStatus.NEEDS_STORAGE)
            return false
        }
        if (background && (
                store.isSnoozed(release.versionCode, System.currentTimeMillis()) ||
                    current.settings.method == InstallMethod.STANDARD && store.confirmationVersion() == release.versionCode
            )
        ) return false
        val allowedToCommit = AtomicBoolean(false)
        try {
            if (!background && current.settings.method == InstallMethod.STANDARD && !canUseStandard()) {
                status(UpdateStatus.NEEDS_INSTALL_PERMISSION)
                return false
            }
            if (current.settings.method == InstallMethod.SHIZUKU) {
                val state = shizuku.awaitReady()
                if (!state.ready) {
                    status(UpdateStatus.ERROR, state.help)
                    return background && state == ShizukuState.NOT_RUNNING
                }
            }
            guard?.block(InstallStage.BEFORE_DOWNLOAD)?.let { blocked ->
                status(blocked)
                return guard.shouldRetry(blocked)
            }
            status(UpdateStatus.DOWNLOADING)
            source.download(release, apk) { directory, bytes -> requireUpdateDownloadSpace(context, directory, bytes) }
            installer.verify(apk, release)
            guard?.block(InstallStage.VERIFIED)?.let { blocked ->
                status(blocked)
                return guard.shouldRetry(blocked)
            }

            val attempt = InstallAttempt(UUID.randomUUID().toString(), release.versionCode, background, System.currentTimeMillis())
            store.begin(attempt)
            watchAttempt(attempt)
            status(UpdateStatus.INSTALLING)
            val blockedAtCommit = AtomicReference<UpdateStatus?>()
            val canCommit: suspend () -> Boolean = {
                val blocked = guard?.block(InstallStage.COMMIT)
                blockedAtCommit.set(blocked)
                allowedToCommit.set(blocked == null)
                blocked == null
            }
            val submitted = when (current.settings.method) {
                InstallMethod.SHIZUKU -> installer.shizuku(apk, attempt.id, canCommit)
                InstallMethod.STANDARD -> installer.standard(
                    apk, attempt.id, background,
                    sessionCreated = { store.begin(attempt.copy(sessionId = it)) },
                    canCommit = canCommit,
                )
            }
            if (submitted) {
                // Standard returns after committing the session. Shizuku reports the outcome separately.
                if (!background && current.settings.method == InstallMethod.STANDARD) store.clearSnooze(attempt.version)
                return false
            }

            finishAttempt()
            val blocked = blockedAtCommit.get() ?: UpdateStatus.AVAILABLE
            status(blocked)
            return guard?.shouldRetry(blocked) == true
        } catch (error: CancellationException) {
            if (!allowedToCommit.get()) {
                if (store.attempt() != null) finishAttempt()
                status(UpdateStatus.AVAILABLE)
            }
            throw error
        } catch (error: Exception) {
            if (reconcile()) return false
            finishAttempt()
            if (error is IOException && error.isInsufficientUpdateStorage()) {
                storageFailure(release.versionCode)
                return false
            }
            status(UpdateStatus.ERROR, error.message)
            return background && error is IOException
        }
    }

    /** Recovers an interrupted self-update or reconciles its result after process replacement. */
    private fun reconcile(expiredAttemptId: String? = null): Boolean {
        val attempt = store.attempt()
        if (attempt == null) {
            if (cleanupNeedsFlush && store.flush()) cleanupNeedsFlush = false
            postPendingInstallNotification()
            return false
        }
        if (reconcileInstalled(attempt)) return true

        val restored = attempt.id == restoredAttemptId && liveConfirmationId != attempt.id
        val sessionId = attempt.sessionId
        if (restored && attempt.phase == InstallPhase.INSTALLING && sessionId != null &&
            installer.abandonUnsubmittedSession(sessionId)
        ) {
            finishAttempt()
            status(UpdateStatus.AVAILABLE)
            return false
        }
        val lostConfirmation = restored && attempt.phase == InstallPhase.AWAITING_CONFIRMATION
        val missingSession = restored && sessionId != null && !installer.hasSession(sessionId)
        val expired = attempt.id == expiredAttemptId || System.currentTimeMillis() - attempt.startedAt >= INSTALL_TIMEOUT_MS
        if (!missingSession && (lostConfirmation || expired) && !installer.abandonInactiveSessions(sessionId)) {
            watchAttempt(attempt, delayMs = ACTIVE_INSTALL_RECHECK_MS, expireOnWake = expired)
            status(UpdateStatus.INSTALLING)
            return false
        }
        if (lostConfirmation || missingSession) {
            finishAttempt(confirmationVersion = if (attempt.background) 0 else attempt.version)
            status(if (attempt.background) UpdateStatus.AVAILABLE else UpdateStatus.NEEDS_CONFIRMATION)
        } else if (expired) {
            finishAttempt()
            status(UpdateStatus.ERROR, "The installation did not finish. Choose Install update to try again.")
        } else {
            watchAttempt(attempt)
            status(UpdateStatus.INSTALLING)
        }
        return false
    }

    private fun reconcileInstalled(attempt: InstallAttempt): Boolean {
        val installedVersion = installedCode(context)
        if (installedVersion < attempt.version) return false
        completeInstall(attempt, installedVersion)
        Log.i("SiloraUpdates", "Recovered installed version ${attempt.version}")
        return true
    }

    private fun watchAttempt(
        attempt: InstallAttempt,
        delayMs: Long = (INSTALL_TIMEOUT_MS - (System.currentTimeMillis() - attempt.startedAt)).coerceIn(0L, INSTALL_TIMEOUT_MS),
        expireOnWake: Boolean = true,
    ) {
        if (recoveryJob?.isActive == true) return
        recoveryJob = scope.launch {
            delay(delayMs)
            gate.withLock {
                if (store.attempt()?.id != attempt.id) return@withLock
                recoveryJob = null
                reconcile(expiredAttemptId = attempt.id.takeIf { expireOnWake })
            }
        }
    }

    private fun finishAttempt(confirmationVersion: Long = 0, installedVersion: Long = 0, notify: Boolean = false) {
        cleanupNeedsFlush = !store.finish(confirmationVersion, installedVersion, notify)
        if (cleanupNeedsFlush) Log.w("SiloraUpdates", "Could not persist install cleanup. Will retry on the next updater action.")
        _confirmation.value = null
        liveConfirmationId = null
        recoveryJob?.cancel()
        recoveryJob = null
    }

    @Synchronized
    private fun completeInstall(attempt: InstallAttempt, installedVersion: Long) {
        val notify = attempt.background && installedVersion == attempt.version &&
            state.value.settings.notifyOnAutomaticInstall
        if (!attempt.background) store.clearSnooze(attempt.version)
        finishAttempt(installedVersion = installedVersion, notify = notify)
        apk.delete()
        _state.update { it.copy(release = null, status = UpdateStatus.INSTALLED, detail = null, playbackDeferrals = 0) }
        postPendingInstallNotification()
    }

    @Synchronized
    private fun postPendingInstallNotification() {
        val pendingVersion = store.pendingInstallNotification() ?: return
        // A success callback can arrive before the package replacement is visible.
        val installedVersion = installedCode(context)
        if (installedVersion < pendingVersion) return
        if (installedVersion == pendingVersion && state.value.settings.notifyOnAutomaticInstall) {
            postAutomaticInstallNotification(context, installedVersion)
        }
        store.clearPendingInstallNotification()
    }

    internal suspend fun onInstallResult(intent: Intent, broadcastCode: Int) = gate.withLock {
        val id = intent.data?.lastPathSegment ?: return@withLock
        val attempt = store.attempt()?.takeIf { it.id == id } ?: return@withLock
        if (reconcileInstalled(attempt)) return@withLock
        val session = intent.getIntExtra(UpdateInstaller.EXTRA_SESSION, -1)
        val result = if (session < 0) broadcastCode
            else intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)

        when (result) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val prompt = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (!attempt.background) store.clearSnooze(attempt.version)
                if (!attempt.background && prompt != null) {
                    val awaiting = attempt.copy(
                        sessionId = session.takeIf { it >= 0 } ?: attempt.sessionId,
                        phase = InstallPhase.AWAITING_CONFIRMATION,
                    )
                    if (store.saveAttempt(awaiting)) {
                        liveConfirmationId = id
                        _confirmation.value = InstallConfirmation(prompt, session, id)
                        watchAttempt(awaiting)
                    } else {
                        installer.abandon(session)
                        finishAttempt(confirmationVersion = attempt.version)
                        status(UpdateStatus.NEEDS_CONFIRMATION)
                    }
                } else {
                    installer.abandon(session)
                    finishAttempt(confirmationVersion = attempt.version)
                    status(UpdateStatus.NEEDS_CONFIRMATION)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> completeInstall(attempt, attempt.version)
            PackageInstaller.STATUS_FAILURE_STORAGE -> {
                finishAttempt()
                storageFailure(attempt.version)
            }
            else -> {
                finishAttempt()
                status(UpdateStatus.ERROR, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    ?: "Android did not install the update. Try again in Settings.")
            }
        }
    }

    private fun status(status: UpdateStatus, detail: String? = null) {
        _state.update { it.copy(status = status.withPlaybackPreference(it.settings), detail = detail) }
    }

    private fun UpdateStatus.withPlaybackPreference(settings: UpdateSettings): UpdateStatus =
        if (this == UpdateStatus.WAITING_FOR_PLAYBACK && (!settings.automatic || !settings.waitUntilPlaybackStops)) {
            UpdateStatus.AVAILABLE
        } else {
            this
        }

    companion object {
        private const val STANDALONE_UPDATER_PACKAGE = "org.silora.updater"
        private const val ACTIVE_INSTALL_RECHECK_MS = 30_000L
        private val INSTALL_TIMEOUT_MS = TimeUnit.MINUTES.toMillis(15)
        private var instance: SiloraUpdates? = null

        @Synchronized
        fun get(context: Context): SiloraUpdates =
            instance ?: SiloraUpdates(context.applicationContext).also { instance = it }
    }
}
