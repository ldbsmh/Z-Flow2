package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Executor

class StaleCacheTest {

    /** 手动泵执行器：刷新任务先排队，测试决定何时跑，模拟慢 Binder。 */
    private class PumpExecutor : Executor {
        val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            queue.addLast(command)
        }
        fun runAll() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
    }

    private fun cache(pump: PumpExecutor, clock: () -> Long) = StaleCache<Boolean>(
        ttlMillis = 3_000,
        failureBackoffMillis = 1_000,
        executor = pump,
        clock = clock,
    )

    @Test
    fun coldStartReturnsDefaultWithoutBlockingAndWarmsInBackground() {
        val pump = PumpExecutor()
        var now = 10_000L
        val cache = cache(pump) { now }
        var loads = 0
        // 冷启动：立即返回 null（调用方安全默认值），不跑 loader。
        assertNull(cache.get("k", now) { loads++; true })
        assertEquals(0, loads)
        assertEquals(1, pump.queue.size)
        pump.runAll()
        assertEquals(1, loads)
        assertEquals(true, cache.get("k", now) { loads++; false })
        assertEquals(1, loads)
    }

    @Test
    fun expiredValueReturnedImmediatelyWhileRefreshPending() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        cache.put("k", true, now)
        now = 3_000L // 恰好过期
        // 过期不阻塞：先给旧值，刷新排队但未执行。
        assertEquals(true, cache.get("k", now) { false })
        assertEquals(1, pump.queue.size)
        assertEquals(true, cache.peek("k"))
        pump.runAll()
        assertEquals(false, cache.get("k", now) { true })
    }

    @Test
    fun concurrentReadsShareSingleFlightRefresh() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        var loads = 0
        repeat(20) { cache.get("k", now) { loads++; true } }
        assertEquals(1, pump.queue.size)
        pump.runAll()
        assertEquals(1, loads)
    }

    @Test
    fun failureKeepsOldValueAndBacksOff() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        cache.put("k", true, now)
        now = 5_000L
        assertEquals(true, cache.get("k", now) { null })
        pump.runAll()
        // 失败保留旧值；退避窗口内不再排刷新。
        assertEquals(true, cache.get("k", now + 500) { false })
        assertEquals(0, pump.queue.size)
        // 退避过后可重试，成功后换新值。
        now += 1_500L
        assertEquals(true, cache.get("k", now) { false })
        pump.runAll()
        assertEquals(false, cache.peek("k"))
    }

    @Test
    fun loaderExceptionIsFailureNotCrash() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        cache.put("k", true, now)
        now = 5_000L
        cache.get("k", now) { throw IllegalStateException("binder died") }
        pump.runAll()
        assertEquals(true, cache.peek("k"))
    }

    @Test
    fun invalidateKeepsValueButForcesRevalidation() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        cache.put("k", true, now)
        cache.invalidate()
        assertEquals(true, cache.get("k", now) { false })
        assertEquals(1, pump.queue.size)
        pump.runAll()
        assertEquals(false, cache.peek("k"))
    }

    @Test
    fun clearDropsValueAndDiscardsInFlightRefresh() {
        val pump = PumpExecutor()
        var now = 0L
        val cache = cache(pump) { now }
        cache.get("k", now) { true }
        cache.clear()
        pump.runAll()
        assertNull(cache.peek("k"))
    }
}
