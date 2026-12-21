package org.siloserver.silo.updates

import androidx.media3.common.Player
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class AutomaticInstallPlaybackTest {
    @Test
    fun bothInstallersSeePlaybackStartingWhileTheMediaSessionConnects() = runBlocking<Unit> {
        for (method in InstallMethod.entries) {
            var settings = UpdateSettings(automatic = true, method = method)
            val connected = CompletableDeferred<Unit>()
            val playback = SiloraPlaybackReader {
                connected.await()
                // The service itself can stay idle while a separate player is in use.
                SiloraMediaSession.status(Player.STATE_IDLE, false)
            }
            suspend fun check() = playback.automaticInstallBlock(method, { settings }, { true }, { false })

            val pending = async(start = CoroutineStart.UNDISPATCHED) { check() }
            assertFalse(pending.isCompleted)
            UpdatePlayback.track { true }.use {
                connected.complete(Unit)
                assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, pending.await())
                settings = settings.copy(waitUntilPlaybackStops = false)
                assertNull(check())
                settings = settings.copy(waitUntilPlaybackStops = true)
                assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, check())
            }
            assertNull(check())
        }
    }

    @Test
    fun shizukuAbandonsIfPlaybackStartsDuringTheWriteAndCanRetryAfterExit() {
        val settings = UpdateSettings(automatic = true, method = InstallMethod.SHIZUKU)
        val playback = SiloraPlaybackReader { SiloraMediaSession.status(Player.STATE_IDLE, false) }
        fun block() = runBlocking {
            playback.automaticInstallBlock(settings.method, { settings }, { true }, { false })
        }

        var watching = false
        val commands = mutableListOf<String>()
        val installer = ShellPackageInstaller { args, _ ->
            val command = args.first()
            commands += command
            if (command == "install-write") watching = true
            if (command == "install-create") "Success: created install session [42]" else "Success"
        }
        fun submit() = installer.install(
            listOf(InstallSource("base.apk", 1, byteArrayOf(0).inputStream())), SILORA_PACKAGE, 0,
        ) { block() == null }

        UpdatePlayback.track { watching }.use {
            assertNull(block())
            assertEquals(ShellInstallResult.BLOCKED, submit())
            assertEquals(listOf("install-create", "install-write", "install-abandon"), commands)
        }
        commands.clear()
        assertEquals(ShellInstallResult.INSTALLED, submit())
        assertEquals(listOf("install-create", "install-write", "install-commit"), commands)
    }

    @Test
    fun anIdleResultCannotOverrideChangesToAutomaticSettingsOrInstallPermission() = runBlocking<Unit> {
        for (method in InstallMethod.entries) {
            val initial = UpdateSettings(automatic = true, method = method)
            suspend fun check(after: UpdateSettings, permission: Boolean = true): UpdateStatus? {
                var settings = initial
                var allowed = true
                val playback = SiloraPlaybackReader {
                    settings = after
                    allowed = permission
                    SiloraPlaybackStatus.IDLE
                }
                return playback.automaticInstallBlock(method, { settings }, { allowed }, { false })
            }

            assertEquals(UpdateStatus.AVAILABLE, check(initial.copy(automatic = false)))
            assertEquals(UpdateStatus.AVAILABLE, check(initial.copy(interval = UpdateCheckInterval.OFF)))
            val alternative = InstallMethod.entries.first { it != method }
            assertEquals(UpdateStatus.AVAILABLE, check(initial.copy(method = alternative)))
            val expected = if (method == InstallMethod.STANDARD) UpdateStatus.NEEDS_INSTALL_PERMISSION else null
            assertEquals(expected, check(initial, permission = false))
        }
    }
}
