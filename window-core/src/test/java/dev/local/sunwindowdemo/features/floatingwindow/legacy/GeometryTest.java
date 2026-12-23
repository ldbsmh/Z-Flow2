package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class GeometryTest {

    private static final float EPS = 0.001f;

    @Test
    public void placePortraitFullscreenApp() {
        var p = Geometry.place(1080, false, 0, 0, 1080, 2400, 24);
        assertEquals(1080, p.width());
        assertEquals(1920, p.height());
        assertEquals(0.75f, p.scale(), EPS);
        assertEquals((1080 - 1080 * 0.75f) / 2f, p.x(), EPS);
        assertEquals(24 + (2400 - 2 * 24 - 1920 * 0.75f) / 2f, p.y(), EPS);
    }

    @Test
    public void placeLandscapeAppOnPortraitDisplayScalesDown() {
        var p = Geometry.place(1080, true, 0, 0, 1080, 2400, 24);
        assertEquals(1920, p.width());
        assertEquals(1080, p.height());
        // 横屏应用在竖屏显示器上：scale = 0.9 * short/long
        assertEquals(0.9f * 1080 / 1920f, p.scale(), 0.01f);
    }

    @Test
    public void placeRejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> Geometry.place(0, false, 0, 0, 1080, 2400, 0));
        assertThrows(IllegalArgumentException.class, () -> Geometry.place(1080, false, 10, 0, 10, 2400, 0));
        assertThrows(IllegalArgumentException.class, () -> Geometry.place(1080, false, 0, 0, 1080, 2400, -1));
        assertThrows(IllegalArgumentException.class, () -> Geometry.place(1080, false, 0, 0, 100, 100, 60));
    }

    @Test
    public void miniTopRightAnchorsToTopRight() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 0, 0);
        var mini = Geometry.miniTopRight(p, 0.5f, 0, 0, 1440, 3200, 16f);
        assertEquals(0.28f, mini.scale(), EPS);
        assertEquals(1440 - 16 - 1000 * 0.28f, mini.x(), EPS);
        assertEquals(16f, mini.y(), EPS);
    }

    @Test
    public void miniTopRightLargeExpands() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 0, 0);
        var small = Geometry.miniTopRight(p, 0.5f, 0, 0, 1440, 3200, 16f, false);
        var large = Geometry.miniTopRight(p, 0.5f, 0, 0, 1440, 3200, 16f, true);
        assertTrue("展开形态比普通迷你大", large.scale() > small.scale());
        // 展开比例 = max(0.28, min(normal*0.95, 0.60)) = 0.475；竖屏安全区很大，不被截断
        // 该位置是「竖屏显示器上的横向预览」：展开比例按 (宽-2边距)/p.width 展开后仍会被 fit 截断
        assertEquals((1440f - 32f) / p.width(), large.scale(), EPS);
        assertTrue("展开形态不超过安全区容纳比例",
                large.scale() <= Math.min((1440f - 32f) / p.width(), (3200f - 32f) / p.height()) + EPS);
    }

    @Test
    public void miniTopRightRejectsBadSafeArea() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 0, 0);
        assertThrows(IllegalArgumentException.class, () -> Geometry.miniTopRight(p, 0.5f, 10, 0, 10, 100, 0));
        assertThrows(IllegalArgumentException.class, () -> Geometry.miniTopRight(p, 0.5f, 0, 10, 100, 10, 0));
        assertThrows(IllegalArgumentException.class, () -> Geometry.miniTopRight(p, 0.5f, 0, 0, 100, 100, -1));
        assertThrows(IllegalArgumentException.class, () -> Geometry.miniTopRight(p, 0f, 0, 0, 100, 100, 0));
        assertThrows(IllegalArgumentException.class, () -> Geometry.miniTopRight(p, 0.5f, 0, 0, 100, 100, 500));
    }

    @Test
    public void resizeMiniKeepsEdgeAndVerticalRatio() {
        var p = new Geometry.Placement(1000, 800, 0.28f, 10, 1500);
        var resized = Geometry.resizeMini(p, 0.5f, 0, 0, 1440, 3200, 16f, false);
        assertEquals("靠左时贴左边", 16f, resized.x(), EPS);
        assertEquals("比例保留", p.scale(), resized.scale(), EPS);
    }

    @Test
    public void remapMiniKeepsVerticalFractionAcrossDisplays() {
        var previous = new Geometry.Placement(1000, 800, 0.28f, 10, 1000);
        var canvas = new Geometry.Placement(1080, 2400, 1f, 0, 0);
        var remapped = Geometry.remapMini(previous, canvas, 0.5f, 0, 0, 1440, 3200, 16f, 0, 0, 1080, 2400, 16f, false);
        assertTrue(remapped.y() >= 16f);
        assertTrue(remapped.x() == 16f || remapped.x() == 1080 - 16 - 1000 * remapped.scale());
    }

    @Test
    public void avoidImeOnlyOnPortrait() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 0, 1000);
        var same = Geometry.avoidIme(p, 1080, 2400, 0);
        assertSame("无输入法时原样返回", p, same);
        var landscape = Geometry.avoidIme(p, 2400, 1080, 500);
        assertSame("横屏不调整", p, landscape);
        // 底部被输入法占据时，窗口被推到输入法上沿之上
        var moved = Geometry.avoidIme(new Geometry.Placement(1000, 800, 0.5f, 0, 1500), 1080, 2400, 800);
        assertEquals(2400 - 800 - 400, moved.y(), EPS);
        var low = new Geometry.Placement(1000, 800, 0.5f, 0, 1400);
        var limited = Geometry.avoidIme(low, 1080, 2400, 100);
        assertEquals("不会把窗口推到输入法上方更低处", 1400, limited.y(), EPS);
        assertSame("已经在上方时不重建对象", low, limited);
    }

    @Test
    public void hideSideThresholds() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 0, 0);
        assertEquals(-1, Geometry.hideSide(p, -200, 1440));
        assertEquals(0, Geometry.hideSide(p, -100, 1440));
        assertEquals(1, Geometry.hideSide(p, 1440 - 100, 1440));
        assertEquals(0, Geometry.hideSide(p, 900, 1440));
        assertThrows(IllegalArgumentException.class, () -> Geometry.hideSide(p, Float.NaN, 1440));
        assertThrows(IllegalArgumentException.class, () -> Geometry.hideSide(p, 10, 0));
    }

    @Test
    public void offscreenOnlyAcceptsSide() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 100, 200);
        assertEquals(0 - 500 - 8, Geometry.offscreen(p, -1, 0, 1440, 8).x(), EPS);
        assertEquals(1440 + 8, Geometry.offscreen(p, 1, 0, 1440, 8).x(), EPS);
        assertThrows(IllegalArgumentException.class, () -> Geometry.offscreen(p, 0, 0, 1440, 8));
    }
}
