package io.relimus.zflow.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeProgressGateTest {

    private fun gate() = SwipeProgressGate(hideThreshold = 2f, showThreshold = 3f, updateDeduplicationMs = 2)

    @Test
    fun zoneThresholds() {
        val g = gate()
        assertEquals(SwipeProgressZone.UNKNOWN, g.zone(Float.NaN))
        assertEquals(SwipeProgressZone.UNKNOWN, g.zone(Float.POSITIVE_INFINITY))
        assertEquals(SwipeProgressZone.LOW, g.zone(0f))
        assertEquals(SwipeProgressZone.LOW, g.zone(1.99f))
        assertEquals(SwipeProgressZone.MIDDLE, g.zone(2f))
        assertEquals(SwipeProgressZone.MIDDLE, g.zone(2.99f))
        assertEquals(SwipeProgressZone.HIGH, g.zone(3f))
        assertEquals(SwipeProgressZone.HIGH, g.zone(9f))
    }

    @Test
    fun sameProgressWithinWindowIsMerged() {
        val g = gate()
        val handler = Any()
        assertTrue(g.shouldProcess(handler, 0.5f, 1000))
        assertFalse("2ms 内同一进度值被合并", g.shouldProcess(handler, 0.5f, 1002))
        assertTrue("超过窗口后放行", g.shouldProcess(handler, 0.5f, 1003))
    }

    @Test
    fun differentProgressAlwaysPasses() {
        val g = gate()
        val handler = Any()
        assertTrue(g.shouldProcess(handler, 0.5f, 1000))
        assertTrue("进度值变了就放行", g.shouldProcess(handler, 0.6f, 1001))
    }

    @Test
    fun handlersAreIndependent() {
        val g = gate()
        val a = Any()
        val b = Any()
        assertTrue(g.shouldProcess(a, 0.5f, 1000))
        assertTrue("另一个 handler 不受影响", g.shouldProcess(b, 0.5f, 1000))
        assertFalse(g.shouldProcess(a, 0.5f, 1001))
    }

    @Test
    fun resetForgetsHandlerHistory() {
        val g = gate()
        val handler = Any()
        assertTrue(g.shouldProcess(handler, 0.5f, 1000))
        g.reset(handler)
        assertTrue("重置后同一进度可以再次处理", g.shouldProcess(handler, 0.5f, 1001))
        g.resetAll()
        assertTrue(g.shouldProcess(Any(), 0.5f, 1001))
    }
}
