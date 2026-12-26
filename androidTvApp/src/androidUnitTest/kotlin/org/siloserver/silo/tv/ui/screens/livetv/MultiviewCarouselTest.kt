package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent.KEYCODE_DPAD_DOWN
import android.view.KeyEvent.KEYCODE_DPAD_LEFT
import android.view.KeyEvent.KEYCODE_DPAD_RIGHT
import android.view.KeyEvent.KEYCODE_DPAD_UP
import androidx.compose.ui.geometry.lerp
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.siloserver.silo.common.livetv.ChannelKey

class MultiviewCarouselTest {
    @Test fun eachArrowSelectsThePictureAtThatPositionFromEveryCenter() {
        // Each string lists the large picture, then the lower row left to right.
        fun check(order: String, expected: List<String>) {
            val count = order.length
            expected.forEachIndexed { center, row ->
                order.forEachIndexed { index, channel ->
                    assertEquals(row.indexOf(channel), carouselPosition(count, center, index))
                }
                fun after(key: Int) = order[carouselNeighbor(count, center, key)]
                assertEquals(row[1], after(KEYCODE_DPAD_LEFT))
                assertEquals(row.last(), after(KEYCODE_DPAD_RIGHT))
                assertEquals(if (count == 4) row[2] else row[0], after(KEYCODE_DPAD_DOWN))
                assertEquals(row[0], after(KEYCODE_DPAD_UP))
            }
        }
        check("ABC", listOf("ACB", "BAC", "CBA"))
        check("ABCD", listOf("ADCB", "BADC", "CBAD", "DCBA"))
        check("DBCA", listOf("DACB", "BDAC", "CBDA", "ACBD"))
    }

    @Test fun successiveMovesAlwaysUseTheLatestTargetAndCanReverseImmediately() {
        for (count in 3..4) for (start in 0 until count) {
            var current = start
            fun press(key: Int) { current = carouselNeighbor(count, current, key) }
            repeat(count * 3) { press(KEYCODE_DPAD_RIGHT) }
            assertEquals(start, current)
            press(KEYCODE_DPAD_RIGHT)
            press(KEYCODE_DPAD_LEFT)
            assertEquals(start, current)
            press(KEYCODE_DPAD_DOWN)
            press(KEYCODE_DPAD_DOWN)
            assertEquals(start, current)
        }
    }

    @Test fun movingArrowsStayHiddenWhilePicturesCrossAndReturnAtTheirDestination() {
        for (count in 3..4) for (a in 0 until count) for (b in 0 until count) {
            if (a == b) continue
            val start = carouselBounds(count, a)
            val target = carouselBounds(count, b)
            assertEquals(0f, carouselLabelAlpha(lerp(start, target, .5f), target))
            val near = carouselLabelAlpha(lerp(start, target, .95f), target)
            assertTrue(near > 0f && near < 1f)
            assertEquals(1f, carouselLabelAlpha(target, target))
        }
    }

    @Test fun losingPicturesKeepsTheCenterOrFindsTheNextSurvivorInSwappedOrder() {
        // Independent playlists may reuse IDs. Check every combination of losses.
        val swapped = listOf(ChannelKey("b", 2), ChannelKey("a", 2), ChannelKey("b", 1), ChannelKey("a", 1))
        for (count in 3..4) {
            val order = swapped.take(count)
            for (index in order.indices) {
                val clockwise = order.drop(index) + order.take(index)
                for (mask in 0 until (1 shl count)) {
                    val survivors = order.filterIndexed { i, _ -> mask and (1 shl i) != 0 }.reversed()
                    assertEquals(clockwise.firstOrNull { it in survivors },
                        carouselSurvivor(order, order[index], survivors))
                }
            }
        }
    }
}
