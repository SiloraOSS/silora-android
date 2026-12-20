package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect

/**
 * Slot order stays tied to the players. [fold] is a separating or occluding hinge in
 * window pixels. [origin] is the position of the measured grid after safe drawing insets.
 * Return grid-local coordinates for absolute placement, including in RTL layouts.
 */
internal fun phoneMultiviewBounds(
    count: Int,
    width: Int,
    height: Int,
    gapPx: Int,
    fold: IntRect? = null,
    foldGuardPx: Int = 0,
    origin: IntOffset = IntOffset.Zero,
    captionPx: Int? = null,
): List<IntRect> {
    val grid = IntRect(0, 0, width, height)
    if (count == 0) return emptyList()
    if (count == 1) return listOf(grid)

    // A flexible crease can have zero width or height, so do not discard empty rects.
    val hinge = fold?.translate(IntOffset.Zero - origin)?.takeIf {
        it.width != it.height && it.left < width && it.right > 0 && it.top < height && it.bottom > 0
    }
    val across = hinge?.let { it.height > it.width } ?: (width > height)
    val guard = maxOf(foldGuardPx, (gapPx + 1) / 2)
    // Keep the captions beside their 16:9 pictures on tall phones and
    // square inner displays. A physical hinge takes priority over centering.
    fun rowHeight(rowWidth: Int) = (rowWidth * 9 + 15) / 16 + (captionPx ?: 0)
    val (first, second) = if (hinge == null && captionPx != null && across) {
        val (left, right) = grid.split(across, gapPx, largeFirst = count == 3)
        val span = if (count == 2) rowHeight(right.width) else rowHeight(right.width) * 2 + gapPx
        val inset = ((height - span) / 2).coerceAtLeast(0)
        left.copy(top = inset, bottom = height - inset) to right.copy(top = inset, bottom = height - inset)
    } else if (hinge == null && captionPx != null) {
        val small = (width - gapPx).coerceAtLeast(0) / 2
        val top = rowHeight(if (count == 4) small else width)
        val bottom = rowHeight(if (count == 2) width else small)
        val span = top + gapPx + bottom
        if (span <= height) {
            val start = (height - span) / 2
            grid.copy(top = start, bottom = start + top) to
                grid.copy(top = start + top + gapPx, bottom = start + span)
        } else grid.split(across, gapPx, largeFirst = count == 3)
    } else if (hinge == null) {
        grid.split(across, gapPx, largeFirst = count == 3)
    } else {
        val before = if (across) grid.copy(right = (hinge.left - guard).coerceAtLeast(0))
            else grid.copy(bottom = (hinge.top - guard).coerceAtLeast(0))
        val after = if (across) grid.copy(left = (hinge.right + guard).coerceAtMost(width))
            else grid.copy(top = (hinge.bottom + guard).coerceAtMost(height))
        // In a partial window, the hinge can occupy only the edge of the usable area.
        when {
            before.isEmpty -> after.split(across, gapPx, largeFirst = count == 3)
            after.isEmpty -> before.split(across, gapPx, largeFirst = count == 3)
            else -> before to after
        }
    }
    if (count == 2) return listOf(first, second)
    val (secondStart, secondEnd) = second.split(!across, gapPx)
    if (count == 3) return listOf(first, secondStart, secondEnd)
    val (firstStart, firstEnd) = first.split(!across, gapPx)
    // Keep a four-picture grid in row-major order on both sides of a rotation.
    return if (across) listOf(firstStart, secondStart, firstEnd, secondEnd)
        else listOf(firstStart, firstEnd, secondStart, secondEnd)
}

private fun IntRect.split(across: Boolean, gapPx: Int, largeFirst: Boolean = false): Pair<IntRect, IntRect> {
    val size = if (across) width else height
    val gap = gapPx.coerceIn(0, (size - 2).coerceAtLeast(0))
    val usable = size - gap
    val first = if (largeFirst) usable * 2 / 3 else usable / 2
    return if (across) {
        copy(right = left + first) to copy(left = left + first + gap)
    } else {
        copy(bottom = top + first) to copy(top = top + first + gap)
    }
}
