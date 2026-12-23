package dev.local.sunwindowdemo;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

public class WindowControlTest {

    private static final WindowControl.Facts CLOSING =
            new WindowControl.Facts("normal", true, false, false, false, false);
    private static final WindowControl.Facts FULL_TRANSITION =
            new WindowControl.Facts("normal", false, true, false, false, false);
    private static final WindowControl.Facts MINI =
            new WindowControl.Facts("mini", false, false, false, false, false);
    private static final WindowControl.Facts MINI_TRANSITIONING =
            new WindowControl.Facts("mini", false, false, true, false, false);
    private static final WindowControl.Facts MINI_ENTERING =
            new WindowControl.Facts("mini", false, false, false, true, false);
    private static final WindowControl.Facts MINI_EDGE_HIDDEN =
            new WindowControl.Facts("mini", false, false, false, false, true);
    private static final WindowControl.Facts NORMAL =
            new WindowControl.Facts("normal", false, false, false, false, false);

    @Test
    public void closingWindowIgnoresEverything() {
        for (String op : List.of("MUTE", "RESTORE_MINI", "MINI_SIZE", "EDGE", "EDGE_BAR_DRAG",
                "MINI_DRAG", "MINI_DRAG_CANCEL", "CLOSE", "FULL", "NORMAL")) {
            assertEquals("op=" + op, WindowControl.Route.IGNORE,
                    WindowControl.route(op, CLOSING));
        }
    }

