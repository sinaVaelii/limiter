package com.limiter.app.model

/**
 * Per-app usage limit rule.
 *
 * - Usage is counted from local midnight (00:00) of the current day.
 * - Minimum limit: 30 minutes.
 * - Maximum limit: 360 minutes (6 hours).
 * - After creation, edits are strictly decrease-only (tightening only).
 * - Removal follows the mandatory 32-hour deferred removal pipeline.
 */
data class UsageLimitEntry(
    val packageName: String,
    val limitMinutes: Int
) {
    init {
        require(packageName.isNotBlank()) { "packageName must not be blank" }
        require(limitMinutes in MIN_LIMIT_MINUTES..MAX_LIMIT_MINUTES) {
            "limitMinutes must be in $MIN_LIMIT_MINUTES..$MAX_LIMIT_MINUTES, was $limitMinutes"
        }
    }

    companion object {
        const val MIN_LIMIT_MINUTES: Int = 30
        const val MAX_LIMIT_MINUTES: Int = 360

        fun validateLimit(minutes: Int?): String? {
            if (minutes == null) return "حداقل و حداکثر سقف مصرف باید مشخص شود"
            if (minutes !in MIN_LIMIT_MINUTES..MAX_LIMIT_MINUTES) {
                return "سقف مصرف باید بین $MIN_LIMIT_MINUTES دقیقه تا $MAX_LIMIT_MINUTES دقیقه (۶ ساعت) باشد"
            }
            return null
        }

        fun validateDecreaseOnly(currentLimitMinutes: Int, newLimitMinutes: Int?): String? {
            val rangeErr = validateLimit(newLimitMinutes)
            if (rangeErr != null) return rangeErr
            if (newLimitMinutes!! > currentLimitMinutes) {
                return "تغییر سقف مصرف فقط در جهت کاهش مجاز است (حداکثر $currentLimitMinutes دقیقه)"
            }
            return null
        }
    }
}

data class UsageLimitConfig(
    val limits: Map<String, UsageLimitEntry> = emptyMap(),
    val pendingRemovals: Map<String, PendingRemoval> = emptyMap(),
    val activeLocks: Map<String, Long> = emptyMap()
) {
    companion object {
        val EMPTY = UsageLimitConfig()
    }
}
