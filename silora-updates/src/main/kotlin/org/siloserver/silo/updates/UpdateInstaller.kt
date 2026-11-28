package org.siloserver.silo.updates

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean


internal fun installedCode(context: Context): Long = context.packageManager.getPackageInfo(context.packageName, 0).let {
    if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong()
}

internal class UpdateInstaller(private val context: Context, private val shizuku: ShizukuManager) {
    @Suppress("DEPRECATION")
    fun verify(apk: File, release: SiloraRelease) {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pm = context.packageManager
        val current = pm.getPackageInfo(context.packageName, flag)
        val archive = pm.getPackageArchiveInfo(apk.path, flag) ?: throw IOException("This file is not an Android APK.")
        val currentCode = installedCode(context)
        val archiveCode = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
        require(archive.packageName == context.packageName && archiveCode == release.versionCode && archiveCode > currentCode) {
            "The APK is not a newer Silora build for this device."
        }
        val currentSigners = if (Build.VERSION.SDK_INT >= 28) current.signingInfo?.apkContentsSigners else current.signatures
        val archiveSigners = if (Build.VERSION.SDK_INT >= 28) archive.signingInfo?.apkContentsSigners else archive.signatures
        require(!currentSigners.isNullOrEmpty() && currentSigners.toSet() == archiveSigners?.toSet()) {
            "The APK was signed with a different key."
        }
    }

    suspend fun standard(
        apk: File,
        attempt: String,
        background: Boolean,
        sessionCreated: (Int) -> Unit,
        canCommit: suspend () -> Boolean,
    ): Boolean {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) {
                setRequireUserAction(if (background) PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED
                    else PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        var committed = false
        try {
            sessionCreated(sessionId)
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val result = callback(attempt, sessionId).intentSender
                // Keep the playback decision and the Standard commit in the same main-thread turn.
                return withContext(Dispatchers.Main.immediate) {
                    if (!canCommit()) return@withContext false
                    ensureActive()
                    session.commit(result)
                    committed = true
                    true
                }
            }
        } finally {
            if (!committed) abandon(sessionId)
        }
    }

    fun abandon(sessionId: Int) {
        if (sessionId >= 0) runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
    }

    fun hasSession(sessionId: Int): Boolean =
        context.packageManager.packageInstaller.getSessionInfo(sessionId)?.appPackageName == context.packageName

    fun abandonInactiveSessions(sessionId: Int?): Boolean {
        val installer = context.packageManager.packageInstaller
        val sessions = if (sessionId == null) installer.mySessions else listOfNotNull(installer.getSessionInfo(sessionId))
        val ownSessions = sessions.filter { it.appPackageName == context.packageName }
        if (ownSessions.any { it.isActive }) return false
        ownSessions.forEach { abandon(it.sessionId) }
        return true
    }

    fun abandonUnsubmittedSession(sessionId: Int): Boolean {
        if (Build.VERSION.SDK_INT < 26) return false
        val installer = context.packageManager.packageInstaller
        val session = installer.getSessionInfo(sessionId) ?: return false
        // Android seals the session during commit, before asynchronous validation can finish.
        if (session.appPackageName != context.packageName || session.isSealed) return false
        return runCatching { installer.abandonSession(sessionId) }.isSuccess
    }

    suspend fun shizuku(apk: File, attempt: String, canCommit: suspend () -> Boolean): Boolean {
        val status = shizuku.awaitReady()
        if (!status.ready) throw IOException(status.help)
        val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuInstallService::class.java))
            .tag("silora-updates-commit-check-${Process.myUid()}")
            .processNameSuffix("shizuku_install")
            .version(installedCode(context).toInt())
            .daemon(true)
        val connected = CompletableDeferred<IShizukuInstaller>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected.complete(IShizukuInstaller.Stub.asInterface(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) {
                connected.completeExceptionally(IOException("Shizuku disconnected. Start it and try again."))
            }
        }
        try {
            val service = withTimeoutOrNull(15_000) {
                withContext(Dispatchers.Main.immediate) { Shizuku.bindUserService(args, connection) }
                connected.await()
            } ?: throw IOException("Shizuku did not connect in time. Start it and try again.")
            if (service.uid !in listOf(0, 2000)) throw IOException("Shizuku did not provide installation privileges.")
            return ParcelFileDescriptor.open(apk, ParcelFileDescriptor.MODE_READ_ONLY).use {
                submitShizukuInstall(canCommit) { check ->
                    service.install(context.packageName, arrayOf(it), arrayOf("base.apk"), longArrayOf(apk.length()),
                        callback(attempt, -1).intentSender, check)
                }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                runCatching { Shizuku.unbindUserService(args, connection, true) }
            }
        }
    }

    private fun callback(attempt: String, sessionId: Int): PendingIntent {
        val intent = Intent(context, UpdateInstallReceiver::class.java)
            .setData(Uri.parse("silora-update://install/$attempt"))
            .putExtra(EXTRA_SESSION, sessionId)
        val flags = when {
            sessionId < 0 -> PendingIntent.FLAG_IMMUTABLE
            Build.VERSION.SDK_INT >= 31 -> PendingIntent.FLAG_MUTABLE
            else -> 0
        }
        return PendingIntent.getBroadcast(context, 0, intent, flags)
    }

    companion object {
        const val EXTRA_SESSION = "silora_update_session"
    }
}

internal suspend fun submitShizukuInstall(
    canCommit: suspend () -> Boolean,
    install: (IUpdateCommitCheck) -> Int,
): Boolean {
    val caller = currentCoroutineContext()
    val commitApproved = AtomicBoolean(false)
    val check = object : IUpdateCommitCheck.Stub() {
        override fun canCommit(): Boolean = runBlocking {
            val approved = caller.isActive && canCommit.invoke() && caller.isActive
            if (approved) commitApproved.set(true)
            approved
        }
    }
    caller.ensureActive()
    val result = try {
        install(check)
    } catch (error: RemoteException) {
        if (!commitApproved.get()) throw error
        Log.w("SiloraUpdates", "Lost the Shizuku connection after approving submission. Waiting for Android's result.", error)
        IShizukuInstaller.INSTALL_COMMIT_OUTCOME_UNKNOWN
    }
    return when (result) {
        IShizukuInstaller.INSTALL_BLOCKED -> false
        IShizukuInstaller.INSTALL_RESULT_REPORTED,
        IShizukuInstaller.INSTALL_COMMIT_OUTCOME_UNKNOWN -> true
        IShizukuInstaller.INSTALL_RETRYABLE_WRITE_TIMEOUT -> throw InstallCommandTimeoutException()
        else -> error("Shizuku returned an unexpected installation result.")
    }
}
