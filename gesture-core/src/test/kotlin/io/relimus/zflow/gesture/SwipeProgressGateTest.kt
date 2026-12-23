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
    fun observeReportsZoneChangeAndHeartbeat() {
        val g = gate()
        val handler = Any()
        // 第一次观测：handler 刚绑定，分区从 UNKNOWN 变成 LOW，所以先记 ZONE
        var obs = g.observe(handler, 0.5f, 1000, heartbeatIntervalMs = 500)
        assertTrue("首次绑定算 handler 切换", obs.handlerChanged)
        assertTrue("UNKNOWN → LOW 是分区变化", obs.zoneChanged)
        assertFalse("分区变化时不记心跳", obs.heartbeatDue)

        obs = g.observe(handler, 0.6f, 1300, heartbeatIntervalMs = 500)
        assertFalse(obs.handlerChanged)
        assertFalse("同分区不记 ZONE", obs.zoneChanged)
        assertFalse("心跳间隔未到（从分区变化那一刻起算 500ms）", obs.heartbeatDue)

        obs = g.observe(handler, 0.7f, 1600, heartbeatIntervalMs = 500)
        assertFalse(obs.zoneChanged)
        assertTrue("满 500ms 记心跳", obs.heartbeatDue)

        obs = g.observe(handler, 3.5f, 1700, heartbeatIntervalMs = 500)
        assertTrue(obs.zoneChanged)
        assertEquals(SwipeProgressZone.HIGH, obs.zone)
    }

    @Test
    fun observeResetsZoneWhenHandlerSwitches() {
        val g = gate()
        val a = Any()
        val b = Any()
        g.observe(a, 3.5f, 1000, 500)
        val obs = g.observe(b, 3.5f, 1100, 500)
        assertTrue("切换 handler", obs.handlerChanged)
        assertTrue("切换后分区重置为 UNKNOWN 再变 HIGH", obs.zoneChanged)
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
