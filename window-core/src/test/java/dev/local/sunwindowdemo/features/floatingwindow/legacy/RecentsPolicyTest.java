package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class RecentsPolicyTest {

    /** 默认事实：开关开、有存活会话、窗口可见。逐项翻转验证每个条件。 */
    private static RecentsPolicy.Facts visible() {
        return new RecentsPolicy.Facts(true, true, true, false, false, false, false);
    }

    @Test
    public void visibleWindowHidesRecent() {
        assertTrue("小窗可见时不在多任务卡片显示", RecentsPolicy.hide(visible()));
    }

    @Test
    public void edgeHiddenWindowHidesRecent() {
        RecentsPolicy.Facts f = visible();
        assertTrue("贴边后应用仍以小窗形态存活，卡片不进多任务",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), f.presented(),
                        true, f.restoring(), f.closing(), f.parked())));
        assertFalse("贴边后滑底关闭，卡片回到多任务",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), f.presented(),
                        true, f.restoring(), true, f.parked())));
    }

    @Test
    public void closedWindowShowsRecent() {
        RecentsPolicy.Facts f = visible();
        assertFalse("滑底关闭中窗口已消失，卡片回到多任务",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), f.presented(),
                        f.edgeHidden(), f.restoring(), true, f.parked())));
        assertFalse("后台关闭/恢复全屏中同样不隐藏",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), f.presented(),
                        f.edgeHidden(), true, f.closing(), f.parked())));
        assertFalse("会话结束（无存活会话）不隐藏",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), false, false,
                        f.edgeHidden(), f.restoring(), f.closing(), f.parked())));
    }

    @Test
    public void switchOffNeverHides() {
        RecentsPolicy.Facts f = visible();
        assertFalse("开关关=永不隐藏，哪怕小窗正可见",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        false, f.sessionPresent(), f.presented(),
                        f.edgeHidden(), f.restoring(), f.closing(), f.parked())));
    }

    @Test
    public void parkedOrUnpresentedWindowShowsRecent() {
        RecentsPolicy.Facts f = visible();
        assertFalse("停放的会话不在屏幕上，不隐藏",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), f.presented(),
                        f.edgeHidden(), f.restoring(), f.closing(), true)));
        assertFalse("会话存在但不占可见槽位（关联任务等）不隐藏",
                RecentsPolicy.hide(new RecentsPolicy.Facts(
                        f.enabled(), f.sessionPresent(), false,
                        f.edgeHidden(), f.restoring(), f.closing(), f.parked())));
    }
}
