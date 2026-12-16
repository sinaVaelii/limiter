package com.limiter.app.policy

import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.UsageEventRecord
import com.limiter.app.model.UsageEventRecord.EventType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinuousUsageCalculatorTest {

    private val targetPkg = "org.telegram.messenger"
    private val gapToleranceMillis = 5_000L // 5 seconds gap tolerance

    private fun resumed(time: Long, className: String = "MainActivity", pkg: String = targetPkg) =
        UsageEventRecord(pkg, className, time, EventType.ACTIVITY_RESUMED)

    private fun paused(time: Long, className: String = "MainActivity", pkg: String = targetPkg) =
        UsageEventRecord(pkg, className, time, EventType.ACTIVITY_PAUSED)

    private fun stopped(time: Long, className: String = "MainActivity", pkg: String = targetPkg) =
        UsageEventRecord(pkg, className, time, EventType.ACTIVITY_STOPPED)

    private fun shutdown(time: Long) =
        UsageEventRecord("android", null, time, EventType.DEVICE_SHUTDOWN)

    @Test
    fun `calculate - returns 0 when events list is empty`() {
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = emptyList(),
            packageName = targetPkg,
            nowMillis = 10_000L,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(0L, result.continuousMillis)
        assertFalse(result.isThresholdExceeded)
        assertEquals(0, result.sessionCount)
    }

    @Test
    fun `calculate - single active session under 60 minutes threshold`() {
        // App started at 1,000, currently active at 30,000 (29 seconds)
        val events = listOf(
            resumed(1_000L)
        )
        val now = 30_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(29_000L, result.continuousMillis)
        assertFalse(result.isThresholdExceeded)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - single completed session within 60 minutes`() {
        // App resumed at 1,000, paused at 11,000 (10 seconds), now is 12,000 (within gap tolerance)
        val events = listOf(
            resumed(1_000L),
            paused(11_000L)
        )
        val now = 12_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(10_000L, result.continuousMillis)
        assertFalse(result.isThresholdExceeded)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - 60 minutes continuous session triggers threshold exceeded`() {
        val t0 = 10_000L
        val t60m = t0 + 60L * 60 * 1000 // 3,600,000 ms
        val events = listOf(
            resumed(t0)
        )
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = t60m,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(3_600_000L, result.continuousMillis)
        assertTrue(result.isThresholdExceeded)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - pauses within gap tolerance maintain continuous session`() {
        val t0 = 10_000L
        // Session 1: 10_000 -> 30_000 (20s)
        // Gap: 30_000 -> 33_000 (3s, <= 5s tolerance)
        // Session 2: 33_000 -> 53_000 (20s)
        val events = listOf(
            resumed(t0),
            paused(t0 + 20_000L),
            resumed(t0 + 23_000L),
            paused(t0 + 43_000L)
        )
        val now = t0 + 44_000L // 1s after last session ended (within gap tolerance)
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(40_000L, result.continuousMillis)
        assertEquals(2, result.sessionCount)
        assertFalse(result.isThresholdExceeded)
    }

    @Test
    fun `calculate - gap exceeding tolerance breaks continuous chain`() {
        val t0 = 10_000L
        // Session 1: 10_000 -> 30_000 (20s)
        // Gap: 30_000 -> 40_000 (10s > 5s tolerance)
        // Session 2: 40_000 -> 55_000 (15s)
        val events = listOf(
            resumed(t0),
            paused(t0 + 20_000L),
            resumed(t0 + 30_000L),
            paused(t0 + 45_000L)
        )
        val now = t0 + 46_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        // Only Session 2 counts (15s)
        assertEquals(15_000L, result.continuousMillis)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - session ended longer than gap tolerance returns 0`() {
        val t0 = 10_000L
        val events = listOf(
            resumed(t0),
            paused(t0 + 20_000L)
        )
        // Now is 30_000L (10s after last pause, tolerance is 5s)
        val now = t0 + 30_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(0L, result.continuousMillis)
        assertFalse(result.isThresholdExceeded)
        assertEquals(0, result.sessionCount)
    }

    @Test
    fun `calculate - overlapping activities in same package do not double count`() {
        val t0 = 10_000L
        // Activity A starts
        // Activity B starts (e.g. ChatActivity -> ImagePreviewActivity)
        // Activity A pauses
        // Activity B pauses
        val events = listOf(
            resumed(t0, "MainActivity"),
            resumed(t0 + 5_000L, "ImagePreviewActivity"),
            paused(t0 + 7_000L, "MainActivity"),
            paused(t0 + 20_000L, "ImagePreviewActivity")
        )
        val now = t0 + 21_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        // Continuous interval is t0 to t0 + 20_000L = 20 seconds
        assertEquals(20_000L, result.continuousMillis)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - device shutdown clears active session`() {
        val t0 = 10_000L
        val events = listOf(
            resumed(t0),
            shutdown(t0 + 15_000L),
            // After restart, new session at t0 + 30_000L
            resumed(t0 + 30_000L)
        )
        val now = t0 + 40_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        // Continuous usage from t0 + 30_000L to now (40_000L) = 10s
        assertEquals(10_000L, result.continuousMillis)
        assertEquals(1, result.sessionCount)
    }

    @Test
    fun `calculate - ignores events from other packages`() {
        val t0 = 10_000L
        val otherPkg = "com.unrelated.app"
        val events = listOf(
            resumed(t0, pkg = otherPkg),
            resumed(t0 + 5_000L, pkg = targetPkg),
            paused(t0 + 15_000L, pkg = targetPkg),
            paused(t0 + 25_000L, pkg = otherPkg)
        )
        val now = t0 + 16_000L
        val result = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
            events = events,
            packageName = targetPkg,
            nowMillis = now,
            gapToleranceMillis = gapToleranceMillis
        )
        assertEquals(10_000L, result.continuousMillis)
        assertEquals(1, result.sessionCount)
    }
}
