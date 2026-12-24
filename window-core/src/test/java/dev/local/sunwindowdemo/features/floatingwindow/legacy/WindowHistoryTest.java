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
        history.windowed(entry(1));
        assertFalse("未就绪不记录", history.observeFullscreen(1, false, 10));
        assertFalse("第一次观察只记时间", history.observeFullscreen(1, true, 100));
        assertFalse("不足 120ms", history.observeFullscreen(1, true, 219));
        assertTrue("满 120ms 才算稳定", history.observeFullscreen(1, true, 220));
        history.clearFullscreen(1);
        assertFalse("清除后重新计时", history.observeFullscreen(1, true, 300));
    }

    @Test
    public void fullscreenObservationDiesWithItsEntry() {
        WindowHistory history = new WindowHistory();
        history.windowed(entry(5));
        assertFalse(history.observeFullscreen(5, true, 100));
        history.removed(5);
        // taskId 被系统复用：新任务不能继承旧观察时间而瞬间通过稳定窗口。
        history.windowed(entry(5));
        assertFalse("删除后重新计时", history.observeFullscreen(5, true, 1000));
        assertFalse(history.observeFullscreen(5, true, 1119));
        assertTrue(history.observeFullscreen(5, true, 1120));
        // fullscreenReady 成功释放时同样清掉观察记录。
        assertTrue(history.fullscreenReady(5, false, true, true, true, false));
        history.windowed(entry(5));
        assertFalse("释放后重新计时", history.observeFullscreen(5, true, 5000));
        // 重新 windowed（同一 taskId 新一轮托管）也重新计时。
        assertTrue(history.observeFullscreen(5, true, 5120));
        history.windowed(entry(5));
        assertFalse("重新托管后重新计时", history.observeFullscreen(5, true, 5200));
        // 没有 entry 的 id 不记录观察，避免无界泄漏与复用误判。
        assertFalse(history.observeFullscreen(99, true, 0));
        history.windowed(entry(99));
        assertFalse("无 entry 时的观察不生效", history.observeFullscreen(99, true, 10000));
    }

    @Test
    public void backgroundSnapshotRefreshClaimedOncePerEntry() {
        WindowHistory history = new WindowHistory();
        assertFalse("无 entry 不能抢占", history.claimBackgroundSnapshotRefresh(7));
        history.windowed(entry(7));
        assertTrue("第一次抢占成功", history.claimBackgroundSnapshotRefresh(7));
        assertFalse("同一条目只刷新一次", history.claimBackgroundSnapshotRefresh(7));
        // 刷新失败归还后可重试。
        history.releaseBackgroundSnapshotRefresh(7);
        assertTrue("归还后可再抢占", history.claimBackgroundSnapshotRefresh(7));
        // 重新托管（新一轮小窗）后重新获得刷新机会。
        history.windowed(entry(7));
        assertTrue("重新 windowed 后可再刷新", history.claimBackgroundSnapshotRefresh(7));
        // 条目删除后标记随之清除，taskId 复用不继承。
        history.removed(7);
        assertFalse("删除后无 entry", history.claimBackgroundSnapshotRefresh(7));
        history.windowed(entry(7));
        assertTrue("复用 id 重新获得机会", history.claimBackgroundSnapshotRefresh(7));
        // 前台全屏释放同样清标记。
        assertTrue(history.fullscreenReady(7, false, true, true, true, false));
        history.windowed(entry(7));
        assertTrue("释放后重新获得机会", history.claimBackgroundSnapshotRefresh(7));
    }
}
