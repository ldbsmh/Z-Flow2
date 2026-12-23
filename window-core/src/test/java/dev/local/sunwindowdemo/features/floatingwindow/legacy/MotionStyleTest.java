package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class MotionStyleTest {

    private static final float EPS = 0.001f;

    @Test
    public void entryDecorationRampsAtDifferentPoints() {
        var early = MotionStyle.entryDecoration(0.2f, true);
        assertEquals("淡入时把手在 0.25 前为 0", 0f, early.handle(), EPS);
        assertEquals("非淡入时 0.65 前把手为 0", 0f, MotionStyle.entryDecoration(0.5f, false).handle(), EPS);
        var done = MotionStyle.entryDecoration(1f, false);
        assertEquals(1f, done.handle(), EPS);
        assertEquals(1f, done.dim(), EPS);
        var late = MotionStyle.entryDecoration(0.9f, false);
        assertTrue("0.9 时把手已接近满值", late.handle() > 0.7f && late.handle() < 1f);
        var mid = MotionStyle.entryDecoration(0.5f, true);
        assertTrue(mid.handle() > 0f && mid.handle() < 1f);
    }

    @Test
    public void visibilityKeepsCenterAndScalesAroundIt() {
        var target = new Geometry.Placement(1000, 800, 0.5f, 100, 200);
        var start = MotionStyle.visibility(target, 0f);
        assertEquals(0f, start.alpha(), EPS);
        assertEquals(0.5f * 0.94f, start.placement().scale(), EPS);
        assertEquals(100 + 1000 * (0.5f - 0.47f) / 2f, start.placement().x(), EPS);
        var end = MotionStyle.visibility(target, 1f);
        assertEquals(target.scale(), end.placement().scale(), EPS);
        assertEquals(target.x(), end.placement().x(), EPS);
    }

    @Test
    public void barAndRadiusScaleWithSize() {
        assertEquals(114f, MotionStyle.bar(1f).length(), EPS);
        assertEquals(4.8f, MotionStyle.bar(1f).thickness(), EPS);
        assertEquals(16f, MotionStyle.bar(1f).margin(), EPS);
        assertEquals(24f, MotionStyle.radius(1f, 1f), EPS);
        assertEquals("小于目标尺寸时半径按比例缩小", 12f, MotionStyle.radius(0.5f, 1f), EPS);
        assertEquals("超过目标尺寸不再放大", 24f, MotionStyle.radius(2f, 1f), EPS);
        assertThrows(IllegalArgumentException.class, () -> MotionStyle.bar(0f));
        assertThrows(IllegalArgumentException.class, () -> MotionStyle.radius(1f, 0f));
    }

    @Test
    public void interpolateClampsProgress() {
        var a = new Geometry.Placement(1000, 800, 0.4f, 0, 0);
        var b = new Geometry.Placement(1000, 800, 0.6f, 100, 50);
        var mid = MotionStyle.interpolate(a, b, 0.5f);
        assertEquals(0.5f, mid.scale(), EPS);
        assertEquals(50f, mid.x(), EPS);
        assertEquals(25f, mid.y(), EPS);
        assertEquals("小于 0 钳制到起点", 0.4f, MotionStyle.interpolate(a, b, -1f).scale(), EPS);
        assertEquals("大于 1 钳制到终点", 0.6f, MotionStyle.interpolate(a, b, 2f).scale(), EPS);
        assertThrows(IllegalArgumentException.class, () -> MotionStyle.interpolate(a, b, Float.NaN));
    }
}
