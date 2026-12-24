package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowRecoveryPolicyTest {

    @Test
    public void missingTaskOutcomes() {
        assertEquals(WindowRecoveryPolicy.Eligibility.WAIT,
                WindowRecoveryPolicy.eligibility(false, false, false, false, false, false));
        assertEquals(WindowRecoveryPolicy.Eligibility.COMPLETE,
                WindowRecoveryPolicy.eligibility(true, false, false, true, false, false));
        assertEquals(WindowRecoveryPolicy.Eligibility.RELEASE_STALE,
                WindowRecoveryPolicy.eligibility(true, true, false, false, false, false));
    }

    @Test
    public void identityAndSameObjectChecks() {
        assertEquals(WindowRecoveryPolicy.Eligibility.REJECT,
                WindowRecoveryPolicy.eligibility(false, false, true, false, true, false));
        assertEquals(WindowRecoveryPolicy.Eligibility.RELEASE_STALE,
                WindowRecoveryPolicy.eligibility(false, true, true, false, true, false));
        assertEquals(WindowRecoveryPolicy.Eligibility.RELEASE_STALE,
                WindowRecoveryPolicy.eligibility(true, true, true, true, false, true));
        assertEquals("没有 baseId 且未就绪时等待", WindowRecoveryPolicy.Eligibility.WAIT,
                WindowRecoveryPolicy.eligibility(false, false, true, true, true, false));
        assertEquals(WindowRecoveryPolicy.Eligibility.RESTORE,
                WindowRecoveryPolicy.eligibility(false, false, true, true, true, true));
    }

    @Test
    public void backgroundNeedsBothCompletionAndInvisibility() {
        for(boolean foreground:new boolean[]{false,true})
            for(boolean requested:new boolean[]{false,true})
                for(boolean complete:new boolean[]{false,true})
                    for(boolean visible:new boolean[]{false,true}) {
                        boolean expected=!foreground&&(visible||requested&&!complete);
                        assertEquals(expected,WindowRecoveryPolicy.waitingForBackground(foreground,requested,complete,visible));
                    }
    }

    @Test
    public void foregroundRecoveryRequiresSelectedExplicitEndpoint() {
        assertTrue(WindowRecoveryPolicy.foregroundEndpoint(true,"手动恢复"));
        assertTrue(WindowRecoveryPolicy.foregroundEndpoint(true,"小窗动画进入全屏"));
        assertFalse(WindowRecoveryPolicy.foregroundEndpoint(false,"手动恢复"));
        assertFalse(WindowRecoveryPolicy.foregroundEndpoint(true,"小窗退出动画完成"));
        assertFalse(WindowRecoveryPolicy.foregroundEndpoint(true,null));
        assertTrue(WindowRecoveryPolicy.retry(99));
        assertFalse(WindowRecoveryPolicy.retry(100));
        assertFalse(WindowRecoveryPolicy.retry(101));
    }

    @Test
    public void retryWaitsUpToHundred() {
        WindowRecoveryPolicy.Retry retry = new WindowRecoveryPolicy.Retry();
        retry.begin();
        assertTrue(retry.needsReadinessCheck());
        for (int i = 0; i < 100; i++) assertTrue("第 " + (i + 1) + " 次等待仍可重试", retry.failed());
        assertEquals(100, retry.waits());
        assertFalse("第 101 次失败不再等", retry.failed());
        assertEquals(101, retry.waits());
        retry.begin();
        assertEquals(0, retry.waits());
    }

    @Test
    public void becameReadyOnlyAfterExhaustedWaits() {
        WindowRecoveryPolicy.Retry retry = new WindowRecoveryPolicy.Retry();
        retry.begin();
        retry.failed();
        assertFalse("等待未耗尽时重扫就绪状态不生效", retry.becameReady());
        assertTrue("未耗尽时不消费一次性复查", retry.needsReadinessCheck());
        // 不重新 begin：耗尽后同一次复查机会仍应可用，而不是永久停在耗尽态。
        for (int i = 0; i < 100; i++) retry.failed();
        assertEquals(101, retry.waits());
        assertTrue("等待耗尽后重扫一次并清零", retry.becameReady());
        assertEquals(0, retry.waits());
        assertFalse("复查已消费", retry.needsReadinessCheck());
        assertFalse("只重扫一次", retry.becameReady());
        for (int i = 0; i < 101; i++) retry.failed();
        assertFalse("再次耗尽也不重复复查", retry.becameReady());
        retry.begin();
        assertTrue("新一轮 begin 后复查机会恢复", retry.needsReadinessCheck());
        for (int i = 0; i < 101; i++) retry.failed();
        assertTrue(retry.becameReady());
    }
}
