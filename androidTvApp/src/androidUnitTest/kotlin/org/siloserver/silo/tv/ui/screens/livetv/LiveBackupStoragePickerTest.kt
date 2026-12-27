package org.siloserver.silo.tv.ui.screens.livetv

import android.app.AppOpsManager
import android.app.Application
import android.content.SharedPreferences
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowEnvironment
import org.robolectric.shadows.StorageVolumeBuilder
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveFolder
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.player.ActivePlayerHolder
import org.siloserver.silo.common.profiles.ProfileAwayTracker
import org.siloserver.silo.common.profiles.ProfileLaunchPreferences
import org.siloserver.silo.network.AccountSignIn
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl
import org.siloserver.silo.network.IdentityTransitionBarrier
import org.siloserver.silo.network.ServerRegistry
import org.siloserver.silo.network.TokenManager
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvExperiment
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutsStore
import org.siloserver.silo.tv.ui.screens.settings.LiveTvBackupRows
import org.siloserver.silo.tv.ui.screens.settings.LocalBackupFile
import org.siloserver.silo.tv.ui.screens.settings.PendingLiveTvRestore
import org.siloserver.silo.tv.ui.screens.settings.ProvideLiveTvBackupPicker
import org.siloserver.silo.tv.ui.theme.SiloTvTheme

@OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LiveBackupStoragePickerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private val storage get() = shadowOf(checkNotNull(ui.activity.getSystemService(StorageManager::class.java)))

    @Before fun mountInternalStorage() {
        val app = ui.activity.application
        val ops = shadowOf(checkNotNull(app.getSystemService(AppOpsManager::class.java)))
        ops.setMode("android:manage_external_storage", app.applicationInfo.uid, app.packageName, AppOpsManager.MODE_IGNORED)
        val root = checkNotNull(ShadowEnvironment.addExternalDir("primary"))
        storage.resetStorageVolumeList()
        storage.addStorageVolume(
            StorageVolumeBuilder("primary", root, "Internal", Process.myUserHandle(), Environment.MEDIA_MOUNTED)
                .setIsRemovable(false).setIsEmulated(true).setIsPrimary(true).build(),
        )
    }

    private fun mountUsb(state: String = Environment.MEDIA_MOUNTED): File {
        val usb = ui.activity.cacheDir.resolve("usb").apply { mkdir() }
        storage.addStorageVolume(
            StorageVolumeBuilder("usb", usb, "Test USB", Process.myUserHandle(), state)
                .setFsUuid("ABCD-1234").setIsRemovable(true).setIsEmulated(false).setIsPrimary(false).build(),
        )
        return usb
    }

    private fun focused(label: String) {
        ui.waitUntil(5_000) { ui.onAllNodes(hasText(label) and isFocused()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun press(label: String, key: Key = Key.DirectionCenter) {
        focused(label)
        ui.onNode(hasText(label) and isFocused()).performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    private fun back() = ui.runOnIdle {
        val dialog = ShadowDialog.getShownDialogs().last { it.isShowing }
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
        dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
    }

    @Test fun encryptedBackupOnUsbRestoresFavoritesOnlyAfterPasswordReviewAndConfirmation() {
        val backups = mountUsb().resolve("Backups").apply { mkdir() }
        val prefs = ui.activity.getSharedPreferences("backup-roundtrip", 0)
        val gate = DefaultIdentityTransitionBarrier()
        val accounts = AndroidServerRegistry(prefs, gate)
        val tokens = EncryptedTokenManagerImpl(prefs, accounts, gate)
        val playlist = LivePlaylist(ProviderLogin("https://station.example", "member", "synthetic-login"))
        val channel = playlist.channel(LiveChannel(7, "Sports"))
        val store = runBlocking {
            tokens.replaceAccountSession(
                serverId = accounts.addOrUpdate("https://fixture.example"), accessToken = "access", refreshToken = "refresh",
                expiresIn = 3600, profileId = "viewer", profileToken = null, account = AccountSignIn("user", "Viewer"),
            )
            val store = checkNotNull(LiveTvStore.open(prefs, ui.activity.filesDir, accounts.activeAccount.value,
                tokens, gate, gate.generation.value))
            store.savePlaylists(emptyList(), listOf(playlist))
            store.toggle(channel)
            store
        }
        val account = checkNotNull(accounts.activeAccount.value)
        startKoin {
            modules(module {
                single<SharedPreferences> { prefs }
                single<IdentityTransitionBarrier> { gate }
                single<ServerRegistry> { accounts }
                single<TokenManager> { tokens }
                single { ProfileAwayTracker(ProfileLaunchPreferences(prefs), ActivePlayerHolder()) }
                single { LiveTvExperiment(prefs).apply { setEnabled(true) } }
                single { TvRemoteShortcutsStore(prefs, accounts.activeEntry) }
            })
        }
        fun password(value: String, count: Int = 1) {
            val fields = ui.onAllNodes(hasSetTextAction())
            ui.waitUntil(5_000) { fields.fetchSemanticsNodes().size == count }
            repeat(count) { fields[it].performTextInput(value) }
        }
        fun favorite() = runBlocking { channel.key in store.favorites(setOf(playlist.key)) }
        try {
            ui.setContent {
                SiloTvTheme {
                    ProvideLiveTvBackupPicker {
                        Column { LiveTvBackupRows() }
                        PendingLiveTvRestore(account)
                    }
                }
            }
            ui.onNodeWithText("Back up").performSemanticsAction(SemanticsActions.OnClick)
            ui.waitForIdle()
            password("test password", 2)
            ui.onNodeWithText("Choose where to save").performSemanticsAction(SemanticsActions.OnClick)
            press("Internal storage", Key.DirectionDown)
            press("USB drive")
            press("Backups")
            press("Use this folder")
            ui.waitUntil(5_000) { ui.onAllNodes(hasText("Use this folder")).fetchSemanticsNodes().isEmpty() }
            val file = checkNotNull(backups.listFiles()).single()
            assertFalse("synthetic-login" in file.readBytes().decodeToString())
            runBlocking { store.toggle(channel) }
            ui.onNodeWithText("Restore").performSemanticsAction(SemanticsActions.OnClick)
            press("Internal storage", Key.DirectionDown)
            press("USB drive")
            press("Backups")
            press(file.name)
            password("wrong password")
            ui.onNodeWithText("Review backup").performSemanticsAction(SemanticsActions.OnClick)
            val invalid = ui.activity.getString(R.string.live_tv_backup_invalid)
            ui.waitUntil(5_000) { ui.onAllNodes(hasText(invalid)).fetchSemanticsNodes().isNotEmpty() }
            assertFalse(favorite())
            password("test password")
            ui.onNodeWithText("Review backup").performSemanticsAction(SemanticsActions.OnClick)
            focused("Cancel")
            ui.onNodeWithText("Review changes").assertExists()
            assertFalse(favorite())
            press("Cancel", Key.DirectionUp)
            press("Restore")
            ui.waitUntil(5_000) { ui.onAllNodes(hasText("Review changes")).fetchSemanticsNodes().isEmpty() }
            assertTrue(favorite())
        } finally {
            stopKoin()
        }
    }

    @Test fun saveUsesAChosenSharedFolderAndAllowsRetryAfterFailure() {
        val folder = mountUsb().resolve("Backups").apply { mkdir() }
        folder.resolve("older.silora").writeText("fixture")
        val attempts = mutableListOf<LiveFolder>()
        var dismissed = false
        ui.setContent {
            SiloTvTheme {
                LiveBackupStoragePicker(onDismiss = { dismissed = true }, onSystemPicker = null, onSave = {
                    attempts.add(it)
                    if (attempts.size == 1) R.string.live_tv_backup_write_error else null
                })
            }
        }
        press("Internal storage", Key.DirectionDown)
        ui.onNodeWithText("Android file picker").assertDoesNotExist()
        press("USB drive")
        focused("Backups")
        ui.onNodeWithText("Default folder").assertDoesNotExist()
        ui.onNodeWithText("Use this folder").assertDoesNotExist()
        press("Backups")
        press("Use this folder")
        ui.onNodeWithText("older.silora").assertDoesNotExist()
        ui.onNodeWithText(ui.activity.getString(R.string.live_tv_backup_write_error)).assertExists()
        if (BuildConfig.ALL_FILES_ACCESS_SUPPORTED) ui.onNodeWithText("All files access").assertExists()
        assertFalse(dismissed)
        press("Use this folder")
        assertEquals(List(2) { LiveFolder("abcd-1234", "Backups") }, attempts)
        assertTrue(dismissed)
    }

    @Test fun restoreListsOnlyBackupFilesAndBackReturnsToThePreviousFolder() {
        val usb = mountUsb(Environment.MEDIA_MOUNTED_READ_ONLY)
        usb.resolve("New.silora").writeText("fixture")
        usb.resolve("video.ts").writeText("unrelated")
        usb.resolve("History").apply { mkdir() }.resolve("Earlier.SILORA").writeText("fixture")
        var chosen: LocalBackupFile? = null
        ui.setContent {
            SiloTvTheme {
                LiveBackupStoragePicker(onDismiss = {}, onSystemPicker = null, onOpen = {
                    chosen = it
                    null
                })
            }
        }
        press("Internal storage", Key.DirectionDown)
        press("USB drive")
        press("New.silora", Key.DirectionDown)
        ui.onNodeWithText("video.ts").assertDoesNotExist()
        if (BuildConfig.ALL_FILES_ACCESS_SUPPORTED) ui.onNodeWithText("All files access").assertExists()
        press("History")
        focused("Earlier.SILORA")
        ui.onNodeWithText("Use this folder").assertDoesNotExist()
        back()
        focused("History")
        back()
        focused("USB drive")
        assertNull(chosen)
        press("USB drive")
        press("New.silora", Key.DirectionDown)
        press("History")
        press("Earlier.SILORA")
        assertEquals(LocalBackupFile("abcd-1234", "History", "Earlier.SILORA"), chosen)
    }

    @Test fun androidPickerAndBroadAccessRequireExplicitSelection() {
        var launches = 0
        ui.setContent {
            SiloTvTheme {
                LiveBackupStoragePicker(onDismiss = {}, onSystemPicker = { launches++ },
                    onOpen = { error("Unexpected read") })
            }
        }
        press("Internal storage", Key.DirectionDown)
        if (BuildConfig.ALL_FILES_ACCESS_SUPPORTED) {
            press("Android file picker", Key.DirectionDown)
            press("All files access")
            press("Cancel")
            assertNull(shadowOf(ui.activity.application).nextStartedActivity)
            press("All files access", Key.DirectionUp)
        } else ui.onNodeWithText("All files access").assertDoesNotExist()
        assertEquals(0, launches)
        press("Android file picker")
        assertEquals(1, launches)
    }
}
