package com.limiter.app.policy

import com.limiter.app.data.CriticalPackageResolver
import com.limiter.app.data.LockStateStore
import com.limiter.app.data.MonkModeRepository
import com.limiter.app.data.PunishmentRepository
import com.limiter.app.data.SettingsRepository
import com.limiter.app.data.UsageLimitRepository
import com.limiter.app.dpm.AppFreezerApi
import com.limiter.app.dpm.DpmGateway
import com.limiter.app.dpm.DpmOperationResult
import com.limiter.app.dpm.PackageInstallStatus
import com.limiter.app.model.LockRecord
import com.limiter.app.model.LockState
import com.limiter.app.model.MonkModeConfig
import com.limiter.app.model.PendingChange
import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.TargetAppConfig
import com.limiter.app.model.UsageLimitConfig
import com.limiter.app.service.UsageMonitorService
import com.limiter.app.time.TimeMath
import com.limiter.app.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * LockCoordinator.
 *
 * This is the authoritative lock transition boundary.
 * Only LockCoordinator owns AppFreezerApi.
 * Only LockCoordinator.reconcile() may transition LockedUntil -> Unlocked.
 * All mutations affecting settings/lock state/physical freeze are serialized by one Mutex.
 *
 * There is no unlock(), forceUnlock(), snooze, or any bypass API.
 */
