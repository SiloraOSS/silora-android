package org.siloserver.silo.android.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import android.os.SystemClock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.MultiviewProblem

// Device class limits additions. Actual system pressure can change after
// admission, including while a provider check is still pending.
@Composable
internal fun WatchMultiviewMemory(context: Context, group: LiveMultiview<*>) {
    if (group.reserved == null) return
    LaunchedEffect(group) {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@LaunchedEffect
        val info = ActivityManager.MemoryInfo()
        while (group.reserved != null) {
            manager.getMemoryInfo(info)
            if (info.lowMemory) {
                group.remove(MultiviewProblem.Resources)
                break
            }
            delay(2_000L)
        }
    }
}

// All changes are made on the playback looper. Browsing, selecting audio
// and changing layout never tune a channel or poll the provider.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PhoneMultiview(val playback: PhonePlayback) {
    val group get() = playback.multiview
    val primary get() = playback.channel
    val sources get() = playback.sources()
    val active get() = group.reserved != null
    val channels get() = listOf(primary) + group.slots.map { it.channel }
    val audible get() = group.slots.firstOrNull { it.tile?.selected == true }?.channel ?: primary
    val ready get() = group.slots.all { it.tile?.ready == true }
    // Use only local reservations and already known limits to decide whether
    // to show Add. The provider is consulted only after a channel is chosen.
    fun canAdd(): Boolean {
        if (!ready || group.slots.size >= 3 || !group.roomForMore()) return false
        val current = channels
        val catalog = sources
        return catalog.keys.any { key ->
            val subscription = catalog.subscription(key)
            current.count { catalog.subscription(it.playlist) == subscription } < (catalog.cap(key) ?: 4)
        }
    }

    var picking by mutableStateOf(false)
        private set
    var editing by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    private var requested: String? = null

    fun tile(channel: LiveChannel) = group.slots.find { it.channel.key == channel.key }?.tile

    fun listen(channel: LiveChannel) {
        if (primary.key == channel.key) group.extra?.select(false)
        else tile(channel)?.takeIf { it.ready }?.select(true)
    }

    fun open() {
        val tune = playback.session
        message = when {
            tune?.replay != null -> R.string.phone_mv_replay
            sources.provider(primary.playlist) == null -> R.string.phone_mv_transport
            tune == null || !tune.rendered || !tune.activelyPlaying -> R.string.phone_mv_ready
            tune.liveDelay.manualAt(SystemClock.elapsedRealtime()) > 0L -> R.string.phone_mv_delayed
            !ready -> R.string.phone_mv_busy
            !group.roomForMore() -> R.string.phone_mv_resources
            else -> null
        }
        picking = message == null
    }

    fun choose(channel: LiveChannel) {
        if (!picking) return
        dismiss()
        requested = channel.playlist
        group.add(channel)
    }

    fun editLimit() {
        dismiss()
        editing = requested
    }

    fun dismiss() {
        picking = false
        editing = null
        message = null
        group.clearProblem()
    }

    fun exit() {
        dismiss()
        group.remove()
    }
}

private fun MultiviewProblem.message() = when (this) {
    MultiviewProblem.NotReady -> R.string.phone_mv_ready
    MultiviewProblem.OtherPlaylist -> R.string.phone_mv_transport
    MultiviewProblem.Duplicate -> R.string.phone_mv_duplicate
    MultiviewProblem.Busy -> R.string.phone_mv_busy
    MultiviewProblem.UnknownLimit -> R.string.phone_mv_unknown
    MultiviewProblem.SingleConnection -> R.string.phone_mv_single
    MultiviewProblem.Full -> R.string.phone_mv_full
    MultiviewProblem.Account -> R.string.phone_mv_account
    MultiviewProblem.Resources -> R.string.phone_mv_resources
    MultiviewProblem.Playback -> R.string.phone_mv_playback
    MultiviewProblem.SavingLimit -> R.string.phone_live_save_error
}

@Composable
internal fun PhoneMultiviewDialogs(pictures: PhoneMultiview) {
    val issue = pictures.group.problem
    val message = issue?.message() ?: pictures.message
    val editing = pictures.editing
    when {
        message != null -> AlertDialog(
            onDismissRequest = pictures::dismiss,
            title = { Text(stringResource(R.string.phone_mv_title)) },
            text = { Text(stringResource(message)) },
            confirmButton = {
                TextButton(onClick = pictures::dismiss) { Text(stringResource(CommonR.string.common_done)) }
            },
            dismissButton = if (issue == MultiviewProblem.UnknownLimit) {
                { TextButton(onClick = pictures::editLimit) { Text(stringResource(R.string.phone_mv_limit)) } }
            } else null,
        )
        editing != null -> PhoneMultiviewLimit(pictures.sources, editing, pictures::dismiss)
        pictures.picking -> PhoneMultiviewPicker(
            pictures.sources, pictures.primary.playlist, pictures.channels, replacing = false,
            onSelect = pictures::choose, onDismiss = pictures::dismiss,
        )
    }
}
