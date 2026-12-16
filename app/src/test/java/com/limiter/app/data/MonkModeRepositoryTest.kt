package com.limiter.app.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.limiter.app.policy.DeferredActionPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for MonkModeRepository serialization, append-only package additions,
 * 32-hour deferred removals, cancellation, and maturation.
 */
class MonkModeRepositoryTest {

    private fun createRepo(): MonkModeRepository {
        val tempFile = File.createTempFile("monk_test_${System.nanoTime()}", ".preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.Unconfined + Job()),
            produceFile = { tempFile }
        )
        return MonkModeRepository(dataStore)
    }

    @Test
    fun `encodePackages - empty set produces empty string`() {
        assertEquals("", MonkModeRepository.encodePackages(emptySet()))
    }

    @Test
    fun `encodePackages and decodePackages - roundtrip preserves packages`() {
        val original = setOf("com.instagram.android", "com.twitter.android", "org.telegram.messenger")
        val encoded = MonkModeRepository.encodePackages(original)
        val decoded = MonkModeRepository.decodePackages(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun `decodePackages - blank string returns empty set`() {
        assertTrue(MonkModeRepository.decodePackages("").isEmpty())
        assertTrue(MonkModeRepository.decodePackages("   ").isEmpty())
    }

    @Test
    fun `encodePackages - filters blank strings`() {
        val encoded = MonkModeRepository.encodePackages(setOf("", "com.app.valid", "  "))
        assertEquals("com.app.valid", encoded)
    }

    @Test
    fun `dailyGoals - initial empty and setDailyGoals persists`() = runTest {
        val repo = createRepo()
        assertEquals("", repo.snapshot().dailyGoals)

        repo.setDailyGoals("Complete compiler module and write report")
        assertEquals("Complete compiler module and write report", repo.snapshot().dailyGoals)
    }

    @Test
    fun `deferred removal - takes 32 hours, preserves original timestamp, supports cancellation`() = runTest {
        val repo = createRepo()
        val pkg = "com.instagram.android"
        repo.addPackage(pkg)

        val t0 = 1_000_000_000L
        val pending = repo.scheduleRemoval(pkg, t0)
        assertNotNull(pending)
        assertEquals(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS, pending!!.effectiveAtMillis)

        // Calling scheduleRemoval again does not reset or postpone the 32h timer
        val secondAttempt = repo.scheduleRemoval(pkg, t0 + 10_000L)
        assertEquals(pending.effectiveAtMillis, secondAttempt?.effectiveAtMillis)

        // Before 32h: applyMatureRemovals must do nothing
        val earlyRemoved = repo.applyMatureRemovals(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS - 1L)
        assertTrue(earlyRemoved.isEmpty())
        assertTrue(pkg in repo.snapshot().selectedPackages)

        // User can cancel before 32h
        repo.cancelRemoval(pkg)
        assertTrue(repo.snapshot().pendingRemovals.isEmpty())
        assertTrue(pkg in repo.snapshot().selectedPackages)

        // Re-schedule and advance exact 32h
        val t1 = 2_000_000_000L
        repo.scheduleRemoval(pkg, t1)
        val matureRemoved = repo.applyMatureRemovals(t1 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS)
        assertEquals(setOf(pkg), matureRemoved)
        assertFalse(pkg in repo.snapshot().selectedPackages)
        assertNull(repo.snapshot().pendingRemovals[pkg])
    }
}
