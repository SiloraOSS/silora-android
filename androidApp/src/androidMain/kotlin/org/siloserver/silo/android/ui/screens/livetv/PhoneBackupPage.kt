package org.siloserver.silo.android.ui.screens.livetv

import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.settings.SettingsSection
import org.siloserver.silo.android.ui.screens.settings.SettingsSwitchRow
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupFile
import org.siloserver.silo.common.livetv.LiveTvBackupPreview
import org.siloserver.silo.common.livetv.NoLiveTvPlaylists
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun PhoneBackupPage(
    catalog: PhoneLiveCatalog,
    preferences: PhoneLivePreferences,
    account: AccountEntry,
    file: Uri?,
    save: (ByteArray) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val changes = rememberPlaylistChanges()
    // Bound to the signed-in store by PhoneLiveRoute. Never save a decrypted preview.
    var preview by remember { mutableStateOf<LiveTvBackupPreview?>(null) }
    val review = preview
    val exporting = file == null
    val title = if (exporting) R.string.phone_backup_title else R.string.phone_restore_title
    if (review != null) {
        PlaylistPage(R.string.phone_restore_review, onBack = { if (!changes.busy) onBack() }, error = changes.error) {
            RestoreChoices(account, review, changes.busy) { category ->
                changes.run {
                    val selected = review.selected
                    preview = catalog.store.selectBackup(
                        review, if (category in selected) selected - category else selected + category,
                    )
                }
            }
            PlaylistButton(
                if (changes.busy) CommonR.string.common_loading else R.string.phone_restore_selected,
                enabled = review.canRestore && !changes.busy,
            ) {
                changes.run {
                    try {
                        catalog.restore(review)
                        Toast.makeText(context, R.string.phone_restore_done, Toast.LENGTH_LONG).show()
                        onBack()
                    } catch (_: IOException) {
                        changes.error = R.string.phone_restore_failed
                    }
                }
            }
        }
        return
    }

    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    val minimum = LiveTvBackupFile.MIN_PASSWORD_LENGTH

    fun submitPassword() {
        changes.error = when {
            password.length < minimum -> R.string.phone_backup_short
            exporting && password != repeat -> R.string.phone_backup_mismatch
            else -> null
        }
        if (changes.error != null) return
        changes.run {
            val secret = password.toCharArray()
            password = ""
            repeat = ""
            try {
                if (file == null) {
                    val encrypted = catalog.store.createBackup(secret, preferences)
                    onBack()
                    save(encrypted)
                } else {
                    val encrypted = withContext(Dispatchers.IO) {
                        val input = context.contentResolver.openInputStream(file) ?: throw IOException()
                        input.use(LiveTvBackupFile::read)
                    }
                    preview = catalog.store.previewBackup(encrypted, secret, preferences)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                changes.error = when {
                    failure is NoLiveTvPlaylists -> R.string.phone_backup_empty
                    exporting -> R.string.phone_backup_write_error
                    failure is IllegalArgumentException -> R.string.phone_backup_invalid
                    else -> R.string.phone_backup_read_error
                }
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    Box(Modifier.imePadding()) {
        PlaylistPage(title, onBack) {
            PlaylistHint(if (exporting) R.string.phone_backup_info else R.string.phone_restore_info)
            if (exporting) Text(
                stringResource(R.string.phone_backup_protection, minimum),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            PlaylistEditor(
                changes = changes,
                ready = password.isNotBlank() && (!exporting || repeat.isNotEmpty()),
                submitLabel = if (exporting) R.string.phone_backup_save else R.string.phone_backup_unlock,
                insecure = false,
                onSubmit = ::submitPassword,
            ) { submit ->
                PlaylistField(R.string.phone_backup_password, password, changes, KeyboardType.Password,
                    onDone = if (exporting) null else submit) { password = it }
                if (exporting) PlaylistField(R.string.phone_backup_repeat, repeat, changes, KeyboardType.Password,
                    onDone = submit) { repeat = it }
            }
        }
    }
}

@Composable
private fun RestoreChoices(
    account: AccountEntry,
    preview: LiveTvBackupPreview,
    busy: Boolean,
    toggle: (LiveTvBackupCategory) -> Unit,
) {
    val current = stringResource(R.string.phone_restore_current)
    val profile = account.cachedProfiles.firstOrNull { it.id == account.profileId }?.name
    Text(stringResource(R.string.phone_restore_target, account.username ?: current, profile ?: current),
        style = MaterialTheme.typography.titleMedium)
    PlaylistHint(R.string.phone_restore_impact)

    @Composable
    fun choice(category: LiveTvBackupCategory, @StringRes label: Int) {
        if (category in preview.available) {
            SettingsSwitchRow(
                label = stringResource(label),
                checked = category in preview.selected,
                enabled = !busy,
                onCheckedChange = { toggle(category) },
            )
        }
    }

    val playlists = listOf(
        R.string.phone_restore_add to preview.newPlaylistNames,
        R.string.phone_restore_keep to preview.existingPlaylistNames,
        R.string.phone_restore_skip to preview.skippedPlaylistNames,
    ).filter { it.second.isNotEmpty() }.map { (label, names) ->
        stringResource(label, names.size) + "\n" + names.joinToString(" · ")
    }
    SettingsSection(stringResource(R.string.phone_restore_account), footer = playlists.joinToString("\n\n")) {
        choice(LiveTvBackupCategory.Playlists, R.string.phone_restore_playlists)
        choice(LiveTvBackupCategory.Epg, R.string.phone_restore_epg)
        choice(LiveTvBackupCategory.Schedules, R.string.phone_restore_schedules)
    }
    SettingsSection(stringResource(R.string.phone_restore_profile)) {
        choice(LiveTvBackupCategory.Favorites, R.string.phone_live_favorites)
        choice(LiveTvBackupCategory.ChannelOrder, R.string.phone_restore_order)
        choice(LiveTvBackupCategory.Groups, R.string.phone_restore_groups)
        choice(LiveTvBackupCategory.Names, R.string.phone_restore_names)
    }
    if (LiveTvBackupCategory.Guide in preview.available) {
        SettingsSection(stringResource(R.string.phone_restore_device)) {
            choice(LiveTvBackupCategory.Guide, R.string.phone_restore_numbers)
            choice(LiveTvBackupCategory.Playback, CommonR.string.settings_playback)
        }
    }
    if (!preview.canRestore) PlaylistHint(R.string.phone_restore_nothing)
}
