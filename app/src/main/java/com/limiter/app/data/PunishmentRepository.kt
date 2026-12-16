package com.limiter.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.limiter.app.model.PendingPunishmentEdit
import com.limiter.app.model.PendingRemoval
import com.limiter.app.model.PunishmentConfig
import com.limiter.app.policy.DeferredActionPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * DataStore-backed repository for Standalone Punishment Mode configuration and active cooldown states.
 *
 * Enforces anti-bypass constraints:
 * - Adding packages is immediate; removing an existing package takes 32 hours.
 * - Initial configuration is immediate; subsequent loosening edits (lower duration / higher gap)
 *   take 4 hours, while tightening edits take effect immediately.
 * - Disabling Punishment Mode takes 32 hours.
 * - Pending removals, disable, and loosening edits can be cancelled before taking effect.
 */
class PunishmentRepository(
    private val dataStore: DataStore<Preferences>
) {

    data class MatureChangesResult(
        val removedPackages: Set<String> = emptySet(),
        val disabled: Boolean = false,
        val editApplied: Boolean = false
    )

    /** Flow of current punishment configuration. */
    val config: Flow<PunishmentConfig> = dataStore.data.map { prefs ->
        decodeConfig(prefs)
    }

    /** Flow of active punishment deadlines keyed by package name. */
    val activeCooldowns: Flow<Map<String, Long>> = dataStore.data.map { prefs ->
        val raw = prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] ?: ""
        decodeCooldowns(raw)
    }

    suspend fun snapshotConfig(): PunishmentConfig = config.first()

    suspend fun snapshotActiveCooldowns(): Map<String, Long> = activeCooldowns.first()

    /**
     * Add a single package to the punishment target set (append-only, idempotent).
     */
    suspend fun addPackage(packageName: String) {
        if (packageName.isBlank()) return
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[PunishmentKeys.SELECTED_PACKAGES] ?: "")
            prefs[PunishmentKeys.SELECTED_PACKAGES] = encodePackages(current + packageName)
        }
    }

    /**
     * Add multiple packages to the punishment target set (append-only).
     */
    suspend fun addPackages(packages: Set<String>) {
        val valid = packages.filter { it.isNotBlank() }.toSet()
        if (valid.isEmpty()) return
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[PunishmentKeys.SELECTED_PACKAGES] ?: "")
            prefs[PunishmentKeys.SELECTED_PACKAGES] = encodePackages(current + valid)
        }
    }

    /**
     * Evaluates and applies or schedules a Punishment config update:
     * - Initial config: immediate.
     * - Tightening (duration >= old && gap <= old): immediate.
     * - Loosening (duration < old || gap > old): tightening dimensions apply now,
     *   desired configuration schedules after 4 hours.
     */
    suspend fun updateConfig(
        durationMinutes: Int,
        gapToleranceSeconds: Int,
        nowMillis: Long
    ): DeferredActionPolicy.PunishmentEditOutcome {
        var outcome: DeferredActionPolicy.PunishmentEditOutcome =
            DeferredActionPolicy.PunishmentEditOutcome.Invalid("Not evaluated")

        dataStore.edit { prefs ->
            val current = decodeConfig(prefs)
            val eval = DeferredActionPolicy.evaluatePunishmentConfigUpdate(
                current = current,
                proposedDuration = durationMinutes,
                proposedGap = gapToleranceSeconds,
                nowMillis = nowMillis
            )
            outcome = eval
            when (eval) {
                is DeferredActionPolicy.PunishmentEditOutcome.Invalid -> Unit
                is DeferredActionPolicy.PunishmentEditOutcome.ApplyImmediate -> {
                    prefs[PunishmentKeys.DURATION_MINUTES] = eval.durationMinutes
                    prefs[PunishmentKeys.GAP_TOLERANCE_SECONDS] = eval.gapToleranceSeconds
                    prefs.remove(PunishmentKeys.PENDING_EDIT_DURATION)
                    prefs.remove(PunishmentKeys.PENDING_EDIT_GAP)
                    prefs.remove(PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS)
                }
                is DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred -> {
                    prefs[PunishmentKeys.DURATION_MINUTES] = eval.appliedNowDuration
                    prefs[PunishmentKeys.GAP_TOLERANCE_SECONDS] = eval.appliedNowGap
                    prefs[PunishmentKeys.PENDING_EDIT_DURATION] = eval.pendingEdit.durationMinutes
                    prefs[PunishmentKeys.PENDING_EDIT_GAP] = eval.pendingEdit.gapToleranceSeconds
                    prefs[PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS] = eval.pendingEdit.effectiveAtMillis
                }
            }
        }
        return outcome
    }

    /** Cancel a pending 4-hour loosening edit. */
    suspend fun cancelPendingEdit() {
        dataStore.edit { prefs ->
            prefs.remove(PunishmentKeys.PENDING_EDIT_DURATION)
            prefs.remove(PunishmentKeys.PENDING_EDIT_GAP)
            prefs.remove(PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS)
        }
    }

    /**
     * Schedule removal of [packageName] from Punishment after 32 hours.
     * Preserves any existing pending removal timestamp.
     */
    suspend fun schedulePackageRemoval(packageName: String, nowMillis: Long): PendingRemoval? {
        var result: PendingRemoval? = null
        dataStore.edit { prefs ->
            val current = decodePackages(prefs[PunishmentKeys.SELECTED_PACKAGES] ?: "")
            if (packageName !in current) return@edit
            val pending = PendingRemoval.decodeMap(
                prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] ?: ""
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
            prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] = PendingRemoval.encodeMap(pending)
            result = created
        }
        return result
    }

    /** Cancel a pending 32-hour package removal. */
    suspend fun cancelPackageRemoval(packageName: String) {
        dataStore.edit { prefs ->
            val pending = PendingRemoval.decodeMap(
                prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] ?: ""
            ).toMutableMap()
            if (pending.remove(packageName) != null) {
                prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] = PendingRemoval.encodeMap(pending)
            }
        }
    }

    /**
     * Schedule Punishment Disable after 32 hours.
     * If already scheduled, preserves existing effective timestamp.
     */
    suspend fun scheduleDisable(nowMillis: Long): Long? {
        var effectiveAt: Long? = null
        dataStore.edit { prefs ->
            val current = decodeConfig(prefs)
            if (!current.isConfigured) return@edit
            val existing = prefs[PunishmentKeys.PENDING_DISABLE_AT_MILLIS]
            if (existing != null) {
                effectiveAt = existing
                return@edit
            }
            val target = nowMillis + DeferredActionPolicy.REMOVAL_DELAY_MILLIS
            prefs[PunishmentKeys.PENDING_DISABLE_AT_MILLIS] = target
            effectiveAt = target
        }
        return effectiveAt
    }

    /** Cancel a pending 32-hour Punishment Disable request. */
    suspend fun cancelDisable() {
        dataStore.edit { prefs ->
            prefs.remove(PunishmentKeys.PENDING_DISABLE_AT_MILLIS)
        }
    }

    /**
     * Apply mature 32h package removals, 4h config edits, and 32h disable at [nowMillis].
     */
    internal suspend fun applyMatureChanges(nowMillis: Long): MatureChangesResult {
        var removedPackages: Set<String> = emptySet()
        var disabled = false
        var editApplied = false

        dataStore.edit { prefs ->
            // 1. Mature package removals
            val pendingRemovals = PendingRemoval.decodeMap(
                prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] ?: ""
            ).toMutableMap()
            val matureRemovals = pendingRemovals.values
                .filter { it.isMature(nowMillis) }
                .map { it.packageName }
                .toSet()

            if (matureRemovals.isNotEmpty()) {
                val currentPkgs = decodePackages(prefs[PunishmentKeys.SELECTED_PACKAGES] ?: "")
                prefs[PunishmentKeys.SELECTED_PACKAGES] = encodePackages(currentPkgs - matureRemovals)
                matureRemovals.forEach { pendingRemovals.remove(it) }
                prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] = PendingRemoval.encodeMap(pendingRemovals)

                val cooldowns = decodeCooldowns(prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] ?: "").toMutableMap()
                var cooldownsModified = false
                matureRemovals.forEach {
                    if (cooldowns.remove(it) != null) cooldownsModified = true
                }
                if (cooldownsModified) {
                    prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] = encodeCooldowns(cooldowns)
                }
                removedPackages = matureRemovals
            }

            // 2. Mature 4h config edit
            val pendingEditDur = prefs[PunishmentKeys.PENDING_EDIT_DURATION]
            val pendingEditGap = prefs[PunishmentKeys.PENDING_EDIT_GAP]
            val pendingEditAt = prefs[PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS]
            if (pendingEditDur != null && pendingEditGap != null && pendingEditAt != null && nowMillis >= pendingEditAt) {
                prefs[PunishmentKeys.DURATION_MINUTES] = pendingEditDur
                prefs[PunishmentKeys.GAP_TOLERANCE_SECONDS] = pendingEditGap
                prefs.remove(PunishmentKeys.PENDING_EDIT_DURATION)
                prefs.remove(PunishmentKeys.PENDING_EDIT_GAP)
                prefs.remove(PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS)
                editApplied = true
            }

            // 3. Mature 32h Disable
            val disableAt = prefs[PunishmentKeys.PENDING_DISABLE_AT_MILLIS]
            if (disableAt != null && nowMillis >= disableAt) {
                prefs.remove(PunishmentKeys.DURATION_MINUTES)
                prefs.remove(PunishmentKeys.GAP_TOLERANCE_SECONDS)
                prefs.remove(PunishmentKeys.PENDING_EDIT_DURATION)
                prefs.remove(PunishmentKeys.PENDING_EDIT_GAP)
                prefs.remove(PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS)
                prefs.remove(PunishmentKeys.PENDING_DISABLE_AT_MILLIS)
                prefs.remove(PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS)
                disabled = true
            }
        }

        return MatureChangesResult(
            removedPackages = removedPackages,
            disabled = disabled,
            editApplied = editApplied
        )
    }

    /**
     * Records a newly triggered punishment cooldown deadline for [packageName].
     */
    suspend fun recordCooldown(packageName: String, untilEpochMillis: Long) {
        dataStore.edit { prefs ->
            val current = decodeCooldowns(prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] ?: "").toMutableMap()
            val existing = current[packageName] ?: 0L
            current[packageName] = maxOf(existing, untilEpochMillis)
            prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] = encodeCooldowns(current)
        }
    }

    /**
     * Prunes expired cooldowns.
     */
    suspend fun pruneExpired(nowMillis: Long) {
        dataStore.edit { prefs ->
            val current = decodeCooldowns(prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] ?: "")
            val active = current.filterValues { it > nowMillis }
            if (active.size != current.size) {
                prefs[PunishmentKeys.ACTIVE_PUNISHMENT_LOCKS] = encodeCooldowns(active)
            }
        }
    }

    private fun decodeConfig(prefs: Preferences): PunishmentConfig {
        val rawPkgs = prefs[PunishmentKeys.SELECTED_PACKAGES] ?: ""
        val pkgs = decodePackages(rawPkgs)
        val duration = prefs[PunishmentKeys.DURATION_MINUTES]
        val gap = prefs[PunishmentKeys.GAP_TOLERANCE_SECONDS]
        val pendingRemovals = PendingRemoval.decodeMap(
            prefs[PunishmentKeys.PENDING_PACKAGE_REMOVALS] ?: ""
        )
        val pendingDisableAt = prefs[PunishmentKeys.PENDING_DISABLE_AT_MILLIS]
        val editDur = prefs[PunishmentKeys.PENDING_EDIT_DURATION]
        val editGap = prefs[PunishmentKeys.PENDING_EDIT_GAP]
        val editAt = prefs[PunishmentKeys.PENDING_EDIT_EFFECTIVE_AT_MILLIS]
        val pendingEdit = if (editDur != null && editGap != null && editAt != null) {
            PendingPunishmentEdit(editDur, editGap, editAt)
        } else null

        return PunishmentConfig(
            selectedPackages = pkgs,
            durationMinutes = if (duration != null && gap != null) duration else null,
            gapToleranceSeconds = if (duration != null && gap != null) gap else null,
            pendingPackageRemovals = pendingRemovals,
            pendingDisableEffectiveAtMillis = pendingDisableAt,
            pendingEdit = pendingEdit
        )
    }

    // ---- Codec ----

    companion object {
        internal fun encodePackages(packages: Set<String>): String =
            packages.filter { it.isNotBlank() }.joinToString(separator = "|")

        internal fun decodePackages(raw: String): Set<String> {
            if (raw.isBlank()) return emptySet()
            return raw.split("|").filter { it.isNotBlank() }.toSet()
        }

        internal fun encodeCooldowns(map: Map<String, Long>): String {
            return map.entries.joinToString(separator = "\n") { (pkg, until) ->
                "$pkg|$until"
            }
        }

        internal fun decodeCooldowns(raw: String): Map<String, Long> {
            if (raw.isBlank()) return emptyMap()
            return raw.lines().filter { it.isNotBlank() }.mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size == 2) {
                    val until = parts[1].toLongOrNull()
                    if (until != null) parts[0] to until else null
                } else null
            }.toMap()
        }
    }
}
