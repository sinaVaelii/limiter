package com.limiter.app.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestrictionPrecedencePolicyTest {

    private val now = 10_000_000L

    @Test
    fun `evaluate - no active restrictions returns unconstrained`() {
        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = null,
            punishmentDeadline = null,
            scheduledWindowDeadline = null,
            dailyLimitDeadline = null,
            nowMillis = now
        )

        assertFalse(result.isRestricted)
        assertNull(result.effectiveUntilMillis)
        assertNull(result.winningRestriction)
        assertTrue(result.activeRestrictions.isEmpty())
        assertEquals("", result.uiBadgeText)
    }

    @Test
    fun `evaluate - expired deadlines are treated as inactive`() {
        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = now - 1000L,
            punishmentDeadline = now - 500L,
            nowMillis = now
        )

        assertFalse(result.isRestricted)
        assertNull(result.effectiveUntilMillis)
        assertNull(result.winningRestriction)
    }

    @Test
    fun `evaluate - single restriction Monk Mode`() {
        val monkUntil = now + 3_600_000L
        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = monkUntil,
            nowMillis = now
        )

        assertTrue(result.isRestricted)
        assertEquals(monkUntil, result.effectiveUntilMillis)
        assertEquals(RestrictionPrecedencePolicy.ActiveRestriction.RuleType.MONK_MODE, result.winningRestriction?.ruleType)
        assertEquals(1, result.activeRestrictions.size)
        assertEquals("Monk Mode (00:00–20:00)", result.uiBadgeText)
    }

    @Test
    fun `evaluate - single restriction Punishment Cooldown`() {
        val punishmentUntil = now + 900_000L // 15 mins
        val result = RestrictionPrecedencePolicy.evaluate(
            punishmentDeadline = punishmentUntil,
            nowMillis = now
        )

        assertTrue(result.isRestricted)
        assertEquals(punishmentUntil, result.effectiveUntilMillis)
        assertEquals(RestrictionPrecedencePolicy.ActiveRestriction.RuleType.PUNISHMENT, result.winningRestriction?.ruleType)
        assertEquals(1, result.activeRestrictions.size)
        assertEquals("Punishment Cooldown", result.uiBadgeText)
    }

    @Test
    fun `evaluate - precedence Monk Mode vs Punishment when Monk Mode deadline is later`() {
        val punishmentUntil = now + 15 * 60 * 1000L // 15 mins
        val monkUntil = now + 4 * 3600 * 1000L       // 4 hours (until 20:00)

        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = monkUntil,
            punishmentDeadline = punishmentUntil,
            nowMillis = now
        )

        assertTrue(result.isRestricted)
        // Stricter restriction wins: later deadline
        assertEquals(monkUntil, result.effectiveUntilMillis)
        assertEquals(RestrictionPrecedencePolicy.ActiveRestriction.RuleType.MONK_MODE, result.winningRestriction?.ruleType)
        assertEquals(2, result.activeRestrictions.size)
        assertTrue(result.uiBadgeText.startsWith("Monk Mode (00:00–20:00) (Stricter)"))
        assertTrue(result.uiBadgeText.contains("Punishment Cooldown"))
    }

    @Test
    fun `evaluate - precedence Monk Mode vs Punishment when Punishment deadline is later`() {
        // e.g. at 19:55, monk mode ends at 20:00 (5 mins), but punishment triggers for 20 mins (until 20:15)
        val monkUntil = now + 5 * 60 * 1000L       // 5 mins
        val punishmentUntil = now + 20 * 60 * 1000L // 20 mins

        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = monkUntil,
            punishmentDeadline = punishmentUntil,
            nowMillis = now
        )

        assertTrue(result.isRestricted)
        // Stricter restriction wins: later deadline
        assertEquals(punishmentUntil, result.effectiveUntilMillis)
        assertEquals(RestrictionPrecedencePolicy.ActiveRestriction.RuleType.PUNISHMENT, result.winningRestriction?.ruleType)
        assertEquals(2, result.activeRestrictions.size)
        assertTrue(result.uiBadgeText.startsWith("Punishment Cooldown (Stricter)"))
        assertTrue(result.uiBadgeText.contains("Monk Mode (00:00–20:00)"))
    }

    @Test
    fun `evaluate - union of all 4 restrictions selects latest deadline`() {
        val monkUntil = now + 10_000L
        val punishmentUntil = now + 20_000L
        val scheduledUntil = now + 50_000L
        val dailyLimitUntil = now + 30_000L

        val result = RestrictionPrecedencePolicy.evaluate(
            monkModeDeadline = monkUntil,
            punishmentDeadline = punishmentUntil,
            scheduledWindowDeadline = scheduledUntil,
            dailyLimitDeadline = dailyLimitUntil,
            nowMillis = now
        )

        assertTrue(result.isRestricted)
        assertEquals(scheduledUntil, result.effectiveUntilMillis)
        assertEquals(RestrictionPrecedencePolicy.ActiveRestriction.RuleType.SCHEDULED_WINDOW, result.winningRestriction?.ruleType)
        assertEquals(4, result.activeRestrictions.size)
        assertTrue(result.uiBadgeText.startsWith("Scheduled Window (Stricter)"))
        assertTrue(result.uiBadgeText.contains("Monk Mode"))
        assertTrue(result.uiBadgeText.contains("Punishment Cooldown"))
        assertTrue(result.uiBadgeText.contains("Daily Limit Reached"))
    }
}
