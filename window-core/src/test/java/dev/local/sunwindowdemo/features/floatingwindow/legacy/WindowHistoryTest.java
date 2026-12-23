package dev.local.sunwindowdemo;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class WindowHistoryTest {

    private static WindowHistory.Entry entry(int taskId) {
        return new WindowHistory.Entry(taskId, 0, "com.a", "com.a/.Main", "base:" + taskId);
    }

    @Test
    public void windowedEntriesAreListedInOrder() {
        WindowHistory history = new WindowHistory();
        history.windowed(entry(3));
        history.windowed(entry(1));
        assertArrayEquals(new int[]{1, 3}, history.ids());
        assertEquals(List.of(entry(3), entry(1)), history.entries());
        assertEquals("com.a", history.get(3).pkg());
        history.removed(3);
        assertNull(history.get(3));
    }

    @Test
    public void fullscreenRequiresAllNativeConditions() {
        WindowHistory history = new WindowHistory();
        history.windowed(entry(7));
        assertFalse("本模块托管时不算全屏", history.fullscreenReady(7, true, true, true, true, false));
        assertFalse("未聚焦", history.fullscreenReady(7, false, false, true, true, false));
        assertFalse("未绘制", history.fullscreenReady(7, false, true, false, true, false));
        assertFalse("边界不对", history.fullscreenReady(7, false, true, true, false, false));
        assertFalse("动画中", history.fullscreenReady(7, false, true, true, true, true));
        assertTrue("全部满足才移除记录", history.fullscreenReady(7, false, true, true, true, false));
        assertFalse("记录已移除", history.fullscreenReady(7, false, true, true, true, false));
    }

    @Test
    public void observeFullscreenNeedsStabilityWindow() {
        WindowHistory history = new WindowHistory();
        assertFalse("未就绪不记录", history.observeFullscreen(1, false, 10));
        assertFalse("第一次观察只记时间", history.observeFullscreen(1, true, 100));
        assertFalse("不足 120ms", history.observeFullscreen(1, true, 219));
        assertTrue("满 120ms 才算稳定", history.observeFullscreen(1, true, 220));
        history.clearFullscreen(1);
        assertFalse("清除后重新计时", history.observeFullscreen(1, true, 300));
    }
}
