package org.siloserver.silo.updates

import java.io.IOException
import java.io.InputStream

/** A narrow command interface, also used to verify session rollback without a device. */
fun interface InstallCommandRunner {
    fun run(arguments: List<String>, input: InputStream?): String
}

data class InstallSource(val name: String, val size: Long, val input: InputStream)

internal enum class ShellInstallResult { BLOCKED, INSTALLED, RETRYABLE_WRITE_TIMEOUT, COMMIT_OUTCOME_UNKNOWN }

/** Uses Android's session commands under Shizuku's shell identity; no shell interpolation. */
internal class ShellPackageInstaller(private val commands: InstallCommandRunner) {
    fun install(sources: List<InstallSource>, packageName: String, userId: Int, canCommit: () -> Boolean): ShellInstallResult {
        require(sources.isNotEmpty() && sources.size <= 128) { "No valid APKs to install" }
        require(sources.all { it.size > 0 && it.name.matches(Regex("[A-Za-z0-9._-]+\\.apk")) }) { "Invalid APK input" }
        require(sources.map { it.name }.distinct().size == sources.size) { "Duplicate APK names" }
        require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) && userId >= 0)
        val size = sources.fold(0L) { total, source ->
            require(total <= Long.MAX_VALUE - source.size) { "APK input is too large" }
            total + source.size
        }
        val created = commands.run(listOf("install-create", "-r", "--user", "$userId", "--pkg", packageName, "-S", "$size"), null)
        requireSuccess(created)
        val session = Regex("\\[(\\d+)]").find(created)?.groupValues?.get(1)
            ?: throw IOException("Android did not return an install session")
        val abandon = listOf("install-abandon", session)
        var abandonOnExit = true
        try {
            try {
                sources.forEach { source ->
                    requireSuccess(commands.run(listOf("install-write", "-S", "${source.size}", session, source.name, "-"), source.input))
                }
            } catch (timeout: InstallCommandTimeoutException) {
                abandonOnExit = false
                val abandoned = runCatching { requireSuccess(commands.run(abandon, null)) }.isSuccess
                if (abandoned) return ShellInstallResult.RETRYABLE_WRITE_TIMEOUT
                throw timeout
            }
            if (!canCommit()) return ShellInstallResult.BLOCKED
            val result = try {
                requireSuccess(commands.run(listOf("install-commit", session), null))
                ShellInstallResult.INSTALLED
            } catch (_: InstallCommandTimeoutException) {
                // Package manager may already be applying the update.
                ShellInstallResult.COMMIT_OUTCOME_UNKNOWN
            }
            abandonOnExit = false
            return result
        } finally {
            if (abandonOnExit) runCatching { commands.run(abandon, null) }
        }
    }

    private fun requireSuccess(output: String) {
        if (output.lineSequence().none { it.trim() == "Success" || it.trim().startsWith("Success:") }) {
            throw IOException(output.trim().take(700).ifEmpty { "Android did not confirm installation" })
        }
    }
}
