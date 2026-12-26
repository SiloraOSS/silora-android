package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import org.siloserver.silo.common.livetv.ChannelKey

// Keep Standard's order, including swaps. Position 0 is the large picture.
// The lower row runs left to right from the previous channel to the next.
internal fun carouselPosition(count: Int, center: Int, index: Int): Int {
    if (count !in 3..4 || center !in 0 until count || index !in 0 until count) return index
    return (center - index + count) % count
}

internal fun carouselNeighbor(count: Int, index: Int, keyCode: Int): Int {
    if (count !in 3..4 || index !in 0 until count) return index
    return when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT -> (index + count - 1) % count
        KeyEvent.KEYCODE_DPAD_RIGHT -> (index + 1) % count
        KeyEvent.KEYCODE_DPAD_DOWN -> if (count == 4) (index + 2) % count else index
        else -> index
    }
}

// Look in the order before removal so the right neighbor is still identifiable
// even when several pictures disappear together or playlist stream IDs overlap.
internal fun carouselSurvivor(
    order: List<ChannelKey>,
    center: ChannelKey,
    survivors: Collection<ChannelKey>,
): ChannelKey? {
    if (center in survivors) return center
    val start = order.indexOf(center)
    for (step in 1..order.size) {
        val next = order[(start + step) % order.size]
        if (next in survivors) return next
    }
    return null
}
