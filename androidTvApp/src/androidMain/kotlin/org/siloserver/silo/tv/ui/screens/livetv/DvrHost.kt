package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrController
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.canArm
import org.siloserver.silo.tv.dvr.channel
import org.siloserver.silo.tv.dvr.dvrNow
import org.siloserver.silo.tv.dvr.preflight
import org.siloserver.silo.tv.dvr.restore
import org.siloserver.silo.tv.ui.components.TvDialog
import org.siloserver.silo.tv.ui.components.TvDialogAction
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

internal val LocalDvr = staticCompositionLocalOf<DvrVisit?> { null }

internal class DvrVisit(val controls: DvrController) {
    var page by mutableStateOf<DvrPage?>(null)
    var playback by mutableStateOf<Pair<DvrPlayTarget, Long>?>(null)
    var sources: Map<String, PlaylistGuide> = emptyMap()
    var markers by mutableStateOf<Map<ChannelKey, List<DvrAiring>>>(emptyMap())
    var blocked by mutableStateOf(false)
    var returnToChannel by mutableStateOf<Pair<String, () -> Unit>?>(null)

    fun matching(channel: LiveChannel, listing: GuideProgram?): DvrAiring? = markers[channel.key]?.firstOrNull {
        if (listing == null) it.active
        else it.program.start == listing.start && it.program.end == listing.end ||
            it.active && !it.program.guide && dvrNow() in listing.start until listing.end
    }

    fun open(channel: LiveChannel, listing: GuideProgram?, series: Boolean = false) {
        val target = sources[channel.playlist]?.playlist ?: return
        val selected = DvrChannel(channel.playlist, channel.id, channel.name, target.name, target.transport == LiveTransport.Hls)
        val program = listing?.let { DvrProgram(selected, it.start, it.end, it.title, it.description) }
        val existing = matching(channel, listing)
        val now = dvrNow()
        page = when {
            program != null && program.end <= now -> return
            series && program != null -> DvrPage.Schedule(program, true)
            existing != null -> DvrPage.Details(existing.id)
            program != null && program.start > now -> DvrPage.Schedule(program)
            else -> DvrPage.Record(selected, program)
        }
    }
}

