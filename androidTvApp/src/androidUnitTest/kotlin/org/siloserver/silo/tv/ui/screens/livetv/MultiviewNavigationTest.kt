package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import kotlin.test.assertEquals
import org.junit.Test
import org.siloserver.silo.common.livetv.InsetCorner
import org.siloserver.silo.common.livetv.InsetCorner.BottomLeft
import org.siloserver.silo.common.livetv.InsetCorner.BottomRight
import org.siloserver.silo.common.livetv.InsetCorner.TopLeft
import org.siloserver.silo.common.livetv.InsetCorner.TopRight

class MultiviewNavigationTest {
    private val directions = listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)

    private fun neighbors(count: Int, position: Int, inset: InsetCorner? = null): List<Int> =
        directions.map { multiviewNeighbor(count, position, it, inset) }

    @Test fun twoEqualPicturesOnlyMoveHorizontally() {
        assertEquals(listOf(0, 1, 0, 0), neighbors(2, 0))
        assertEquals(listOf(0, 1, 1, 1), neighbors(2, 1))
    }

    @Test fun insetMovesOnOneAxisAndStopsAtTheEdge() {
        assertEquals(listOf(TopLeft, TopRight, TopRight, BottomRight), directions.map(TopRight::move))
        assertEquals(listOf(TopLeft, TopRight, TopLeft, BottomLeft), directions.map(TopLeft::move))
        assertEquals(listOf(BottomLeft, BottomRight, TopLeft, BottomLeft), directions.map(BottomLeft::move))
        assertEquals(listOf(BottomLeft, BottomRight, TopRight, BottomRight), directions.map(BottomRight::move))
    }

    @Test fun playbackSelectsTheInsetFromEitherAxisAtEveryCorner() {
        for (position in 0..1) {
            assertEquals(listOf(0, 1, 1, 0), neighbors(2, position, TopRight))
            assertEquals(listOf(1, 0, 1, 0), neighbors(2, position, TopLeft))
            assertEquals(listOf(1, 0, 0, 1), neighbors(2, position, BottomLeft))
            assertEquals(listOf(0, 1, 0, 1), neighbors(2, position, BottomRight))
        }
    }

    @Test fun eitherSmallPictureCanReturnDirectlyToTheLargePicture() {
        assertEquals(listOf(0, 1, 0, 0), neighbors(3, 0))
        assertEquals(listOf(0, 1, 1, 2), neighbors(3, 1))
        assertEquals(listOf(0, 2, 1, 2), neighbors(3, 2))
    }

    @Test fun gridStaysInTheCurrentRowOrColumnWithoutWrapping() {
        assertEquals(listOf(0, 1, 0, 2), neighbors(4, 0))
        assertEquals(listOf(0, 1, 1, 3), neighbors(4, 1))
        assertEquals(listOf(2, 3, 0, 2), neighbors(4, 2))
        assertEquals(listOf(2, 3, 1, 3), neighbors(4, 3))
    }
}
