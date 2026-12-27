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
    public void watchdogRecoversWhenEveryBroadcastIsLost() {
        // 广播全丢/poll 链断：没有任何事件，只有周期采样。
        // 有窗口、亮屏解锁、控制层缺席持续过阈值必须触发强制重同步。
        ScreenResync.Watchdog watchdog = new ScreenResync.Watchdog();
        assertFalse(watchdog.sample(0, false, true, false, true, false, false));
        assertFalse(watchdog.sample(500, false, true, false, true, false, false));
        assertTrue(watchdog.sample(800, false, true, false, true, false, false));
        assertEquals(800, watchdog.missingDuration(800));
    }

    @Test
    public void watchdogNeverFiresWhileScreenOffOrLocked() {
        ScreenResync.Watchdog watchdog = new ScreenResync.Watchdog();
        // 息屏/锁屏时控制层本就该隐藏，缺席时长不能累计到解锁后误触发。
        for (long now = 0; now <= 10000; now += 500) {
            assertFalse(watchdog.sample(now, false, false, true, true, false, false));
            assertFalse(watchdog.sample(now, false, true, true, true, false, false));
        }
        assertFalse(watchdog.sample(10500, false, true, false, true, false, false));
        assertTrue(watchdog.sample(11300, false, true, false, true, false, false));
    }

    @Test
    public void watchdogLeavesHealthyControlsAlone() {
        ScreenResync.Watchdog watchdog = new ScreenResync.Watchdog();
        for (long now = 0; now <= 10000; now += 500) {
            assertFalse(watchdog.sample(now, false, true, false, true, true, false));
            assertFalse(watchdog.sample(now, false, true, false, false, false, false));
        }
        // 短暂缺席（转场/解锁动画）在阈值内恢复，不抖动触发。
        assertFalse(watchdog.sample(10500, false, true, false, true, false, false));
        assertFalse(watchdog.sample(11000, false, true, false, true, true, false));
        assertFalse(watchdog.sample(11500, false, true, false, true, false, false));
        assertFalse(watchdog.sample(12250, false, true, false, true, false, false));
    }

    @Test
    public void watchdogRespectsLegitimateSuppressionThenReconcilesStaleState() {
        ScreenResync.Watchdog watchdog = new ScreenResync.Watchdog();
        // 截图/系统焦点/转场等合法抑制先宽限，不强行呈现。
        for (long now = 0; now < ScreenResync.Watchdog.SUPPRESSION_GRACE_MS; now += 500) {
            assertFalse(watchdog.sample(now, false, true, false, true, false, true));
        }
        // 抑制异常持续过久可能是陈旧采样卡死：宽限后仍要对账一次，
        // 但缺席阈值照样要走完，不能宽限一到立刻刷。
        long graceEnd = ScreenResync.Watchdog.SUPPRESSION_GRACE_MS;
        assertFalse(watchdog.sample(graceEnd, false, true, false, true, false, true));
        assertTrue(watchdog.sample(
                graceEnd + ScreenResync.Watchdog.MISSING_THRESHOLD_MS,
                false, true, false, true, false, true));
    }

    @Test
    public void watchdogRepeatsWithCooldownUntilRecovered() {
        ScreenResync.Watchdog watchdog = new ScreenResync.Watchdog();
        assertFalse(watchdog.sample(0, false, true, false, true, false, false));
        assertTrue(watchdog.sample(800, false, true, false, true, false, false));
        // 恢复通道真断时按冷却重复对账，不每轮采样都刷 STATUS。
        assertFalse(watchdog.sample(1000, false, true, false, true, false, false));
        assertFalse(watchdog.sample(2500, false, true, false, true, false, false));
        assertTrue(watchdog.sample(2800, false, true, false, true, false, false));
        // 恢复后立即停手，计时清零。
        assertFalse(watchdog.sample(3000, false, true, false, true, true, false));
        assertEquals(0, watchdog.missingDuration(3000));
    }

    @Test
    public void presentingOnlyWhenInteractiveAndUnlocked() {
        assertTrue(ScreenResync.presentingAllowed(true, false));
        assertFalse(ScreenResync.presentingAllowed(true, true));
        assertFalse(ScreenResync.presentingAllowed(false, false));
        assertFalse(ScreenResync.presentingAllowed(false, true));
    }
}
