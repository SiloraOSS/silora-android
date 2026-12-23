package org.siloserver.silo.common.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** Only labels live here. Catalogs, player keys, guide assignments and sports matching keep provider data. */
@Serializable
data class LiveNameOverrides(
    val channels: Map<Long, String> = emptyMap(),
    val groups: Map<String, String> = emptyMap(),
) {
    internal fun validate(combined: Boolean) {
        require(channels.size <= 100_000 && groups.size <= 16_384)
        require(!combined || channels.isEmpty())
        require(channels.all { (id, value) -> id > 0 && validLiveName(value) })
        require(groups.all { (key, value) -> validGroupKey(key, combined) && validLiveName(value) })
    }

    override fun toString() = "LiveNameOverrides(redacted)"
}

private fun validLiveName(value: String) =
    value.length in 1..256 && value == value.trim() && value.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }

sealed class LiveNameTarget(val playlist: String?, val default: String) {
    abstract fun custom(names: LiveNameOverrides): String?
    internal abstract fun update(names: LiveNameOverrides, label: String?): LiveNameOverrides

    class Channel(channel: LiveChannel) : LiveNameTarget(channel.playlist, channel.name) {
        private val id = channel.id
        override fun custom(names: LiveNameOverrides) = names.channels[id]
        override fun update(names: LiveNameOverrides, label: String?) =
            names.copy(channels = if (label == null) names.channels - id else names.channels + (id to label))
    }

    class Group(playlist: String?, private val key: String, default: String) : LiveNameTarget(playlist, default) {
        override fun custom(names: LiveNameOverrides) = names.groups[key]
        override fun update(names: LiveNameOverrides, label: String?) =
            names.copy(groups = if (label == null) names.groups - key else names.groups + (key to label))
    }
}

/** A Live TV visit owns one snapshot. Saving a label must not rebuild the lineup or retune the player. */
class LiveNames(private val store: LiveTvStore) {
    var byPlaylist by mutableStateOf(emptyMap<String?, LiveNameOverrides>())
        private set

    suspend fun load(playlists: Set<String>) {
        byPlaylist = store.customNames(playlists)
    }

    suspend fun save(target: LiveNameTarget, label: String?) {
        val updated = store.rename(target, label)
        byPlaylist = byPlaylist + (target.playlist to updated)
    }
}

val LocalLiveNames = staticCompositionLocalOf<LiveNames?> { null }

@Composable
fun liveNamesFor(playlist: String?): LiveNameOverrides =
    LocalLiveNames.current?.byPlaylist?.get(playlist) ?: NoOverrides

private val NoOverrides = LiveNameOverrides()

val LiveChannel.displayName: String
    @Composable get() = liveNamesFor(playlist).channels[id] ?: name

/** The editor holds the original target even if the provider refreshes under the dialog. */
class LiveNameEditor internal constructor(
    private val names: LiveNames,
    private val target: LiveNameTarget,
    private val scope: CoroutineScope,
    private val close: () -> Unit,
) {
    val default = target.default
    private val custom = names.byPlaylist[target.playlist]?.let(target::custom)
    private val initial = custom ?: default
    var input by mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length)))
    private val value get() = input.text.trim()
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    val invalid get() = !validLiveName(value)
    val canSave get() = !busy && !invalid && value != initial
    val canRestore get() = custom != null

    fun dismiss() { if (!busy) close() }
    fun restore() { if (canRestore && !busy) write(null) }
    fun save() { if (canSave) write(value.takeUnless { it == default }) }

    private fun write(label: String?) {
        busy = true
        failed = false
        scope.launch {
            try {
                names.save(target, label)
                close()
            } catch (_: LiveTvStorageFailure) {
                failed = true
                busy = false
            }
        }
    }
}

@Composable
fun rememberLiveNameEditor(target: LiveNameTarget, close: () -> Unit): LiveNameEditor {
    val names = checkNotNull(LocalLiveNames.current)
    val scope = rememberCoroutineScope()
    return remember(names) { LiveNameEditor(names, target, scope, close) }
}
