package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class GestureMathTest {

    @Test
    public void releaseThresholds() {
        // 竖屏非横屏应用：原始默认 0.75；0.3 归一后 0.4 -> mini，1.0 归一后 1.33 -> full
        // 归一化 = visualScale / defaultVisual * 0.75（竖屏非横屏）
        assertEquals("mini", GestureMath.release(0.4f, 0.75f, false, false));
        assertEquals("normal", GestureMath.release(0.62f, 0.75f, false, false));
        assertEquals("full", GestureMath.release(0.9f, 0.75f, false, false));
        assertEquals("mini", GestureMath.release(0.1f, 1f, true, true));
    }

    @Test
    public void clampScaleKeepsWithinRange() {
        float clamped = GestureMath.clampScale(0.01f, 1f, false, false);
        assertEquals(0.28f, clamped, 0.0001f);
        // 上限 = factor * normal / original，original 取决于横竖是否翻转
        assertEquals(0.96f * 1f / 0.75f, GestureMath.clampScale(99f, 1f, false, false), 0.0001f);
        assertEquals(1.1f * 1f / 0.9f, GestureMath.clampScale(99f, 1f, false, true), 0.0001f);
        assertThrows(IllegalArgumentException.class, () -> GestureMath.clampScale(Float.NaN, 1f, false, false));
    }

    @Test
    public void horizontalReleaseAndScale() {
        assertEquals("full", GestureMath.horizontalRelease(100f, 50f));
        assertEquals("mini", GestureMath.horizontalRelease(-100f, 50f));
        assertEquals("normal", GestureMath.horizontalRelease(10f, 50f));
        assertEquals(1.1f, GestureMath.horizontalScale(1f, 50f, 50f, 2f), 0.0001f);
        assertEquals(0.9f, GestureMath.horizontalScale(1f, -50f, 50f, 2f), 0.0001f);
        assertEquals(2f, GestureMath.horizontalScale(1.9f, 50f, 50f, 2f), 0.0001f);
    }

    @Test
    public void dragScaleHasFloor() {
        assertEquals(0.5f, GestureMath.dragScale(0.5f, 0f, 100), 0.0001f);
        assertEquals("拖到最小不低于是 0.28", 0.28f, GestureMath.dragScale(0.5f, -1000f, 100), 0.0001f);
        assertThrows(IllegalArgumentException.class, () -> GestureMath.dragScale(0.5f, 0f, 0));
    }
}
