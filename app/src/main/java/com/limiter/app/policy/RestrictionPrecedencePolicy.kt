package com.limiter.app.policy

/**
 * Pure policy for evaluating restriction precedence and the union of active restrictions.
 *
 * Requirements:
 * - When Telegram/Telegraph is:
 *   (a) selected in Monk Mode during 00:00–20:00 AND
 *   (b) hits the 60-minute continuous-usage punishment rule,
 *   the stricter restriction wins (the latest unlock deadline), and the UI clearly
 *   indicates which rule is active.
 * - If existing limiter rules (daily limit, scheduled window) also apply, the union of
 *   restrictions applies: effective deadline = max(all active rule deadlines).
 */
object RestrictionPrecedencePolicy {

    sealed interface ActiveRestriction {
        val untilEpochMillis: Long
        val ruleType: RuleType
        val description: String

        enum class RuleType {
            MONK_MODE,
            PUNISHMENT,
            SCHEDULED_WINDOW,
            DAILY_LIMIT
        }

        data class MonkMode(override val untilEpochMillis: Long) : ActiveRestriction {
            override val ruleType: RuleType = RuleType.MONK_MODE
            override val description: String = "Monk Mode (00:00–20:00)"
        }

        data class Punishment(override val untilEpochMillis: Long) : ActiveRestriction {
            override val ruleType: RuleType = RuleType.PUNISHMENT
            override val description: String = "Punishment Cooldown"
        }

        data class ScheduledWindow(override val untilEpochMillis: Long) : ActiveRestriction {
            override val ruleType: RuleType = RuleType.SCHEDULED_WINDOW
            override val description: String = "Scheduled Window"
        }

        data class DailyLimit(override val untilEpochMillis: Long) : ActiveRestriction {
            override val ruleType: RuleType = RuleType.DAILY_LIMIT
            override val description: String = "Daily Limit Reached"
        }
    }

    data class PrecedenceEvaluation(
        val isRestricted: Boolean,
        val effectiveUntilMillis: Long?,
        val activeRestrictions: List<ActiveRestriction>,
        val winningRestriction: ActiveRestriction?,
        val uiBadgeText: String
    )

    /**
     * Evaluates the union of restrictions and resolves the stricter (winning) rule.
     *
     * @param monkModeDeadline If Monk Mode is currently active for this package, its reveal millis (20:00).
     * @param punishmentDeadline If Punishment cooldown is active for this package, its expiration millis.
     * @param scheduledWindowDeadline If target app's scheduled window is active, its reveal millis.
     * @param dailyLimitDeadline If target app's daily limit was reached today, its reset millis.
     * @param nowMillis Current timestamp.
     */
    fun evaluate(
        monkModeDeadline: Long? = null,
        punishmentDeadline: Long? = null,
        scheduledWindowDeadline: Long? = null,
        dailyLimitDeadline: Long? = null,
        nowMillis: Long
    ): PrecedenceEvaluation {
        val active = mutableListOf<ActiveRestriction>()

        if (monkModeDeadline != null && monkModeDeadline > nowMillis) {
            active.add(ActiveRestriction.MonkMode(monkModeDeadline))
        }
        if (punishmentDeadline != null && punishmentDeadline > nowMillis) {
            active.add(ActiveRestriction.Punishment(punishmentDeadline))
        }
        if (scheduledWindowDeadline != null && scheduledWindowDeadline > nowMillis) {
            active.add(ActiveRestriction.ScheduledWindow(scheduledWindowDeadline))
        }
        if (dailyLimitDeadline != null && dailyLimitDeadline > nowMillis) {
            active.add(ActiveRestriction.DailyLimit(dailyLimitDeadline))
        }

        if (active.isEmpty()) {
            return PrecedenceEvaluation(
                isRestricted = false,
                effectiveUntilMillis = null,
                activeRestrictions = emptyList(),
                winningRestriction = null,
                uiBadgeText = ""
            )
        }

        // Stricter restriction wins: latest deadline
        val winner = active.maxByOrNull { it.untilEpochMillis }!!
        val effectiveUntil = winner.untilEpochMillis

        val badgeText = if (active.size == 1) {
            winner.description
        } else {
            val others = active.filter { it != winner }.map { it.description }
            "${winner.description} (Stricter) + ${others.joinToString(", ")}"
        }

        return PrecedenceEvaluation(
            isRestricted = true,
            effectiveUntilMillis = effectiveUntil,
            activeRestrictions = active,
            winningRestriction = winner,
            uiBadgeText = badgeText
        )
    }
}