@Composable
internal fun DvrHost(store: LiveTvStore, initial: DvrPage? = null, dismiss: () -> Unit = {}, navigation: LiveNavigation? = null, content: @Composable () -> Unit) {
    var visit by remember(store) { mutableStateOf<DvrVisit?>(null) }
    var failure by remember(store) { mutableStateOf(DvrIssue.None) }
    LaunchedEffect(store) {
        try {
            val controls = DvrController.open(store)
            if (controls != null) {
                visit = DvrVisit(controls).also { it.page = initial }
                controls.runtime.launch { reconcileGuide(controls.owner, false) }
            } else failure = DvrIssue.Authorization
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failure = DvrIssue.Storage
        }
    }
    val host = visit
    CompositionLocalProvider(LocalDvr provides host) { content() }
    if (failure != DvrIssue.None && initial != null) {
        TvDialog(stringResource(R.string.dvr_recordings), dismiss,
            listOf(TvDialogAction(stringResource(R.string.dvr_back), dismiss)),
            message = dvrIssueText(failure), useNavigationActions = true)
        return
    }
    if (host == null) return
    val controls = host.controls
    val selection = navigation?.profileSelectionRequired ?: controls.runtime.sessions.selectionRequired
    val selecting by selection.collectAsState()
    val wake = navigation?.wake
    val library by controls.library.collectAsStateWithLifecycle()
    LaunchedEffect(library.airings) {
        host.markers = library.airings.filter { it.pending || it.active }
            .groupBy { ChannelKey(it.channel.playlist, it.channel.id) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        controls.runtime.launch { restore() }
    }
    fun close() {
        // A missed-recording dialog can return to Live TV over a saved
        // episode. Drop the local player before restoring the live tune.
        host.playback = null
        host.page = null
        host.returnToChannel = null
        if (initial != null) dismiss()
    }
    // Dialogs have their own windows. The activity's profile cover cannot obscure them.
    if (selecting || wake?.awaitingDestination() == true || !controls.current) return
    val page = host.page
    if (page != null) {
        BackHandler { close() }
        // Keep the guide, its pending D-pad target and its exact focus under the modal. The
        // player's recording path is independent of both the guide and this window.
        TvNavigationDialog(::close, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Box(Modifier.fillMaxSize()) {
                DvrScreen(controls, page, { target, position -> host.playback = target to position }, ::close, playbackShowing = host.playback != null)
                val playing = host.playback
                if (playing != null) DvrPlayback(controls, playing.first, playing.second,
                    allowed = { !selection.value && wake?.awaitingDestination() != true }) { host.playback = null }
            }
        }
    }
    if (host.blocked) {
        TvDialog(stringResource(R.string.dvr_connection_busy), { host.blocked = false },
            listOf(TvDialogAction(stringResource(R.string.dvr_back), { host.blocked = false })),
            useNavigationActions = true)
    }
    val interrupted = host.returnToChannel?.let { library.airing(it.first) }
    val resume = host.returnToChannel?.second
    if (interrupted?.status == DvrStatus.Missed && resume != null) {
        TvDialog(stringResource(R.string.dvr_missed), { host.returnToChannel = null }, listOf(
            TvDialogAction(stringResource(R.string.dvr_return_channel), { close(); resume() }),
            TvDialogAction(stringResource(R.string.dvr_back), { host.returnToChannel = null }),
        ), message = if (interrupted.issue == DvrIssue.Late) stringResource(R.string.dvr_window_expired)
            else dvrIssueText(interrupted.issue), width = 600.dp, useNavigationActions = true)
    }
    DvrWarnings(controls, library::airing)
}

@Composable
private fun DvrWarnings(controls: DvrController, ownAiring: (String) -> DvrAiring?) {
    val runtime = controls.runtime
    val connections = runtime.connections
    val scope = rememberCoroutineScope()
    val warning by connections.warning.collectAsStateWithLifecycle()
    // Only a foreground screen with an attached live viewer can receive a warning. A timer
    // in standby never starts an activity. A late tune is checked on the next pass.
    LaunchedEffect(controls) {
        while (isActive) {
            val pending = try {
                connections.warnUpcoming(controls.aliases.value, runtime::recordingLibraries) { owner, next ->
                    try {
                        val checked = withContext(Dispatchers.IO) {
                            val ready = runtime.preflight(owner, next)
                            // Re-read the ticket after slow folder/provider checks. A
                            // cancellation or edit must not publish a stale warning.
                            val current = runtime.repository.read(owner).airing(next.id)
                            if (current != null && current.revision == next.revision && current.canArm)
                                ready.source to ready.counts else null
                        }
                        checked.takeIf { controls.current && runtime.sessions.canRecord(owner) }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        null
                    }
                }
            } catch (cancel: CancellationException) {
                // A provider snapshot can expire while a viewer changes.
                // Respect disposal, but keep polling on a still-live host.
                ensureActive()
                false
            } catch (_: Exception) {
                false
            }
            delay(if (pending) 3_000 else 1_000)
        }
    }
    val notice = warning ?: return
    fun visible() = !runtime.sessions.selectionRequired.value && controls.current && runtime.sessions.canRecord(notice.owner) &&
        connections.presentedTo(notice, controls.owner)
    if (!visible()) return
    // Resolve private metadata only from the viewing profile. A generic
    // warning never offers navigation, playback or a timer change.
    val row = if (connections.canManage(notice, controls.owner))
        ownAiring(notice.ticket.id)?.takeIf { notice.ticket.matches(it) && it.canArm } ?: return
    else null
    var confirm by remember(notice) { mutableStateOf(false) }
    var seconds by remember(notice) { mutableLongStateOf((notice.until - dvrNow()).coerceAtLeast(0)) }
    LaunchedEffect(notice) {
        while (true) {
            seconds = (notice.until - dvrNow()).coerceAtLeast(0)
            delay(500)
        }
    }
    fun keep() {
        if (visible()) connections.answer(notice, controls.owner)
    }
    if (confirm && row != null) {
        DvrConfirm(stringResource(R.string.dvr_skip_airing), row.program.title, { confirm = false }) {
            scope.launch {
                if (visible() && connections.canManage(notice, controls.owner) &&
                    controls.library.value.airing(row.id)?.let(notice.ticket::matches) == true &&
                    controls.skip(row.id) == DvrIssue.None) keep()
            }
        }
    } else {
        TvDialog(
            title = row?.program?.title ?: stringResource(R.string.dvr_recordings),
            message = if (row == null) {
                pluralStringResource(R.plurals.dvr_other_profile_warning, seconds.toInt(), seconds)
            } else if (notice.multiviewChannel != null) {
                pluralStringResource(R.plurals.dvr_multiview_warning, seconds.toInt(),
                    dvrTime(row.start), seconds, notice.multiviewChannel)
            } else {
                pluralStringResource(R.plurals.dvr_switch_warning, seconds.toInt(), dvrTime(row.start), seconds)
            },
            onDismissRequest = ::keep, width = 690.dp, initialFocusIndex = 0, useNavigationActions = true,
            actions = buildList {
                add(TvDialogAction(stringResource(if (row == null) android.R.string.ok else R.string.dvr_as_planned), ::keep))
                if (row != null) add(TvDialogAction(stringResource(R.string.dvr_keep_watching), { confirm = true }))
            },
        )
    }
}
