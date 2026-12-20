package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PhoneMultiviewBoundsTest {
    @Test
    fun `pair stacks in portrait and sits alongside in landscape with no lost pixels`() {
        assertEquals(
            listOf(IntRect(0, 0, 400, 398), IntRect(0, 402, 400, 801)),
            phoneMultiviewBounds(2, 400, 801, 4),
        )
        assertEquals(
            listOf(IntRect(0, 0, 398, 400), IntRect(402, 0, 801, 400)),
            phoneMultiviewBounds(2, 801, 400, 4),
        )
    }

    @Test
    fun `trio gives the primary two thirds and divides the other pane evenly`() {
        assertEquals(
            listOf(IntRect(0, 0, 400, 600), IntRect(0, 604, 198, 904), IntRect(202, 604, 400, 904)),
            phoneMultiviewBounds(3, 400, 904, 4),
        )
        assertEquals(
            listOf(IntRect(0, 0, 600, 400), IntRect(604, 0, 904, 198), IntRect(604, 202, 904, 400)),
            phoneMultiviewBounds(3, 904, 400, 4),
        )
    }

    @Test
    fun `an off-center book crease overrides portrait and accounts for window origin`() {
        val crease = IntRect(412, 0, 412, 1200)
        val origin = IntOffset(32, 80)
        assertEquals(
            listOf(IntRect(0, 0, 372, 1000), IntRect(388, 0, 800, 1000)),
            phoneMultiviewBounds(2, 800, 1000, 4, crease, 8, origin),
        )
        assertEquals(
            listOf(
                IntRect(0, 0, 372, 498), IntRect(388, 0, 800, 498),
                IntRect(0, 502, 372, 1000), IntRect(388, 502, 800, 1000),
            ),
            phoneMultiviewBounds(4, 800, 1000, 4, crease, 8, origin),
        )
    }

    @Test
    fun `a tabletop hinge reserves its full thickness plus both guards in landscape`() {
        val hinge = IntRect(0, 440, 1200, 460)
        val origin = IntOffset(0, 40)
        assertEquals(
            listOf(IntRect(0, 0, 1000, 392), IntRect(0, 428, 498, 800), IntRect(502, 428, 1000, 800)),
            phoneMultiviewBounds(3, 1000, 800, 4, hinge, 8, origin),
        )
        assertEquals(
            listOf(
                IntRect(0, 0, 498, 392), IntRect(502, 0, 1000, 392),
                IntRect(0, 428, 498, 800), IntRect(502, 428, 1000, 800),
            ),
            phoneMultiviewBounds(4, 1000, 800, 4, hinge, 8, origin),
        )
    }

    @Test
    fun `a partial window skips an outside hinge and keeps edge occlusion clear`() {
        val hinge = IntRect(0, 490, 1080, 510)
        assertEquals(
            phoneMultiviewBounds(2, 300, 400, 4),
            phoneMultiviewBounds(2, 300, 400, 4, hinge, 8),
        )
        assertEquals(
            listOf(IntRect(0, 18, 300, 207), IntRect(0, 211, 300, 400)),
            phoneMultiviewBounds(2, 300, 400, 4, hinge, 8, IntOffset(0, 500)),
        )
    }

    @Test
    fun `a tall portrait window centers fitted rows with room for both footers`() {
        val (main, left, right) = phoneMultiviewBounds(3, 400, 900, 4, captionPx = 48)
        assertEquals(273, main.height)
        assertEquals(160, left.height)
        assertEquals(main.bottom + 4, left.top)
        assertEquals(left.height, right.height)
        assertEquals(main.top + 1, 900 - right.bottom)
        val four = phoneMultiviewBounds(4, 400, 900, 4, captionPx = 48)
        assertEquals(listOf(160, 160, 160, 160), four.map { it.height })
    }

    @Test
    fun `a square inner screen keeps neighboring pictures level and ignores unused letterbox height`() {
        val (left, right) = phoneMultiviewBounds(2, 800, 700, 4, captionPx = 48)
        assertEquals(272, left.height)
        assertEquals(left.top, right.top)
        assertEquals(left.top, 700 - left.bottom)
        assertEquals(4, right.left - left.right)
    }

    @Test
    fun `empty and narrow resize frames keep all constraints valid`() {
        for (count in 0..4) for (width in 0..5) for (height in 0..5) {
            val slots = phoneMultiviewBounds(count, width, height, 10)
            assertEquals(count, slots.size)
            slots.forEach {
                assertTrue(it.left in 0..it.right && it.right <= width)
                assertTrue(it.top in 0..it.bottom && it.bottom <= height)
            }
        }
    }
}
