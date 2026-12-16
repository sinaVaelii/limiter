package com.limiter.app.service

import com.limiter.app.model.LockRecord
import com.limiter.app.model.LockState

/**
 * Pure helper for monitoring loop watchdog.
 * Detects when any persisted lock deadline or retry backoff timestamp has expired,
 * allowing UsageMonitorService to trigger reconciliation without direct DPM coupling.
 */
object UsageMonitorWatchdog {

    /**
     * Returns true if any active lock deadline has passed, any retry backoff has elapsed,
     * any ReleasePending state is ready to be resolved, or any deferred removal/edit has matured.
     */
    fun isAnyLockOrRetryDue(
        records: Map<String, LockRecord>,
        now: Long,
        earliestPendingMatureAtMillis: Long? = null
    ): Boolean {
        if (earliestPendingMatureAtMillis != null && now >= earliestPendingMatureAtMillis) {
            return true
        }
        for ((_, record) in records) {
            val retryAt = record.nextUnlockRetryAtMillis
            if (retryAt != null && now >= retryAt) {
                return true
            }

            when (val state = record.state) {
                is LockState.LockedUntil -> {
                    if (now >= state.untilEpochMillis) {
                        return true
                    }
                }
                is LockState.ReleasePending -> {
                    if (retryAt == null || now >= retryAt) {
                        return true
                    }
                }
                is LockState.Unlocked -> {
                    // Nothing due
                }
            }
        }
        return false
    }

    /**
     * Executes the watchdog reconciliation step: checks if any lock or retry deadline is due.
     * Never calls DPM or freezer directly.
     */
    suspend fun reconcileIfDue(
        records: Map<String, LockRecord>,
        now: Long,
        onReconcile: suspend () -> Unit
    ): Boolean = reconcileIfDue(records, now, null, onReconcile)

    /**
     * Executes the watchdog reconciliation step: checks if any lock, retry deadline,
     * or deferred pending action is due.
     * Never calls DPM or freezer directly.
     */
    suspend fun reconcileIfDue(
        records: Map<String, LockRecord>,
        now: Long,
        earliestPendingMatureAtMillis: Long?,
        onReconcile: suspend () -> Unit
    ): Boolean {
        if (isAnyLockOrRetryDue(records, now, earliestPendingMatureAtMillis)) {
            onReconcile()
            return true
        }
        return false
    }
}
