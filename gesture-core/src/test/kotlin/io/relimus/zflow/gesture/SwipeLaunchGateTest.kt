package io.relimus.zflow.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeLaunchGateTest {

    private fun gate() = SwipeLaunchGate(initWindowMs = 600, launchWindowMs = 1000)

    @Test
    fun initWindowMergesSameHandler() {
        val gate = gate()
        val handler = Any()
        assertTrue(gate.allowInit(handler, 1000))
        assertFalse("600ms 内的第二次初始化被合并", gate.allowInit(handler, 1599))
        assertTrue("窗口过后允许重新初始化", gate.allowInit(handler, 1600))
    }

    @Test
    fun rejectedInitDoesNotRefreshTimestamp() {
        val gate = gate()
        val handler = Any()
        assertTrue(gate.allowInit(handler, 1000))
        assertFalse(gate.allowInit(handler, 1400))
        // 1400 被合并但没有刷新时间戳：仍然以 1000 为起点
        assertTrue(gate.allowInit(handler, 1600))
    }

    @Test
    fun distinctHandlersAreIndependent() {
        val gate = gate()
        val a = Any()
        val b = Any()
        assertTrue(gate.allowInit(a, 1000))
        assertTrue(gate.allowInit(b, 1000))
        assertFalse(gate.allowInit(a, 1100))
        assertFalse(gate.allowInit(b, 1100))
    }

    @Test
    fun launchWindowRejectsSecondLaunch() {
        val gate = gate()
        assertTrue(gate.allowLaunch(5000))
        assertFalse("1s 内重复提交被丢弃", gate.allowLaunch(5999))
        assertTrue("满 1s 后可以再启动", gate.allowLaunch(6000))
    }

    @Test
    fun commitByHintNeedsBothFlags() {
        assertTrue("提示框已展示且本次提交过", SwipeLaunchGate.shouldLaunch(true, true, false))
        assertFalse("提示框没展示就不算提交", SwipeLaunchGate.shouldLaunch(true, false, false))
        assertFalse("没提交过就不算", SwipeLaunchGate.shouldLaunch(false, true, false))
        assertTrue("原始抬手命中落点也算", SwipeLaunchGate.shouldLaunch(false, false, true))
        assertFalse("两者都没有", SwipeLaunchGate.shouldLaunch(false, false, false))
    }

    @Test
    fun resetKeepsLaunchWindow() {
        val gate = gate()
        val handler = Any()
        assertTrue(gate.allowInit(handler, 1000))
        assertTrue(gate.allowLaunch(1000))
        gate.reset()
        assertTrue("reset 后同一 handler 可以重新初始化", gate.allowInit(handler, 1001))
        assertFalse("reset 后启动窗口仍有效，防手势结束后的重复回调", gate.allowLaunch(1001))
    }

    @Test
    fun firstLaunchIsAlwaysAllowed() {
        val gate = gate()
        assertTrue("第一次启动没有窗口限制", gate.allowLaunch(0))
        assertTrue(gate.allowLaunch(1000))
        assertEquals("窗口记录在 reset 前一直有效", false, gate.allowLaunch(1500))
    }
}
