package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.LiveChannel

// Layout keys are playlist-local. A provider row keeps its owner even in All Playlists.
internal data class PhoneGroup(
    val playlist: String?,
    val key: String,
    val entry: PhonePlaylistGroup? = null,
) {
    val browseKey get() = entry?.browseKey ?: key
}

internal class PhoneChannelGroups(
    playlists: Map<String, List<PhonePlaylistGroup>>,
    private val layouts: Map<String?, ChannelGroupLayout>,
) {
    fun layout(key: String?) = layouts[key] ?: ChannelGroupLayout()

    // Keep the phone's default shortcut order, using the same saved keys as TV.
    val sections = buildMap<String?, List<PhoneGroup>> {
        fun section(key: String?, entries: List<PhonePlaylistGroup>) {
            put(key, buildList {
                add(PhoneGroup(key, AllChannels))
                add(PhoneGroup(key, FavoriteChannels))
                for (entry in entries) add(PhoneGroup(key, "group-${entry.group.id}", entry))
            })
        }
        section(null, emptyList())
        for ((key, entries) in playlists) section(key, entries)
    }
    private val visible = sections.mapValues { (key, rows) ->
        val layout = layout(key)
        layout.arrange(rows, PhoneGroup::key).filterNot { it.key in layout.hidden }
    }
    private val combined = buildList {
        addAll(visible.getValue(null))
        for (section in visible.values) section.filterTo(this) { it.entry != null }
    }

    fun rows(key: String?) = if (key == null) combined else visible[key].orEmpty()

    fun hasHiddenGroups(key: String?) = if (key == null) layouts.values.any { it.hidden.isNotEmpty() }
        else layout(key).hidden.isNotEmpty()

    fun returnGroup(channel: LiveChannel): String? {
        if (AllChannels !in layout(channel.playlist).hidden) return AllChannels
        val id = channel.groupId ?: return null
        return rows(channel.playlist).firstOrNull { it.key == "group-$id" }?.browseKey
    }
}

/** An edit uses a stable snapshot even if the provider refreshes while a finger is down. */
internal class PhoneGroupDraft(
    private val defaults: List<PhoneGroup>,
    private val original: ChannelGroupLayout,
) {
    private val initial = original.arrange(defaults, PhoneGroup::key)
    val rows = initial.toMutableStateList()
    var hidden by mutableStateOf(original.hidden)
        private set
    private var reset by mutableStateOf(false)

    fun toggle(key: String) {
        hidden = if (key in hidden) hidden - key else hidden + key
    }

    fun setAllVisible(show: Boolean) {
        val keys = rows.mapTo(mutableSetOf()) { it.key }
        hidden = if (show) hidden - keys else hidden + keys
    }

    fun move(from: Int, to: Int) {
        if (from != to && from in rows.indices && to in rows.indices) rows.add(to, rows.removeAt(from))
    }

    fun resetOrder() {
        rows.clear()
        rows.addAll(defaults)
        reset = true
    }

    fun result(): ChannelGroupLayout {
        val base = if (reset) original.copy(order = emptyList()) else original
        val baseline = if (reset) defaults else initial
        val ordered = if (rows.toList() == baseline) base else base.reordered(rows.map { it.key })
        return ordered.copy(hidden = hidden)
    }
}

// Clear only hidden bookmarks. A group missing during a partial refresh may still come back.
internal fun GuideBrowseState.withoutHiddenGroups(layouts: Map<String?, ChannelGroupLayout>): GuideBrowseState =
    copy(positions = positions.mapValues { (playlist, position) ->
        val group = position.group ?: return@mapValues position
        val owner = group.substringBefore(':', playlist).ifEmpty { null }
        val key = if (':' in group) "group-${group.substringAfter(':')}" else group
        if (key in layouts[owner]?.hidden.orEmpty()) position.copy(group = null, channelIndex = 0, channelOffset = 0)
        else position
    })
