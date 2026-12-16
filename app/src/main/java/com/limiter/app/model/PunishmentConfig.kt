package com.limiter.app.model

/**
 * Represents a deferred loosening edit to Punishment configuration (4-hour delay).
 */
data class PendingPunishmentEdit(
    val durationMinutes: Int,
    val gapToleranceSeconds: Int,
    val effectiveAtMillis: Long
) {
    fun isMature(nowMillis: Long): Boolean = nowMillis >= effectiveAtMillis
}

/**
 * Standalone Punishment Mode configuration.
 *
 * Operates as an independent locker:
 * - No scheduled window (no 00:00-20:00 limit)
 * - No daily usage quota limit
 * - Applies to any user-selected packages in [selectedPackages]
 * - Continuous usage of 60 minutes triggers cooldown of [durationMinutes] (10-20m)
 *   with gap tolerance of [gapToleranceSeconds].
 * - Package removal and Disable take 32 hours to apply.
 * - Loosening edits take 4 hours to apply; tightening edits apply immediately.
 */
data class PunishmentConfig(
    val selectedPackages: Set<String> = emptySet(),
    val durationMinutes: Int? = null,
    val gapToleranceSeconds: Int? = null,
    val pendingPackageRemovals: Map<String, PendingRemoval> = emptyMap(),
    val pendingDisableEffectiveAtMillis: Long? = null,
    val pendingEdit: PendingPunishmentEdit? = null
) {
    val isConfigured: Boolean
        get() = durationMinutes != null &&
                gapToleranceSeconds != null &&
                durationMinutes in MIN_DURATION_MINUTES..MAX_DURATION_MINUTES &&
                gapToleranceSeconds >= 0

    companion object {
        val UNCONFIGURED = PunishmentConfig(emptySet(), null, null)

        /** Continuous usage required to trigger punishment: strictly 60 minutes. */
        const val CONTINUOUS_USAGE_THRESHOLD_MILLIS: Long = 60L * 60 * 1000 // 60 minutes

        const val MIN_DURATION_MINUTES: Int = 10
        const val MAX_DURATION_MINUTES: Int = 20

        /**
         * Validates proposed duration. Returns null if valid, or a human-readable error reason.
         */
        fun validateDuration(minutes: Int?): String? {
            if (minutes == null) return "Duration must be configured"
            if (minutes !in MIN_DURATION_MINUTES..MAX_DURATION_MINUTES) {
                return "Punishment duration must be between $MIN_DURATION_MINUTES and $MAX_DURATION_MINUTES minutes"
            }
            return null
        }

        /**
         * Validates proposed gap tolerance. Returns null if valid, or a human-readable error reason.
         */
        fun validateGapTolerance(seconds: Int?): String? {
            if (seconds == null) return "Gap tolerance must be configured"
            if (seconds < 0) return "Gap tolerance cannot be negative"
            return null
        }
    }
}