class LockCoordinator(
    private val gateway: DpmGateway,
    private val freezer: AppFreezerApi,
    private val lockStateStore: LockStateStore,
    private val settingsRepository: SettingsRepository,
    private val criticalPackageResolver: CriticalPackageResolver,
    private val timeSource: TimeSource,
    private val selfPackageName: String = "com.limiter.app",
    private val monkModeRepository: MonkModeRepository? = null,
    private val punishmentRepository: PunishmentRepository? = null,
    private val usageLimitRepository: UsageLimitRepository? = null
) : UsageMonitorService.LimitReachedCallback {

    /**
     * Events emitted during reconciliation.
     */
    sealed interface LockEvent {
        data class LimitLocked(val pkg: String, val until: Long) : LockEvent
        data class WindowLocked(val pkg: String, val until: Long) : LockEvent
        data class MonkLocked(val pkg: String, val until: Long) : LockEvent
        data class PunishmentLocked(val pkg: String, val until: Long) : LockEvent
        data class Unlocked(val pkg: String) : LockEvent
    }

    /**
     * Sealed result for self-protection policy application.
     */
    sealed interface SelfProtectionResult {
        data object Applied : SelfProtectionResult
        data object NotDeviceOwner : SelfProtectionResult
        data class PartialOrFailed(
            val uninstallResult: DpmOperationResult,
            val userControlResult: DpmOperationResult
        ) : SelfProtectionResult
    }

    /** Single mutex for all lock/settings/physical-freeze mutations. */
    private val mutex = Mutex()

    /**
     * Sealed result of reconciliation.
     */
    sealed interface ReconcileResult {
        data class Ok(
            val events: List<LockEvent>,
            val selfProtection: SelfProtectionResult = SelfProtectionResult.Applied
        ) : ReconcileResult
        data object NotDeviceOwner : ReconcileResult
    }

    /**
     * Full reconciliation.
     *
     * Idempotent. Reconciles desired state + persisted state + actual DPM state.
     */
    suspend fun reconcile(): ReconcileResult = mutex.withLock {
        reconcileInternal()
    }

    /**
     * Called by the monitor service when a package's daily limit is reached.
     */
    override suspend fun onLimitReached(packageName: String, usedMillis: Long) {
        mutex.withLock {
            onLimitReachedInternal(packageName, usedMillis)
        }
    }

    /**
     * Trigger a punishment cooldown for [packageName].
     * Extends the lock deadline via lockUntilAtLeast (stricter restriction wins: max(existing, newUntil))
     * and physically freezes the package.
     */
    suspend fun triggerPunishment(packageName: String, durationMinutes: Int): Long = mutex.withLock {
        val now = timeSource.nowMillis()
        val until = now + durationMinutes * 60_000L
        punishmentRepository?.recordCooldown(packageName, until)
        lockStateStore.lockUntilAtLeast(packageName, until)
        val freezeResult = freezer.freeze(packageName)
        if (freezeResult !is DpmOperationResult.Ok) {
            safeLogE("Failed to freeze $packageName on punishment trigger: $freezeResult")
            lockStateStore.recordUnlockFailure(packageName, now)
        }
        until
    }

    /**
     * Called when a per-app daily Usage Limit (counted from 00:00) is reached or exceeded.
     * Locks [packageName] until next local midnight (00:00), respecting stricter precedence.
     */
    suspend fun onUsageLimitReached(packageName: String, usedMillis: Long) {
        mutex.withLock {
            onUsageLimitReachedInternal(packageName, usedMillis)
        }
    }

    // -----------------------------------------------------------------------
    // Internal reconciliation implementation
    // -----------------------------------------------------------------------

    private suspend fun reconcileInternal(): ReconcileResult {
        val now = timeSource.nowMillis()
        val zone = timeSource.zone()
        val events = mutableListOf<LockEvent>()

        // 1. Snapshot
        if (!gateway.isDeviceOwner()) {
            return ReconcileResult.NotDeviceOwner
        }

        val rawTargets = settingsRepository.snapshotTargets()
        val targets = rawTargets.toMutableMap()
        for ((pkg, config) in rawTargets) {
            if (config.dailyLimitMinutes > SettingsPolicy.MAX_DAILY_LIMIT_MINUTES) {
                val clamped = config.copy(dailyLimitMinutes = SettingsPolicy.MAX_DAILY_LIMIT_MINUTES)
                safeLogE("Clamping target $pkg daily limit from ${config.dailyLimitMinutes} to ${SettingsPolicy.MAX_DAILY_LIMIT_MINUTES} minutes")
                settingsRepository.putTarget(clamped)
                targets[pkg] = clamped
            }
        }
        val pendingChanges = settingsRepository.snapshotPending()
        val lockRecords = lockStateStore.snapshot().toMutableMap()
        val protectedPkgs = criticalPackageResolver.resolveProtected()

        // Horizon Clamp: inspect each stored lock record to prevent multi-day lock deadlines
        for ((pkg, record) in lockRecords.toMap()) {
            val lockedUntil = record.state as? LockState.LockedUntil ?: continue
            if (lockedUntil.untilEpochMillis > now + MAX_LOCK_HORIZON_MILLIS) {
                val config = targets[pkg]
                val clampedUntil = if (config != null && isInsideWindow(config, now, zone)) {
                    TimeMath.nextOccurrence(now, zone, config.revealAtMinuteOfDay)
                } else {
                    now
                }
                val clampedRecord = record.copy(state = LockState.LockedUntil(clampedUntil))
                lockRecords[pkg] = clampedRecord
                if (clampedUntil > now) {
                    lockStateStore.recordUnlock(pkg)
                    lockStateStore.lockUntilAtLeast(pkg, clampedUntil)
                }
            }
        }

        // 2. Apply mature deferred actions (32h removals / 32h disable / 4h Punishment edit)
        usageLimitRepository?.pruneExpiredLocks(now)
        punishmentRepository?.pruneExpired(now)

        val removedMonkPkgs = monkModeRepository?.applyMatureRemovals(now) ?: emptySet()
        val removedLimitPkgs = usageLimitRepository?.applyMatureRemovals(now) ?: emptySet()
        val punishmentApplied = punishmentRepository?.applyMatureChanges(now)
            ?: PunishmentRepository.MatureChangesResult()

        // 3. Build recovery set
        // Only recover packages using reliable Limiter-managed history:
        // configured targets + pending changes + persisted lock records + monk mode + usage limits + punishment.
        val monkConfig = monkModeRepository?.snapshot() ?: MonkModeConfig.EMPTY
        val punishmentConfig = punishmentRepository?.snapshotConfig() ?: PunishmentConfig.UNCONFIGURED
        val activeCooldowns = punishmentRepository?.snapshotActiveCooldowns() ?: emptyMap()
        val usageLimitConfig = usageLimitRepository?.snapshot() ?: UsageLimitConfig.EMPTY

        // Recalculate lock deadlines for packages whose 32h removal or Punishment disable just matured
        val newlyUnruled = removedMonkPkgs + removedLimitPkgs + punishmentApplied.removedPackages +
                (if (punishmentApplied.disabled) lockRecords.keys else emptySet())
        for (pkg in newlyUnruled) {
            val existingRecord = lockRecords[pkg] ?: continue
            if (existingRecord.state !is LockState.LockedUntil && existingRecord.state !is LockState.ReleasePending) continue

            val remainingCandidates = mutableListOf<Long>()
            if (pkg in monkConfig.selectedPackages && MonkModePolicy.isInMonkWindow(now, zone)) {
                remainingCandidates.add(MonkModePolicy.nextRevealMillis(now, zone))
            }
            if (punishmentConfig.isConfigured && pkg in punishmentConfig.selectedPackages) {
                activeCooldowns[pkg]?.takeIf { now < it }?.let { remainingCandidates.add(it) }
            }
            if (pkg in usageLimitConfig.limits) {
                usageLimitConfig.activeLocks[pkg]?.takeIf { now < it }?.let { remainingCandidates.add(it) }
            }
            val legacyCfg = targets[pkg]
            if (legacyCfg != null && isInsideWindow(legacyCfg, now, zone)) {
                remainingCandidates.add(TimeMath.nextOccurrence(now, zone, legacyCfg.revealAtMinuteOfDay))
            }

            val bestRemaining = remainingCandidates.maxOrNull()
            if (bestRemaining == null) {
                lockStateStore.recordReleasePending(pkg, now)
                lockRecords[pkg] = LockRecord(LockState.ReleasePending(now))
            } else {
                val currentUntil = (existingRecord.state as? LockState.LockedUntil)?.untilEpochMillis
                if (currentUntil == null || currentUntil != bestRemaining) {
                    lockStateStore.recordUnlock(pkg)
                    lockStateStore.lockUntilAtLeast(pkg, bestRemaining)
                    lockRecords[pkg] = LockRecord(LockState.LockedUntil(bestRemaining))
                }
            }
        }

        val managedPackages = (targets.keys +
                pendingChanges.map { it.packageName } +
                lockRecords.keys +
                monkConfig.selectedPackages +
                usageLimitConfig.limits.keys +
                usageLimitConfig.activeLocks.keys +
                activeCooldowns.keys).toSet()
        val recoverySet = managedPackages.toMutableSet()

        // 4. Recover missing packages and preserve recovery history
        // Never forget or remove a package's persistent record until its required physical restoration
        // has succeeded (hidden == false && suspended == false).
        for (pkg in recoverySet.toSet()) {
            val installStatus = gateway.getPackageInstallStatus(pkg)
            if (installStatus !is PackageInstallStatus.NotInstalled) {
                // If package is Installed OR Unknown (transient error), do NOT treat as missing!
                continue
            }
            val record = lockRecords[pkg]
                if (record != null) {
                    val lockedUntil = record.state as? LockState.LockedUntil
                    // Preserve active restrictions on configured targets:
                    // Active lock on configured target (pkg in targets && now < untilEpochMillis)
                    // must NEVER be destroyed by transient package visibility or temporary detection failures.
                    if (pkg in targets && lockedUntil != null && now < lockedUntil.untilEpochMillis) {
                        continue
                    }

                    // For an expired lock, release-pending, or unconfigured missing package,
                    // verify physical restoration before forgetting.
                    val isHidden = freezer.isHidden(pkg) == true
                    val isSuspended = freezer.isSuspended(pkg) == true

                    if (isHidden || isSuspended) {
                        val restoration = attemptIndependentUnfreeze(
                            pkg = pkg,
                            initialVisibilityRestored = !isHidden,
                            initialUnsuspensionRestored = !isSuspended
                        )

                        if (!restoration.isFullyRestored) {
                            // Unfreeze failed; retain recovery record with backoff
                            lockStateStore.recordUnlockFailure(
                                pkg = pkg,
                                now = now,
                                visibilityRestored = restoration.visibilityRestored,
                                unsuspensionRestored = restoration.unsuspensionRestored
                            )
                            val updated = lockStateStore.snapshot()[pkg]
                            if (updated != null) {
                                lockRecords[pkg] = updated
                            }
                            continue // Do NOT forget while physical restoration is incomplete!
                        }
                    }

                    // Physical restoration has succeeded (package is neither hidden nor suspended).
                    // If the package is no longer a target, monk app, usage limit, or cooldown, and has no pending changes, it can be safely forgotten.
                    if (pkg !in targets && pendingChanges.none { it.packageName == pkg } &&
                        pkg !in monkConfig.selectedPackages && pkg !in usageLimitConfig.limits &&
                        pkg !in activeCooldowns) {
                        lockStateStore.recordUnlock(pkg)
                        lockStateStore.clearUnlockRetry(pkg)
                        lockStateStore.forget(pkg)
                        lockRecords.remove(pkg)
                    } else {
                        // Still in targets: transition to Unlocked
                        lockStateStore.recordUnlock(pkg)
                        lockStateStore.clearUnlockRetry(pkg)
                        lockRecords[pkg] = LockRecord(LockState.Unlocked)
                    }
                }
        }

        // 5. Resolve expired locks and ReleasePending first
        for (pkg in recoverySet.toSet()) {
            val record = lockRecords[pkg] ?: continue
            val state = record.state

            val needsRelease = when (state) {
                is LockState.LockedUntil -> now >= state.untilEpochMillis
                is LockState.ReleasePending -> true
                is LockState.Unlocked -> false
            }

            if (!needsRelease) continue

            // Check exponential backoff retry window
            val retryAt = record.nextUnlockRetryAtMillis
            if (retryAt != null && now < retryAt) {
                continue // Backoff has not elapsed yet
            }

            // If Monk Mode immediately covers this package in [00:00, 20:00) and it is not undergoing release,
            // extend deadline directly to 20:00 without transient unfreeze/re-freeze at midnight.
            if (pkg in monkConfig.selectedPackages &&
                MonkModePolicy.isInMonkWindow(now, zone) &&
                pkg !in protectedPkgs &&
                state !is LockState.ReleasePending &&
                gateway.isPackageInstalled(pkg)
            ) {
                val monkUntil = MonkModePolicy.nextRevealMillis(now, zone)
                if (monkUntil > now) {
                    lockStateStore.lockUntilAtLeast(pkg, monkUntil)
                    lockRecords[pkg] = LockRecord(LockState.LockedUntil(monkUntil))
                    events.add(LockEvent.MonkLocked(pkg, monkUntil))
                    continue
                }
            }

            // Query package installation status
            val installStatus = gateway.getPackageInstallStatus(pkg)

            // If package is confirmed missing, step 4 handles physical verification
            if (installStatus is PackageInstallStatus.NotInstalled) continue

            // If status is Unknown:
            // An inconclusive package query does not normally authorize unhide, unsuspend, or release operations.
            // However, after 3 consecutive Unknown failures, attempt unfreeze fallback safely.
            // If both restoreVisibility and restoreSuspension succeed, transition to Unlocked and commit.
            if (installStatus is PackageInstallStatus.Unknown) {
                var visRestored = record.visibilityRestored || ((state as? LockState.ReleasePending)?.visibilityRestored ?: false)
                var unsusRestored = record.unsuspensionRestored || ((state as? LockState.ReleasePending)?.unsuspensionRestored ?: false)
                if (record.unlockFailureCount >= 3) {
                    val restoration = attemptIndependentUnfreeze(
                        pkg = pkg,
                        initialVisibilityRestored = visRestored,
                        initialUnsuspensionRestored = unsusRestored
                    )
                    visRestored = restoration.visibilityRestored
                    unsusRestored = restoration.unsuspensionRestored
                    if (restoration.isFullyRestored) {
                        lockStateStore.recordUnlock(pkg)
                        lockStateStore.clearUnlockRetry(pkg)
                        lockRecords[pkg] = LockRecord(LockState.Unlocked)
                        events.add(LockEvent.Unlocked(pkg))
                        continue
                    }
                }
                lockStateStore.recordUnlockFailure(
                    pkg = pkg,
                    now = now,
                    visibilityRestored = visRestored,
                    unsuspensionRestored = unsusRestored
                )
                val updated = lockStateStore.snapshot()[pkg]
                if (updated != null) {
                    lockRecords[pkg] = updated
                }
                continue
            }

            // Determine current restoration status
            var visibilityRestored = record.visibilityRestored || ((state as? LockState.ReleasePending)?.visibilityRestored ?: false)
            var unsuspensionRestored = record.unsuspensionRestored || ((state as? LockState.ReleasePending)?.unsuspensionRestored ?: false)

            val restoration = attemptIndependentUnfreeze(
                pkg = pkg,
                initialVisibilityRestored = visibilityRestored,
                initialUnsuspensionRestored = unsuspensionRestored
            )
            visibilityRestored = restoration.visibilityRestored
            unsuspensionRestored = restoration.unsuspensionRestored

            if (restoration.isFullyRestored) {
                // Both restored successfully!
                lockStateStore.recordUnlock(pkg)
                lockStateStore.clearUnlockRetry(pkg)
                lockRecords[pkg] = LockRecord(LockState.Unlocked)
                events.add(LockEvent.Unlocked(pkg))
            } else {
                // Partial or total failure: persist ReleasePending with partial progress flags and schedule backoff
                lockStateStore.recordUnlockFailure(
                    pkg = pkg,
                    now = now,
                    visibilityRestored = visibilityRestored,
                    unsuspensionRestored = unsuspensionRestored
                )
                val updated = lockStateStore.snapshot()[pkg]
                if (updated != null) {
                    lockRecords[pkg] = updated
                }
            }
        }

        // 6. Repair active locks
        for (pkg in recoverySet.toSet()) {
            if (!gateway.isPackageInstalled(pkg)) continue
            val record = lockRecords[pkg] ?: continue
            val lockedUntil = record.state as? LockState.LockedUntil ?: continue

            // Ensure reconciliation cannot re-freeze a package while it is
            // undergoing release (state is not ReleasePending) or protected.
            if (now < lockedUntil.untilEpochMillis && pkg !in protectedPkgs) {
                val retryAt = record.nextUnlockRetryAtMillis
                if (retryAt != null && now < retryAt) {
                    continue
                }
                val frozen = freezer.isFrozen(pkg)
                if (frozen != true) {
                    // Repair physical state — do not change logical until
                    val freezeResult = freezer.freeze(pkg)
                    if (freezeResult !is DpmOperationResult.Ok) {
                        safeLogE("Failed to repair freeze for $pkg: $freezeResult")
                        lockStateStore.recordUnlockFailure(pkg, now)
                        val updated = lockStateStore.snapshot()[pkg]
                        if (updated != null) {
                            lockRecords[pkg] = updated
                        }
                    } else {
                        if (record.unlockFailureCount > 0 || record.nextUnlockRetryAtMillis != null) {
                            lockStateStore.clearUnlockRetry(pkg)
                            val updated = lockStateStore.snapshot()[pkg]
                            if (updated != null) {
                                lockRecords[pkg] = updated
                            }
                        }
                    }
                }
            }
        }

        // 7. Apply pending changes after unlock
        val todayEpochDay = TimeMath.localEpochDay(now, zone)
        // Re-read lock records since some may have been unlocked
        val currentLockStates = lockRecords.mapValues { (_, record) -> record.state }
        val eligiblePending = SettingsPolicy.filterEligiblePending(
            pending = pendingChanges,
            todayEpochDay = todayEpochDay,
            lockStates = currentLockStates,
            protectedPackages = protectedPkgs
        )

        if (eligiblePending.isNotEmpty()) {
            val updatedTargets = targets.toMutableMap()
            val remainingPending = pendingChanges.toMutableList()

            for (change in eligiblePending) {
                when (gateway.getPackageInstallStatus(change.packageName)) {
                    is PackageInstallStatus.Unknown -> {
                        // Transient error: do NOT discard pending change, do NOT modify targets.
                        // Leave change in remainingPending so it retries on next reconciliation.
                        continue
                    }
                    is PackageInstallStatus.NotInstalled -> {
                        // Package is confirmed not installed on the device.
                        // Ensure removed from targets and clear pending change so it doesn't re-trigger indefinitely.
                        updatedTargets.remove(change.packageName)
                        remainingPending.removeAll { it.packageName == change.packageName }
                        continue
                    }
                    is PackageInstallStatus.Installed -> {
                        if (change.desired != null) {
                            updatedTargets[change.packageName] = change.desired
                        } else {
                            updatedTargets.remove(change.packageName)
                        }
                        remainingPending.removeAll { it.packageName == change.packageName }
                    }
                }
            }

            settingsRepository.setTargetsAndPending(updatedTargets, remainingPending)
        }

        // Recalculate effective targets after pending changes
        val effectiveTargets = settingsRepository.snapshotTargets()

        // 8. Enforce scheduled window locks
        for ((pkg, config) in effectiveTargets) {
            if (!gateway.isPackageInstalled(pkg)) continue
            val record = lockRecords[pkg]
            // Never re-lock a package that is already actively locked or undergoing release.
            if (record != null) {
                val isActivelyLocked = record.state is LockState.LockedUntil && now < record.state.untilEpochMillis
                val isUndergoingRelease = record.state is LockState.ReleasePending ||
                        record.nextUnlockRetryAtMillis != null ||
                        record.unlockFailureCount > 0 ||
                        record.unsuspensionRestored ||
                        record.visibilityRestored
                if (isActivelyLocked || isUndergoingRelease) continue
            }
            if (pkg in protectedPkgs) continue

            if (isInsideWindow(config, now, zone)) {
                val revealUntil = TimeMath.nextOccurrence(now, zone, config.revealAtMinuteOfDay)
                lockStateStore.lockUntilAtLeast(pkg, revealUntil)
                val freezeResult = freezer.freeze(pkg)
                if (freezeResult is DpmOperationResult.Ok) {
                    lockRecords[pkg] = LockRecord(LockState.LockedUntil(revealUntil))
                    events.add(LockEvent.WindowLocked(pkg, revealUntil))
                } else {
                    safeLogE("Failed to freeze $pkg during scheduled window: $freezeResult")
                    lockStateStore.recordUnlockFailure(pkg, now)
                    val updated = lockStateStore.snapshot()[pkg]
                    if (updated != null) {
                        lockRecords[pkg] = updated
                    }
                }
            }
        }

        // 9. Enforce Monk Mode scheduled window locks (00:00–20:00)
        if (MonkModePolicy.isInMonkWindow(now, zone)) {
            val monkUntil = MonkModePolicy.nextRevealMillis(now, zone)
            for (pkg in monkConfig.selectedPackages) {
                if (!gateway.isPackageInstalled(pkg)) continue
                if (pkg in protectedPkgs) continue
                val record = lockRecords[pkg]
                if (record != null) {
                    val isActivelyLocked = record.state is LockState.LockedUntil && now < record.state.untilEpochMillis
                    val isUndergoingRelease = record.state is LockState.ReleasePending ||
                            record.nextUnlockRetryAtMillis != null ||
                            record.unlockFailureCount > 0 ||
                            record.unsuspensionRestored ||
                            record.visibilityRestored
                    if (isActivelyLocked && (record.state as LockState.LockedUntil).untilEpochMillis >= monkUntil) {
                        continue
                    }
                    if (isUndergoingRelease) continue
                }
                lockStateStore.lockUntilAtLeast(pkg, monkUntil)
                val freezeResult = freezer.freeze(pkg)
                if (freezeResult is DpmOperationResult.Ok) {
                    val currentUntil = (lockRecords[pkg]?.state as? LockState.LockedUntil)?.untilEpochMillis ?: 0L
                    lockRecords[pkg] = LockRecord(LockState.LockedUntil(maxOf(currentUntil, monkUntil)))
                    events.add(LockEvent.MonkLocked(pkg, monkUntil))
                } else {
                    safeLogE("Failed to freeze monk target $pkg: $freezeResult")
                    lockStateStore.recordUnlockFailure(pkg, now)
                }
            }
        }

        // 10. Enforce active Punishment cooldown locks
        for ((pkg, until) in activeCooldowns) {
            if (!punishmentConfig.isConfigured || pkg !in punishmentConfig.selectedPackages) continue
            if (now >= until) continue
            if (!gateway.isPackageInstalled(pkg)) continue
            if (pkg in protectedPkgs) continue
            val record = lockRecords[pkg]
            if (record != null) {
                val isActivelyLocked = record.state is LockState.LockedUntil && now < record.state.untilEpochMillis
                if (isActivelyLocked && (record.state as LockState.LockedUntil).untilEpochMillis >= until) {
                    continue
                }
            }
            lockStateStore.lockUntilAtLeast(pkg, until)
            val freezeResult = freezer.freeze(pkg)
            if (freezeResult is DpmOperationResult.Ok) {
                val currentUntil = (lockRecords[pkg]?.state as? LockState.LockedUntil)?.untilEpochMillis ?: 0L
                lockRecords[pkg] = LockRecord(LockState.LockedUntil(maxOf(currentUntil, until)))
                events.add(LockEvent.PunishmentLocked(pkg, until))
            } else {
                safeLogE("Failed to freeze punishment target $pkg: $freezeResult")
                lockStateStore.recordUnlockFailure(pkg, now)
            }
        }

        // 11. Enforce active per-app daily usage limit midnight locks
        for ((pkg, until) in usageLimitConfig.activeLocks) {
            if (pkg !in usageLimitConfig.limits) continue
            if (now >= until) continue
            if (!gateway.isPackageInstalled(pkg)) continue
            if (pkg in protectedPkgs) continue
            val record = lockRecords[pkg]
            if (record != null) {
                val isActivelyLocked = record.state is LockState.LockedUntil && now < record.state.untilEpochMillis
                val isUndergoingRelease = record.state is LockState.ReleasePending ||
                        record.nextUnlockRetryAtMillis != null ||
                        record.unlockFailureCount > 0 ||
                        record.unsuspensionRestored ||
                        record.visibilityRestored
                if (isUndergoingRelease) continue
                if (isActivelyLocked && (record.state as LockState.LockedUntil).untilEpochMillis >= until) {
                    continue
                }
            }
            lockStateStore.lockUntilAtLeast(pkg, until)
            val freezeResult = freezer.freeze(pkg)
            if (freezeResult is DpmOperationResult.Ok) {
                val currentUntil = (lockRecords[pkg]?.state as? LockState.LockedUntil)?.untilEpochMillis ?: 0L
                lockRecords[pkg] = LockRecord(LockState.LockedUntil(maxOf(currentUntil, until)))
                events.add(LockEvent.LimitLocked(pkg, until))
            } else {
                safeLogE("Failed to freeze usage-limit target $pkg: $freezeResult")
                lockStateStore.recordUnlockFailure(pkg, now)
            }
        }

        // 12. Orphan physical freeze recovery
        for (pkg in recoverySet.toSet()) {
            if (!gateway.isPackageInstalled(pkg)) continue
            val record = lockRecords[pkg]
            val isUnlocked = record == null || record.state is LockState.Unlocked

            if (isUnlocked) {
                val hidden = freezer.isHidden(pkg) == true
                val suspended = freezer.isSuspended(pkg) == true

                if (hidden || suspended) {
                    // Check if this package should be newly locked by window/limit/monk/punishment rules
                    val config = effectiveTargets[pkg]
                    val shouldBeLocked = (config != null &&
                            pkg !in protectedPkgs &&
                            isInsideWindow(config, now, zone)) ||
                            (pkg in monkConfig.selectedPackages &&
                                    pkg !in protectedPkgs &&
                                    MonkModePolicy.isInMonkWindow(now, zone)) ||
                            (punishmentConfig.isConfigured && pkg in punishmentConfig.selectedPackages &&
                                    activeCooldowns[pkg]?.let { now < it && pkg !in protectedPkgs } == true) ||
                            (pkg in usageLimitConfig.limits &&
                                    usageLimitConfig.activeLocks[pkg]?.let { now < it && pkg !in protectedPkgs } == true)

                    if (!shouldBeLocked) {
                        val restoration = attemptIndependentUnfreeze(
                            pkg = pkg,
                            initialVisibilityRestored = !hidden,
                            initialUnsuspensionRestored = !suspended
                        )

                        if (restoration.isFullyRestored) {
                            lockStateStore.recordUnlock(pkg)
                            lockStateStore.clearUnlockRetry(pkg)
                            lockRecords[pkg] = LockRecord(LockState.Unlocked)
                            events.add(LockEvent.Unlocked(pkg))
                        } else {
                            // Persist ReleasePending and retry on failure so recovery history is NOT lost!
                            lockStateStore.recordUnlockFailure(
                                pkg = pkg,
                                now = now,
                                visibilityRestored = restoration.visibilityRestored,
                                unsuspensionRestored = restoration.unsuspensionRestored
                            )
                            val updated = lockStateStore.snapshot()[pkg]
                            if (updated != null) {
                                lockRecords[pkg] = updated
                            }
                        }
                    }
                }
            }
        }

        // 13. Protected package transition
        for (pkg in recoverySet.toSet()) {
            if (!gateway.isPackageInstalled(pkg)) continue
            if (pkg !in protectedPkgs) continue

            val record = lockRecords[pkg]
            val isRestricted = freezer.isHidden(pkg) == true || freezer.isSuspended(pkg) == true

            // Protected + no active lock record (null or Unlocked) + physically restricted -> recover
            if ((record == null || record.state is LockState.Unlocked) && isRestricted) {
                freezer.restoreSuspension(pkg)
                freezer.restoreVisibility(pkg)
            }
        }

        // Enforce self-protection policies
        val selfProtection = enforceSelfProtection()

        return ReconcileResult.Ok(events, selfProtection)
    }

    /**
     * onLimitReached implementation.
     */
    @Suppress("UNUSED_PARAMETER")
    private suspend fun onLimitReachedInternal(packageName: String, usedMillis: Long) {
        val now = timeSource.nowMillis()
        val zone = timeSource.zone()

        // Ignore if Device Owner absent
        if (!gateway.isDeviceOwner()) return

        // Ignore if package not installed
        if (!gateway.isPackageInstalled(packageName)) return

        // Ignore if protected
        val protectedPkgs = criticalPackageResolver.resolveProtected()
        if (packageName in protectedPkgs) return

        // Ignore if not effective target
        val targets = settingsRepository.snapshotTargets()
        val config = targets[packageName] ?: return

        // Ignore if already locked until a future instant >= target midnight OR undergoing release
        val nextReveal = TimeMath.nextOccurrence(now, zone, config.revealAtMinuteOfDay)
        val nextMidnight = TimeMath.nextLocalMidnightMillis(now, zone)
        val until = maxOf(nextReveal, nextMidnight)

        val lockRecords = lockStateStore.snapshot()
        val existing = lockRecords[packageName]
        if (existing != null) {
            val lockedUntil = existing.state as? LockState.LockedUntil
            if (lockedUntil != null && lockedUntil.untilEpochMillis >= until && lockedUntil.untilEpochMillis > now) {
                return
            }
            val isUndergoingRelease = existing.state is LockState.ReleasePending ||
                    existing.nextUnlockRetryAtMillis != null ||
                    existing.unlockFailureCount > 0 ||
                    existing.unsuspensionRestored ||
                    existing.visibilityRestored
            if (isUndergoingRelease) {
                return // Undergoing release, do not re-lock
            }
        }

        // 1. Persist lock (persist first, then freeze)
        lockStateStore.lockUntilAtLeast(packageName, until)

        // 2. Freeze
        val freezeResult = freezer.freeze(packageName)
        if (freezeResult !is DpmOperationResult.Ok) {
            safeLogE("Failed to freeze $packageName on limit reached: $freezeResult")
            lockStateStore.recordUnlockFailure(packageName, now)
        }
    }

    private suspend fun onUsageLimitReachedInternal(packageName: String, usedMillis: Long) {
        val now = timeSource.nowMillis()
        val zone = timeSource.zone()

        if (!gateway.isDeviceOwner()) return
        if (!gateway.isPackageInstalled(packageName)) return
        if (packageName in criticalPackageResolver.resolveProtected()) return

        val repo = usageLimitRepository ?: return
        val limitConfig = repo.snapshot()
        val entry = limitConfig.limits[packageName] ?: return
        if (usedMillis < entry.limitMinutes * 60_000L) return

        val until = TimeMath.nextLocalMidnightMillis(now, zone)
        val existing = lockStateStore.snapshot()[packageName]
        if (existing != null) {
            val isUndergoingRelease = existing.state is LockState.ReleasePending ||
                    existing.nextUnlockRetryAtMillis != null ||
                    existing.unlockFailureCount > 0 ||
                    existing.unsuspensionRestored ||
                    existing.visibilityRestored
            if (isUndergoingRelease) return
        }

        repo.recordActiveLock(packageName, until)
        lockStateStore.lockUntilAtLeast(packageName, until)

        if (freezer.isFrozen(packageName) != true) {
            val freezeResult = freezer.freeze(packageName)
            if (freezeResult !is DpmOperationResult.Ok) {
                safeLogE("Failed to freeze $packageName on usage limit reached: $freezeResult")
                lockStateStore.recordUnlockFailure(packageName, now)
            }
        }
    }

    /**
     * Enforce Device Owner policies on Limiter itself.
     */
    fun enforceSelfProtection(): SelfProtectionResult {
        if (!gateway.isDeviceOwner()) return SelfProtectionResult.NotDeviceOwner

        // Block uninstall
        val uninstallResult = gateway.setUninstallBlocked(selfPackageName, true)

        // Disable user control (prevents clear-data, force-stop)
        val userControlResult = gateway.setUserControlDisabled(listOf(selfPackageName))

        // Lock OS Date, Time, and TimeZone
        gateway.enforceTimeTamperProtection()

        return if (uninstallResult is DpmOperationResult.Ok && userControlResult is DpmOperationResult.Ok) {
            SelfProtectionResult.Applied
        } else {
            SelfProtectionResult.PartialOrFailed(
                uninstallResult = uninstallResult,
                userControlResult = userControlResult
            )
        }
    }

    /**
     * Check if the current time is inside the configured lock window:
     *   hideAt < revealAt: [hideAt, revealAt)
     *   hideAt > revealAt: [hideAt, 1440) OR [0, revealAt)
     */
    private fun isInsideWindow(
        config: TargetAppConfig,
        nowMillis: Long,
        zone: java.time.ZoneId
    ): Boolean = SelfLockPolicy.isInsideWindow(config, nowMillis, zone)

    /**
     * Submit a configuration edit.
     * Enforces self-lock policy at the authoritative mutation boundary within the single mutex.
     */
    suspend fun tryEditConfig(config: TargetAppConfig): com.limiter.app.policy.SettingsPolicy.EditResult = mutex.withLock {
        val now = timeSource.nowMillis()
        val zone = timeSource.zone()
        
        val targets = settingsRepository.snapshotTargets()
        val protectedPkgs = criticalPackageResolver.resolveProtected()

        // Enforce self-lock: management controls locked during active restriction window
        val selfLock = SelfLockPolicy.calculateSelfLockStatus(targets, now, zone, protectedPkgs)
        val isNewTarget = config.packageName !in targets

        // Protected packages cannot be added or edited as targets
        if (config.packageName in protectedPkgs) {
            return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Protected
        }
        
        // Treat as Add if it doesn't exist
        if (isNewTarget) {
            if (!SelfLockGate.isActionAllowed(SelfLockAction.AddTarget(config.packageName, config), selfLock)) {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.SelfLocked
            }
            val addResult = com.limiter.app.policy.SettingsPolicy.evaluateAdd(config, targets, protectedPkgs)
            if (addResult is com.limiter.app.policy.SettingsPolicy.AddResult.Ok) {
                settingsRepository.putTarget(addResult.config)
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Applied(addResult.config)
            } else if (addResult is com.limiter.app.policy.SettingsPolicy.AddResult.Protected) {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Protected
            } else if (addResult is com.limiter.app.policy.SettingsPolicy.AddResult.Duplicate) {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Duplicate
            } else if (addResult is com.limiter.app.policy.SettingsPolicy.AddResult.SelfLocked) {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.SelfLocked
            } else if (addResult is com.limiter.app.policy.SettingsPolicy.AddResult.Invalid) {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Invalid(addResult.reason)
            } else {
                return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.Invalid("Add failed: $addResult")
            }
        }

        val existing = targets[config.packageName] ?: return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.NotFound

        // Enforce self-lock: blocks loosening (limit increase, window loosening), allows tightening (e.g. limit decrease)
        val editAction = SelfLockAction.EditTarget(config.packageName, existing, config)
        if (!SelfLockGate.isActionAllowed(editAction, selfLock)) {
            return@withLock com.limiter.app.policy.SettingsPolicy.EditResult.SelfLocked
        }

        val editResult = com.limiter.app.policy.SettingsPolicy.evaluateEdit(config, targets, now, zone)

        when (editResult) {
            is com.limiter.app.policy.SettingsPolicy.EditResult.Applied -> {
                settingsRepository.putTarget(editResult.config)
                settingsRepository.removePending(config.packageName)
            }
            is com.limiter.app.policy.SettingsPolicy.EditResult.Deferred -> {
                settingsRepository.putPending(editResult.pending)
            }
            is com.limiter.app.policy.SettingsPolicy.EditResult.PartialApplied -> {
                settingsRepository.putTarget(editResult.appliedNow)
                settingsRepository.putPending(editResult.pending)
            }
            else -> {}
        }
        
        return@withLock editResult
    }

    /**
     * Submit a configuration removal.
     * Enforces self-lock policy at the authoritative mutation boundary within the single mutex.
     */
    suspend fun tryRemoveConfig(packageName: String): com.limiter.app.policy.SettingsPolicy.RemoveResult = mutex.withLock {
        val now = timeSource.nowMillis()
        val zone = timeSource.zone()
        val targets = settingsRepository.snapshotTargets()
        val protectedPkgs = criticalPackageResolver.resolveProtected()

        // Enforce self-lock: removing a target is loosening and strictly blocked during self-lock
        val selfLock = SelfLockPolicy.calculateSelfLockStatus(targets, now, zone, protectedPkgs)
        if (!SelfLockGate.isActionAllowed(SelfLockAction.RemoveTarget(packageName), selfLock)) {
            return@withLock com.limiter.app.policy.SettingsPolicy.RemoveResult.SelfLocked
        }
        
        val removeResult = com.limiter.app.policy.SettingsPolicy.evaluateRemove(packageName, targets, now, zone)
        if (removeResult is com.limiter.app.policy.SettingsPolicy.RemoveResult.Deferred) {
            settingsRepository.putPending(removeResult.pending)
        }
        
        return@withLock removeResult
    }

    private data class RestorationResult(
        val visibilityRestored: Boolean,
        val unsuspensionRestored: Boolean
    ) {
        val isFullyRestored: Boolean get() = visibilityRestored && unsuspensionRestored
    }

    private fun attemptIndependentUnfreeze(
        pkg: String,
        initialVisibilityRestored: Boolean,
        initialUnsuspensionRestored: Boolean
    ): RestorationResult {
        var vis = initialVisibilityRestored
        var unsusp = initialUnsuspensionRestored
        if (!unsusp) {
            if (freezer.restoreSuspension(pkg) is DpmOperationResult.Ok) {
                unsusp = true
            }
        }
        if (!vis) {
            if (freezer.restoreVisibility(pkg) is DpmOperationResult.Ok) {
                vis = true
            }
        }
        return RestorationResult(vis, unsusp)
    }

    companion object {
        private const val MAX_LOCK_HORIZON_MILLIS = 36L * 60L * 60L * 1000L

        private fun safeLogE(msg: String, tr: Throwable? = null) {
            try {
                if (tr != null) android.util.Log.e("Limiter", msg, tr) else android.util.Log.e("Limiter", msg)
            } catch (_: Throwable) {
                System.err.println("Limiter: $msg")
            }
        }
    }
}
