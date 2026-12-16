# Limiter

An offline-first Android **Device Owner (DPC)** application-restriction engine built with Kotlin, Jetpack Compose, and Preferences DataStore.

Limiter enforces behavioral application locks solely through supported `android.app.admin.DevicePolicyManager` APIs—without root access, accessibility service abuse, overlay blocking hacks, `INTERNET` permission, or in-app unlock/bypass controls.

---

## Architecture Overview

```text
+------------------------------------------------------------------------------------+
|                                      UI Layer                                      |
|  MainActivity -> LimiterScreen (Compose / Material 3: DARK, MATRIX, CYBERPUNK)     |
|  MainViewModel + GoalNotificationManager (ongoing ID 2001 notification)            |
+-----------------------------------------+------------------------------------------+
                                          |
                                          v
+------------------------------------------------------------------------------------+
|                            Authoritative Policy Boundary                           |
|                           LockCoordinator (single Mutex)                           |
|  - RestrictionPrecedencePolicy (effective deadline = max active deadlines)         |
|  - DeferredActionPolicy (32h removals/disable, 4h Punishment loosening)            |
|  - MonkModePolicy | SelfLockPolicy | SettingsPolicy                                |
+----------+------------------------------+-------------------------------+----------+
           |                              |                               |
           v                              v                               v
+-----------------------+   +-----------------------------+   +-----------------------+
| DataStore Layer       |   | Enforcement Layer           |   | Schedulers & Service  |
| - LockStateStore      |   | - AppFreezer                |   | - UsageMonitorService |
| - MonkModeRepository  |   | - DeviceDpmGateway          |   | - PollPlanner         |
| - PunishmentRepository|   | - DeviceCriticalPackage-    |   | - TimeWindowScheduler |
| - UsageLimitRepository|   |   Resolver                  |   | - AlarmReceiver       |
| - UsageSnapshotStore  |   +-----------------------------+   | - SystemEventsReceiver|
+-----------------------+                                     | - UsageMonitorWatchdog|
                                                              +-----------------------+
```

### Design Invariants

1. **Offline & Non-Root:** `AndroidManifest.xml` declares no `android.permission.INTERNET`. All telemetry, configuration, and enforcement stay strictly local.
2. **Single Mutation Boundary:** Only `LockCoordinator` owns `AppFreezerApi`. All lock creation, cooldown triggers, deferred action maturity, and unlocks run inside one coroutine `Mutex` via `LockCoordinator.reconcile()`.
3. **Dual-Layer Physical Freeze (`AppFreezer`):** A package is considered frozen only when **both** `setPackagesSuspended(..., true)` and `setApplicationHidden(..., true)` succeed. Unlocking reverses both (`unhide` + `unsuspend`) and transitions to `Unlocked` only after physical restoration is confirmed.
4. **Monotonic Lock Deadlines & Retry Backoff:** Active lock timestamps are updated monotonically (`lockUntilAtLeast`) and never shortened early. Failed freeze/unfreeze calls or inconclusive package queries transition to `ReleasePending` / bounded retry with exponential backoff (`30s`, `1m`, `2m`, `5m`, `10m`, `15m`, capped at `30m`).
5. **No Bypass APIs:** There are no in-app force-unlock, snooze, or immediate removal paths for active rules.

---

## Restriction Engines

When multiple engines target the same package, `RestrictionPrecedencePolicy` computes the union of active restrictions and applies the latest deadline (`max(all active deadlines)`).

| Engine | Rule Scope | Window / Trigger | Edit & Removal Constraints |
| :--- | :--- | :--- | :--- |
| **Monk Mode** (`MonkModeRepository`, `MonkModePolicy`) | Selected distracting apps | Fixed daily window **`00:00`–`20:00`** local time (`hide=0`, `reveal=1200`) | Removal queued for **32 hours** (`115,200,000 ms`) with cancel option |
| **Daily Usage Limit** (`UsageLimitRepository`, `UsageStatsReader`, `UsageCalculator`) | Per-app daily cumulative quota | **`30`–`360` minutes** (`30m`–`6h`), counted from local **`00:00`**; locks until next local midnight (`00:00`) | **Decrease-only** edits after creation; removal delayed **32 hours** |
| **Punishment Engine** (`PunishmentRepository`, `ContinuousUsageCalculator`) | Independent continuous-use monitor | **`60` min** continuous foreground usage (`gapToleranceSeconds >= 0`) triggers **`10`–`20` min** cooldown | Tightening edits immediate; **loosening edits wait 4h**; Disable & app removal wait **32h** |

