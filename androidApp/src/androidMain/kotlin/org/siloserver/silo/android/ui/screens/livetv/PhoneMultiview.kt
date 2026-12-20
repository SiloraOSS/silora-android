package org.siloserver.silo.android.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import org.siloserver.silo.android.R
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LiveTileLimit
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.sportsCheck
import org.siloserver.silo.common.livetv.sportsProblem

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

internal fun MultiviewSources.occupiedChannels(playlist: String, playing: List<LiveChannel>): List<LiveChannel> {
    val subscription = subscription(playlist)
    return playing.filter { it.playlist in keys && subscription(it.playlist) == subscription }
}

// A different playlist may still have room. Unknown limits are checked on channel selection.
internal fun MultiviewSources.allConnectionsInUse(playing: List<LiveChannel>) = keys.all { key ->
    val limit = cap(key) ?: return@all false
    occupiedChannels(key, playing).size >= limit
}

// All changes are made on the playback looper. Browsing, selecting audio
// and changing layout never tune a channel or poll the provider.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PhoneMultiview(val playback: PhonePlayback) {
    val group get() = playback.multiview
    val primary get() = playback.channel
    val sources get() = playback.sources()
    val active get() = group.reserved != null
    private var order by mutableStateOf(emptyList<ChannelKey>())
    val channels get() = listOf(primary) + group.slots.map { it.channel }.sortedBy {
        order.indexOf(it.key).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE
    }
    val audible get() = group.slots.firstOrNull { it.tile?.selected == true }?.channel ?: primary
    val ready get() = group.slots.all { it.tile?.ready == true }
    // Keep the picker (including its limit editor) available from a single channel.
    // Replacing an existing picture doesn't need an additional reservation.
    private fun addProblem(tune: PhoneTune): Int? = when (val limit = tune.tileLimit()) {
        LiveTileLimit.Maximum -> R.string.phone_mv_maximum
        LiveTileLimit.LowRam -> R.string.phone_mv_low_ram
        LiveTileLimit.MemoryPressure -> R.string.phone_mv_pressure
        LiveTileLimit.Decoders -> R.string.phone_mv_decoders
        LiveTileLimit.BufferMemory -> R.string.phone_mv_memory
        LiveTileLimit.Unknown -> R.string.phone_mv_resources
        LiveTileLimit.Timeshift, null -> when {
            active && sources.allConnectionsInUse(channels) -> R.string.phone_mv_connections
            limit == LiveTileLimit.Timeshift -> R.string.phone_mv_timeshift
            else -> null
        }
    }

    var changing by mutableStateOf<LiveChannel?>(null)
        private set
    var picking by mutableStateOf(false)
        private set
    var editing by mutableStateOf<String?>(null)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    private var requested: String? = null
    // Share the last filters and scroll position across Add and Replace in
    // this player only. Opening the regular picker never observes a schedule.
    private val visit = lazy(LazyThreadSafetyMode.NONE) { PhoneSportsVisit() }
    val sports get() = visit.value

    fun tile(channel: LiveChannel) = group.slots.find { it.channel.key == channel.key }?.tile

    fun listen(channel: LiveChannel) {
        if (primary.key == channel.key) group.extra?.select(false)
        else tile(channel)?.takeIf { it.ready }?.select(true)
    }

    private fun problem(change: LiveChannel?): Int? {
        val tune = playback.session
        return when {
            tune?.replay != null -> R.string.phone_mv_replay
            sources.provider(primary.playlist) == null -> R.string.phone_mv_transport
            tune == null || !tune.rendered || !tune.activelyPlaying -> R.string.phone_mv_ready
            tune.delayedSingle -> R.string.phone_mv_delayed
            !ready -> R.string.phone_mv_busy
            change == null -> addProblem(tune)
            else -> null
        }
    }

    fun open(change: LiveChannel? = null) {
        message = problem(change)
        changing = change
        picking = message == null
    }

    fun choose(channel: LiveChannel, beforeAdd: () -> Unit, event: Boolean = false) {
        if (!picking) return
        val old = changing
        dismiss()
        // Buffers can grow or playback can pause while the viewer browses.
        // Recheck aliases and the replacement target after async event
        // validation, before promoting a survivor or touching PiP.
        message = problem(old) ?: if (event) sources.eventProblem(channel, channels, old?.key) else null
        if (message != null) return
        val stillCurrent = if (event) sources.sportsCheck(channel) { sources } else null
        beforeAdd()
        requested = channel.playlist
        if (old == null) {
            order = channels.map { it.key } + channel.key
            group.add(channel, fromSports = event, stillCurrent = stillCurrent)
        } else if (old.key == primary.key) {
            if (!promoteSurvivor()) return
            order = channels.map { it.key } + channel.key
            group.add(channel, afterPromotion = true, fromSports = event, stillCurrent = stillCurrent)
        } else {
            // Keep this picture’s position while the old transport drains.
            order = channels.map { if (it.key == old.key) channel.key else it.key }
            group.add(channel, replaceKey = old.key, fromSports = event, stillCurrent = stillCurrent)
        }
    }

    private fun promoteSurvivor(): Boolean {
        val survivor = audible.takeUnless { it.key == primary.key } ?: channels.getOrNull(1) ?: return false
        return ready && playback.promote(survivor, keepOthers = true)
    }

    fun remove(channel: LiveChannel) {
        if (channel.key == primary.key) promoteSurvivor()
        else group.removeOne(channel.key)
    }

    fun expand(channel: LiveChannel): Boolean {
        if (channel.key == primary.key) {
            exit()
            return true
        }
        return tile(channel)?.ready == true && playback.promote(channel, keepOthers = false)
    }

    fun editLimit() {
        dismiss()
        editing = requested
    }

    fun dismiss() {
        if (visit.isInitialized()) sports.guide.closeDetails()
        picking = false
        changing = null
        editing = null
        message = null
        group.clearProblem()
    }

    fun exit() {
        dismiss()
        order = emptyList()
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
    MultiviewProblem.ListingChanged -> CommonR.string.sports_change
}

