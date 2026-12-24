package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class SnapshotPolicyTest {

    private static SnapshotPolicy.Refresh refresh(boolean owned, int mode, boolean animating,
            boolean drawn, int taskW, int taskH, int reportedW, int reportedH,
            int frameW, int frameH) {
        return new SnapshotPolicy.Refresh(owned, mode, animating, drawn,
                taskW, taskH, reportedW, reportedH, frameW, frameH);
    }

    @Test
    public void captureSuppressedWhileSessionPresent() {
        assertTrue("小窗/mini/贴边期间禁止捕获", SnapshotPolicy.suppressCapture(true));
        assertFalse("会话结束、恢复全屏后放行", SnapshotPolicy.suppressCapture(false));
    }

    @Test
    public void backgroundRefreshReadyInPortraitAndLandscape() {
        assertTrue("竖屏全屏 bounds 且客户端已重报",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 1080, 2400, 1080, 2400, 1080, 2400)));
        assertTrue("横屏宽高互换，判定不变",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 2400, 1080, 2400, 1080, 2400, 1080)));
        assertTrue("frame 小于 task（状态栏等）仍可刷新",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 1080, 2400, 1080, 2400, 1080, 2280)));
    }

    @Test
    public void backgroundRefreshRejectsMiniCanvasGeometry() {
        assertFalse("竖屏小窗逻辑画布 1080x1920 不是全屏 1080x2400",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 1080, 2400, 1080, 1920, 1080, 1920)));
        assertFalse("横屏小窗逻辑画布 1920x1080 不是全屏 2400x1080",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 2400, 1080, 1920, 1080, 1920, 1080)));
        assertFalse("旋转后 reported 还是旧方向宽高",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 2400, 1080, 1080, 2400, 1080, 2400)));
        assertFalse("半高 frame 不刷新",
                SnapshotPolicy.backgroundRefreshReady(
                        refresh(false, 1, false, true, 1080, 2400, 1080, 2400, 1080, 0)));
    }

    @Test
    public void backgroundRefreshRequiresSettledFullscreenTask() {
        assertFalse("仍被会话托管", SnapshotPolicy.backgroundRefreshReady(
                refresh(true, 1, false, true, 1080, 2400, 1080, 2400, 1080, 2400)));
        assertFalse("仍是 freeform", SnapshotPolicy.backgroundRefreshReady(
                refresh(false, 5, false, true, 1080, 1920, 1080, 1920, 1080, 1920)));
        assertFalse("动画中", SnapshotPolicy.backgroundRefreshReady(
                refresh(false, 1, true, true, 1080, 2400, 1080, 2400, 1080, 2400)));
        assertFalse("未绘制", SnapshotPolicy.backgroundRefreshReady(
                refresh(false, 1, false, false, 1080, 2400, 1080, 2400, 1080, 2400)));
        assertFalse("空 bounds", SnapshotPolicy.backgroundRefreshReady(
                refresh(false, 1, false, true, 0, 0, 0, 0, 0, 0)));
    }
}
