package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class LaunchCoverFlowTest {

    @Test
    public void quietIntervalEndsAfterOneSecondOfNoChange() {
        LaunchCoverFlow flow = new LaunchCoverFlow(1000);
        assertTrue(flow.active());
        assertTrue(flow.continuing(1500));
        assertFalse("尚未就绪", flow.ready(true, 1200));
        assertFalse("重绘未稳定满 1 秒", flow.ready(true, 2100));
        assertTrue("满 1 秒后可以结束", flow.ready(true, 2200));
    }

    @Test
    public void changeResetsQuietWindow() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        assertFalse(flow.ready(true, 500));
        flow.changed(700);
        // changed 清掉 readyAt：下一次 ready() 重新计时
        assertFalse("改动后重新计时", flow.ready(true, 1500));
        assertFalse("未到 1 秒", flow.ready(true, 2499));
        assertTrue("满 1 秒后可结束", flow.ready(true, 2500));
    }

    @Test
    public void notDrawnNeverReady() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        assertFalse(flow.ready(false, 4000));
        assertFalse("超时但未绘制", flow.ready(false, 5000));
    }

    @Test
    public void timeoutEndsRegardlessOfQuietWindow() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        assertFalse(flow.timedOut(4999));
        assertTrue(flow.timedOut(5000));
        assertFalse("超时后不再继续", flow.continuing(5000));
        assertTrue(flow.active());
        flow.finish();
        assertFalse(flow.active());
        assertTrue("结束后 ready 直接返回 drawn", flow.ready(true, 6000));
    }

    @Test
    public void invisibilityPausesTheClock() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        flow.visibility(false, 600);
        flow.visibility(true, 1600);
        // 1000ms 不可见期间时钟暂停：静默窗口从恢复时刻继续计算
        assertFalse("恢复后尚未稳定 1 秒", flow.ready(true, 1900));
        // 恢复瞬间 readyAt 重设为 1900（之前没到过 1 秒静默），再过 1 秒才能结束
        assertFalse("恢复后不足 1 秒", flow.ready(true, 2899));
        assertTrue("恢复满 1 秒后可结束", flow.ready(true, 2900));
    }

    @Test
    public void hiddenTimeDoesNotCountTowardsTimeout() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        flow.visibility(false, 1000);
        flow.visibility(true, 5000);
        assertFalse("不可见 4 秒不计入超时", flow.timedOut(5500));
        flow.changed(5500);
        assertTrue("总时长仍会到上限", flow.timedOut(9000));
    }
}
