package com.limiter.app.policy

import com.limiter.app.model.PendingPunishmentEdit
import com.limiter.app.model.PunishmentConfig

/**
 * Pure delay and edit-tightening rules for deferred mutations:
 * - App removals & Punishment disable: 32 hours (1 day + 8 hours) delay.
 * - Punishment loosening edits (lower duration or higher gap tolerance): 4 hours delay.
 * - Punishment tightening edits (higher duration & lower/equal gap): immediate.
 */
object DeferredActionPolicy {

    /** Mandatory delay before any removal or disable takes effect: 1 day + 8 hours = 32 hours. */
    const val REMOVAL_DELAY_MILLIS: Long = 32L * 60L * 60L * 1000L

    /** Mandatory delay before loosening Punishment duration or gap tolerance: 4 hours. */
    const val PUNISHMENT_EDIT_DELAY_MILLIS: Long = 4L * 60L * 60L * 1000L

    sealed interface PunishmentEditOutcome {
        data class Invalid(val reason: String) : PunishmentEditOutcome
        data class ApplyImmediate(
            val durationMinutes: Int,
            val gapToleranceSeconds: Int
        ) : PunishmentEditOutcome
        data class ScheduleDeferred(
            val appliedNowDuration: Int,
            val appliedNowGap: Int,
            val hasImmediateTightening: Boolean,
            val pendingEdit: PendingPunishmentEdit
        ) : PunishmentEditOutcome
    }

    fun evaluatePunishmentConfigUpdate(
        current: PunishmentConfig,
        proposedDuration: Int,
        proposedGap: Int,
        nowMillis: Long
    ): PunishmentEditOutcome {
        val durErr = PunishmentConfig.validateDuration(proposedDuration)
        if (durErr != null) return PunishmentEditOutcome.Invalid(durErr)

        val gapErr = PunishmentConfig.validateGapTolerance(proposedGap)
        if (gapErr != null) return PunishmentEditOutcome.Invalid(gapErr)

        if (!current.isConfigured) {
            return PunishmentEditOutcome.ApplyImmediate(proposedDuration, proposedGap)
        }

        val oldDuration = current.durationMinutes!!
        val oldGap = current.gapToleranceSeconds!!

        val isDurationLoosened = proposedDuration < oldDuration
        val isGapLoosened = proposedGap > oldGap

        return if (!isDurationLoosened && !isGapLoosened) {
            PunishmentEditOutcome.ApplyImmediate(proposedDuration, proposedGap)
        } else {
            val appliedNowDuration = maxOf(oldDuration, proposedDuration)
            val appliedNowGap = minOf(oldGap, proposedGap)
            val hasTightening = appliedNowDuration != oldDuration || appliedNowGap != oldGap
            PunishmentEditOutcome.ScheduleDeferred(
                appliedNowDuration = appliedNowDuration,
                appliedNowGap = appliedNowGap,
                hasImmediateTightening = hasTightening,
                pendingEdit = PendingPunishmentEdit(
                    durationMinutes = proposedDuration,
                    gapToleranceSeconds = proposedGap,
                    effectiveAtMillis = nowMillis + PUNISHMENT_EDIT_DELAY_MILLIS
                )
            )
        }
    }

    /**
     * Format remaining milliseconds concisely into "Xh Ym" (or "<1m") for Persian UI.
     */
    fun formatDelayRemainingPersian(remainingMillis: Long): String {
        if (remainingMillis <= 0L) return "آماده اعمال"
        val totalMinutes = (remainingMillis + 59_999L) / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return when {
            hours > 0 && minutes > 0 -> "$hours ساعت و $minutes دقیقه"
            hours > 0 -> "$hours ساعت"
            else -> "$minutes دقیقه"
        }
    }
}
