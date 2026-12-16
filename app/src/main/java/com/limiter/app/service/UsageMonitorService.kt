package com.limiter.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.limiter.app.LimiterApp
import com.limiter.app.model.LockState
import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.UsageSnapshot
import com.limiter.app.policy.ContinuousUsageCalculator
import com.limiter.app.policy.MonkModePolicy
import com.limiter.app.policy.PollPlanner
import com.limiter.app.scheduler.TimeWindowScheduler
import com.limiter.app.time.TimeMath
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that monitors usage for all target packages.
 *
 * On each tick:
 *   1. Verify Device Owner
 *   2. Verify Usage Access
 *   3. Read usage
 *   4. Publish snapshot
 *   5. For every effective target: if usedMillis >= limit → callback onLimitReached
 *   6. Wait according to PollPlanner
 *
 * The service never directly freezes a package.
 * No lock semantics belong inside the service.
 *
 * Uses foregroundServiceType="systemExempted" for Device Owner on API 34+.
 */
class UsageMonitorService : LifecycleService() {

    companion object {
        private const val CHANNEL_ID = "limiter_monitor"
        private const val NOTIFICATION_ID = 1
        private const val NO_USAGE_ACCESS_RETRY_MS = 60_000L

        val LOOP_ERROR_BACKOFF_MS = longArrayOf(5_000L, 10_000L, 30_000L, 60_000L)

        fun calculateLoopBackoff(consecutiveFailures: Int): Long {
            if (consecutiveFailures <= 0) return 0L
            val index = (consecutiveFailures - 1).coerceIn(0, LOOP_ERROR_BACKOFF_MS.size - 1)
            return LOOP_ERROR_BACKOFF_MS[index]
        }

        fun start(context: Context) {
            try {
                val intent = Intent(context, UsageMonitorService::class.java)
                context.startForegroundService(intent)
            } catch (e: android.app.ForegroundServiceStartNotAllowedException) {
                android.util.Log.e("Limiter", "Foreground service start not allowed in UsageMonitorService.start", e)
            } catch (e: Exception) {
                android.util.Log.e("Limiter", "Failed to start UsageMonitorService", e)
            }
        }

        fun stop(context: Context) {
            try {
                val intent = Intent(context, UsageMonitorService::class.java)
                context.stopService(intent)
            } catch (e: Exception) {
                android.util.Log.e("Limiter", "Failed to stop UsageMonitorService", e)
            }
        }
    }

    /**
     * Callback interface for limit-reached events.
     */
    interface LimitReachedCallback {
        suspend fun onLimitReached(packageName: String, usedMillis: Long)
    }

    private var monitorJob: Job? = null
    internal var consecutiveLoopFailures: Int = 0
        private set

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        if (monitorJob?.isActive == true) {
            return START_STICKY
        }

