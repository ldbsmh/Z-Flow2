package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class LaunchCoverFlowTest {

    @Test
    public void quietIntervalIsShortPromptReveal() {
        LaunchCoverFlow flow = new LaunchCoverFlow(1000);
        assertTrue(flow.active());
        assertTrue(flow.covering());
        assertTrue(flow.continuing(1500));
        assertFalse("尚未绘制稳定", flow.ready(true, 1050));
        assertFalse(flow.ready(true, 1129));
        assertTrue("静默满 80ms 即可揭示", flow.ready(true, 1130));
    }

    @Test
    public void changeResetsQuietWindow() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        assertFalse(flow.ready(true, 50));
        flow.changed(70);
        assertFalse("改动后重新计时", flow.ready(true, 149));
        assertTrue(flow.ready(true, 229));
    }

    @Test
    public void hopWhileCoveringKeepsCoverAndResetsQuiet() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object();
        flow.target(splash, 10);
        assertFalse(flow.ready(true, 50));
        // 遮罩还没撤，Splash 就跳了：不需要重盖，旧遮罩持续呈现
        assertFalse("覆盖中跳转不重盖", flow.hop(splash, main, 60));
        assertTrue(flow.covering());
        assertFalse("新目标未稳定", flow.ready(true, 139));
        assertTrue(flow.ready(true, 219));
        // 同一目标重复上报不重置
        LaunchCoverFlow same = new LaunchCoverFlow(0);
        same.target(main, 10);
        assertFalse(same.ready(true, 20));
        same.target(main, 500);
        assertTrue(same.ready(true, 590));
    }

    @Test
    public void hopAfterRevealRequiresSynchronousRecover() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object();
        flow.target(splash, 10);
        assertFalse(flow.ready(true, 20));
        assertTrue(flow.ready(true, 100));
        flow.reveal(100);
        assertTrue("揭示后链未结束", flow.armed());
        assertTrue(flow.active());
        // Splash 停留约 1 秒后跳目标页：必须同步重盖，不能先消失
        assertTrue("已揭示帧跳转必须重盖", flow.hop(splash, main, 1100));
        assertTrue(flow.covering());
        // 目标未 drawn 前绝不撤旧帧（遮罩）
        assertFalse(flow.ready(false, 2000));
        assertFalse("drawn 但未静默", flow.ready(true, 2050));
        assertTrue("目标 drawn 且静默后单次揭示", flow.ready(true, 2130));
        flow.reveal(2130);
        assertTrue(flow.armed());
    }

    @Test
    public void consecutiveHopsRevealOnlyOnceAtEnd() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object(), detail = new Object();
        flow.target(splash, 0);
        assertFalse(flow.ready(true, 20));
        assertTrue(flow.ready(true, 100));
        flow.reveal(100);
        assertTrue(flow.hop(splash, main, 500));
        // main 还没揭示就再跳 detail：仍在覆盖中，不产生第二次揭示/重盖
        assertFalse(flow.hop(main, detail, 700));
        assertFalse(flow.ready(true, 750));
        assertTrue(flow.ready(true, 830));
        assertEquals(2, flow.hops());
    }

    @Test
    public void armedExpiryEndsChainWithoutRecover() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object();
        flow.target(splash, 0);
        assertFalse(flow.ready(true, 20));
        assertTrue(flow.ready(true, 100));
        flow.reveal(100);
        assertFalse(flow.armedExpired(3100));
        assertTrue(flow.armedExpired(3101));
        assertFalse("armed 过期后的跳转是普通导航，不重盖",
                flow.hop(splash, main, 3200));
        assertFalse(flow.active());
    }

    @Test
    public void hopBudgetBoundsRecoveries() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object a = new Object(), b = new Object(), c = new Object(), d = new Object(), e = new Object();
        flow.target(a, 0);
        flow.reveal(100);
        assertTrue(flow.hop(a, b, 200));
        flow.reveal(300);
        assertTrue(flow.hop(b, c, 400));
        flow.reveal(500);
        assertTrue(flow.hop(c, d, 600));
        flow.reveal(700);
        assertFalse("跳数预算耗尽后不再重盖", flow.hop(d, e, 800));
        assertFalse(flow.active());
    }

    @Test
    public void hopFromOtherActivityIsNotLaunchChain() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), other = new Object(), main = new Object();
        flow.target(splash, 0);
        flow.reveal(100);
        assertFalse(flow.hop(other, main, 200));
        assertFalse("来源不是链目标，链结束", flow.active());
    }

    @Test
    public void verifiedHopIgnoresSourceRecordIdentity() {
        // WPS 长按打开：遮罩占位（239 灰）呈现中 Splash 跳转，窗口消失两帧
        // 又以同一姿态回来。来源记录不是链目标（helper activity 或无来源）
        // 时旧 hop() 直接结束链、转场无遮罩；按精确任务验证的 hop 必须继续。
        LaunchCoverFlow covering = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object();
        covering.target(splash, 10);
        assertFalse("覆盖中跳转不重盖，但链继续", covering.hopVerified(main, 300));
        assertTrue(covering.covering());
        assertEquals(1, covering.hops());
        assertFalse(covering.ready(true, 379));
        assertTrue(covering.ready(true, 460));

        LaunchCoverFlow armed = new LaunchCoverFlow(0);
        armed.target(splash, 0);
        armed.reveal(100);
        assertTrue("已揭示后验证跳转必须同步重盖", armed.hopVerified(main, 400));
        assertTrue(armed.covering());

        LaunchCoverFlow expired = new LaunchCoverFlow(0);
        expired.target(splash, 0);
        expired.reveal(100);
        assertFalse("armed 过期后验证跳转仍是普通导航", expired.hopVerified(main, 3200));
        assertFalse(expired.active());
    }

    @Test
    public void notDrawnNeverReadyButTimeoutRevealsDrawn() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        assertFalse(flow.ready(false, 4000));
        assertFalse("超时但未绘制", flow.ready(false, 5000));
        assertTrue("超时兜底揭示已绘制帧", flow.ready(true, 5000));
    }

    @Test
    public void hopExtendsLegDeadlineWithinTotalCap() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        Object splash = new Object(), main = new Object();
        flow.target(splash, 0);
        flow.reveal(2000);
        assertTrue(flow.hop(splash, main, 4000));
        assertFalse("新一腿有自己的期限", flow.timedOut(8000));
        assertTrue(flow.timedOut(9000));
        assertFalse(flow.continuing(9000));
    }

    @Test
    public void invisibilityPausesTheClock() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        flow.visibility(false, 60);
        flow.visibility(true, 1060);
        assertFalse(flow.ready(true, 1100));
        assertTrue(flow.ready(true, 1180));
        assertFalse("不可见时间不计入超时", flow.timedOut(5500));
        assertTrue(flow.timedOut(6000));
    }

    @Test
    public void finishEndsChain() {
        LaunchCoverFlow flow = new LaunchCoverFlow(0);
        flow.finish();
        assertFalse(flow.active());
        assertFalse(flow.hop(new Object(), new Object(), 100));
        assertTrue("结束后 ready 直接返回 drawn", flow.ready(true, 6000));
    }
}
