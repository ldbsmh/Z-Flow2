package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowLifecycleTest {

    @Test
    public void tickDecision() {
        assertEquals(WindowLifecycle.Tick.STOP, WindowLifecycle.tick(false, false, false, true));
        assertEquals(WindowLifecycle.Tick.STOP, WindowLifecycle.tick(true, true, false, true));
        assertEquals(WindowLifecycle.Tick.STOP, WindowLifecycle.tick(true, false, true, true));
        assertEquals(WindowLifecycle.Tick.VISIBLE, WindowLifecycle.tick(true, false, false, true));
        assertEquals(WindowLifecycle.Tick.HIDDEN, WindowLifecycle.tick(true, false, false, false));
    }

    @Test
    public void pauseDelaySelection() {
        assertEquals(WindowLifecycle.Pause.PRIORITY, WindowLifecycle.pause(true, true));
        assertEquals(WindowLifecycle.Pause.SCREEN, WindowLifecycle.pause(false, true));
        assertEquals(WindowLifecycle.Pause.LIVE, WindowLifecycle.pause(false, false));
        assertEquals(250L, WindowLifecycle.Pause.LIVE.delay());
        assertEquals(1000L, WindowLifecycle.Pause.HIDDEN.delay());
    }

    @Test
    public void continuationEligibility() {
        var ok = new WindowLifecycle.Continuation(true, true, true, true, false, false, false, false, false,
                true, "mini", 10123);
        assertTrue(WindowLifecycle.continuation(ok));
        assertFalse("未安装", WindowLifecycle.continuation(new WindowLifecycle.Continuation(false, true, true, true,
                false, false, false, false, false, true, "mini", 10123)));
        assertFalse("不可用", WindowLifecycle.continuation(new WindowLifecycle.Continuation(true, false, true, true,
                false, false, false, false, false, true, "mini", 10123)));
        assertFalse("未贴边", WindowLifecycle.continuation(new WindowLifecycle.Continuation(true, true, true, true,
                false, false, false, false, false, false, "mini", 10123)));
        assertFalse("不是迷你", WindowLifecycle.continuation(new WindowLifecycle.Continuation(true, true, true, true,
                false, false, false, false, false, true, "normal", 10123)));
        assertFalse("UID 过低", WindowLifecycle.continuation(new WindowLifecycle.Continuation(true, true, true, true,
                false, false, false, false, false, true, "mini", 1000)));
        assertFalse("优先级挂起中", WindowLifecycle.continuation(new WindowLifecycle.Continuation(true, true, true, true,
                false, false, false, false, true, true, "mini", 10123)));
    }

    @Test
    public void priorityAndInput() {
        assertEquals(0, WindowLifecycle.priority(false, true, 1, 2, true));
        assertEquals(0, WindowLifecycle.priority(true, true, -1, 2, true));
        assertEquals(0, WindowLifecycle.priority(true, true, 1, 1, true));
        assertEquals(1, WindowLifecycle.priority(true, true, 1, 2, true));
        assertEquals(2, WindowLifecycle.priority(true, false, 1, 2, true));
        assertEquals(WindowLifecycle.Input.ALLOW, WindowLifecycle.input(false, 2));
        assertEquals(WindowLifecycle.Input.ALLOW, WindowLifecycle.input(true, 1));
        assertEquals(WindowLifecycle.Input.BLOCK, WindowLifecycle.input(true, 2));
        assertEquals(WindowLifecycle.Input.STATE, WindowLifecycle.input(true, 0));
    }

    @Test
    public void priorityStateTransitions() {
        var same = WindowLifecycle.priority(1);
        assertTrue(same.blocked());
        assertFalse(same.hide());
        assertTrue(same.changed(false, false));
        assertFalse(same.changed(true, false));
        assertTrue("只阻止不隐藏的优先级挂起保留焦点", same.focusable(true, false, "normal"));
        var hidden = WindowLifecycle.priority(2);
        assertTrue(hidden.hide());
        // 隐藏优先级（blocked 且 hide）时永远不可聚焦
        assertFalse(hidden.focusable(true, false, "normal"));
        assertFalse(hidden.focusable(true, false, "mini"));
        // 只阻止不隐藏时：blocked 分支返回「保留焦点」，不再看原焦点/停泊/形态
        assertTrue(same.focusable(true, false, "normal"));
    }

    @Test
    public void contentAndResumeGates() {
        assertFalse(WindowLifecycle.blocksContent(new WindowLifecycle.Content(false, false, false, false,
                false, false, "normal", false)));
        assertTrue(WindowLifecycle.blocksContent(new WindowLifecycle.Content(false, false, false, false,
                false, false, "mini", false)));
        assertTrue(WindowLifecycle.blocksContent(new WindowLifecycle.Content(true, false, false, false,
                false, false, "normal", false)));
        assertTrue(WindowLifecycle.resumeCandidate(new WindowLifecycle.Resume(true, false, false, false, false, false)));
        assertFalse("全屏不恢复", WindowLifecycle.resumeCandidate(new WindowLifecycle.Resume(true, false, false, true, false, false)));
        assertFalse("停泊不恢复", WindowLifecycle.resumeCandidate(new WindowLifecycle.Resume(true, false, false, false, true, false)));
        assertTrue(WindowLifecycle.retainTop(new WindowLifecycle.Top(true, false, true, true, 0)));
        assertFalse(WindowLifecycle.retainTop(new WindowLifecycle.Top(true, true, true, true, 0)));
        assertTrue(WindowLifecycle.resumeMini(true, true, "mini", false, false, false));
        assertFalse(WindowLifecycle.resumeMini(true, true, "mini", true, false, false));
        assertTrue(WindowLifecycle.resumableState("PAUSED"));
        assertFalse(WindowLifecycle.resumableState("DESTROYED"));
    }
}
