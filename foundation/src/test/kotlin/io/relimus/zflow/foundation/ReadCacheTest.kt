package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadCacheTest {
    @Test
    fun configuredTtlsExpireAtTheirExactBoundaries() {
        for (ttl in listOf(250L, 3_000L)) {
            val cache = ReadCache<Boolean>(ttlMillis = ttl)
            var reads = 0
            val read = { ++reads; reads == 1 }
            assertEquals(true, cache.getOrLoad("flag", 10, read))
            assertEquals(true, cache.getOrLoad("flag", 10 + ttl - 1, read))
            assertEquals(1, reads)
            assertEquals(false, cache.getOrLoad("flag", 10 + ttl, read))
            assertEquals(2, reads)
        }
    }

    @Test
    fun unknownIsRetriedWhileKnownFalseIsCached() {
        val cache = ReadCache<Boolean>(ttlMillis = 3_000)
        var reads = 0
        assertNull(cache.getOrLoad("flag", 100) { reads++; null })
        assertEquals(false, cache.getOrLoad("flag", 100) { reads++; false })
        assertEquals(false, cache.getOrLoad("flag", 101) { reads++; true })
        assertEquals(2, reads)
    }

    @Test
    fun unknownAppListDoesNotPoisonEitherCacheWithFalse() {
        val lists = ReadCache<Set<String>>(ttlMillis = 250)
        val packages = ReadCache<Boolean>(ttlMillis = 250)
        var response: Set<String>? = null
        var reads = 0
        fun enabled(now: Long): Boolean = packages.getOrLoad("app", now) {
            lists.getOrLoad("apps", now) { reads++; response }?.contains("app")
        } ?: false

        assertFalse(enabled(0))
        response = setOf("app")
        assertTrue(enabled(1))
        assertTrue(enabled(2))
        assertEquals(2, reads)
    }

    @Test
    fun successfulEmptyListAndAbsentPackageAreCached() {
        val lists = ReadCache<Set<String>>(ttlMillis = 250)
        val packages = ReadCache<Boolean>(ttlMillis = 250)
        var reads = 0
        fun enabled(now: Long): Boolean = packages.getOrLoad("app", now) {
            lists.getOrLoad("apps", now) { reads++; emptySet() }?.contains("app")
        } ?: false

        assertFalse(enabled(0))
        assertFalse(enabled(1))
        assertEquals(1, reads)
    }

    @Test
    fun clearForcesReadBeforeTtlExpires() {
        val cache = ReadCache<Boolean>(ttlMillis = 3_000)
        assertEquals(true, cache.getOrLoad("flag", 0) { true })
        cache.clear()
        assertEquals(false, cache.getOrLoad("flag", 1) { false })
    }

    @Test
    fun expiredSuccessDoesNotTurnSubsequentFailureIntoACacheHit() {
        val cache = ReadCache<Boolean>(ttlMillis = 250)
        cache.getOrLoad("flag", 0) { true }
        assertNull(cache.getOrLoad("flag", 250) { null })
        assertEquals(false, cache.getOrLoad("flag", 251) { false })
    }

    @Test
    fun inFlightReadCannotPublishAcrossClearOrReplaceFreshValue() {
        val cache = ReadCache<Boolean>(ttlMillis = 3_000)
        val stale = cache.getOrLoad("flag", 10) {
            cache.clear()
            assertEquals(false, cache.getOrLoad("flag", 11) { false })
            true
        }
        assertNull(stale)
        assertEquals(false, cache.get("flag", 12))
    }

    @Test(timeout = 5_000)
    fun concurrentSameKeyMissDoesNotBlockOrIssueASecondRead() {
        val cache = ReadCache<Boolean>(3_000)
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val first = worker.submit<Boolean?> {
                cache.getOrLoad("flag", 0) {
                    entered.countDown()
                    check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    true
                }
            }
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(cache.getOrLoad("flag", 1) { error("duplicate Provider query") })
            assertEquals(false, cache.getOrLoad("other", 1) { false })
            release.countDown()
            assertEquals(true, first.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(true, cache.getOrLoad("flag", 2) { error("cache hit expected") })
        } finally {
            release.countDown()
            worker.shutdownNow()
        }
    }

    @Test(timeout = 5_000)
    fun oldCompletionCannotReleaseTheNewGenerationsInFlightRead() {
        val cache = ReadCache<Boolean>(3_000)
        val oldEntered = java.util.concurrent.CountDownLatch(1)
        val newEntered = java.util.concurrent.CountDownLatch(1)
        val releaseOld = java.util.concurrent.CountDownLatch(1)
        val releaseNew = java.util.concurrent.CountDownLatch(1)
        val workers = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val old = workers.submit<Boolean?> {
                cache.getOrLoad("flag", 0) {
                    oldEntered.countDown()
                    check(releaseOld.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    true
                }
            }
            assertTrue(oldEntered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            cache.clear()
            val current = workers.submit<Boolean?> {
                cache.getOrLoad("flag", 1) {
                    newEntered.countDown()
                    check(releaseNew.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    false
                }
            }
            assertTrue(newEntered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            releaseOld.countDown()
            assertNull(old.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(cache.getOrLoad("flag", 2) { error("new read must still own this key") })
            releaseNew.countDown()
            assertEquals(false, current.get(3, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(false, cache.get("flag", 3))
        } finally {
            releaseOld.countDown()
            releaseNew.countDown()
            workers.shutdownNow()
        }
    }

    @Test
    fun recursiveSameKeyReadIsUnknownAndFailureReleasesItsSlot() {
        val cache = ReadCache<Boolean>(3_000)
        assertNull(cache.getOrLoad("flag", 0) {
            assertNull(cache.getOrLoad("flag", 0) { error("recursive read") })
            null
        })
        assertEquals(true, cache.getOrLoad("flag", 1) { true })
    }

    @Test
    fun readExceptionLeavesNoEntryAndDoesNotBlockRecovery() {
        val cache = ReadCache<Boolean>(ttlMillis = 250)
        var thrown = false
        try {
            cache.getOrLoad("flag", 0) { error("provider unavailable") }
        } catch (_: IllegalStateException) {
            thrown = true
        }
        assertTrue(thrown)
        assertEquals(true, cache.getOrLoad("flag", 0) { true })
    }
}
