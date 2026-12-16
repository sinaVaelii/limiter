package com.limiter.app.model

/**
 * Monk Mode configuration.
 *
 * [selectedPackages]: the set of package names the user has chosen as "distracting".
 * These packages are enforced during the fixed restriction window 00:00–20:00
 * local device time (hideAtMinuteOfDay=0, revealAtMinuteOfDay=1200).
 *
 * An empty set means Monk Mode has no targets; it is NOT the same as being disabled.
 * There is no separate "enabled/disabled" flag — if the set is empty, nothing is enforced.
 */
data class MonkModeConfig(
    val selectedPackages: Set<String> = emptySet(),
    val dailyGoals: String = "",
    val pendingRemovals: Map<String, PendingRemoval> = emptyMap()
) {
    companion object {
        val EMPTY = MonkModeConfig(emptySet(), "", emptyMap())

        /** Fixed Monk Mode restriction window: 00:00 (inclusive) → 20:00 (exclusive). */
        const val HIDE_MINUTE_OF_DAY: Int = 0      // 00:00
        const val REVEAL_MINUTE_OF_DAY: Int = 1200 // 20:00
    }
}
