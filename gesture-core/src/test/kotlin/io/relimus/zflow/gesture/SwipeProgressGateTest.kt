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
    fun progressActionsMatchTheThreeBranches() {
        val g = gate()
        fun action(progress: Float, dismissed: Boolean = false, armed: Boolean = true) =
            SwipeProgressRules.action(progress, 2f, 3f, dismissed, armed, g.zone(progress))

        assertEquals(SwipeProgressAction.RESET_AND_REMOVE_HINT, action(0f))
        assertEquals(SwipeProgressAction.RESET_AND_REMOVE_HINT, action(1.5f))
        assertEquals("中间区间不动", SwipeProgressAction.NOTHING, action(2.5f))
        assertEquals(SwipeProgressAction.SHOW_HINT, action(3.5f))
        assertEquals("已忽略则挡住", SwipeProgressAction.BLOCKED_BY_STATE, action(3.5f, dismissed = true))
        assertEquals("未武装则挡住", SwipeProgressAction.BLOCKED_BY_STATE, action(3.5f, armed = false))
        assertEquals("NaN 归 UNKNOWN，走重置分支", SwipeProgressAction.RESET_AND_REMOVE_HINT, action(Float.NaN))
    }

    @Test
    fun onlyActiveHandlerMayUpdate() {
        val a = Any()
        val b = Any()
        assertTrue(SwipeProgressRules.allowsUpdate(a, a))
        assertFalse(SwipeProgressRules.allowsUpdate(a, b))
        assertFalse("没有活动 handler 时谁都不许", SwipeProgressRules.allowsUpdate(null, a))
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
