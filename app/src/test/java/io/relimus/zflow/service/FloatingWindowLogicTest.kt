package io.relimus.zflow.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingWindowLogicTest {

    // ---- 悬浮窗权限提示节流 ----

    @Test fun overlayPromptShownOncePerCycle() {
        val gate = OverlayPromptGate()
        assertTrue(gate.tryAcquire())
        assertFalse(gate.tryAcquire())
        assertFalse(gate.tryAcquire())
    }

    @Test fun overlayPromptResetAllowsPromptAgain() {
        val gate = OverlayPromptGate()
        assertTrue(gate.tryAcquire())
        gate.reset()
        assertTrue(gate.tryAcquire())
        assertFalse(gate.tryAcquire())
    }

    // ---- 触摸状态机 ----

    @Test fun tapEndsWithClick() {
        val tracker = FloatingTouchTracker()
        tracker.onDown(100f)
        assertNull(tracker.onMove(101f))
        assertEquals(FloatingTouchTracker.End.CLICK, tracker.onUp())
    }

    @Test fun dragEndsWithPersistAndReportsDelta() {
        val tracker = FloatingTouchTracker()
        tracker.onDown(100f)
        tracker.onScroll()
        assertEquals(10f, tracker.onMove(110f))
        assertEquals(-5f, tracker.onMove(105f))
        assertEquals(FloatingTouchTracker.End.PERSIST_POSITION, tracker.onUp())
        assertFalse(tracker.scrolling)
    }

    @Test fun cancelNeverClicks() {
        val tracker = FloatingTouchTracker()
        tracker.onDown(100f)
        assertEquals(FloatingTouchTracker.End.NONE, tracker.onCancel())
        // 取消后状态已重置：迟到的 UP 不能再补出点击。
        assertEquals(FloatingTouchTracker.End.NONE, tracker.onUp())
    }

    @Test fun cancelDuringDragPersistsAndResets() {
        val tracker = FloatingTouchTracker()
        tracker.onDown(100f)
        tracker.onScroll()
        tracker.onMove(130f)
        assertEquals(FloatingTouchTracker.End.PERSIST_POSITION, tracker.onCancel())
        assertFalse(tracker.scrolling)
        assertNull(tracker.onMove(140f))
        assertEquals(FloatingTouchTracker.End.NONE, tracker.onUp())
    }

    @Test fun newDownClearsStuckDragState() {
        val tracker = FloatingTouchTracker()
        tracker.onDown(100f)
        tracker.onScroll()
        // 上一手势的 UP/CANCEL 丢失时，新 DOWN 必须清掉拖拽态。
        tracker.onDown(200f)
        assertFalse(tracker.scrolling)
        assertEquals(FloatingTouchTracker.End.CLICK, tracker.onUp())
    }

    @Test fun scrollWithoutDownIgnored() {
        val tracker = FloatingTouchTracker()
        tracker.onScroll()
        assertFalse(tracker.scrolling)
        assertEquals(FloatingTouchTracker.End.NONE, tracker.onUp())
        assertEquals(FloatingTouchTracker.End.NONE, tracker.onCancel())
    }
}
