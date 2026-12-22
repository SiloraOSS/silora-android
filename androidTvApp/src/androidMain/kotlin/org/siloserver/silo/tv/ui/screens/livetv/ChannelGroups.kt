package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.PlaylistGuide

internal sealed interface Category {
    val playlist: String?
    data class Favorites(override val playlist: String? = null) : Category
    data class All(override val playlist: String? = null) : Category
    data class Group(override val playlist: String, val group: LiveGroup) : Category
    data class Header(override val playlist: String, val name: String, val expanded: Boolean, val failed: Boolean) : Category
    data class Retry(override val playlist: String) : Category
    data object Empty : Category { override val playlist: String? = null }
    data object Playlists : Category { override val playlist: String? = null }
}

internal fun Category.key() = "${playlist ?: "global"}:${localKey()}"

internal fun Category.localKey() = when (this) {
    is Category.Header -> "header"
    is Category.Retry -> "retry"
    Category.Empty -> "empty"
    Category.Playlists -> "playlists"
    is Category.Favorites -> "favorites"
    is Category.All -> "all"
    is Category.Group -> "group-${group.id}"
}

// Keep the raw catalog intact for search, Sports Guide, channel surfing and Favorites.
// A null playlist is the combined section, gated by Show combined channel groups.
internal class ChannelGroups(
    private val sources: Map<String, PlaylistGuide>,
    private val layouts: Map<String?, ChannelGroupLayout>,
    combined: Boolean,
) {
    fun layout(playlist: String?) = layouts[playlist] ?: ChannelGroupLayout()

    val sections = buildMap<String?, List<Category>> {
        fun section(playlist: String?, groups: List<LiveGroup>) {
            val rows = buildList {
                add(Category.Favorites(playlist))
                add(Category.All(playlist))
                if (playlist != null) for (group in groups) add(Category.Group(playlist, group))
            }
            put(playlist, layout(playlist).arrange(rows, Category::localKey))
        }
        if (combined) section(null, emptyList())
        for ((key, source) in sources) section(key, source.groups.orEmpty())
    }
    private val visible = sections.mapValues { (key, rows) ->
        rows.filterNot { it.localKey() in layout(key).hidden }
    }
    private val byKey = visible.values.flatten().associateBy(Category::key)

    fun sidebar(expanded: Set<String>) = buildList {
        addAll(visible[null].orEmpty())
        add(Category.Playlists)
        for ((key, source) in sources) {
            val open = key in expanded
            add(Category.Header(key, source.playlist.name, open, source.groupsProblem != null))
            if (open) {
                if (source.groupsProblem != null) add(Category.Retry(key))
                addAll(visible[key].orEmpty())
            }
        }
    }

    fun shown(item: Category) = item.key() in byKey

    // A batch may have removed rows both above and below the cursor.
    fun focusAfterEdit(item: Category): Category {
        if (item is Category.Header || shown(item)) return item
        val rows = sections[item.playlist].orEmpty()
        val position = rows.indexOfFirst { it.key() == item.key() }
        return rows.drop(position + 1).firstOrNull(::shown)
            ?: visible[item.playlist]?.lastOrNull()
            ?: sources.getValue(item.playlist ?: sources.keys.first()).let {
                Category.Header(it.key, it.playlist.name, true, it.groupsProblem != null)
            }
    }

    // Never reselect a hidden group on startup, after a tune or when leaving full screen.
    // Prefer a visible list containing the tuned channel, then a visible neighbor.
    fun resolve(item: Category, anchor: ChannelKey?, favorites: Map<ChannelKey, String>?): Category {
        byKey[item.key()]?.let { return it }
        if (item is Category.Group && sources[item.playlist]?.groups == null &&
            item.localKey() !in layout(item.playlist).hidden) return item
        val playlist = anchor?.playlist ?: item.playlist ?: sources.keys.first()
        if (item.playlist == null && null !in sections) {
            val equivalent = when (item) {
                is Category.All -> Category.All(playlist)
                is Category.Favorites -> Category.Favorites(
                    if (favorites == null || anchor in favorites) playlist else favorites.keys.firstOrNull()?.playlist ?: playlist,
                )
                else -> null
            }
            if (equivalent != null && shown(equivalent)) return equivalent
        }
        if (anchor != null) {
            if (anchor in favorites.orEmpty()) {
                Category.Favorites(playlist).takeIf(::shown)?.let { return it }
                Category.Favorites().takeIf(::shown)?.let { return it }
            }
            val groupId = sources[playlist]?.catalog?.firstOrNull { it.id == anchor.id }?.groupId
            if (groupId != null) byKey["$playlist:group-$groupId"]?.let { return it }
            Category.All(playlist).takeIf(::shown)?.let { return it }
            Category.All().takeIf(::shown)?.let { return it }
        }
        return visible[item.playlist]?.firstOrNull() ?: visible[playlist]?.firstOrNull()
            ?: byKey.values.firstOrNull() ?: Category.Empty
    }
}

internal enum class GroupMode { Manage, Reorder }

// Freeze the sections for this edit. Provider refreshes cannot move a row under the remote.
internal class GroupEditor(private val original: ChannelGroups, val start: Category, val mode: GroupMode) {
    private val playlists = original.sections.keys.toList()
    private val ordered = original.sections.mapValues { it.value.toMutableStateList() }
    private var visibility by mutableStateOf(emptyMap<String?, ChannelGroupLayout>())
    var playlist by mutableStateOf(start.playlist)
        private set
    val rows get() = ordered.getValue(playlist)
    val current get() = rows[index]
    val canSwitch get() = !moving && playlists.size > 1
    var index by mutableIntStateOf(rows.indexOfFirst { it.key() == start.key() }.coerceAtLeast(0))
        private set
    var moving by mutableStateOf(false)
        private set

    private fun layout(key: String?) = visibility[key] ?: original.layout(key)
    fun hidden(row: Category) = row.localKey() in layout(row.playlist).hidden

    fun select() {
        if (mode == GroupMode.Reorder) {
            moving = !moving
        } else {
            visibility = visibility + (playlist to layout(playlist).toggle(current.localKey()))
        }
    }

    fun moveTo(target: Int) {
        if (target == index || target !in rows.indices) return
        if (moving) rows.add(target, rows.removeAt(index))
        index = target
    }

    fun horizontal(right: Boolean) {
        if (moving) {
            moveTo(if (right) rows.lastIndex else 0)
        } else if (canSwitch) {
            val next = playlists.indexOf(playlist) + if (right) 1 else -1
            playlist = playlists[Math.floorMod(next, playlists.size)]
            index = 0
        }
    }

    fun changes(): Map<String?, ChannelGroupLayout> {
        if (mode == GroupMode.Manage) return visibility.filter { (key, value) -> value != original.layout(key) }
        return buildMap {
            for ((key, section) in original.sections) {
                val ids = ordered.getValue(key).map(Category::localKey)
                if (ids != section.map(Category::localKey)) put(key, original.layout(key).reordered(ids))
            }
        }
    }
}
