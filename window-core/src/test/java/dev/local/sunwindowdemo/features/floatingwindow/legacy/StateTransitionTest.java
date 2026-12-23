package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class StateTransitionTest {

    private static StateTransition.Request req(String target, boolean entering, boolean deco,
            boolean placement, String frame, boolean edgeHidden) {
        return new StateTransition.Request(target, entering, deco, placement, frame, edgeHidden);
    }

    @Test
    public void enteringIsIgnored() {
        var d = StateTransition.decide(req("mini", true, true, true, "normal", false), 1f);
        assertTrue(d.dispose());
        assertFalse(d.enableDim());
        assertFalse(d.toMini());
        assertEquals("入场中被忽略时不改起始 bar", 1f, d.startBar(), 0.001f);
    }

    @Test
    public void normalTargetEnablesDimOnlyWithDecoration() {
        assertTrue(StateTransition.decide(req("normal", false, true, true, "mini", false), 0f).enableDim());
        assertFalse(StateTransition.decide(req("normal", false, false, true, "mini", false), 0f).enableDim());
        assertFalse("目标是迷你时不建 dim", StateTransition.decide(req("mini", false, true, true, "normal", false), 1f).enableDim());
    }

    @Test
    public void startBarDependsOnCurrentFrame() {
        assertEquals("当前迷你窗从 0 起", 0f,
                StateTransition.decide(req("normal", false, true, true, "mini", false), 0.7f).startBar(), 0.001f);
        assertEquals("当前默认窗沿用当前 bar", 0.7f,
                StateTransition.decide(req("mini", false, true, true, "normal", false), 0.7f).startBar(), 0.001f);
    }

    @Test
    public void placementFlagIsPassedThrough() {
        assertTrue(StateTransition.decide(req("mini", false, true, true, "normal", false), 1f).hasPlacement());
        assertFalse("还没算过几何要先刷新", StateTransition.decide(req("mini", false, true, false, "normal", false), 1f).hasPlacement());
    }

    @Test
    public void displacedAlwaysTrueWhenExecuting() {
        assertTrue(StateTransition.decide(req("mini", false, true, true, "normal", false), 1f).displaced());
        assertFalse("入场中被忽略不算占位", StateTransition.decide(req("mini", true, true, true, "normal", false), 1f).displaced());
    }

    @Test
    public void rememberMiniPlacementOnlyForVisibleSettledMini() {
        assertTrue(StateTransition.rememberMiniPlacement(req("normal", false, true, true, "mini", false)));
        assertFalse("贴边隐藏的位置不记成常规位置",
                StateTransition.rememberMiniPlacement(req("normal", false, true, true, "mini", true)));
        assertFalse("默认窗不需要记迷你位置",
                StateTransition.rememberMiniPlacement(req("mini", false, true, true, "normal", false)));
        assertFalse("入场中走 dispose 分支",
                StateTransition.rememberMiniPlacement(req("normal", true, true, true, "mini", false)));
    }

    @Test
    public void clearsEdgeHiddenOnlyWhenExecuting() {
        assertTrue(StateTransition.clearsEdgeHidden(StateTransition.decide(req("mini", false, true, true, "normal", true), 1f)));
        assertFalse(StateTransition.clearsEdgeHidden(StateTransition.decide(req("mini", true, true, true, "normal", true), 1f)));
    }
}
