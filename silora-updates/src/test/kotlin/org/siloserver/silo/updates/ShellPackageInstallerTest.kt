package org.siloserver.silo.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ShellPackageInstallerTest {
    private val events = mutableListOf<String>()
    private var timedOutCommand: String? = null
    private var abandonResult = "Success"
    private val installer = ShellPackageInstaller { arguments, input ->
        val command = arguments.first()
        events += command
        if (command == timedOutCommand) throw InstallCommandTimeoutException()
        when (command) {
            "install-create" -> "Success: created install session [42]"
            "install-write" -> {
                assertEquals(listOf(1, 2, 3), checkNotNull(input).readBytes().map(Byte::toInt))
                "Success"
            }
            "install-commit" -> "Success"
            "install-abandon" -> abandonResult
            else -> error("Unexpected command: $command")
        }
    }

    @Test
    fun checksAfterWritingAndAbandonsWhenPlaybackBlocksTheCommit() {
        val submitted = installer.install(listOf(apk()), SILORA_PACKAGE, 0) {
            events += "check"
            assertEquals("install-write", events[events.lastIndex - 1])
            false
        }

        assertEquals(ShellInstallResult.BLOCKED, submitted)
        assertEquals(listOf("install-create", "install-write", "check", "install-abandon"), events)
    }

    @Test
    fun submitsAfterTheCommitCheckApprovesTheStagedSession() {
        val submitted = installer.install(listOf(apk()), SILORA_PACKAGE, 0) {
            events += "check"
            true
        }

        assertEquals(ShellInstallResult.INSTALLED, submitted)
        assertEquals(listOf("install-create", "install-write", "check", "install-commit"), events)
    }

    @Test
    fun retriesAWriteTimeoutOnlyAfterAbandoningTheSession() {
        timedOutCommand = "install-write"

        val result = installer.install(listOf(apk()), SILORA_PACKAGE, 0) { error("APK was not staged") }

        assertEquals(ShellInstallResult.RETRYABLE_WRITE_TIMEOUT, result)
        assertEquals(listOf("install-create", "install-write", "install-abandon"), events)
    }

    @Test
    fun doesNotReturnARetryableResultWhenSessionCleanupFails() {
        timedOutCommand = "install-write"
        abandonResult = "Failure: unable to abandon the session"

        assertThrows(InstallCommandTimeoutException::class.java) {
            installer.install(listOf(apk()), SILORA_PACKAGE, 0) { error("APK was not staged") }
        }
        assertEquals(listOf("install-create", "install-write", "install-abandon"), events)
    }

    @Test
    fun preservesAnInstallWhenTheCommitResultIsUnknown() {
        timedOutCommand = "install-commit"

        val result = installer.install(listOf(apk()), SILORA_PACKAGE, 0) { true }

        assertEquals(ShellInstallResult.COMMIT_OUTCOME_UNKNOWN, result)
        assertEquals(listOf("install-create", "install-write", "install-commit"), events)
    }

    private fun apk() = InstallSource("base.apk", 3L, byteArrayOf(1, 2, 3).inputStream())
}
