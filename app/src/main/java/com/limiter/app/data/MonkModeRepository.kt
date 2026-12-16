package com.limiter.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.limiter.app.model.MonkModeConfig
import com.limiter.app.model.PendingRemoval
import com.limiter.app.policy.DeferredActionPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * Repository for Monk Mode configuration.
 *
 * Append-only for immediate mutations: packages can be added immediately,
 * while removing an existing package requires a mandatory 32-hour deferred removal.
 */
class MonkModeRepository(
    private val dataStore: DataStore<Preferences>
) {

    /** Flow of the current Monk Mode configuration. */
    val config: Flow<MonkModeConfig> = dataStore.data.map { prefs ->
        val raw = prefs[MonkModeKeys.MONK_PACKAGES] ?: ""
        val goals = prefs[MonkModeKeys.DAILY_GOALS] ?: ""
        val pendingRaw = prefs[MonkModeKeys.MONK_PENDING_REMOVALS] ?: ""
        MonkModeConfig(
            selectedPackages = decodePackages(raw),
            dailyGoals = goals,
            pendingRemovals = PendingRemoval.decodeMap(pendingRaw)
        )
    }

    /** Snapshot of the current Monk Mode configuration. */
    suspend fun snapshot(): MonkModeConfig = config.first()

    /** Update user-defined daily goals. */
    suspend fun setDailyGoals(goals: String) {
        dataStore.edit { prefs ->
            prefs[MonkModeKeys.DAILY_GOALS] = goals.trim()
        }
    }

    /** Add a single package to the selected set (append-only, idempotent). */
    suspend fun addPackage(packageName: String) {
        if (packageName.isBlank()) return
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[MonkModeKeys.MONK_PACKAGES] ?: "")
            prefs[MonkModeKeys.MONK_PACKAGES] = encodePackages(current + packageName)
        }
    }

    /** Add multiple packages to the selected set (append-only). */
    suspend fun addPackages(packages: Set<String>) {
        val valid = packages.filter { it.isNotBlank() }.toSet()
        if (valid.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[MonkModeKeys.MONK_PACKAGES] ?: "")
            prefs[MonkModeKeys.MONK_PACKAGES] = encodePackages(current + valid)
        }
    }

    /**
     * Schedule removal of [packageName] from Monk Mode after 32 hours (1d 8h).
     * If already pending, preserves the existing scheduled time.
     * Returns null if [packageName] is not currently in Monk Mode.
     */
    suspend fun scheduleRemoval(packageName: String, nowMillis: Long): PendingRemoval? {
        var result: PendingRemoval? = null
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[MonkModeKeys.MONK_PACKAGES] ?: "")
            if (packageName !in current) return@edit
            val pending = PendingRemoval.decodeMap(prefs[MonkModeKeys.MONK_PENDING_REMOVALS] ?: "").toMutableMap()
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
            prefs[MonkModeKeys.MONK_PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            result = created
        }
        return result
    }

    /** Cancel a pending removal for [packageName] before the 32-hour delay completes. */
    suspend fun cancelRemoval(packageName: String) {
        dataStore.edit { prefs ->
            val pending = PendingRemoval.decodeMap(prefs[MonkModeKeys.MONK_PENDING_REMOVALS] ?: "").toMutableMap()
            if (pending.remove(packageName) != null) {
                prefs[MonkModeKeys.MONK_PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            }
        }
    }

    /**
     * Apply any pending removals whose 32-hour delay has elapsed at [nowMillis].
     * Returns the set of package names removed in this pass.
     */
    internal suspend fun applyMatureRemovals(nowMillis: Long): Set<String> {
        val removed = mutableSetOf<String>()
        dataStore.edit { prefs ->
            val pending = PendingRemoval.decodeMap(prefs[MonkModeKeys.MONK_PENDING_REMOVALS] ?: "").toMutableMap()
            val mature = pending.values.filter { it.isMature(nowMillis) }.map { it.packageName }.toSet()
            if (mature.isEmpty()) return@edit

            val current = decodePackages(prefs[MonkModeKeys.MONK_PACKAGES] ?: "")
            prefs[MonkModeKeys.MONK_PACKAGES] = encodePackages(current - mature)
            for (pkg in mature) {
                pending.remove(pkg)
            }
            prefs[MonkModeKeys.MONK_PENDING_REMOVALS] = PendingRemoval.encodeMap(pending)
            removed.addAll(mature)
        }
        return removed
    }

    // ---- Codec ----

    companion object {
        internal fun encodePackages(packages: Set<String>): String =
            packages.filter { it.isNotBlank() }.joinToString(separator = "|")

        internal fun decodePackages(raw: String): Set<String> {
            if (raw.isBlank()) return emptySet()
            return raw.split("|").filter { it.isNotBlank() }.toSet()
        }
    }
}