    @Test
    public void fullTransitionOnlyHonoursClose() {
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("FULL", FULL_TRANSITION));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MUTE", FULL_TRANSITION));
        assertEquals(WindowControl.Route.GENERAL, WindowControl.route("CLOSE", FULL_TRANSITION));
    }

    @Test
    public void muteOnlyInSettledMini() {
        assertEquals(WindowControl.Route.MUTE, WindowControl.route("MUTE", MINI));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MUTE", MINI_TRANSITIONING));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MUTE", MINI_ENTERING));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MUTE", NORMAL));
    }

    @Test
    public void restoreMiniNeedsEdgeHidden() {
        assertEquals(WindowControl.Route.RESTORE_MINI, WindowControl.route("RESTORE_MINI", MINI_EDGE_HIDDEN));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("RESTORE_MINI", MINI));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("RESTORE_MINI", NORMAL));
    }

    @Test
    public void miniSizeNeedsVisibleSettledMini() {
        assertEquals(WindowControl.Route.MINI_SIZE, WindowControl.route("MINI_SIZE", MINI));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MINI_SIZE", MINI_EDGE_HIDDEN));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MINI_SIZE", MINI_ENTERING));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MINI_SIZE", MINI_TRANSITIONING));
    }

    @Test
    public void edgeOpsNeedEdgeHiddenMini() {
        assertEquals(WindowControl.Route.EDGE, WindowControl.route("EDGE_DRAG", MINI_EDGE_HIDDEN));
        assertEquals(WindowControl.Route.EDGE, WindowControl.route("EDGE_BAR_DOCK", MINI_EDGE_HIDDEN));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("EDGE_DRAG", MINI));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("EDGE_DRAG", NORMAL));
        var hiddenEntering = new WindowControl.Facts("mini", false, false, false, true, true);
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("EDGE_DRAG", hiddenEntering));
    }

    @Test
    public void miniDragNeedsVisibleMini() {
        assertEquals(WindowControl.Route.MINI_DRAG, WindowControl.route("MINI_DRAG", MINI));
        assertEquals(WindowControl.Route.MINI_DRAG, WindowControl.route("MINI_DRAG_CANCEL", MINI));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MINI_DRAG", MINI_EDGE_HIDDEN));
        assertEquals(WindowControl.Route.IGNORE, WindowControl.route("MINI_DRAG", MINI_ENTERING));
    }

    @Test
    public void generalOpsPassThrough() {
        for (String op : List.of("NORMAL", "MINI", "FULL", "CLOSE", "RESIZE", "END_RESIZE", "DOCK")) {
            assertEquals("op=" + op, WindowControl.Route.GENERAL, WindowControl.route(op, NORMAL));
            assertEquals("op=" + op, WindowControl.Route.GENERAL, WindowControl.route(op, MINI));
        }
    }

    @Test
    public void entryRequestOnlyKnownOps() {
        for (String op : List.of("RESIZE", "END_RESIZE", "NORMAL", "MINI", "FULL", "CLOSE")) {
            assertTrue(op, WindowControl.entryRequest(op));
        }
        for (String op : Arrays.asList("MUTE", "EDGE", "MINI_DRAG", "STATUS", null)) {
            assertFalse(String.valueOf(op), WindowControl.entryRequest(op));
        }
        assertTrue(WindowControl.cancelsLaunch("CLOSE"));
        assertTrue(WindowControl.cancelsLaunch("FULL"));
        assertFalse(WindowControl.cancelsLaunch("MINI"));
    }

    @Test
    public void formMapping() {
        assertEquals("closed", WindowControl.form("CLOSE"));
        assertEquals("full", WindowControl.form("FULL"));
        assertEquals("mini", WindowControl.form("MINI"));
        assertEquals("normal", WindowControl.form("NORMAL"));
        assertNull(WindowControl.form("MUTE"));
        assertNull(WindowControl.form(null));
    }

    @Test
    public void slotChange() {
        assertEquals(WindowControl.SlotChange.EXPAND_PINNED, WindowControl.slot("normal", false, true));
        assertEquals(WindowControl.SlotChange.MINIMIZE_ACTIVE, WindowControl.slot("mini", true, false));
        assertEquals(WindowControl.SlotChange.KEEP, WindowControl.slot("normal", true, false));
        assertEquals(WindowControl.SlotChange.KEEP, WindowControl.slot("mini", false, true));
    }

    @Test
    public void previousDisposition() {
        assertEquals(WindowControl.Previous.KEEP, WindowControl.previous(false, true, false, "normal", true, false));
        assertEquals(WindowControl.Previous.KEEP, WindowControl.previous(true, false, false, "normal", true, false));
        assertEquals(WindowControl.Previous.KEEP, WindowControl.previous(true, true, true, "normal", true, false));
        assertEquals(WindowControl.Previous.RETAIN_MINI, WindowControl.previous(true, true, false, "mini", true, false));
        assertEquals(WindowControl.Previous.MINIMIZE, WindowControl.previous(true, true, false, "normal", true, false));
        assertEquals(WindowControl.Previous.FINISH, WindowControl.previous(true, true, false, "normal", false, false));
    }

    @Test
    public void dragProgressScalesAndFades() {
        var base = new Geometry.Placement(1000, 800, 0.5f, 10, 20);
        var drag = WindowControl.drag(base, 1f, 1f, 500, 500);
        assertNotNull(drag);
        assertEquals("缩放按 MiniMagnet 进度衰减", base.scale() * MiniMagnet.scaleFactor(1f), drag.placement().scale(), 0.0001f);
        assertEquals("透明度按进度衰减", 1f * MiniMagnet.alphaFactor(1f), drag.opacity(), 0.0001f);
        assertNull("非有限进度拒绝", WindowControl.drag(base, 1f, Float.NaN, 500, 500));
    }

    @Test
    public void endDragRestoresOrKeepsPosition() {
        var base = new Geometry.Placement(1000, 800, 0.5f, 10, 20);
        var moved = new Geometry.Placement(1000, 800, 0.5f, 40, 60);
        var cancelled = WindowControl.endDrag(base, moved, true);
        assertEquals(base.x(), cancelled.x(), 0.001f);
        var kept = WindowControl.endDrag(base, moved, false);
        assertEquals("松手保持当前中心", 40f + 250f, kept.x() + 250f, 0.001f);
    }

    @Test
    public void moveDocksOrHides() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 100, 100);
        var safe = new WindowControl.Safe(0, 0, 1440, 3200, 16f);
        var moved = WindowControl.move(p, 700, 300, safe, 1440);
        assertEquals("未贴边时停在最近的安全边", 0, moved.hiddenSide());
        assertEquals(safe.right() - safe.margin() - p.width() * p.scale(), moved.placement().x(), 0.001f);
        var hidden = WindowControl.move(p, -200, 300, safe, 1440);
        assertEquals("拖出左边界外三分之一即隐藏", -1, hidden.hiddenSide());
    }

    @Test
    public void resizeClampsToAllowedRange() {
        var p = new Geometry.Placement(1000, 800, 0.5f, 100, 100);
        var bigger = WindowControl.resize(p, 99f, 0.5f, false, false);
        assertEquals(GestureMath.clampScale(99f, 0.5f, false, false), bigger.scale(), 0.0001f);
        assertEquals("缩放保持中心不变", 100f + 250f, bigger.x() + 500f * bigger.scale(), 0.001f);
    }

    @Test
    public void miniTargetUsesTopRightWithoutRetained() {
        var start = new Geometry.Placement(1000, 800, 0.5f, 0, 0);
        var safe = new WindowControl.Safe(0, 0, 1440, 3200, 16f);
        var target = WindowControl.miniTarget(start, null, 0.5f, safe, false);
        assertEquals(safe.right() - safe.margin() - 1000f * target.scale(), target.x(), 0.001f);
        assertEquals(safe.top() + safe.margin(), target.y(), 0.001f);
    }
}
