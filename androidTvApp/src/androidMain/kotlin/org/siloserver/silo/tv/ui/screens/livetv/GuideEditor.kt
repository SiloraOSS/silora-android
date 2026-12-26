package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTvStore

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

    sealed class Toggle(
        override val channels: List<LiveChannel>,
        initialIndex: Int,
        protected val original: Set<ChannelKey>,
    ) : GuideEditor(initialIndex) {
        // Only changed IDs are written. Channels outside this list stay intact.
        var changes by mutableStateOf(emptySet<ChannelKey>())
            protected set

        fun checked(id: ChannelKey) = (id in original) != (id in changes)

        override fun select() {
            val id = channels[index].key
            changes = if (id in changes) changes - id else changes + id
        }
    }

    class Favorites(channels: List<LiveChannel>, initialIndex: Int, original: Set<ChannelKey>) :
        Toggle(channels, initialIndex, original) {
        override fun horizontal(right: Boolean) {
            changes = buildSet {
                for (channel in channels) if ((channel.key in original) != right) add(channel.key)
            }
        }
    }

    class Visibility(channels: List<LiveChannel>, anchor: ChannelKey?, hidden: Set<ChannelKey>) :
        Toggle(channels, channels.indexOfFirst { it.key == anchor }.coerceAtLeast(0), hidden) {
        fun hidden(key: ChannelKey) = checked(key)

        // The editor includes hidden rows. Its numeric index can be far from the
        // same spot in the guide, especially after hiding several rows at once.
        fun returnChannel(saved: Boolean): ChannelKey? {
            fun visible(row: Int): Boolean {
                val key = channels[row].key
                return if (saved) !hidden(key) else key !in original
            }
            val row = (index..channels.lastIndex).firstOrNull(::visible)
                ?: (index - 1 downTo 0).firstOrNull(::visible)
            return row?.let { channels[it].key }
        }

        override fun horizontal(right: Boolean) = Unit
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
