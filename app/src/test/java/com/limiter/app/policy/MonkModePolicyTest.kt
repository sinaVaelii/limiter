package com.limiter.app.policy

import com.limiter.app.model.MonkModeConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Unit tests for MonkModePolicy.
 *
 * Verifies exact 00:00–20:00 local time window evaluation and boundary semantics.
 */
class MonkModePolicyTest {

    private val utc = ZoneId.of("UTC")
    private val tehran = ZoneId.of("Asia/Tehran")

    private fun zdtToMillis(hour: Int, minute: Int, day: Int = 20, zone: ZoneId = utc): Long {
        return ZonedDateTime.of(2026, 11, day, hour, minute, 0, 0, zone)
            .toInstant().toEpochMilli()
    }

    @Test
    fun `isInMonkWindow - 00_00 is inclusive`() {
        assertTrue(MonkModePolicy.isInMonkWindow(zdtToMillis(0, 0, zone = utc), utc))
    }

    @Test
    fun `isInMonkWindow - inside window daytime`() {
        assertTrue(MonkModePolicy.isInMonkWindow(zdtToMillis(8, 30, zone = utc), utc))
        assertTrue(MonkModePolicy.isInMonkWindow(zdtToMillis(12, 0, zone = utc), utc))
        assertTrue(MonkModePolicy.isInMonkWindow(zdtToMillis(19, 59, zone = utc), utc))
    }

    @Test
    fun `isInMonkWindow - 20_00 is exclusive`() {
        assertFalse(MonkModePolicy.isInMonkWindow(zdtToMillis(20, 0, zone = utc), utc))
    }

    @Test
    fun `isInMonkWindow - outside window night`() {
        assertFalse(MonkModePolicy.isInMonkWindow(zdtToMillis(20, 1, zone = utc), utc))
        assertFalse(MonkModePolicy.isInMonkWindow(zdtToMillis(22, 0, zone = utc), utc))
        assertFalse(MonkModePolicy.isInMonkWindow(zdtToMillis(23, 59, zone = utc), utc))
    }

    @Test
    fun `isInMonkWindow - respects local device timezone`() {
        // 12:00 UTC is 15:30 Tehran (inside window for Tehran)
        val millis = zdtToMillis(15, 30, zone = tehran)
        assertTrue(MonkModePolicy.isInMonkWindow(millis, tehran))

        // 20:00 Tehran is outside window
        val endMillis = zdtToMillis(20, 0, zone = tehran)
        assertFalse(MonkModePolicy.isInMonkWindow(endMillis, tehran))
    }

    @Test
    fun `activeMonkTargets - empty when outside window`() {
        val config = MonkModeConfig(setOf("com.distracting.app1", "com.distracting.app2"))
        val nightMillis = zdtToMillis(21, 0, zone = utc)
        val active = MonkModePolicy.activeMonkTargets(config, nightMillis, utc)
        assertTrue(active.isEmpty())
    }

    @Test
    fun `activeMonkTargets - returns all selected targets when inside window`() {
        val pkgs = setOf("com.distracting.app1", "com.distracting.app2")
        val config = MonkModeConfig(pkgs)
        val dayMillis = zdtToMillis(10, 0, zone = utc)
        val active = MonkModePolicy.activeMonkTargets(config, dayMillis, utc)
        assertEquals(pkgs, active)
    }

    @Test
    fun `isPackageRestricted - true only when package in config and inside window`() {
        val config = MonkModeConfig(setOf("com.target.app"))
        val dayMillis = zdtToMillis(14, 0, zone = utc)
        val nightMillis = zdtToMillis(21, 0, zone = utc)

        assertTrue(MonkModePolicy.isPackageRestricted("com.target.app", config, dayMillis, utc))
        assertFalse(MonkModePolicy.isPackageRestricted("com.other.app", config, dayMillis, utc))
        assertFalse(MonkModePolicy.isPackageRestricted("com.target.app", config, nightMillis, utc))
    }

    @Test
    fun `nextRevealMillis - points to next 20_00`() {
        val morningMillis = zdtToMillis(10, 0, day = 20, zone = utc)
        val reveal = MonkModePolicy.nextRevealMillis(morningMillis, utc)
        val expected = zdtToMillis(20, 0, day = 20, zone = utc)
        assertEquals(expected, reveal)
    }
}
