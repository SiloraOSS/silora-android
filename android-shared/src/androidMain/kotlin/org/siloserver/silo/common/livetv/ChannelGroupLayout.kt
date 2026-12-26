package org.siloserver.silo.common.livetv

import kotlinx.serialization.Serializable

internal fun validGroupKey(key: String, combined: Boolean) =
    key == "favorites" || key == "all" || (!combined &&
        key.startsWith("group-") && key.length in 7..512 && key.none { it.isISOControl() })

/**
 * One profile's guide layout, scoped to a playlist or the two combined views.
 * Keys match channelOrder's category keys. Provider names can change at any refresh.
 * A channel belongs to its own playlist even when hidden from a combined view.
 */
@Serializable
data class ChannelGroupLayout(
    val hidden: Set<String> = emptySet(),
    val order: List<String> = emptyList(),
    val hiddenChannels: Set<Long> = emptySet(),
) {
    internal fun validate(combined: Boolean) {
        require(hidden.size <= 16_384 && order.size <= 16_384 && order.toSet().size == order.size)
        require(hidden.all { validGroupKey(it, combined) } && order.all { validGroupKey(it, combined) })
        require(!combined || hiddenChannels.isEmpty())
        require(hiddenChannels.size <= 100_000 && hiddenChannels.all { it > 0 })
    }

    fun toggle(key: String) = copy(hidden = if (key in hidden) hidden - key else hidden + key)

    // A partial refresh must neither resurrect a hidden group nor discard its saved position.
    // Append new provider groups in provider order. Keep hidden rows in the editor.
    fun <T> arrange(rows: List<T>, key: (T) -> String): List<T> {
        if (order.isEmpty()) return rows
        val remaining = rows.associateByTo(linkedMapOf(), key)
        return buildList {
            for (id in order) remaining.remove(id)?.let { add(it) }
            addAll(remaining.values)
        }
    }

    fun reordered(keys: List<String>): ChannelGroupLayout {
        val present = keys.toHashSet()
        val moved = keys.iterator()
        val merged = buildList {
            for (key in order) add(if (key in present) moved.next() else key)
            addAll(moved.asSequence())
        }
        return copy(order = merged)
    }
}
