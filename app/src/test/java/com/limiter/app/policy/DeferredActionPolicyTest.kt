package com.limiter.app.policy

import com.limiter.app.model.PendingRemoval
import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.MonkModeConfig
import com.limiter.app.model.UsageLimitConfig
import com.limiter.app.scheduler.TimeWindowScheduler
import com.limiter.app.service.UsageMonitorWatchdog
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeferredActionPolicyTest {

    @Test
    fun `constants match 32 hours and 4 hours exactly`() {
        assertEquals(32L * 60L * 60L * 1000L, DeferredActionPolicy.REMOVAL_DELAY_MILLIS)
        assertEquals(4L * 60L * 60L * 1000L, DeferredActionPolicy.PUNISHMENT_EDIT_DELAY_MILLIS)
    }

    @Test
    fun `evaluatePunishmentConfigUpdate - distinguishes tightening immediate vs 4h loosening`() {
        val current = PunishmentConfig(
            selectedPackages = setOf("org.telegram.messenger"),
            durationMinutes = 15,
            gapToleranceSeconds = 20
        )
        val now = 1_000_000L

        // Increasing duration & decreasing gap = strictly tightening -> immediate
        val tighten = DeferredActionPolicy.evaluatePunishmentConfigUpdate(current, 18, 10, now)
        assertTrue(tighten is DeferredActionPolicy.PunishmentEditOutcome.ApplyImmediate)

        // Decreasing duration only = loosening -> 4h deferred
        val loosenDur = DeferredActionPolicy.evaluatePunishmentConfigUpdate(current, 12, 20, now)
        assertTrue(loosenDur is DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred)
        val sched = loosenDur as DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred
        assertFalse(sched.hasImmediateTightening)
        assertEquals(15, sched.appliedNowDuration)
        assertEquals(12, sched.pendingEdit.durationMinutes)
        assertEquals(now + 4L * 3600_000L, sched.pendingEdit.effectiveAtMillis)

        // Increasing duration + increasing gap = mixed -> immediate tightening on duration, 4h on gap
        val mixed = DeferredActionPolicy.evaluatePunishmentConfigUpdate(current, 20, 45, now)
        assertTrue(mixed is DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred)
        val mixedSched = mixed as DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred
        assertTrue(mixedSched.hasImmediateTightening)
        assertEquals(20, mixedSched.appliedNowDuration)
        assertEquals(20, mixedSched.appliedNowGap)
        assertEquals(20, mixedSched.pendingEdit.durationMinutes)
        assertEquals(45, mixedSched.pendingEdit.gapToleranceSeconds)
    }

    @Test
    fun `scheduler pending calculation picks earliest across all engines`() {
        val monk = MonkModeConfig(
            selectedPackages = setOf("a"),
            pendingRemovals = mapOf("a" to PendingRemoval("a", 100L, 5000L))
        )
        val limit = UsageLimitConfig(
            pendingRemovals = mapOf("b" to PendingRemoval("b", 100L, 3000L))
        )
        val punish = PunishmentConfig(
            pendingDisableEffectiveAtMillis = 4000L
        )
        assertEquals(
            3000L,
            TimeWindowScheduler.calculateEarliestPendingApplyMillis(monk, punish, limit)
        )
    }

    @Test
    fun `watchdog triggers reconcile when earliestPendingMatureAtMillis elapsed`() = runTest {
        var reconciled = false
        val notDue = UsageMonitorWatchdog.reconcileIfDue(emptyMap(), 2999L, 3000L) {
            reconciled = true
        }
        assertFalse(notDue)
        assertFalse(reconciled)

        val due = UsageMonitorWatchdog.reconcileIfDue(emptyMap(), 3000L, 3000L) {
            reconciled = true
        }
        assertTrue(due)
        assertTrue(reconciled)
    }
}
