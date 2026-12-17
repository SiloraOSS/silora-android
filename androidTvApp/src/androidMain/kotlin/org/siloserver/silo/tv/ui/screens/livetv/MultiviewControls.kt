package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.runtime.*
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.launch

internal class MultiviewLineup(
    val group: List<LiveChannel>,
    val favorites: List<LiveChannel>,
    val recent: List<LiveChannel>,
    val saveLimit: suspend (Int?) -> Unit,
)

private enum class Panel { Add, Actions, Change, Limit }

@UnstableApi
internal class MultiviewControls(val session: LiveMultiview<LiveTile>) {
    private val ok = GuidePress()
    private var panel by mutableStateOf<Panel?>(null)
    private var incoming: LiveTile? = null
    private var replacement by mutableStateOf<LiveChannel?>(null)
    private var selectNew = false
    var reversed by mutableStateOf(false)
        private set
    val active get() = session.reserved != null || replacement != null
    val modal get() = panel != null || session.problem != null

    fun open() { panel = Panel.Add }

    fun dismiss() {
        panel = null
        session.clearProblem()
        ok.cancel()
    }

    fun exit() {
        dismiss()
        session.remove()
        replacement = null
        selectNew = false
        reversed = false
    }

    fun dispose() {
        exit()
        incoming?.close()
        incoming = null
    }

    // The host changes its tune synchronously. Only one lifecycle may own a
    // player at a time. Take over its open source once the old owner is gone.
    private fun expand(extra: Boolean, tune: (LiveChannel) -> Unit, change: LiveChannel? = null) {
        if (!extra) return exit()
        val tile = session.takeExtra() ?: return
        dismiss()
        tile.detach()
        incoming = tile
        replacement = change
        reversed = change != null && !reversed
        tune(tile.channel)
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
        session.add(next, afterPromotion = true)
    }

    fun handle(key: KeyEvent, tune: (LiveChannel) -> Unit): Boolean {
        if (!active && !modal) return false
        if (key.keyCode == KeyEvent.KEYCODE_BACK) return false
        val tile = session.extra
        if (modal || tile?.ready != true) return true
        when (key.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (key.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) {
                    tile.select((key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != reversed)
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                ok.handle(key, { panel = Panel.Actions }, { expand(tile.selected, tune) })
        }
        return true
    }

    @Composable
    fun Panels(
        primary: LiveChannel,
        lineup: () -> MultiviewLineup,
        verified: Int?,
        tune: (LiveChannel) -> Unit,
    ) {
        val tile = session.extra
        val problem = session.problem
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        LaunchedEffect(tile, tile?.ready, active, problem) {
            if (!active) {
                reversed = false
                selectNew = false
                ok.cancel()
                if (panel == Panel.Actions || panel == Panel.Change) panel = null
            } else if (tile?.ready == true && selectNew) {
                tile.select(true)
                selectNew = false
            }
        }
        val limit = {
            session.clearProblem()
            panel = Panel.Limit
        }
        if (problem != null) {
            MultiviewIssue(problem, limit, ::dismiss)
            return
        }
        when (panel) {
            Panel.Actions -> if (tile != null) {
                MultiviewActions(if (tile.selected) tile.channel else primary,
                    onExpand = { expand(tile.selected, tune) },
                    onChange = { panel = Panel.Change },
                    onRemove = { expand(!tile.selected, tune) },
                    onDismiss = ::dismiss,
                )
            }
            Panel.Add, Panel.Change -> {
                val channels = remember(primary.key, panel) { lineup() }
                MultiviewPicker(channels.group, channels.favorites, channels.recent,
                    setOfNotNull(primary.key, session.reserved), tile != null, verified,
                    onSelect = { next ->
                        dismiss()
                        selectNew = tile != null
                        if (tile != null && !tile.selected) expand(true, tune, next)
                        else session.add(next, replace = tile != null)
                    },
                    onLimit = limit,
                    onDismiss = ::dismiss,
                )
            }
            Panel.Limit -> MultiviewLimit(verified, onSave = { value ->
                if (!saving) {
                    saving = true
                    val channels = lineup()
                    scope.launch {
                        try {
                            channels.saveLimit(value)
                            session.setVerifiedLimit(value)
                            if (panel == Panel.Limit) panel = if (session.extra == null) Panel.Add else Panel.Change
                        } catch (_: LiveTvStorageFailure) {
                            session.remove(MultiviewProblem.SavingLimit)
                        } finally {
                            saving = false
                        }
                    }
                }
            }, onDismiss = ::dismiss)
            null -> Unit
        }
    }
}