internal fun MultiviewSources.eventProblem(
    channel: LiveChannel,
    playing: List<LiveChannel>,
    replacing: ChannelKey?,
) = when (val problem = sportsProblem(channel, playing, replacing)) {
    MultiviewProblem.Duplicate -> CommonR.string.sports_already_playing
    MultiviewProblem.OtherPlaylist -> CommonR.string.sports_unsupported_transport
    MultiviewProblem.Full, MultiviewProblem.SingleConnection -> CommonR.string.sports_connection_limit
    else -> problem?.message()
}

@Composable
internal fun PhoneMultiviewDialogs(
    pictures: PhoneMultiview,
    catalog: PhoneLiveCatalog,
    beforeAdd: () -> Unit,
    hideScores: Boolean,
    delayed: Boolean,
) {
    val issue = pictures.group.problem
    val message = issue?.message() ?: pictures.message
    val editing = pictures.editing
    when {
        message != null -> MultiviewDialog(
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
        editing != null -> PhoneMultiviewLimit(pictures.sources, editing, pictures.channels, pictures::dismiss)
        pictures.picking -> PhoneMultiviewPicker(
            catalog, pictures.sources, pictures.changing?.playlist ?: pictures.primary.playlist, pictures.channels,
            replacing = pictures.changing?.key,
            visit = pictures.sports,
            hideScores = hideScores,
            delayed = delayed,
            onSelect = { channel -> pictures.choose(channel, beforeAdd) },
            onEvent = { channel -> pictures.choose(channel, beforeAdd, event = true) },
            onDismiss = pictures::dismiss,
        )
    }
}

/** Keep the connection prompt and playback errors clear of a separating hinge. */
@Composable
internal fun MultiviewDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    val fold = rememberMultiviewFold()
    val size = LocalWindowInfo.current.containerSize
    val pane = with(LocalDensity.current) {
        when {
            fold == null -> Modifier
            fold.height > fold.width && fold.right in 1 until size.width ->
                Modifier.absolutePadding(left = fold.right.toDp() + 12.dp, right = 12.dp)
            fold.width > fold.height && fold.bottom in 1 until size.height ->
                Modifier.absolutePadding(top = fold.bottom.toDp() + 12.dp, bottom = 12.dp)
            else -> Modifier
        }
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = pane,
        title = title,
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        properties = DialogProperties(usePlatformDefaultWidth = fold == null),
    )
}
