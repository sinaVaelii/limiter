package com.limiter.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.limiter.app.model.PendingRemoval
import com.limiter.app.model.UsageLimitConfig
import com.limiter.app.model.UsageLimitEntry
import com.limiter.app.policy.DeferredActionPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * DataStore-backed repository for per-app daily Usage Limits (30m–360m / 6h).
 *
 * Rules:
 * - Each package has an independent daily limit counted from local 00:00 midnight.
 * - Initial limit can be set to 30..360 minutes.
 * - Subsequent edits are strictly decrease-only (tightening only; increases are rejected).
 * - Removing a package requires a mandatory 32-hour (1 day + 8 hours) deferred removal.
 */
class UsageLimitRepository(
    private val dataStore: DataStore<Preferences>
) {

    sealed interface MutateResult {
        data class Ok(val entry: UsageLimitEntry) : MutateResult
        data class Rejected(val reason: String) : MutateResult
    }

    val config: Flow<UsageLimitConfig> = dataStore.data.map { prefs ->
        decodeConfig(prefs)
    }

    suspend fun snapshot(): UsageLimitConfig = config.first()

    /**
     * Add a new package with [limitMinutes], or tighten an existing package's limit (decrease only).
     */
    suspend fun addOrTightenLimit(packageName: String, limitMinutes: Int): MutateResult {
        if (packageName.isBlank()) return MutateResult.Rejected("Invalid package name")
        val rangeErr = UsageLimitEntry.validateLimit(limitMinutes)
        if (rangeErr != null) return MutateResult.Rejected(rangeErr)

        var outcome: MutateResult = MutateResult.Rejected("Not evaluated")
        dataStore.edit { prefs ->
            val current = decodeEntries(prefs[UsageLimitKeys.ENTRIES] ?: "").toMutableMap()
            val existing = current[packageName]
            if (existing != null) {
                val decreaseErr = UsageLimitEntry.validateDecreaseOnly(existing.limitMinutes, limitMinutes)
                if (decreaseErr != null) {
                    outcome = MutateResult.Rejected(decreaseErr)
                    return@edit
                }
            }
            val entry = UsageLimitEntry(packageName, limitMinutes)
            current[packageName] = entry
            prefs[UsageLimitKeys.ENTRIES] = encodeEntries(current)
            outcome = MutateResult.Ok(entry)
        }
        return outcome
    }

    /**
     * Schedule removal of [packageName] from Usage Limits after 32 hours.
     * Preserves any existing pending removal timestamp.
     */
    suspend fun scheduleRemoval(packageName: String, nowMillis: Long): PendingRemoval? {
        var result: PendingRemoval? = null
        dataStore.edit { prefs ->
            val current = decodeEntries(prefs[UsageLimitKeys.ENTRIES] ?: "")
            if (packageName !in current) return@edit

            val pending = PendingRemoval.decodeMap(
                prefs[UsageLimitKeys.PENDING_REMOVALS] ?: ""
            ).toMutableMap()
            val existing = pending[packageName]
            if (existing != null) {
                result = existing
                return@edit
            }
            val created = PendingRemoval(
                packageName = packageName,
                requestedAtMillis = nowMillis,
                effectiveAtMillis = nowMillis + DeferredActionPolicy.REMOVAL_DELAY_MILLIS
            )
            pending[packageName] = created
            prefs[UsageLimitKeys.PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            result = created
        }
        return result
    }

    /** Cancel a pending 32-hour removal request for [packageName]. */
    suspend fun cancelRemoval(packageName: String) {
        dataStore.edit { prefs ->
            val pending = PendingRemoval.decodeMap(
                prefs[UsageLimitKeys.PENDING_REMOVALS] ?: ""
            ).toMutableMap()
            if (pending.remove(packageName) != null) {
                prefs[UsageLimitKeys.PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            }
        }
    }

    /** Record an active midnight lock deadline triggered by exceeding usage limit. */
    suspend fun recordActiveLock(packageName: String, untilEpochMillis: Long) {
        dataStore.edit { prefs ->
            val locks = PunishmentRepository.decodeCooldowns(
                prefs[UsageLimitKeys.ACTIVE_LOCKS] ?: ""
            ).toMutableMap()
            val existing = locks[packageName] ?: 0L
            locks[packageName] = maxOf(existing, untilEpochMillis)
            prefs[UsageLimitKeys.ACTIVE_LOCKS] = PunishmentRepository.encodeCooldowns(locks)
        }
    }

    /** Prune expired midnight lock records when [nowMillis] >= deadline. */
    suspend fun pruneExpiredLocks(nowMillis: Long) {
        dataStore.edit { prefs ->
            val locks = PunishmentRepository.decodeCooldowns(prefs[UsageLimitKeys.ACTIVE_LOCKS] ?: "")
            val active = locks.filterValues { it > nowMillis }
            if (active.size != locks.size) {
                prefs[UsageLimitKeys.ACTIVE_LOCKS] = PunishmentRepository.encodeCooldowns(active)
            }
        }
    }

    /**
     * Apply mature 32-hour package removals at [nowMillis].
     * Returns packages removed in this pass.
     */
    internal suspend fun applyMatureRemovals(nowMillis: Long): Set<String> {
        val removed = mutableSetOf<String>()
        dataStore.edit { prefs ->
            val pending = PendingRemoval.decodeMap(
                prefs[UsageLimitKeys.PENDING_REMOVALS] ?: ""
            ).toMutableMap()
            val mature = pending.values.filter { it.isMature(nowMillis) }.map { it.packageName }.toSet()
            if (mature.isEmpty()) return@edit

            val entries = decodeEntries(prefs[UsageLimitKeys.ENTRIES] ?: "").toMutableMap()
            val locks = PunishmentRepository.decodeCooldowns(
                prefs[UsageLimitKeys.ACTIVE_LOCKS] ?: ""
            ).toMutableMap()
            for (pkg in mature) {
                entries.remove(pkg)
                pending.remove(pkg)
                locks.remove(pkg)
            }
            prefs[UsageLimitKeys.ENTRIES] = encodeEntries(entries)
            prefs[UsageLimitKeys.PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            prefs[UsageLimitKeys.ACTIVE_LOCKS] = PunishmentRepository.encodeCooldowns(locks)
            removed.addAll(mature)
        }
        return removed
    }

    private fun decodeConfig(prefs: Preferences): UsageLimitConfig {
        return UsageLimitConfig(
            limits = decodeEntries(prefs[UsageLimitKeys.ENTRIES] ?: ""),
            pendingRemovals = PendingRemoval.decodeMap(prefs[UsageLimitKeys.PENDING_REMOVALS] ?: ""),
            activeLocks = PunishmentRepository.decodeCooldowns(prefs[UsageLimitKeys.ACTIVE_LOCKS] ?: "")
        )
    }

    companion object {
        internal fun encodeEntries(entries: Map<String, UsageLimitEntry>): String {
            if (entries.isEmpty()) return ""
            return entries.values.joinToString(separator = "\n") { e ->
                "${e.packageName}|${e.limitMinutes}"
            }
        }

        internal fun decodeEntries(raw: String): Map<String, UsageLimitEntry> {
            if (raw.isBlank()) return emptyMap()
            return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size != 2) return@mapNotNull null
                val pkg = parts[0].trim()
                val mins = parts[1].toIntOrNull()
                if (pkg.isBlank() || mins == null) return@mapNotNull null
                if (mins !in UsageLimitEntry.MIN_LIMIT_MINUTES..UsageLimitEntry.MAX_LIMIT_MINUTES) {
                    return@mapNotNull null
                }
                pkg to UsageLimitEntry(pkg, mins)
            }.toMap()
        }
    }
}