### Additional Runtime Components

- **Daily Focus Goals (`GoalNotificationManager`):** Persists user-defined daily goals and displays them inside the Monk Mode header card as well as a non-dismissible ongoing notification (`CHANNEL_ID = "limiter_daily_goal"`, `NOTIFICATION_ID = 2001`).
- **Continuous Session Tracking (`ContinuousUsageCalculator`):** Queries a `75`-minute event lookback (`ACTIVITY_RESUMED`, `ACTIVITY_PAUSED`, `ACTIVITY_STOPPED`, `DEVICE_SHUTDOWN`), resolves overlapping activities, and bridges brief inactivity gaps `<= gapToleranceSeconds`.
- **Midnight-Spanning Usage Stats (`UsageStatsReader`):** Queries `UsageStatsManager` starting `3 hours` prior to local midnight (`LOOKBACK_MILLIS`) to capture sessions opened before `00:00` that cross into the current day.
- **Adaptive Foreground Monitoring (`UsageMonitorService`, `PollPlanner`):** Runs as `foregroundServiceType="systemExempted"`. Polling delay scales by remaining quota (`>30m` -> `5m`, `<=30m` -> `2m`, `<=12m` -> `30s`, floored at `30s` when expired) and invokes `UsageMonitorWatchdog.reconcileIfDue` on every tick.
- **Exact Alarms & System Event Recovery (`TimeWindowScheduler`, `AlarmReceiver`, `SystemEventsReceiver`):** Schedules hide boundaries, earliest unlock/retry timestamps, pending action maturity, and midnight resets (`SCHEDULE_EXACT_ALARM` with inexact idle-safe fallback). Re-reconciles on `BOOT_COMPLETED`, `MY_PACKAGE_REPLACED`, `TIME_SET`, and `TIMEZONE_CHANGED`.

---

## Device Owner Hardening & Safety Boundaries

Upon reconciliation as Device Owner, `DeviceDpmGateway` enforces:
- `setUninstallBlocked("com.limiter.app", true)`
- `setUserControlDisabledPackages(listOf("com.limiter.app"))`
- Clock tamper protection: `setAutoTimeEnabled(true)`, `setAutoTimeZoneEnabled(true)`, and `UserManager.DISALLOW_CONFIG_DATE_TIME`

**Critical Package Protection (`DeviceCriticalPackageResolver`):** Dynamically excludes Limiter itself, `android`, SystemUI, Settings, package installers, permission controllers, active HOME launcher, default dialer/telecom/SMS roles, active IMEs, WebView provider, and emergency packages from ever being frozen.

**Preserved Recovery Boundary:** Limiter intentionally does **not** restrict `DISALLOW_DEBUGGING_FEATURES`, `DISALLOW_FACTORY_RESET`, or `DISALLOW_SAFE_BOOT`.

---

## Repository Structure

```text
.
├── .github/workflows/build.yml        # GitHub Actions CI (JDK 17, Gradle caches, debug build + unit tests)
├── scripts/check-environment.sh       # Local JDK 17 / Android SDK 34 verification script
└── app/src/
    ├── debug/AndroidManifest.xml      # android:testOnly="true" for adb Device Owner provisioning/removal
    ├── main/java/com/limiter/app/
    │   ├── LimiterApp.kt              # App graph + startup reconciliation & monitor service launch
    │   ├── MainActivity.kt            # Compose host, runtime permissions, theme wiring
    │   ├── admin/                     # LimiterAdminReceiver
    │   ├── data/                      # DataStore repos, UsageStatsReader, UsageCalculator, Codecs, CriticalPackageResolver
    │   ├── dpm/                       # DpmGateway, DeviceDpmGateway, AppFreezer, PackageInstallStatus
    │   ├── model/                     # Configs, LockRecord/LockState, PendingRemoval, UsageSnapshot
    │   ├── notification/              # GoalNotificationManager
    │   ├── policy/                    # LockCoordinator, MonkModePolicy, DeferredActionPolicy, ContinuousUsageCalculator, etc.
    │   ├── scheduler/                 # TimeWindowScheduler, AlarmReceiver, SystemEventsReceiver
    │   ├── service/                   # UsageMonitorService, UsageMonitorWatchdog
    │   ├── time/                      # TimeMath, TimeSource
    │   └── ui/                        # LimiterScreen, MainViewModel, Material 3 themes (DARK / MATRIX / CYBERPUNK)
    ├── main/res/                      # Localization (values-en, values-fa, default values) & device_admin.xml
    └── test/java/com/limiter/app/     # JVM unit tests (coordinator, policies, math, codecs, regression suite)
```

