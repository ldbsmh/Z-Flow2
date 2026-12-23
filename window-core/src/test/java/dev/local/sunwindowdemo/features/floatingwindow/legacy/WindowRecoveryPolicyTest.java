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
        for (int i = 0; i < 101; i++) retry.failed();
        retry.begin();
        for (int i = 0; i < 101; i++) retry.failed();
        assertTrue("等待耗尽后重扫一次并清零", retry.becameReady());
        assertEquals(0, retry.waits());
        assertFalse("只重扫一次", retry.becameReady());
    }
}
