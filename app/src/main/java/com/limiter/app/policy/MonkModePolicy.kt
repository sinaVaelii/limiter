package com.limiter.app.policy

import com.limiter.app.model.MonkModeConfig
import com.limiter.app.time.TimeMath
import java.time.Instant
import java.time.ZoneId

/**
 * Pure policy logic for Monk Mode time-window evaluation.
 *
 * The restriction window is fixed at 00:00–20:00 local device time.
 * Convention: inclusive at hideAt (00:00), exclusive at revealAt (20:00).
 * This matches the existing limiter convention in SelfLockPolicy.isInsideWindow:
 *   hideAt < revealAt → currentMinute in [hide, reveal)  (same-day case)
 *
 * Since 0 < 1200, the same-day branch applies:
 *   isActive iff currentMinuteOfDay in [0, 1200)   i.e. 00:00 ≤ local time < 20:00
 *
 * No Android dependencies. Fully testable with fake inputs.
 */
object MonkModePolicy {

    /**
     * Returns true if [nowMillis] falls within the Monk Mode restriction window
     * [00:00, 20:00) in [zone].
     *
     * Uses the same integer-minute arithmetic as SelfLockPolicy.isInsideWindow.
     */
    fun isInMonkWindow(nowMillis: Long, zone: ZoneId): Boolean {
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zone)
        val currentMinute = nowZoned.hour * 60 + nowZoned.minute
        // hide=0 < reveal=1200 → same-day case: [0, 1200)
        return currentMinute in MonkModeConfig.HIDE_MINUTE_OF_DAY until MonkModeConfig.REVEAL_MINUTE_OF_DAY
    }

    /**
     * Returns the epoch-millis of the next 20:00 (reveal boundary) strictly after [nowMillis] in [zone].
     */
    fun nextRevealMillis(nowMillis: Long, zone: ZoneId): Long {
        return TimeMath.nextOccurrence(nowMillis, zone, MonkModeConfig.REVEAL_MINUTE_OF_DAY)
    }

    /**
     * Returns the epoch-millis of the next 00:00 (hide boundary) strictly after [nowMillis] in [zone].
     */
    fun nextHideMillis(nowMillis: Long, zone: ZoneId): Long {
        return TimeMath.nextOccurrence(nowMillis, zone, MonkModeConfig.HIDE_MINUTE_OF_DAY)
    }

    /**
     * Returns true if [packageName] is currently restricted by Monk Mode.
     */
    fun isPackageRestricted(
        packageName: String,
        config: MonkModeConfig,
        nowMillis: Long,
        zone: ZoneId
    ): Boolean {
        return packageName in config.selectedPackages && isInMonkWindow(nowMillis, zone)
    }

    /**
     * Returns the subset of [MonkModeConfig.selectedPackages] that should currently be
     * enforced, given [nowMillis] and [zone].
     *
     * Returns an empty set outside the restriction window.
     */
    fun activeMonkTargets(config: MonkModeConfig, nowMillis: Long, zone: ZoneId): Set<String> {
        if (config.selectedPackages.isEmpty()) return emptySet()
        return if (isInMonkWindow(nowMillis, zone)) config.selectedPackages else emptySet()
    }
}
