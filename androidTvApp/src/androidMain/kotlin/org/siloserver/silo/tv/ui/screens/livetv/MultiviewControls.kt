package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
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
import org.siloserver.silo.common.livetv.hideSportsScores
import org.siloserver.silo.common.livetv.sportsCheck
import org.siloserver.silo.common.livetv.sportsDisplayName
import org.siloserver.silo.common.livetv.sportsProblem

private enum class Panel { Add, Actions, Change, Limit, Swap }

private class EventPicker(val replacing: ChannelKey?)

internal const val MULTIVIEW_IDLE_MS = 30_000L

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
    private val showLogos: () -> Boolean = { true },
) {
    private val ok = GuidePress()
    val idle = MultiviewIdle()
    private var panel by mutableStateOf<Panel?>(null)
    private var incoming: LiveTile? = null
    private class Replacement(val channel: LiveChannel, val fromSports: Boolean, val stillCurrent: (() -> Boolean)?)
    private var replacement by mutableStateOf<Replacement?>(null)
    private var selectNew by mutableStateOf<ChannelKey?>(null)
    private var order by mutableStateOf(emptyList<ChannelKey>())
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
    var pip by mutableStateOf(false)
        private set
    val active get() = session.reserved != null || replacement != null
    val modal get() = panel != null || session.problem != null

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
        session.remove()
        replacement = null
        selectNew = null
        order = emptyList()
        origins.clear()
        pip = false
    }

    fun dispose() {
        exit()
        incoming?.close()
        incoming = null
    }

    private fun channels(primary: LiveChannel): List<LiveChannel> =
        (listOf(primary) + session.slots.map { it.channel }).sortedBy {
            order.indexOf(it.key).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE
        }

    private fun tile(key: ChannelKey) = session.slots.find { it.channel.key == key }?.tile

    private fun selected(primary: LiveChannel) =
        session.slots.firstOrNull { it.tile?.selected == true }?.channel ?: primary

    fun pictures(engine: ExoPlayer?, primary: LiveChannel, sources: MultiviewSources?): List<MultiviewPicture> {
        if (!active) return listOf(MultiviewPicture(engine, primary, selected = true, loading = false, source = null))
        val audible = selected(primary).key
        return channels(primary).map { channel ->
            val original = channel.key == primary.key
            val extra = tile(channel.key)
            val source = sources?.takeIf { it.keys.size > 1 }?.name(channel.playlist)
            MultiviewPicture(if (original) engine else extra?.player, channel, channel.key == audible,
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
        val tile = session.takeExtra(channel.key, keepOthers) ?: return
        dismiss()
        tile.detach()
        incoming = tile
        replacement = change
        tune(tile.channel)
    }

    private fun expand(primary: LiveChannel, tune: (LiveChannel) -> Unit) {
        val current = selected(primary)
        if (current.key == primary.key) exit() else promote(current, tune, keepOthers = false)
    }

    fun claim(key: ChannelKey): PromotedChannel? {
        val tile = incoming ?: return null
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
        if (active && !modal && idle.consume(key)) return true
        if (key.keyCode == KeyEvent.KEYCODE_BACK) return false
        if (modal || replacement != null || session.slots.any { it.tile?.ready != true }) return true
        when (key.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                    val items = channels(primary)
                    val index = items.indexOfFirst { it.key == selected(primary).key }
                    val next = multiviewNeighbor(items.size, index, key.keyCode, pip)
                    if (next != index) {
                        val target = items[next]
                        if (target.key == primary.key) session.extra?.select(false)
                        else tile(target.key)?.select(true)
                    }
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                ok.handle(key, { panel = Panel.Actions }, { expand(primary, tune) })
        }
        return true
    }

    @Composable
    fun Panels(primary: LiveChannel, sources: MultiviewSources, tune: (LiveChannel) -> Unit) {
        val latestSources by rememberUpdatedState(sources)
        val problem = session.problem ?: refused
        val pending = selectNew?.let(::tile)
        val slots = session.slots
        idle.Track(active && !modal)
        LaunchedEffect(slots, pending?.ready, active, problem, replacement) {
            val remaining = slots.map { it.channel.key } + listOfNotNull(replacement?.channel?.key)
            origins.keys.retainAll(remaining)
            if (slots.size > 1 || !active) pip = false
            if (!active) {
                order = emptyList()
                ok.cancel()
                if (panel == Panel.Actions || panel == Panel.Change || panel == Panel.Swap) panel = null
            }
            if (problem != null || panel == null) events = null
            if (problem != null || !active) selectNew = null
            else if (pending?.ready == true) {
                pending.select(true)
                selectNew = null
            }
        }
        val source = playlist ?: primary.playlist
        val picking = panel == Panel.Add || panel == Panel.Change
        DisposableEffect(if (picking) source else null) {
            if (picking) sources.load(source)
            onDispose { if (picking) sources.load(null) }
        }
        val limit = {
            session.clearProblem()
            panel = Panel.Limit
        }
        if (problem != null) {
            MultiviewIssue(problem, limit, ::dismiss)
            return
        }
        if (panel == null) return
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
                val available = sources.keys.filter { sameAccount(it).size < (sources.cap(it) ?: 4) }
                MultiviewActions(label(current),
                    onExpand = { expand(primary, tune) },
                    onChange = {
                        playlist = current.playlist
                        panel = Panel.Change
                    },
                    onRemove = {
                        dismiss()
                        order = others.map { it.key }
                        if (current.key == primary.key) promote(others.first(), tune, keepOthers = true)
                        else session.removeOne(current.key)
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
                    onTogglePip = if (items.size == 2) ({
                        pip = !pip
                        dismiss()
                    }) else null,
                    pip = pip,
                    onSwap = { if (items.size == 2) swap(items, 0, 1) else panel = Panel.Swap },
                )
            }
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
                        order = items.map { if (it.key == current.key) next.key else it.key }
                        selectNew = next.key
                        if (current.key == primary.key) {
                            promote(others.first(), tune, keepOthers = true, change = Replacement(next, fromSports, check))
                        } else session.add(next, replaceKey = current.key, fromSports = fromSports, stillCurrent = check)
                    } else {
                        order = items.map { it.key } + next.key
                        if (active) selectNew = next.key
                        session.add(next, fromSports = fromSports, stillCurrent = check)
                    }
                    if (origin != null && (replacement?.channel?.key == next.key ||
                            session.slots.any { it.channel.key == next.key })) {
                        origins[next.key] = origin
                    }
                }
                val initial = origins[current.key]?.takeIf { source == current.playlist }
                val page = multiviewGroupPage(sources.guide(source), store, lineup, playing, initial,
                    sources.hiddenChannels, ::select)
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
                )
            }
            Panel.Limit -> Limit(sources, source)
            null -> Unit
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
