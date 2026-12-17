package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import kotlin.test.assertEquals
import org.junit.Test

class MultiviewNavigationTest {
    private fun neighbors(count: Int, position: Int, pip: Boolean = false): List<Int> =
        listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)
            .map { multiviewNeighbor(count, position, it, pip) }

    @Test fun twoEqualPicturesOnlyMoveHorizontally() {
        assertEquals(listOf(0, 1, 0, 0), neighbors(2, 0))
        assertEquals(listOf(0, 1, 1, 1), neighbors(2, 1))
    }

    @Test fun topRightInsetIsReachableFromEitherAxis() {
        assertEquals(listOf(0, 1, 1, 0), neighbors(2, 0, pip = true))
        assertEquals(listOf(0, 1, 1, 0), neighbors(2, 1, pip = true))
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
