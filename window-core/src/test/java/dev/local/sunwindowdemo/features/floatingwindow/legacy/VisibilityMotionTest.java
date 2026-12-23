package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class VisibilityMotionTest {

    @Test
    public void durationScalesWithAnimatorDuration() {
        assertEquals(VisibilityMotion.BASE_DURATION_NS, VisibilityMotion.durationNs(1f));
        assertEquals(VisibilityMotion.BASE_DURATION_NS * 2, VisibilityMotion.durationNs(2f));
        assertEquals("关闭动画时一步到位", 0L, VisibilityMotion.durationNs(0f));
        assertEquals("非法缩放按 0 处理", 0L, VisibilityMotion.durationNs(Float.NaN));
        assertEquals(0L, VisibilityMotion.durationNs(-1f));
    }

    @Test
    public void linearProgressRunsToEndpoints() {
        long d = 1000;
        assertEquals("显示从 0 开始", 0f, VisibilityMotion.linearProgress(true, 0, 0, d), 0.0001f);
        assertEquals("显示一半", 0.5f, VisibilityMotion.linearProgress(true, 500, 0, d), 0.0001f);
        assertEquals("显示到终点", 1f, VisibilityMotion.linearProgress(true, 1500, 0, d), 0.0001f);
        assertEquals("隐藏从 1 开始", 1f, VisibilityMotion.linearProgress(false, 0, 0, d), 0.0001f);
        assertEquals("隐藏一半", 0.5f, VisibilityMotion.linearProgress(false, 500, 0, d), 0.0001f);
        assertEquals("隐藏到终点", 0f, VisibilityMotion.linearProgress(false, 1500, 0, d), 0.0001f);
    }

    @Test
    public void zeroDurationJumpsToEndpoint() {
        assertEquals(1f, VisibilityMotion.linearProgress(true, 0, 0, 0), 0.0001f);
        assertEquals(0f, VisibilityMotion.linearProgress(false, 0, 0, 0), 0.0001f);
        assertEquals("还没开始第一帧时显示直接到终点", 1f, VisibilityMotion.linearProgress(true, 0, -1, 1000), 0.0001f);
    }

    @Test
    public void animateBaseDurationDependsOnFullOrModeChange() {
        assertEquals(VisibilityMotion.ANIMATE_FULL_NS, VisibilityMotion.animateBaseNs(true, false));
        assertEquals(VisibilityMotion.ANIMATE_FULL_NS, VisibilityMotion.animateBaseNs(false, true));
        assertEquals(VisibilityMotion.ANIMATE_MODE_NS, VisibilityMotion.animateBaseNs(false, false));
        assertEquals(VisibilityMotion.ANIMATE_FULL_NS, VisibilityMotion.durationNs(320_000_000L, 1f));
        assertEquals(0L, VisibilityMotion.durationNs(336_000_000L, 0f));
    }

    @Test
    public void pausedBeganShiftsTimeline() {
        // 在 began=0、lastFrame=300 时被暂停到 now=600：把 began 后移 300，恢复后接着走
        assertEquals(300L, VisibilityMotion.pausedBegan(600, 0, 300, true));
        assertEquals("未暂停不动", 0L, VisibilityMotion.pausedBegan(600, 0, 300, false));
        assertEquals("尚未开始计时不动", -1L, VisibilityMotion.pausedBegan(600, -1, -1, true));
    }
}
