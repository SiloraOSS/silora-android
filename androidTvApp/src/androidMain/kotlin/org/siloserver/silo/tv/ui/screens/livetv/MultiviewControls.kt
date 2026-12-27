package org.siloserver.silo.tv.ui.screens.livetv

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.InsetCorner
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LiveTile
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LocalLiveNames
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PromotedChannel
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.TvMultiviewPair
import org.siloserver.silo.common.livetv.hideSportsScores
import org.siloserver.silo.common.livetv.sportsCheck
import org.siloserver.silo.common.livetv.sportsDisplayName
import org.siloserver.silo.common.livetv.sportsProblem

private sealed interface Panel {
    data object Add : Panel
    data object Actions : Panel
    data object Change : Panel
    data object Limit : Panel
    data object Swap : Panel

    // The preview belongs to the panel. Back or a lost picture discards it.
    class MoveInset(start: InsetCorner, val confirm: (InsetCorner) -> Unit) : Panel {
        var corner by mutableStateOf(start)
    }
}

private class EventPicker(val replacing: ChannelKey?)

internal const val MULTIVIEW_IDLE_MS = 15_000L
internal const val MULTIVIEW_BACKGROUND_MS = 15 * 60_000L

// Keep only channel metadata across the timeout. The session owns all players.
private class ExpandedPicture(
    val channel: LiveChannel,
    val lineup: List<LiveChannel>,
    val sports: Set<ChannelKey>,
    keepPlaying: Boolean,
) {
    val deadline = if (keepPlaying) SystemClock.uptimeMillis() + MULTIVIEW_BACKGROUND_MS else null
    var returning by mutableStateOf(false)
    var hints by mutableIntStateOf(1)
}

// The activity handles Back before the player. Both paths must consume the
// whole wake-up press, including long-press repeats and the matching release.
internal class MultiviewIdle {
    var dimmed by mutableStateOf(false)
        private set
    private var interaction by mutableIntStateOf(0)
    private var wakeKey: Int? = null

    @Composable
    fun Track(watching: Boolean) {
        LaunchedEffect(watching, interaction) {
            if (!watching) {
                reset()
                return@LaunchedEffect
            }
            delay(MULTIVIEW_IDLE_MS)
            dimmed = true
        }
    }

    fun reset() {
        dimmed = false
        wakeKey = null
    }

    fun wake(): Boolean {
        val wasDimmed = dimmed
        dimmed = false
        interaction++
        return wasDimmed
    }

    fun consume(key: KeyEvent): Boolean {
        val code = key.keyCode
        if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0 && code == wakeKey) wakeKey = null
        val slept = wake()
        if (slept && key.action == KeyEvent.ACTION_DOWN && (code == KeyEvent.KEYCODE_BACK ||
                code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
                code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A)) {
            wakeKey = code
        }
        if (wakeKey != code) return false
        if (key.action == KeyEvent.ACTION_UP) wakeKey = null
        return true
    }
}

