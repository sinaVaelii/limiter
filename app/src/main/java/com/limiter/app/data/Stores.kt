package com.limiter.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

/**
 * DataStore delegates.
 *
 * Exactly one DataStore instance per file.
 * All preference delegates for a file live here.
 * No duplicate DataStore delegates.
 */

/** Settings store — persists target app configurations and pending changes. */
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "limiter_settings"
)

/** Usage snapshot store — publishes current usage snapshots. */
val Context.usageSnapshotDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "limiter_usage_snapshots"
)

// Preference keys for settings
object SettingsKeys {
    /** JSON-encoded Map<String, TargetAppConfig> */
    val TARGETS = stringPreferencesKey("targets")

    /** JSON-encoded List<PendingChange> */
    val PENDING_CHANGES = stringPreferencesKey("pending_changes")

    /** App theme setting: DARK, MATRIX, or CYBERPUNK */
    val APP_THEME = stringPreferencesKey("app_theme")
}

// Preference keys for usage snapshots
object UsageSnapshotKeys {
    /** JSON-encoded Map<String, UsageSnapshot.Available> */
    val SNAPSHOTS = stringPreferencesKey("usage_snapshots")

    /** Local midnight timestamp (epoch millis) representing the calendar day of recorded usage */
    val DAY_START_MILLIS = longPreferencesKey("day_start_millis")
}

/** Lock state store — persists lock records with retry metadata. */
val Context.lockStateDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "limiter_lock_state"
)

// Preference keys for lock state
object LockStateKeys {
    /** Encoded Map<String, LockRecord> */
    val LOCK_RECORDS = stringPreferencesKey("lock_records")
}

// Preference keys for Monk Mode
object MonkModeKeys {
    /**
     * Pipe-separated set of package names selected for Monk Mode restriction.
     * Example: "com.foo|com.bar"
     * Empty string = empty set (no Monk Mode targets).
     */
    val MONK_PACKAGES = stringPreferencesKey("monk_packages")

    /** User-defined daily goals / focus intention text. */
    val DAILY_GOALS = stringPreferencesKey("monk_daily_goals")

    /** Pending 32h removals: newline-separated "pkg|requestedAtMillis|effectiveAtMillis". */
    val MONK_PENDING_REMOVALS = stringPreferencesKey("monk_pending_removals")
}

// Preference keys for Punishment Mode
object PunishmentKeys {
    /** Pipe-separated set of package names subject to continuous usage punishment. */
    val SELECTED_PACKAGES = stringPreferencesKey("punishment_selected_packages")

    /** Punishment cooldown duration in minutes (10–20). Unset = null. */
    val DURATION_MINUTES = intPreferencesKey("punishment_duration_minutes")

    /** Inactivity gap tolerance in seconds. Unset = null. */
    val GAP_TOLERANCE_SECONDS = intPreferencesKey("punishment_gap_tolerance_seconds")

    /**
     * Active punishment deadlines: newline-separated "pkg|untilEpochMillis".
     */
    val ACTIVE_PUNISHMENT_LOCKS = stringPreferencesKey("punishment_active_locks")

    /** Pending 32h package removals: newline-separated "pkg|requestedAtMillis|effectiveAtMillis". */
    val PENDING_PACKAGE_REMOVALS = stringPreferencesKey("punishment_pending_package_removals")

    /** Timestamp when a scheduled Punishment Disable takes effect (32h delay). Unset = null. */
    val PENDING_DISABLE_AT_MILLIS = longPreferencesKey("punishment_pending_disable_at_millis")

    /** Pending 4h edit duration in minutes. */
    val PENDING_EDIT_DURATION = intPreferencesKey("punishment_pending_edit_duration")

    /** Pending 4h edit gap tolerance in seconds. */
    val PENDING_EDIT_GAP = intPreferencesKey("punishment_pending_edit_gap")

    /** Effective epoch millis for pending 4h edit. */
    val PENDING_EDIT_EFFECTIVE_AT_MILLIS = longPreferencesKey("punishment_pending_edit_effective_at_millis")
}

// Preference keys for Per-App Daily Usage Limit (counted from 00:00, 30m..6h)
object UsageLimitKeys {
    /** Newline-separated "pkg|limitMinutes". */
    val ENTRIES = stringPreferencesKey("usage_limit_entries")

    /** Pending 32h removals: newline-separated "pkg|requestedAtMillis|effectiveAtMillis". */
    val PENDING_REMOVALS = stringPreferencesKey("usage_limit_pending_removals")

    /** Active usage limit lock deadlines until local midnight: newline-separated "pkg|untilEpochMillis". */
    val ACTIVE_LOCKS = stringPreferencesKey("usage_limit_active_locks")
}
