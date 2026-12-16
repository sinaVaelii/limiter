package com.limiter.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.limiter.app.policy.DeferredActionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class PunishmentRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val dataStoreJob = Job()

    private lateinit var repository: PunishmentRepository

    @Before
    fun setup() {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(testDispatcher + dataStoreJob),
            produceFile = { tempFolder.newFile("test_punishment.preferences_pb") }
        )
        repository = PunishmentRepository(dataStore)
    }

    // --- Codec tests ---

    @Test
    fun `codec - empty map roundtrip`() {
        val encoded = PunishmentRepository.encodeCooldowns(emptyMap())
        assertEquals("", encoded)
        assertTrue(PunishmentRepository.decodeCooldowns(encoded).isEmpty())
    }

    @Test
    fun `codec - multiple entries roundtrip`() {
        val original = mapOf(
            "org.telegram.messenger" to 1700000000000L,
            "ir.ilmili.telegraph" to 1700000060000L
        )
        val encoded = PunishmentRepository.encodeCooldowns(original)
        assertEquals(original, PunishmentRepository.decodeCooldowns(encoded))
    }

    @Test
    fun `codec - ignores malformed lines`() {
        val malformed = "not_valid\npkg|invalid_num\norg.telegram.messenger|12345\n\n"
        assertEquals(mapOf("org.telegram.messenger" to 12345L), PunishmentRepository.decodeCooldowns(malformed))
    }

    // --- Config validation, 4h loosening delay, 32h disable ---

    @Test
    fun `initial state is unconfigured`() = runTest(testDispatcher) {
        val config = repository.snapshotConfig()
        assertFalse(config.isConfigured)
        assertNull(config.durationMinutes)
        assertNull(config.gapToleranceSeconds)
    }

    @Test
    fun `updateConfig - initial config is immediate, invalid ranges rejected`() = runTest(testDispatcher) {
        val badDur = repository.updateConfig(9, 5, nowMillis = 1000L)
        assertTrue(badDur is DeferredActionPolicy.PunishmentEditOutcome.Invalid)

        val badGap = repository.updateConfig(15, -1, nowMillis = 1000L)
        assertTrue(badGap is DeferredActionPolicy.PunishmentEditOutcome.Invalid)

        val ok = repository.updateConfig(15, 10, nowMillis = 1000L)
        assertTrue(ok is DeferredActionPolicy.PunishmentEditOutcome.ApplyImmediate)
        val cfg = repository.snapshotConfig()
        assertTrue(cfg.isConfigured)
        assertEquals(15, cfg.durationMinutes)
        assertEquals(10, cfg.gapToleranceSeconds)
    }

    @Test
    fun `updateConfig - tightening applies immediately, loosening takes 4 hours and can be cancelled`() = runTest(testDispatcher) {
        val t0 = 1_000_000L
        repository.updateConfig(12, 20, t0)

        // Tightening (duration up 12 -> 18, gap down 20 -> 5): immediate
        val tighten = repository.updateConfig(18, 5, t0 + 1000L)
        assertTrue(tighten is DeferredActionPolicy.PunishmentEditOutcome.ApplyImmediate)
        assertEquals(18, repository.snapshotConfig().durationMinutes)
        assertEquals(5, repository.snapshotConfig().gapToleranceSeconds)

        // Mixed: duration tightened (18 -> 20), gap loosened (5 -> 30):
        // tightening applies immediately, loosening schedules after 4h
        val t1 = 2_000_000L
        val mixed = repository.updateConfig(20, 30, t1)
        assertTrue(mixed is DeferredActionPolicy.PunishmentEditOutcome.ScheduleDeferred)
        val afterMixed = repository.snapshotConfig()
        assertEquals(20, afterMixed.durationMinutes)
        assertEquals(5, afterMixed.gapToleranceSeconds)
        assertNotNull(afterMixed.pendingEdit)
        assertEquals(t1 + DeferredActionPolicy.PUNISHMENT_EDIT_DELAY_MILLIS, afterMixed.pendingEdit!!.effectiveAtMillis)

        // Before 4h: stays at old gap
        repository.applyMatureChanges(t1 + DeferredActionPolicy.PUNISHMENT_EDIT_DELAY_MILLIS - 1L)
        assertEquals(5, repository.snapshotConfig().gapToleranceSeconds)

        // Cancel pending edit
        repository.cancelPendingEdit()
        assertNull(repository.snapshotConfig().pendingEdit)

        // Schedule pure loosening (duration down 20 -> 10, gap up 5 -> 60)
        val t2 = 5_000_000L
        repository.updateConfig(10, 60, t2)
        repository.applyMatureChanges(t2 + DeferredActionPolicy.PUNISHMENT_EDIT_DELAY_MILLIS)
        val finalCfg = repository.snapshotConfig()
        assertEquals(10, finalCfg.durationMinutes)
        assertEquals(60, finalCfg.gapToleranceSeconds)
        assertNull(finalCfg.pendingEdit)
    }

    @Test
    fun `scheduleDisable - takes 32 hours, supports cancel, clears config and cooldowns when mature`() = runTest(testDispatcher) {
        val t0 = 10_000_000L
        repository.updateConfig(15, 5, t0)
        repository.addPackage("org.telegram.messenger")
        repository.recordCooldown("org.telegram.messenger", t0 + 900_000L)

        val disableAt = repository.scheduleDisable(t0)
        assertEquals(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS, disableAt)

        // Cancel disable works
        repository.cancelDisable()
        assertNull(repository.snapshotConfig().pendingDisableEffectiveAtMillis)

        // Re-schedule
        val t1 = 20_000_000L
        repository.scheduleDisable(t1)

        // Before 32h: still configured
        val early = repository.applyMatureChanges(t1 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS - 1L)
        assertFalse(early.disabled)
        assertTrue(repository.snapshotConfig().isConfigured)

        // At 32h: disabled
        val mature = repository.applyMatureChanges(t1 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS)
        assertTrue(mature.disabled)
        val after = repository.snapshotConfig()
        assertFalse(after.isConfigured)
        assertNull(after.durationMinutes)
        assertNull(after.gapToleranceSeconds)
        assertTrue(repository.snapshotActiveCooldowns().isEmpty())
    }

    @Test
    fun `selectedPackages - append-only add, 32h deferred removal, cancel and maturation`() = runTest(testDispatcher) {
        repository.addPackage("com.instagram.android")
        repository.addPackages(setOf("com.twitter.android", "com.tiktok.app"))
        assertEquals(
            setOf("com.instagram.android", "com.twitter.android", "com.tiktok.app"),
            repository.snapshotConfig().selectedPackages
        )

        val t0 = 1_000_000L
        val pending = repository.schedulePackageRemoval("com.instagram.android", t0)
        assertNotNull(pending)
        assertEquals(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS, pending!!.effectiveAtMillis)

        // Cancel removal preserves package
        repository.cancelPackageRemoval("com.instagram.android")
        assertTrue("com.instagram.android" in repository.snapshotConfig().selectedPackages)

        // Schedule and apply after 32h
        repository.schedulePackageRemoval("com.twitter.android", t0)
        val early = repository.applyMatureChanges(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS - 1L)
        assertTrue(early.removedPackages.isEmpty())

        val mature = repository.applyMatureChanges(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS)
        assertEquals(setOf("com.twitter.android"), mature.removedPackages)
        assertFalse("com.twitter.android" in repository.snapshotConfig().selectedPackages)
        assertTrue("com.instagram.android" in repository.snapshotConfig().selectedPackages)
    }

    // --- Active Cooldown management ---

    @Test
    fun `recordCooldown - updates deadline and retains max`() = runTest(testDispatcher) {
        val pkg = "org.telegram.messenger"
        repository.recordCooldown(pkg, 1000L)
        assertEquals(1000L, repository.snapshotActiveCooldowns()[pkg])

        repository.recordCooldown(pkg, 500L)
        assertEquals(1000L, repository.snapshotActiveCooldowns()[pkg])

        repository.recordCooldown(pkg, 2000L)
        assertEquals(2000L, repository.snapshotActiveCooldowns()[pkg])
    }

    @Test
    fun `pruneExpired - removes expired cooldowns`() = runTest(testDispatcher) {
        repository.recordCooldown("org.telegram.messenger", 1000L)
        repository.recordCooldown("ir.ilmili.telegraph", 3000L)

        repository.pruneExpired(nowMillis = 2000L)
        val active = repository.snapshotActiveCooldowns()

        assertNull(active["org.telegram.messenger"])
        assertEquals(3000L, active["ir.ilmili.telegraph"])
    }
}