@UnstableApi
internal class MultiviewControls(
    val session: LiveMultiview<LiveTile>,
    private val store: LiveTvStore? = null,
    private val delayed: () -> Boolean = { false },
    private val primaryFromSports: () -> Boolean = { false },
    private val keepPlaying: () -> Boolean = { true },
    private val showLogos: () -> Boolean = { true },
    private val onStorageFailure: () -> Unit = {},
) {
    private val ok = GuidePress()
    val idle = MultiviewIdle()
    private var panel by mutableStateOf<Panel?>(null)
    private var incoming by mutableStateOf<LiveTile?>(null)
    private class Replacement(val channel: LiveChannel, val fromSports: Boolean, val stillCurrent: (() -> Boolean)?)
    private var replacement by mutableStateOf<Replacement?>(null)
    private class Selection(val key: ChannelKey, val replacing: Boolean)
    private var selectNew by mutableStateOf<Selection?>(null)
    private var order by mutableStateOf(emptyList<ChannelKey>())
    // Track the third feed through admission, but keep the selected picture
    // and its sound when a pair becomes a Carousel.
    private val selectionTarget get() = selectNew?.takeUnless {
        preferCarousel == true && !it.replacing && order.size == 3
    }?.key
    private var expansion by mutableStateOf<ExpandedPicture?>(null)
    val expandedKey get() = expansion?.takeUnless { it.returning }?.channel?.key
    val expanded get() = expandedKey != null
    private var preferCarousel by mutableStateOf<Boolean?>(if (store == null) false else null)
    private var pair by mutableStateOf(if (store == null) TvMultiviewPair() else null)
    private val layoutWrites = Mutex()
    // Two presses before a frame can land on the same channel again.
    // Each press owns its own deadline, including those round trips.
    private class SoundMove(val key: ChannelKey) {
        val deadline = SystemClock.uptimeMillis() + 140L
    }
    private var pendingSound by mutableStateOf<SoundMove?>(null)
    // Replacing the original promotes a survivor to own playback. The new
    // channel then occupies the original's position as a secondary player.
    private var returnReplacement: ChannelKey? = null
    private var playlist by mutableStateOf<String?>(null)
    // Add and Replace share their own filters without moving the main guide.
    private val eventGuide by lazy(LazyThreadSafetyMode.NONE) { SportsGuideState() }
    private var events by mutableStateOf<EventPicker?>(null)
    private var refused by mutableStateOf<MultiviewProblem?>(null)
    private var restoreEvents by mutableStateOf(false)
    val browsingEvents get() = events != null
    val scoresProtected get() = delayed()

    private val origins = mutableMapOf<ChannelKey, MultiviewOrigin>()
    fun origin(key: ChannelKey) = origins[key]
    val inset: InsetCorner? get() {
        val choice = pair ?: return null
        if (!choice.pip || !active) return null
        // Keep the pair in place while a third picture awaits admission.
        val extras = expansion?.let { it.lineup.size - 1 }
            ?: if (checkingAddition) session.slots.count { it.tile != null }
            else session.slots.size + if (replacement != null) 1 else 0
        if (extras != 1) return null
        return (panel as? Panel.MoveInset)?.corner ?: choice.corner
    }
    val carousel get() = preferCarousel == true && when {
        expansion != null -> order.size >= 3
        // Reserve the outgoing primary's place across the composition in
        // which a survivor takes ownership, before the next tune starts.
        replacement != null -> session.slots.isNotEmpty()
        selectNew?.replacing == true -> session.slots.size >= 2
        // Only admitted players get a slot on screen. Leave the old center
        // audible while the new picture tunes in its real lower slot.
        else -> session.slots.count { it.tile != null } >= 2
    }
    // Don't rearrange the existing pictures just to check provider capacity.
    val checkingAddition get() = preferCarousel == true && selectNew?.replacing == false &&
        session.slots.any { it.channel.key == selectNew?.key && it.tile == null }
    val active get() = session.reserved != null || replacement != null || expansion != null
    private val issue get() = if (expansion == null) session.problem ?: refused else null
    val modal get() = panel != null || issue != null

    fun open() {
        playlist = null
        panel = Panel.Add
    }

    fun back() {
        if (events != null && refused == null && session.problem == null) {
            events = null
            restoreEvents = true
        } else dismiss()
    }

    fun dismiss() {
        events = null
        refused = null
        restoreEvents = false
        panel = null
        session.clearProblem()
        ok.cancel()
    }

    fun exit() {
        dismiss()
        idle.reset()
        expansion = null
        pendingSound = null
        returnReplacement = null
        session.remove()
        replacement = null
        selectNew = null
        order = emptyList()
        origins.clear()
    }

    fun dispose() {
        exit()
        incoming?.close()
        incoming = null
    }

    private fun channels(primary: LiveChannel): List<LiveChannel> =
        (listOfNotNull(primary, replacement?.channel) + session.slots.map { it.channel }).sortedBy {
            order.indexOf(it.key).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE
        }

    private fun tile(key: ChannelKey) = session.slots.find { it.channel.key == key }?.tile

    private fun selected(primary: LiveChannel): LiveChannel {
        if (incoming?.channel?.key == primary.key) return primary
        // Use the new center on the first frame, before Panels commits sound.
        if (incoming == null && carousel) selectionTarget?.let(::tile)?.takeIf { it.ready }?.let { return it.channel }
        pendingSound?.key?.let { key ->
            if (key == primary.key) return primary
            tile(key)?.let { return it.channel }
        }
        return session.slots.firstOrNull { it.tile?.selected == true }?.channel ?: primary
    }

    private fun listen(primary: LiveChannel, target: ChannelKey) {
        val rotation = pendingSound?.key == target && carousel
        pendingSound = null
        if (target == primary.key) session.slots.firstNotNullOfOrNull { it.tile }?.select(false)
        else tile(target)?.select(true, carousel = rotation)
    }

    private fun survivor(primary: LiveChannel, lost: ChannelKey): LiveChannel? {
        val items = channels(primary)
        val available = items.filter { channel ->
            channel.key != lost && (channel.key == primary.key || tile(channel.key)?.usable() == true)
        }
        val key = carouselSurvivor(items.map { it.key }, selected(primary).key, available.map { it.key })
        return available.find { it.key == key }
    }

    private fun LiveTile.usable() = ready && !player.isReleased && player.playerError == null &&
        player.playbackState != Player.STATE_ENDED

    // A scheduled writer takes only the required subscription slot. Promote a surviving
    // picture, even in Standard layout, when the primary is the only matching channel.
    fun releaseForRecording(primary: LiveChannel, key: ChannelKey, tune: (LiveChannel) -> Unit): Boolean {
        if (key == primary.key) {
            val survivor = survivor(primary, key) ?: return false
            promoteSurvivor(primary, survivor, tune)
            return true
        }
        losingExtra(primary, key)
        session.removeOne(key)
        dismiss()
        return true
    }

    // Select a successor before the failed player's audio renderer goes
    // away. Otherwise the audio owner would briefly return to the primary.
    fun losingExtra(primary: LiveChannel, key: ChannelKey) {
        if (expansion?.channel?.key == key) expansion = null
        if (carousel && (selected(primary).key == key || pendingSound != null)) {
            survivor(primary, key)?.let { listen(primary, it.key) }
        }
    }

    // Only a terminal player event comes here. Normal buffering must never
    // rotate a picture, and Standard keeps its bounded reconnect policy.
    fun losingPrimary(primary: LiveChannel, tune: (LiveChannel) -> Unit, problem: MultiviewProblem?): Boolean {
        // An ending callback from the outgoing player must not start a
        // reconnect while a new primary is waiting for its lifecycle effect.
        if (incoming != null) return true
        val visit = expansion
        if (visit == null && !carousel) return false
        val next = survivor(primary, primary.key) ?: run {
            // A provider check for the old player cannot continue through a
            // primary reconnect. Leave recovery in charge of the only feed.
            if (visit?.returning == true) exit()
            return false
        }
        promoteSurvivor(primary, next, tune, problem ?: MultiviewProblem.Playback)
        return true
    }

    private fun promoteSurvivor(
        primary: LiveChannel,
        next: LiveChannel,
        tune: (LiveChannel) -> Unit,
        problem: MultiviewProblem? = null,
    ) {
        val visit = expansion
        // An outstanding account check captures the old primary. Once open,
        // even a tile awaiting its first frame belongs to the surviving group.
        session.slots.filter { it.tile == null }.forEach { session.removeOne(it.channel.key) }
        if (visit != null && next.key == visit.channel.key) {
            // The background owner left. Keep the selected picture and its Back destination.
            promoteExpanded(primary, visit, tune, keepOthers = true)
        } else {
            expansion = null
            promote(next, tune, keepOthers = true)
            // A deliberate handoff to a recording has no playback error to report.
            refused = problem
        }
    }

    fun leave(tune: (LiveChannel) -> Unit) {
        val visit = expansion
        if (visit != null && !visit.returning) {
            ok.cancel()
            session.clearProblem()
            // A release can be between promotion and claim when Back arrives.
            if (incoming == null && session.slots.size == visit.lineup.size - 1) expansion = null
            else visit.returning = true
            return
        }
        if (incoming != null) return
        // A second Back can arrive after the original picture has returned
        // but while a different subscription check is still pending.
        expansion = null
        val replacement = returnReplacement?.let(::tile)
        if (replacement?.usable() == true) promote(replacement.channel, tune, keepOthers = false)
        else exit()
    }

    fun pictures(engine: ExoPlayer?, primary: LiveChannel, sources: MultiviewSources?): List<MultiviewPicture> {
        if (!active) return listOf(MultiviewPicture(engine, primary, selected = true, loading = false, source = null))
        val items = expansion?.takeIf { it.returning }?.lineup ?: channels(primary)
        val center = expansion?.channel?.key?.takeIf { key -> items.any { it.key == key } } ?: selected(primary).key
        return items.mapNotNull { channel ->
            val original = channel.key == primary.key
            val extra = tile(channel.key)
            if (!original && extra == null && checkingAddition) return@mapNotNull null
            val source = sources?.takeIf { it.keys.size > 1 }?.name(channel.playlist)
            MultiviewPicture(if (original) engine else extra?.player, channel, channel.key == center,
                !original && extra?.ready != true, source)
        }
    }

    // Position and audio selection are independent of ownership of the original
    // player. Swapping positions never retunes or transfers a channel.
    private fun swap(items: List<LiveChannel>, first: Int, second: Int) {
        order = items.map { it.key }.toMutableList().apply {
            this[first] = items[second].key
            this[second] = items[first].key
        }
        dismiss()
    }

    private fun promote(
        channel: LiveChannel,
        tune: (LiveChannel) -> Unit,
        keepOthers: Boolean,
        change: Replacement? = null,
    ) {
        if (incoming != null) return
        val tile = session.takeExtra(channel.key, keepOthers = true) ?: return
        // Freeze audio ownership before releasing a different audible tile.
        // Otherwise closing it would re-enable the outgoing primary.
        tile.detach()
        if (!keepOthers) session.remove()
        dismiss()
        pendingSound = null
        incoming = tile
        replacement = change
        tune(tile.channel)
    }

    private fun expand(primary: LiveChannel, tune: (LiveChannel) -> Unit) {
        val current = selected(primary)
        val lineup = channels(primary)
        if (lineup.size < 2 || session.slots.any { it.tile?.usable() != true }) return dismiss()
        val sports = buildSet {
            if (primaryFromSports()) add(primary.key)
            for (slot in session.slots) if (slot.fromSports) add(slot.channel.key)
        }
        dismiss()
        idle.reset()
        // The first decoded Carousel frame can precede the sound effect in Panels.
        if (pendingSound != null || selectNew != null) listen(primary, current.key)
        selectNew = null
        order = lineup.map { it.key }
        val visit = ExpandedPicture(current, lineup, sports, keepPlaying())
        expansion = visit
        if (visit.deadline == null) releaseBackground(primary, visit, tune)
    }

    private fun releaseBackground(primary: LiveChannel, visit: ExpandedPicture, tune: (LiveChannel) -> Unit) {
        // The original owner can fail just before the deadline. The selected
        // tile is already out of the session even before the next composition.
        if (tile(visit.channel.key) == null) session.remove()
        else promoteExpanded(primary, visit, tune, keepOthers = false)
    }

    private fun promoteExpanded(
        primary: LiveChannel,
        visit: ExpandedPicture,
        tune: (LiveChannel) -> Unit,
        keepOthers: Boolean,
    ) {
        // A subsequent Back from the restored layout still exits to the original picture.
        returnReplacement = (returnReplacement ?: primary.key).takeUnless { it == visit.channel.key }
        promote(visit.channel, tune, keepOthers)
    }

    private suspend fun restorePictures(visit: ExpandedPicture, primary: ChannelKey) {
        // Admission is serialized. Give each subscription its own chance even
        // when an earlier one is unavailable. Keep the first refusal with the
        // correct playlist for the Connection limit action.
        var failure: MultiviewProblem? = null
        for (channel in visit.lineup) {
            if (expansion !== visit || incoming != null) return
            if (channel.key == primary || tile(channel.key) != null) continue
            session.add(channel, afterPromotion = true, fromSports = channel.key in visit.sports)
            snapshotFlow { session.slots.none { it.tile == null } }.first { it }
            if (expansion !== visit || incoming != null) return
            if (session.problem != null && failure == null) {
                failure = session.problem
                playlist = channel.playlist
            }
        }
        session.clearProblem()
        refused = failure
        expansion = null
    }

    fun incomingPlayer(key: ChannelKey): ExoPlayer? =
        incoming?.takeIf { it.channel.key == key && it.usable() }?.player

    fun claim(key: ChannelKey): PromotedChannel? {
        val tile = incoming ?: run {
            // A fresh tune can replace an owner without a normal promotion.
            val visit = expansion
            if (visit != null && (visit.returning || visit.channel.key != key)) exit()
            return null
        }
        incoming = null
        if (tile.channel.key != key || tile.player.playerError != null || tile.player.playbackState == Player.STATE_ENDED) {
            tile.close()
            exit()
            return null
        }
        return tile.promote()
    }

    fun onPromoted() {
        val next = replacement ?: return
        replacement = null
        session.add(next.channel, afterPromotion = true, fromSports = next.fromSports, stillCurrent = next.stillCurrent)
    }

    fun handle(key: KeyEvent, primary: LiveChannel, tune: (LiveChannel) -> Unit): Boolean {
        if (!active && !modal) return false
        val visit = expansion
        if (visit != null) {
            // The ordinary controls belong to the original tune, which may
            // be off screen. Hold OK again to keep only the visible picture.
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BUTTON_A -> if (!visit.returning && incoming == null) {
                    ok.handle(key, { visit.hints++ }) {
                        expansion = null
                        if (visit.channel.key == primary.key) exit()
                        else promote(visit.channel, tune, keepOthers = false)
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN,
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_INFO -> if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) visit.hints++
                else -> return false
            }
            return true
        }
        if (active && !modal && idle.consume(key)) return true
        if (key.keyCode == KeyEvent.KEYCODE_BACK) return false
        val move = panel as? Panel.MoveInset
        if (move != null && inset != null && session.problem == null) {
            fun confirm() {
                move.confirm(move.corner)
                dismiss()
            }
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> ok.handle(key, ::confirm, ::confirm)
                else -> if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) move.corner = move.corner.move(key.keyCode)
            }
            return true
        }
        if (modal || incoming != null || replacement != null || session.slots.any { it.tile?.ready != true }) return true
        when (key.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                    val items = channels(primary)
                    val index = items.indexOfFirst { it.key == selected(primary).key }
                    val next = if (carousel) carouselNeighbor(items.size, index, key.keyCode)
                        else multiviewNeighbor(items.size, index, key.keyCode, inset)
                    if (next != index) {
                        if (carousel) {
                            // A direction on the new tile's first frame wins
                            // over its still-pending automatic sound change.
                            selectNew = null
                            pendingSound = SoundMove(items[next].key)
                        } else listen(primary, items[next].key)
                    }
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                ok.handle(key, {
                    pendingSound?.let { listen(primary, it.key) }
                    panel = Panel.Actions
                }, { expand(primary, tune) })
        }
        return true
    }

    @Composable
    fun Panels(primary: LiveChannel, sources: MultiviewSources, tune: (LiveChannel) -> Unit) {
        val latestSources by rememberUpdatedState(sources)
        val problem = issue
        val pending = selectNew?.key?.let(::tile)
        val slots = session.slots
        val scope = rememberCoroutineScope()
        // Start reading when the picker opens so the first pair uses the saved layout.
        if ((panel == Panel.Add || active) && pair == null && store != null) {
            LaunchedEffect(this@MultiviewControls) {
                pair = try {
                    store.tvMultiviewPair()
                } catch (_: LiveTvStorageFailure) {
                    onStorageFailure()
                    TvMultiviewPair()
                }
            }
        }
        if (active && preferCarousel == null && store != null) {
            LaunchedEffect(this@MultiviewControls) {
                preferCarousel = try {
                    store.tvMultiviewCarousel()
                } catch (_: LiveTvStorageFailure) {
                    onStorageFailure()
                    false
                }
            }
        }
        // Focus moves on key-down. Commit only the latest audio destination
        // during the glide, so a fast reversal never plays the middle feed.
        val target = pendingSound
        if (target != null) LaunchedEffect(target, primary.key) {
            delay(target.deadline - SystemClock.uptimeMillis())
            if (pendingSound === target) listen(primary, target.key)
        }
        idle.Track(active && !modal && expansion == null)
        val visit = expansion
        if (visit != null) ExpandedPlayback(visit, primary, sources, tune)
        LaunchedEffect(slots, pending?.ready, active, problem, replacement, primary.key, incoming, visit) {
            if (expansion != null) return@LaunchedEffect
            // A promotion can finish between composition and this effect.
            // Read both sides of the handoff from the same snapshot.
            val remaining = session.slots.map { it.channel.key } + listOfNotNull(replacement?.channel?.key)
            origins.keys.retainAll(remaining)
            if (returnReplacement !in remaining) returnReplacement = null
            if (!active) {
                pendingSound = null
                order = emptyList()
                ok.cancel()
                if (panel == Panel.Actions || panel == Panel.Change || panel == Panel.Swap || panel is Panel.MoveInset) panel = null
            }
            if (problem != null || panel == null) events = null
            // A different picture can fail while a replacement waits for
            // release. Keep the accepted selection until its own slot leaves.
            val requested = selectNew?.key
            if (requested == null || !active || requested !in remaining) selectNew = null
            else if (incoming == null && tile(requested)?.ready == true) {
                selectionTarget?.let { listen(primary, it) }
                selectNew = null
            }
        }
        // The initial picker precedes the first tile. Keep its choices through Add,
        // Change and temporary full screen, then forget them on return to one channel.
        val groupChoices = remember(this, active || modal) { mutableStateMapOf<String, GroupChoice>() }
        val source = playlist ?: primary.playlist
        val picking = panel == Panel.Add || panel == Panel.Change
        DisposableEffect(if (picking) source else null) {
            if (picking) sources.load(source)
            onDispose { if (picking) sources.load(null) }
        }
        val limit = {
            session.clearProblem()
            refused = null
            panel = Panel.Limit
        }
        if (problem != null) {
            MultiviewIssue(problem, limit, ::dismiss)
            return
        }
        if (panel == null) return
        // Preserve ordering even on immediate exit or a rapid second toggle.
        fun saveLayout(write: suspend LiveTvStore.() -> Unit) {
            if (store == null) return
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    try {
                        layoutWrites.withLock { store.write() }
                    } catch (_: LiveTvStorageFailure) {
                        onStorageFailure()
                    }
                }
            }
        }
        fun choosePair(value: TvMultiviewPair) {
            pair = value
            saveLayout { saveTvMultiviewPair(value) }
        }
        val hidden = sources.hideSportsScores() || scoresProtected
        val fallback = stringResource(CommonR.string.sports_channel_fallback)
        val items = channels(primary)
        val current = selected(primary)
        val index = items.indexOfFirst { it.key == current.key }
        val others = items.filterNot { it.key == current.key }
        fun sameAccount(key: String) = items.filter {
            sources.subscription(it.playlist) == sources.subscription(key)
        }
        val customNames = LocalLiveNames.current?.byPlaylist.orEmpty()
        fun label(channel: LiveChannel): LiveChannel {
            val display = channel.sportsDisplayName(hidden, fallback, customNames)
            val suffix = if (sources.keys.size == 1) "" else " · " + sources.name(channel.playlist)
            val name = if (display.endsWith(suffix)) display else display + suffix
            return channel.copy(name = name, originalName = channel.providerName.takeIf { it != name })
        }
        when (panel) {
            Panel.Actions -> if (others.isNotEmpty()) {
                val layout = pair?.takeIf { items.size == 2 }
                val available = sources.keys.filter { sameAccount(it).size < (sources.cap(it) ?: 4) }
                MultiviewActions(label(current),
                    onExpand = { expand(primary, tune) },
                    onChange = {
                        playlist = current.playlist
                        panel = Panel.Change
                    },
                    onRemove = {
                        dismiss()
                        val successor = if (carousel) survivor(primary, current.key) else null
                        order = others.map { it.key }
                        if (current.key == primary.key) promote(successor ?: others.first(), tune, keepOthers = true)
                        else {
                            successor?.let { listen(primary, it.key) }
                            session.removeOne(current.key)
                        }
                    },
                    onDismiss = ::dismiss,
                    onAdd = if (items.size < 4) ({
                        when {
                            !session.roomForMore() -> refused = MultiviewProblem.Resources
                            available.isEmpty() -> refused = MultiviewProblem.Full
                            else -> {
                                playlist = current.playlist.takeIf { it in available } ?: available.first()
                                panel = Panel.Add
                            }
                        }
                    }) else null,
                    onTogglePip = if (layout != null) ({
                        choosePair(layout.copy(pip = !layout.pip))
                        dismiss()
                    }) else null,
                    pip = layout?.pip == true,
                    onMoveInset = if (layout?.pip == true) ({
                        panel = Panel.MoveInset(layout.corner) { choosePair(layout.copy(corner = it)) }
                    }) else null,
                    carousel = carousel,
                    onToggleCarousel = if (items.size in 3..4 && preferCarousel != null) ({
                        val enabled = !carousel
                        preferCarousel = enabled
                        dismiss()
                        saveLayout { saveTvMultiviewCarousel(enabled) }
                    }) else null,
                    onSwap = { if (items.size == 2) swap(items, 0, 1) else panel = Panel.Swap },
                )
            }
            is Panel.MoveInset -> inset?.let { MoveInsetHints(it) }
            Panel.Swap -> if (others.isNotEmpty()) {
                MultiviewSwap(items.map(::label), index, { swap(items, index, it) }, ::dismiss)
            }
            Panel.Add, Panel.Change -> {
                val lineup = sources.lineup(source)
                val same = sameAccount(source)
                val changing = panel == Panel.Change
                val playing = same.mapTo(mutableSetOf()) { ChannelKey(source, it.id) }
                fun select(next: LiveChannel, origin: MultiviewOrigin? = null) {
                    val fromSports = events != null
                    val check = if (fromSports) sources.sportsCheck(next) { latestSources } else null
                    dismiss()
                    if (changing) {
                        val successor = if (carousel) survivor(primary, current.key) else null
                        fun replacePosition() {
                            if (current.key == returnReplacement ||
                                (carousel && returnReplacement == null && current.key == primary.key)) {
                                returnReplacement = next.key
                            }
                            order = items.map { if (it.key == current.key) next.key else it.key }
                            selectNew = Selection(next.key, replacing = true)
                        }
                        if (current.key == primary.key) {
                            replacePosition()
                            promote(successor ?: others.first(), tune, keepOthers = true, change = Replacement(next, fromSports, check))
                        } else session.add(next, replaceKey = current.key, fromSports = fromSports,
                            beforeReplace = {
                                replacePosition()
                                successor?.let { listen(primary, it.key) }
                            }, stillCurrent = check)
                    } else {
                        order = items.map { it.key } + next.key
                        if (active) selectNew = Selection(next.key, replacing = false)
                        session.add(next, fromSports = fromSports, stillCurrent = check)
                    }
                    if (origin != null && (replacement?.channel?.key == next.key ||
                            session.slots.any { it.channel.key == next.key })) {
                        origins[next.key] = origin
                    }
                }
                val initial = origins[current.key]?.takeIf { source == current.playlist }
                val guide = sources.guide(source)
                val page = multiviewGroupPage(guide, store, lineup, playing, initial,
                    groupChoices[source], { groupChoices[source] = it }, sources.hiddenChannels, ::select)
                val picker = events
                if (picker != null) {
                    val locked = scoresProtected
                    SideEffect { eventGuide.protectScores(locked) }
                    val room = remember(items, changing) { changing || session.roomForMore() }
                    fun refusal(channel: LiveChannel, lineup: List<LiveChannel>, hasRoom: Boolean): MultiviewProblem? {
                        if (picker.replacing != selected(primary).key.takeIf { changing }) return MultiviewProblem.NotReady
                        if (session.slots.any { it.tile?.ready != true }) return MultiviewProblem.Busy
                        return sources.sportsProblem(channel, lineup, picker.replacing)
                            ?: MultiviewProblem.Resources.takeUnless { hasRoom }
                    }
                    MultiviewSportsDialog(eventGuide, sources.sportsSources, showLogos(), ::back,
                        hiddenChannels = sources.hiddenChannels,
                        unavailable = { channel -> refusal(channel, items, room)?.sportsHint() },
                    ) { channel ->
                        // A guide check is asynchronous. Never release a tile if
                        // the target or subscription changed during that check.
                        if (events !== picker || session.problem != null) return@MultiviewSportsDialog
                        val reason = refusal(channel, channels(primary), changing || session.roomForMore())
                        if (reason != null) {
                            refused = reason
                            return@MultiviewSportsDialog
                        }
                        playlist = channel.playlist
                        select(channel)
                    }
                    return
                }
                MultiviewPicker(page.channels, lineup.favorites, lineup.recent,
                    playing, changing, sources.verified(source),
                    onSelect = { select(it) },
                    onLimit = limit,
                    onDismiss = ::dismiss,
                    playlists = sources.keys.map(sources::name),
                    playlistIndex = sources.keys.indexOf(source),
                    favoritesName = customNames[source]?.groups?.get("favorites"),
                    onPlaylist = { playlist = sources.keys[it] },
                    loading = page.loading,
                    groups = page.groups,
                    allowLimit = !changing && same.size < 2,
                    onLiveEvents = {
                        eventGuide.closeDetails()
                        eventGuide.protectScores(scoresProtected)
                        events = EventPicker(current.key.takeIf { changing })
                    },
                    restoreEvents = restoreEvents,
                    hideScores = hidden,
                    schedules = guide.schedules,
                )
            }
            Panel.Limit -> Limit(sources, source)
            null -> Unit
        }
    }

    @Composable
    private fun ExpandedPlayback(
        visit: ExpandedPicture,
        primary: LiveChannel,
        sources: MultiviewSources,
        tune: (LiveChannel) -> Unit,
    ) {
        if (visit.returning) {
            if (incoming == null) LaunchedEffect(visit, primary.key) { restorePictures(visit, primary.key) }
            return
        }
        val latestPrimary by rememberUpdatedState(primary)
        val latestTune by rememberUpdatedState(tune)
        if (visit.deadline != null) LaunchedEffect(visit) {
            delay(visit.deadline - SystemClock.uptimeMillis())
            if (expansion !== visit || visit.returning) return@LaunchedEffect
            releaseBackground(latestPrimary, visit, latestTune)
        }
        if (visit.hints != 0) {
            LaunchedEffect(visit, visit.hints) {
                delay(4_000)
                visit.hints = 0
            }
            ExpandedPictureHints(visit.channel,
                sources.takeIf { it.keys.size > 1 }?.name(visit.channel.playlist),
                sources.hideSportsScores() || scoresProtected)
        }
    }

    @Composable
    private fun Limit(sources: MultiviewSources, source: String) {
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        MultiviewLimit(sources.verified(source), onSave = { value ->
            if (!saving) {
                saving = true
                scope.launch {
                    try {
                        sources.saveLimit(source, value)
                        if (panel == Panel.Limit) panel = Panel.Add
                    } catch (_: LiveTvStorageFailure) {
                        session.saveFailed()
                    } finally {
                        saving = false
                    }
                }
            }
        }, onDismiss = ::dismiss)
    }
}
