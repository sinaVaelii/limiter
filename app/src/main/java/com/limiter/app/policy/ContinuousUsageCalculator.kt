package com.limiter.app.policy

import com.limiter.app.model.PunishmentConfig
import com.limiter.app.model.UsageEventRecord
import com.limiter.app.model.UsageEventRecord.EventType

/**
 * Pure policy calculator for continuous usage of target applications.
 *
 * Takes a list of [UsageEventRecord]s, isolates sessions for [packageName],
 * bridges pauses shorter than or equal to [gapToleranceMillis], and computes
 * the continuous foreground usage duration of the current active session up to [nowMillis].
 *
 * No Android dependencies. Fully testable with fake inputs.
 */
object ContinuousUsageCalculator {

    data class ContinuousUsageResult(
        val continuousMillis: Long,
        val isThresholdExceeded: Boolean,
        val sessionCount: Int
    )

    private data class Interval(val start: Long, val end: Long) {
        val duration: Long get() = maxOf(0L, end - start)
    }

    /**
     * Calculates the continuous foreground milliseconds of the most recent active session
     * for [packageName] ending at or near [nowMillis].
     *
     * @param events Usage events covering lookback period up to [nowMillis].
     * @param packageName Target package name.
     * @param nowMillis Current timestamp.
     * @param gapToleranceMillis Maximum allowed inactivity gap between foreground intervals
     *                           before the continuous session is considered broken.
     */
    fun calculateContinuousForegroundMillis(
        events: List<UsageEventRecord>,
        packageName: String,
        nowMillis: Long,
        gapToleranceMillis: Long
    ): ContinuousUsageResult {
        val relevant = events
            .filter {
                (it.packageName == packageName || it.eventType == EventType.DEVICE_SHUTDOWN) &&
                        it.timestampMillis <= nowMillis
            }
            .sortedBy { it.timestampMillis }

        if (relevant.isEmpty()) {
            return ContinuousUsageResult(0L, false, 0)
        }

        // 1. Build distinct non-overlapping foreground intervals
        val intervals = mutableListOf<Interval>()
        val activeActivities = mutableSetOf<String>()
        var sessionStart: Long? = null

        fun activityKey(event: UsageEventRecord): String = event.className ?: "unknown"

        for (event in relevant) {
            when (event.eventType) {
                EventType.ACTIVITY_RESUMED -> {
                    if (event.packageName != packageName) continue
                    val key = activityKey(event)
                    if (activeActivities.isEmpty()) {
                        sessionStart = event.timestampMillis
                    }
                    activeActivities.add(key)
                }
                EventType.ACTIVITY_PAUSED,
                EventType.ACTIVITY_STOPPED -> {
                    if (event.packageName != packageName) continue
                    val key = activityKey(event)
                    if (key in activeActivities) {
                        activeActivities.remove(key)
                        if (activeActivities.isEmpty() && sessionStart != null) {
                            val end = minOf(event.timestampMillis, nowMillis)
                            if (end > sessionStart) {
                                intervals.add(Interval(sessionStart, end))
                            }
                            sessionStart = null
                        }
                    }
                }
                EventType.DEVICE_SHUTDOWN -> {
                    if (activeActivities.isNotEmpty() && sessionStart != null) {
                        val end = minOf(event.timestampMillis, nowMillis)
                        if (end > sessionStart) {
                            intervals.add(Interval(sessionStart, end))
                        }
                    }
                    activeActivities.clear()
                    sessionStart = null
                }
            }
        }

        // Still active at nowMillis
        if (activeActivities.isNotEmpty() && sessionStart != null) {
            val end = nowMillis
            if (end > sessionStart) {
                intervals.add(Interval(sessionStart, end))
            }
        }

        if (intervals.isEmpty()) {
            return ContinuousUsageResult(0L, false, 0)
        }

        // 2. Scan intervals backwards from the latest to find the contiguous chain
        // connected by gaps <= gapToleranceMillis.
        val lastInterval = intervals.last()
        // If the last interval ended longer than gapToleranceMillis ago from nowMillis,
        // and no activity is currently running, the continuous session has already elapsed/reset.
        val timeSinceLastEnd = nowMillis - lastInterval.end
        if (timeSinceLastEnd > gapToleranceMillis) {
            return ContinuousUsageResult(0L, false, 0)
        }

        var chainDuration = lastInterval.duration
        var chainCount = 1

        for (i in intervals.size - 2 downTo 0) {
            val nextInterval = intervals[i + 1]
            val currInterval = intervals[i]
            val gap = nextInterval.start - currInterval.end
            if (gap <= gapToleranceMillis) {
                chainDuration += currInterval.duration
                chainCount++
            } else {
                // Gap exceeded tolerance; chain breaks
                break
            }
        }

        val exceeded = chainDuration >= PunishmentConfig.CONTINUOUS_USAGE_THRESHOLD_MILLIS
        return ContinuousUsageResult(
            continuousMillis = chainDuration,
            isThresholdExceeded = exceeded,
            sessionCount = chainCount
        )
    }
}
