package org.siloserver.silo.common.ui.components

import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import org.siloserver.silo.common.R

class StartupSplashAssetTest {
    @Test
    fun decemberRecursAtLocalMidnightForBothDecoderTiers() {
        val zone = ZoneId.of("America/Los_Angeles")
        for (year in listOf(2024, 2026, 2031)) {
            val december = LocalDate.of(year, 12, 1).atStartOfDay(zone).toInstant()
            val january = LocalDate.of(year + 1, 1, 1).atStartOfDay(zone).toInstant()
            assertSplash(Clock.fixed(december.minusSeconds(1), zone), christmas = false)
            assertSplash(Clock.fixed(december, zone), christmas = true)
            assertSplash(Clock.fixed(january.minusSeconds(1), zone), christmas = true)
            assertSplash(Clock.fixed(january, zone), christmas = false)
        }
    }

    @Test
    fun theSameInstantCanFallInDifferentMonthsOnDifferentDevices() {
        val instant = Instant.parse("2028-11-30T12:00:00Z")
        assertSplash(Clock.fixed(instant, ZoneOffset.UTC), christmas = false)
        assertSplash(Clock.fixed(instant, ZoneId.of("Pacific/Auckland")), christmas = true)
    }

    private fun assertSplash(clock: Clock, christmas: Boolean) {
        val baseline = if (christmas) R.raw.startup_splash_christmas else R.raw.startup_splash
        val hd = if (christmas) R.raw.startup_splash_christmas_hd else R.raw.startup_splash_hd
        assertEquals(baseline, startupSplashRes(clock, hd = false), "720p30 at $clock")
        assertEquals(hd, startupSplashRes(clock, hd = true), "1080p60 at $clock")
    }
}
