package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTvStore

/** Resolve the saved order against current provider metadata, including any new streams. */
internal fun List<LiveChannel>.inGuideOrder(order: List<ChannelKey>): List<LiveChannel> {
    if (order.isEmpty()) return this
    val remaining = associateBy { it.key }.toMutableMap()
    return buildList(size) {
        for (id in order) remaining.remove(id)?.let { add(it) }
        addAll(remaining.values)
    }
}

internal suspend fun LiveTvStore.saveFavorites(draft: GuideEditor.Favorites) =
    saveFavorites(draft.channels, draft.changes.associateWith(draft::checked))

// Freeze membership while editing so a refresh can't move a checkbox or a picked-up row.
internal sealed class GuideEditor(initialIndex: Int) {
    abstract val channels: List<LiveChannel>
    var index by mutableIntStateOf(initialIndex)
        private set

    fun moveTo(target: Int) {
        if (target !in channels.indices || target == index) return
        if (this is Reorder && moving) channels.add(target, channels.removeAt(index))
        index = target
    }

    abstract fun select()
    abstract fun horizontal(right: Boolean)

    class Favorites(
        override val channels: List<LiveChannel>,
        initialIndex: Int,
        private val original: Set<ChannelKey>,
    ) : GuideEditor(initialIndex) {
        // Only changed IDs are written. Favorites belonging to other groups stay intact.
        var changes by mutableStateOf(emptySet<ChannelKey>())
            private set

        fun checked(id: ChannelKey) = (id in original) != (id in changes)

        override fun select() {
            val id = channels[index].key
            changes = if (id in changes) changes - id else changes + id
        }

        override fun horizontal(right: Boolean) {
            changes = buildSet {
                for (channel in channels) if ((channel.key in original) != right) add(channel.key)
            }
        }
    }

    class Reorder(private val original: List<LiveChannel>, initialIndex: Int) : GuideEditor(initialIndex) {
        override val channels = original.toMutableStateList()
        var moving by mutableStateOf(false)
            private set
        val changed get() = channels.toList() != original

        override fun select() {
            moving = !moving
        }

        override fun horizontal(right: Boolean) {
            if (moving) moveTo(if (right) channels.lastIndex else 0)
        }
    }
}
