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
class UsageLimitRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()
    private val dataStoreJob = Job()
    private lateinit var repository: UsageLimitRepository

    @Before
    fun setup() {
        val ds = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(testDispatcher + dataStoreJob),
            produceFile = { tempFolder.newFile("test_usage_limit.preferences_pb") }
        )
        repository = UsageLimitRepository(ds)
    }

    @Test
    fun `addOrTightenLimit - validates range 30m to 6h and allows decrease-only`() = runTest(testDispatcher) {
        // Below 30m rejected
        assertTrue(repository.addOrTightenLimit("com.a", 29) is UsageLimitRepository.MutateResult.Rejected)
        // Above 360m (6h) rejected
        assertTrue(repository.addOrTightenLimit("com.a", 361) is UsageLimitRepository.MutateResult.Rejected)

        // Valid boundaries 30..360 accepted
        assertTrue(repository.addOrTightenLimit("com.a", 360) is UsageLimitRepository.MutateResult.Ok)
        assertTrue(repository.addOrTightenLimit("com.b", 30) is UsageLimitRepository.MutateResult.Ok)

        // Decrease existing allowed
        assertTrue(repository.addOrTightenLimit("com.a", 90) is UsageLimitRepository.MutateResult.Ok)
        assertEquals(90, repository.snapshot().limits["com.a"]?.limitMinutes)

        // Increase existing strictly rejected
        val incResult = repository.addOrTightenLimit("com.a", 120)
        assertTrue(incResult is UsageLimitRepository.MutateResult.Rejected)
        assertEquals(90, repository.snapshot().limits["com.a"]?.limitMinutes)
    }

    @Test
    fun `scheduleRemoval - enforces 32h delay, allows cancel, clears entry and active lock when mature`() = runTest(testDispatcher) {
        repository.addOrTightenLimit("com.ig", 45)
        val t0 = 5_000_000L
        repository.recordActiveLock("com.ig", t0 + 99_999_999L)

        val pending = repository.scheduleRemoval("com.ig", t0)
        assertNotNull(pending)
        assertEquals(t0 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS, pending!!.effectiveAtMillis)

        // Cancel works
        repository.cancelRemoval("com.ig")
        assertTrue(repository.snapshot().pendingRemovals.isEmpty())
        assertTrue("com.ig" in repository.snapshot().limits)

        // Re-schedule
        val t1 = 10_000_000L
        repository.scheduleRemoval("com.ig", t1)
        assertTrue(repository.applyMatureRemovals(t1 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS - 1L).isEmpty())
        assertTrue("com.ig" in repository.snapshot().limits)

        val removed = repository.applyMatureRemovals(t1 + DeferredActionPolicy.REMOVAL_DELAY_MILLIS)
        assertEquals(setOf("com.ig"), removed)
        assertFalse("com.ig" in repository.snapshot().limits)
        assertNull(repository.snapshot().activeLocks["com.ig"])
    }
}
