package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowPresentationTest {

    private static WindowPresentation.Facts facts(boolean managed, boolean attached, boolean restoring,
            boolean placement, boolean prioritySuspended, boolean priorityHideTask, boolean parked,
            boolean screenSuspended, boolean startMasked, boolean rotationHidden) {
        return new WindowPresentation.Facts(managed, attached, restoring, placement, prioritySuspended,
                priorityHideTask, parked, screenSuspended, startMasked, rotationHidden);
    }

    private static WindowPresentation.Alpha alpha(boolean prioritySuspended, boolean priorityHideTask,
            boolean parked, boolean screenSuspended, boolean restoring, boolean restoreForeground,
            boolean startMasked, boolean rotationMasked, boolean coverMasked, boolean coverExiting,
            float opacity, float rotationAlpha) {
        return new WindowPresentation.Alpha(prioritySuspended, priorityHideTask, parked, screenSuspended,
                restoring, restoreForeground, startMasked, rotationMasked, coverMasked, coverExiting,
                opacity, rotationAlpha);
    }

    @Test
    public void admissionOrder() {
        assertEquals(WindowPresentation.Route.UNMANAGED,
                WindowPresentation.admission(false, true, false, true));
        assertEquals(WindowPresentation.Route.UNMANAGED,
                WindowPresentation.admission(true, false, false, true));
        assertEquals(WindowPresentation.Route.RESTORING,
                WindowPresentation.admission(true, true, true, true));
        assertEquals(WindowPresentation.Route.NO_PLACEMENT,
                WindowPresentation.admission(true, true, false, false));
        assertEquals(WindowPresentation.Route.PROBE_NATIVE,
                WindowPresentation.admission(true, true, false, true));
    }

    @Test
    public void gateOrder() {
        assertEquals(WindowPresentation.Route.PROBE_NATIVE,
                WindowPresentation.gate(facts(true, true, false, true, false, false, false, false, false, false)));
        assertEquals(WindowPresentation.Route.PRIORITY_HIDDEN,
                WindowPresentation.gate(facts(true, true, false, true, true, true, false, false, false, false)));
        assertEquals(WindowPresentation.Route.PRIORITY_HIDDEN,
                WindowPresentation.gate(facts(true, true, false, true, true, false, true, false, false, false)));
        assertEquals(WindowPresentation.Route.PRIORITY_SAME_TASK,
                WindowPresentation.gate(facts(true, true, false, true, true, false, false, false, false, false)));
        assertEquals(WindowPresentation.Route.SUSPENDED,
                WindowPresentation.gate(facts(true, true, false, true, false, false, true, false, false, false)));
        assertEquals(WindowPresentation.Route.SUSPENDED,
                WindowPresentation.gate(facts(true, true, false, true, false, false, false, true, false, false)));
        assertEquals(WindowPresentation.Route.START_MASK,
                WindowPresentation.gate(facts(true, true, false, true, false, false, false, false, true, false)));
        assertEquals(WindowPresentation.Route.ROTATION_MASK,
                WindowPresentation.gate(facts(true, true, false, true, false, false, false, false, false, true)));
    }

    @Test
    public void presentationProbeResult() {
        assertEquals(WindowPresentation.Route.NATIVE_LEASH, WindowPresentation.presentation(true, true));
        assertEquals(WindowPresentation.Route.COVER_REUSE, WindowPresentation.presentation(false, true));
        assertEquals(WindowPresentation.Route.LIVE, WindowPresentation.presentation(false, false));
    }

    @Test
    public void alphaRules() {
        assertEquals("优先级挂起但未隐藏时保持可见", 1f,
                WindowPresentation.alpha(alpha(true, false, false, false, false, false, false, false, false, false, 0.5f, 0.5f)), 0.0001f);
        assertEquals("停泊时透明", 0f,
                WindowPresentation.alpha(alpha(false, false, true, false, false, false, false, false, false, false, 1f, 1f)), 0.0001f);
        assertEquals("恢复中透明", 0f,
                WindowPresentation.alpha(alpha(false, false, false, false, true, false, false, false, false, false, 1f, 1f)), 0.0001f);
        assertEquals("正常时乘透明度", 0.25f,
                WindowPresentation.alpha(alpha(false, false, false, false, false, false, false, false, false, false, 0.5f, 0.5f)), 0.0001f);
    }

    @Test
    public void coverReleaseAlphaRevealsOwnerOnRestore() {
        assertEquals("退场时透明", 0f,
                WindowPresentation.coverReleaseAlpha(alpha(false, false, false, false, false, false, false, false, false, true, 1f, 1f)), 0.0001f);
        assertEquals("恢复中且需要恢复前台时显形", 1f,
                WindowPresentation.coverReleaseAlpha(alpha(false, false, false, false, true, true, false, false, false, false, 0f, 0f)), 0.0001f);
        assertEquals("恢复但不需要前台时透明", 0f,
                WindowPresentation.coverReleaseAlpha(alpha(false, false, false, false, true, false, false, false, false, false, 1f, 1f)), 0.0001f);
        assertEquals("开始遮罩时透明", 0f,
                WindowPresentation.coverReleaseAlpha(alpha(false, false, false, false, false, false, true, false, false, false, 1f, 1f)), 0.0001f);
        assertEquals(0.4f,
                WindowPresentation.coverReleaseAlpha(alpha(false, false, false, false, false, false, false, false, false, false, 0.8f, 0.5f)), 0.0001f);
    }

    @Test
    public void cropOnlyWhenWindowStartsInsideTask() {
        var full = WindowPresentation.crop(1440, 3200, true, 0, 100, 1440, 3200, 0, 0, 1440, 3200);
        assertEquals(100, full.top());
        var edge = WindowPresentation.crop(1440, 3200, true, 10, 100, 1440, 3200, 0, 0, 1440, 3200);
        assertEquals("窗口越界时不裁剪", 0, edge.top());
        var notMain = WindowPresentation.crop(1440, 3200, false, 0, 100, 1440, 3200, 0, 0, 1440, 3200);
        assertEquals(0, notMain.top());
        var outside = WindowPresentation.crop(1440, 3200, true, 0, 0, 1440, 3200, 0, 0, 1440, 3200);
        assertEquals(0, outside.top());
    }

    @Test
    public void radiusClampedByCropAndSize() {
        var p = new Geometry.Placement(1000, 800, 1f, 0, 0);
        float r = WindowPresentation.radius(p, 3f, 1f, 1f, 3200);
        assertEquals(Math.min(3f * MotionStyle.radius(1f, 1f), 400f), r, 0.001f);
        float clamped = WindowPresentation.radius(p, 3f, 1f, 1f, 100);
        assertEquals(50f, clamped, 0.001f);
    }

    @Test
    public void hideAndImeAdjustmentGates() {
        assertTrue(WindowPresentation.hideOnlyHandle(true, false, false, false));
        assertFalse(WindowPresentation.hideOnlyHandle(true, true, false, false));
        assertFalse(WindowPresentation.hideOnlyHandle(true, false, true, false));
        assertFalse(WindowPresentation.hideOnlyHandle(true, false, false, true));
        assertTrue(WindowPresentation.adjustForIme(true, false, false, false, false, false));
        assertFalse(WindowPresentation.adjustForIme(true, true, false, false, false, false));
        assertFalse(WindowPresentation.adjustForIme(true, false, true, false, false, false));
        assertTrue(WindowPresentation.backing(false, false, false));
        assertFalse(WindowPresentation.backing(true, false, false));
    }
}
