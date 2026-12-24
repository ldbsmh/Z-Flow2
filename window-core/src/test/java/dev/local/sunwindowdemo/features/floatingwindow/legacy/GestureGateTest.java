package dev.local.sunwindowdemo;

import org.junit.Test;

import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

public class GestureGateTest {

    private static final int W = 1080, H = 2400;

    private static int[] validRects() {
        // 底部贴边、宽度不超过 1/4 屏宽的热区
        return new int[]{0, H - 400, W / 4, H};
    }

    @Test
    public void updateRejectsInvalidGeometry() {
        GestureGate gate = new GestureGate();
        BooleanSupplier alive = () -> true;
        assertFalse("宽高必须为正", gate.update(0, H, validRects(), alive));
        assertFalse("空矩形列表拒绝", gate.update(W, H, new int[0], alive));
        assertFalse("矩形个数必须成组", gate.update(W, H, new int[]{0, H - 400, W}, alive));
        assertFalse("矩形列表超长或几何非法拒绝", gate.update(W, H, new int[32], alive));
        assertFalse("不在底部贴边拒绝", gate.update(W, H, new int[]{0, 0, W / 4, 100}, alive));
        assertTrue(gate.update(W, H, validRects(), alive));
    }

    @Test
    public void downInsideRectOwnsStreamUntilUp() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertTrue("落在热区内", gate.event(0, 100, H - 10, true, 0, 3, 100));
        assertTrue("move 继续归本流", gate.event(4, 100, H - 20, true, 0, 3, 100));
        assertTrue("up 也归本流", gate.event(1, 100, H - 20, true, 0, 3, 100));
        assertFalse("up 之后不再是本流", gate.event(4, 100, H - 20, true, 0, 3, 100));
    }

    @Test
    public void downOutsideDoesNotOwn() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertFalse("热区外按下", gate.event(0, 540, 100, true, 0, 3, 100));
        assertFalse("未拥有时不转发后续事件", gate.event(1, 540, 100, true, 0, 3, 100));
    }

    @Test
    public void newDownClearsPreviousOwnership() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 100));
        assertFalse("已拥有时其他设备 id 的 DOWN 被忽略", gate.event(0, 100, H - 10, true, 0, 4, 200));
        // 先释放所有权，新的 DOWN 才能重新接管
        assertTrue(gate.event(1, 100, H - 10, true, 0, 3, 100));
        assertTrue("释放后新设备 id 可以重新接管", gate.event(0, 100, H - 10, true, 0, 4, 200));
        assertFalse("旧设备的事件不再归本流", gate.event(4, 100, H - 20, true, 0, 3, 100));
        assertTrue("新设备的事件归本流", gate.event(4, 100, H - 20, true, 0, 4, 200));
    }

    @Test
    public void alivePredicateGatesOwnership() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> false));
        assertFalse("存活判断失败不拥有", gate.event(0, 100, H - 10, true, 0, 3, 100));
        assertTrue(gate.update(W, H, validRects(), () -> { throw new IllegalStateException("boom"); }));
        assertFalse("存活判断异常不拥有", gate.event(0, 100, H - 10, true, 0, 3, 100));
    }

    @Test
    public void controlsExtendAllowList() {
        GestureGate gate = new GestureGate();
        int[] controls = new int[]{0, 0, 300, 200};
        assertTrue(gate.update(W, H, validRects(), controls, () -> true));
        assertTrue("控件区域也可起手", gate.event(0, 100, 100, true, 0, 3, 100));
        assertTrue(gate.event(3, 100, 100, true, 0, 3, 100));
        assertFalse("cancel 后释放", gate.event(1, 100, 100, true, 0, 3, 100));
    }

    @Test
    public void disableDropsOwnership() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 100));
        gate.disable();
        assertFalse("disable 后不再拥有", gate.event(0, 100, H - 10, true, 0, 3, 200));
    }

    @Test
    public void disableStopsOwnedStreamAndDoesNotReviveIt() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 100));
        assertTrue(gate.event(4, 100, H - 20, true, 0, 3, 100));
        gate.disable();
        assertFalse("disable 后 MOVE 不再放行", gate.event(4, 100, H - 30, true, 0, 3, 100));
        assertFalse("disable 后 UP 不再放行", gate.event(1, 100, H - 30, true, 0, 3, 100));
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertFalse("重新 update 不能复活旧流", gate.event(4, 100, H - 30, true, 0, 3, 100));
        assertTrue("新 DOWN 仍可重新拥有", gate.event(0, 100, H - 10, true, 0, 3, 300));
    }

    @Test
    public void failedUpdateAndOwnerDeathStopOwnedStream() {
        boolean[] alive = {true};
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> alive[0]));
        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 100));
        alive[0] = false;
        assertFalse("拥有者死亡后 MOVE 不再放行", gate.event(4, 100, H - 20, true, 0, 3, 100));
        alive[0] = true;
        assertFalse("死亡后旧流不复活", gate.event(4, 100, H - 20, true, 0, 3, 100));

        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 200));
        assertFalse("非法 update 失败", gate.update(0, H, validRects(), () -> true));
        assertFalse("失败 update 后 MOVE 不再放行", gate.event(4, 100, H - 20, true, 0, 3, 200));
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertFalse("失败 update 后旧流不复活", gate.event(4, 100, H - 20, true, 0, 3, 200));
    }

    @Test
    public void successfulUpdateKeepsOwnedStream() {
        GestureGate gate = new GestureGate();
        assertTrue(gate.update(W, H, validRects(), () -> true));
        assertTrue(gate.event(0, 100, H - 10, true, 0, 3, 100));
        assertTrue("几何刷新", gate.update(W, H, validRects(), () -> true));
        assertTrue("刷新后同一流继续", gate.event(4, 100, H - 20, true, 0, 3, 100));
        assertTrue(gate.event(1, 100, H - 20, true, 0, 3, 100));
    }
}
