package org.siloserver.silo.tv.ui.screens.livetv

import kotlin.test.Test
import kotlin.test.assertEquals
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.XtreamProvider

class ReplayWindowTest {
    private val provider = XtreamProvider("https://test.invalid", "user", "test", liveTvHttpClient())

    @Test fun distantSeekUsesPanelTimeAcrossMidnightAndEndsAtTheOriginalStop() {
        val channel = LiveChannel(42, "News")
        val program = GuideProgram(100, 3700, "News", "", "2026-12-31:23-30")
        val target = 3_523_000L // 58:43
        val window = ReplayWindow.forTarget(program, target, program.end)
        val clip = window.recording(program, program.end)
        assertEquals(listOf("2", "2027-01-01:00-28", "42.ts"), provider.replayUrl(channel, clip).pathSegments.takeLast(3))
        assertEquals(43_000L, window.local(target))
        assertEquals(target, window.position(43_000L))
        assertEquals(3_600_000L, window.duration(120_000L))
        assertEquals(-1L, window.duration(-1L))
        assertEquals(program.end, clip.end)
        assertEquals(program, ReplayWindow.forTarget(program, 0, program.end).recording(program, program.end))
    }

    @Test fun growingRequestsAddFiveMinutesWithoutMovingTheProgramBoundary() {
        val channel = LiveChannel(42, "News")
        val program = GuideProgram(100, 3700, "News", "", "2026-12-31:23-30")
        val now = program.start + 30 * 60
        val window = ReplayWindow.forTarget(program, 1_725_000, now)
        val clip = window.recording(program, now)
        assertEquals(listOf("7", "2026-12-31:23-58", "42.ts"), provider.replayUrl(channel, clip).pathSegments.takeLast(3))
        assertEquals(45_000, window.local(1_725_000))
        assertEquals(program.end, window.recording(program, program.end - 30).end)
        assertEquals(now + 300, ReplayWindow().recording(program, now).end)
        assertEquals(program.end, ReplayWindow().recording(program, program.end + 1).end)
    }
}