---

## Requirements & Build Setup

- **Android SDK:** `compileSdk 34`, `targetSdk 34`, `minSdk 34` (Android 14+)
- **Toolchain:** JDK 17 (`JAVA_HOME` pointing to JDK 17)
- **Gradle:** Wrapper included (`./gradlew`)

### 1. Verify Environment & Run Build/Tests

```bash
chmod +x scripts/check-environment.sh
./scripts/check-environment.sh

# Run full JVM unit tests and build debug APK
JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 ./gradlew testDebugUnitTest assembleDebug
```

Current unit test suite: **359 unit tests** passing (`./gradlew testDebugUnitTest`).

### 2. Local Keystore Setup (for Signing Configuration)

`app/build.gradle.kts` reads signing credentials from `keystore.properties` (excluded via `.gitignore`). Create a local keystore if not present:

```bash
keytool -genkeypair -v \
  -keystore limiter.jks \
  -alias limiter \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -storepass changeit \
  -keypass changeit \
  -dname "CN=Limiter, OU=Limiter, O=Limiter, L=Unknown, ST=Unknown, C=Unknown"

cat <<'EOF' > keystore.properties
storeFile=limiter.jks
storePassword=changeit
keyAlias=limiter
keyPassword=changeit
EOF
```

### 3. Install & Provision Device Owner (ADB)

Device Owner provisioning (`dpm set-device-owner`) requires either a freshly reset device or a device with **no active accounts** (Google/work/vendor accounts temporarily removed during setup; accounts can be re-added afterward).

```bash
# 1. Install debug APK
adb install -t -r app/build/outputs/apk/debug/app-debug.apk

# 2. Set Limiter as Device Owner
adb shell dpm set-device-owner com.limiter.app/.admin.LimiterAdminReceiver

# 3. Grant runtime permissions required for monitoring & notifications
adb shell appops set com.limiter.app android:get_usage_stats allow
adb shell pm grant com.limiter.app android.permission.POST_NOTIFICATIONS

# 4. Verify Device Owner status
adb shell dumpsys device_policy | grep -A 5 "Device Owner"
```

#### OEM Background & HyperOS / MIUI Compatibility Notes

On devices running aggressive background process managers (e.g., HyperOS / MIUI):
1. Set Battery Saver policy to **No restrictions** for Limiter.
2. Enable **Autostart** in device security settings so `BOOT_COMPLETED` and alarm broadcasts execute reliably.
3. Keep `Usage Access` enabled.

### 4. Emergency Recovery (Debug Builds Only)

Because `app/src/debug/AndroidManifest.xml` sets `android:testOnly="true"`, Device Owner status can be cleanly removed via ADB if needed:

```bash
adb shell dpm remove-active-admin com.limiter.app/.admin.LimiterAdminReceiver
```

*(Note: Once `remove-active-admin` succeeds, Limiter loses Device Owner authority; any frozen target apps should be allowed to expire normally prior to removal or manually restored via `pm unhide` / `am` if needed.)*

---

## CI Workflow

[`.github/workflows/build.yml`](.github/workflows/build.yml) runs on pushes/PRs to `main` and tags matching `v*`:
- Configures JDK 17 (`temurin`)
- Uses multi-layer Gradle distribution + cache warming
- Generates an ephemeral keystore for CI builds
- Executes `./gradlew assembleDebug testDebugUnitTest --stacktrace`

---

## License

Private / Unlicensed unless otherwise specified.