        monitorJob = lifecycleScope.launch {
            monitorLoop()
        }

        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        super.onDestroy()
    }

    private suspend fun monitorLoop() {
        val app = application as LimiterApp
        val reader = app.usageStatsReader
        val snapshotStore = app.usageSnapshotStore
        val settingsRepo = app.settingsRepository
        val callback = app.limitReachedCallback

        while (lifecycleScope.coroutineContext[Job]?.isActive == true) {
            try {
                // 1. Verify Device Owner
                if (!app.isDeviceOwner()) {
                    // Publish DeviceOwnerRequired status — don't fabricate enforcement
                    snapshotStore.clear()
                    delay(NO_USAGE_ACCESS_RETRY_MS)
                    continue
                }

                // 2. Verify Usage Access
                if (!reader.hasUsageAccess()) {
                    snapshotStore.clear()
                    delay(NO_USAGE_ACCESS_RETRY_MS)
                    continue
                }

                // 3 & 4 & 5. Read usage, publish snapshots, check limits
                val targets = settingsRepo.snapshotTargets()
                val usageLimitConfig = app.usageLimitRepository.snapshot()
                val monkConfig = app.monkModeRepository.snapshot()
                var minRemaining = Long.MAX_VALUE

                val nowMillis = app.timeSource.nowMillis()
                val zone = app.timeSource.zone()
                val dayStartMillis = TimeMath.localMidnightMillis(nowMillis, zone)
                val nextMidnightMillis = TimeMath.nextLocalMidnightMillis(nowMillis, zone)
                val inMonkWindow = MonkModePolicy.isInMonkWindow(nowMillis, zone)

                val allUsageKeys = (targets.keys + usageLimitConfig.limits.keys).toSet()
                val allSnapshots = mutableMapOf<String, UsageSnapshot.Available>()
                val usageMap = reader.readTodayUsageMillisBatch(allUsageKeys)
                val existingSnapshots = snapshotStore.getSnapshots()
                val storedDayStart = snapshotStore.getStoredDayStartMillis()
                val existingLockRecords = app.lockStateStore.snapshot()
                var needsReschedule = false

                for ((pkg, config) in targets) {
                    val rawUsedMillis = usageMap[pkg] ?: 0L
                    // Enforce Monotonic Daily Usage (Anti-Reset) within the same local calendar day
                    val usedMillis = if (storedDayStart == dayStartMillis && existingSnapshots.containsKey(pkg)) {
                        maxOf(rawUsedMillis, existingSnapshots[pkg]?.usedMillis ?: 0L)
                    } else {
                        rawUsedMillis
                    }

                    val effectiveDailyLimitMinutes = minOf(config.dailyLimitMinutes, com.limiter.app.policy.SettingsPolicy.MAX_DAILY_LIMIT_MINUTES)
                    val limitMillis = effectiveDailyLimitMinutes * 60_000L
                    val remainingMillis = (limitMillis - usedMillis).coerceAtLeast(0)

                    val snapshot = UsageSnapshot.Available(
                        packageName = pkg,
                        usedMillis = usedMillis,
                        remainingMillis = remainingMillis,
                        limitMinutes = effectiveDailyLimitMinutes
                    )
                    allSnapshots[pkg] = snapshot

                    if (remainingMillis < minRemaining) {
                        minRemaining = remainingMillis
                    }

                    // 5. Check limit: usedMillis >= limitMillis
                    if (usedMillis >= limitMillis) {
                        callback?.onLimitReached(pkg, usedMillis)
                        needsReschedule = true
                    }
                }

                // 5.1. Check per-app daily Usage Limits (counted from 00:00, coexists with Monk Mode 20:00-00:00)
                for ((pkg, limitEntry) in usageLimitConfig.limits) {
                    val rawUsedMillis = usageMap[pkg] ?: 0L
                    val usedMillis = if (storedDayStart == dayStartMillis && existingSnapshots.containsKey(pkg)) {
                        maxOf(rawUsedMillis, existingSnapshots[pkg]?.usedMillis ?: 0L)
                    } else {
                        rawUsedMillis
                    }

                    val limitMillis = limitEntry.limitMinutes * 60_000L
                    val remainingMillis = (limitMillis - usedMillis).coerceAtLeast(0L)

                    allSnapshots[pkg] = UsageSnapshot.Available(
                        packageName = pkg,
                        usedMillis = usedMillis,
                        remainingMillis = remainingMillis,
                        limitMinutes = limitEntry.limitMinutes
                    )

                    val recState = existingLockRecords[pkg]?.state
                    val alreadyLockedThroughMidnight = recState is LockState.LockedUntil &&
                            nowMillis < recState.untilEpochMillis &&
                            recState.untilEpochMillis >= nextMidnightMillis

                    val frozenByMonk = inMonkWindow && pkg in monkConfig.selectedPackages
                    if (!alreadyLockedThroughMidnight && (!frozenByMonk || usedMillis >= limitMillis)) {
                        if (remainingMillis < minRemaining) {
                            minRemaining = remainingMillis
                        }
                    }

                    if (usedMillis >= limitMillis && !alreadyLockedThroughMidnight) {
                        app.lockCoordinator.onUsageLimitReached(pkg, usedMillis)
                        needsReschedule = true
                    }
                }

                snapshotStore.publishAll(allSnapshots, dayStartMillis)

                // 5.2. Check continuous usage for punishment mode targets
                val punishmentConfig = app.punishmentRepository.snapshotConfig()
                if (punishmentConfig.isConfigured) {
                    val durationMins = punishmentConfig.durationMinutes!!
                    val gapToleranceMs = punishmentConfig.gapToleranceSeconds!! * 1000L
                    val queryStart = nowMillis - (75L * 60 * 1000)
                    val punishmentEvents = reader.queryEvents(queryStart, nowMillis)

                    for (pkg in punishmentConfig.selectedPackages) {
                        val currentRecord = app.lockStateStore.snapshot()[pkg]
                        val isLocked = currentRecord?.state is LockState.LockedUntil &&
                                (currentRecord.state as LockState.LockedUntil).untilEpochMillis > nowMillis
                        if (!isLocked) {
                            val res = ContinuousUsageCalculator.calculateContinuousForegroundMillis(
                                events = punishmentEvents,
                                packageName = pkg,
                                nowMillis = nowMillis,
                                gapToleranceMillis = gapToleranceMs
                            )
                            if (res.isThresholdExceeded) {
                                app.lockCoordinator.triggerPunishment(pkg, durationMins)
                                needsReschedule = true
                            }
                        }
                    }
                }

                // 5.5. Watchdog check: reconcile and reschedule if any lock deadline, retry, or deferred action is due
                val currentLockRecords = app.lockStateStore.snapshot()
                val earliestPendingMatureAt = TimeWindowScheduler.calculateEarliestPendingApplyMillis(
                    monkConfig = monkConfig,
                    punishmentConfig = punishmentConfig,
                    usageLimitConfig = usageLimitConfig
                )
                val reconciled = UsageMonitorWatchdog.reconcileIfDue(
                    records = currentLockRecords,
                    now = nowMillis,
                    earliestPendingMatureAtMillis = earliestPendingMatureAt
                ) {
                    app.lockCoordinator.reconcile()
                }

                if (needsReschedule || reconciled) {
                    app.timeWindowScheduler.rescheduleIfPlanChanged()
                }

                // Successful poll cycle: reset consecutive failure count
                consecutiveLoopFailures = 0

                // 6. Wait according to PollPlanner
                val delayMs = if (minRemaining == Long.MAX_VALUE) {
                    PollPlanner.nextDelayMillis(Long.MAX_VALUE)
                } else if (minRemaining <= 0) {
                    // All targets reached limit or have 0 remaining; wait 30s instead of spinning at 0ms
                    30_000L
                } else {
                    PollPlanner.nextDelayMillis(minRemaining)
                }

                delay(delayMs)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                consecutiveLoopFailures++
                val backoffMs = calculateLoopBackoff(consecutiveLoopFailures)
                android.util.Log.e(
                    "Limiter",
                    "Recovered from unexpected exception in monitorLoop (consecutive failures: $consecutiveLoopFailures, backoff: ${backoffMs}ms)",
                    e
                )
                delay(backoffMs)
            }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Limiter Monitor",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Monitors app usage limits"
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_recent_history)
            .setContentTitle("Limiter")
            .setContentText("Monitoring app usage")
            .setOngoing(true)
            .build()
    }
}
