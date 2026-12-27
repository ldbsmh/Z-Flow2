package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * 息屏→亮屏后手势全丢的回归：poll 在亮屏过渡期采样到非交互
 * 不能永久终止，否则解锁帧被锁屏采样隐藏后无人再恢复控制层。
 */
public class ScreenResyncTest {

    @Test
    public void pollRetriesInsteadOfDyingWhileWakeTransition() {
        // SCREEN_ON 后首跑采样 isInteractive=false：旧逻辑 polling=false
        // 永久终止；新逻辑必须重试，等交互态翻转后继续发 STATUS。
        assertEquals(ScreenResync.Poll.RETRY, ScreenResync.poll(false, false));
        assertEquals(ScreenResync.Poll.SEND, ScreenResync.poll(false, true));
        assertEquals(ScreenResync.Poll.STOP, ScreenResync.poll(true, true));
        assertEquals(ScreenResync.Poll.STOP, ScreenResync.poll(true, false));
    }

    @Test
    public void resyncDelaysCoverKeyguardSamplingLag() {
        // 解锁后至少两轮延迟复查，且都在 poll 兜底接管前完成。
        assertTrue(ScreenResync.RESYNC_DELAYS_MS.length >= 2);
        long previous = 0;
        for (long delay : ScreenResync.RESYNC_DELAYS_MS) {
            assertTrue(delay > previous);
            previous = delay;
        }
        assertTrue(ScreenResync.POLL_RETRY_MS < ScreenResync.POLL_INTERVAL_MS);
    }

    @Test
    public void presentingOnlyWhenInteractiveAndUnlocked() {
        assertTrue(ScreenResync.presentingAllowed(true, false));
        assertFalse(ScreenResync.presentingAllowed(true, true));
        assertFalse(ScreenResync.presentingAllowed(false, false));
        assertFalse(ScreenResync.presentingAllowed(false, true));
    }
}
