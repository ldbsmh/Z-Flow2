package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class BackRootPolicyTest {

    private static BackRootPolicy.Facts ok() {
        return new BackRootPolicy.Facts(true, true, false, false, false, false, false, false,
                false, false, false, "normal", true, false, true, false);
    }

    @Test
    public void healthyNormalSessionIsEligible() {
        assertTrue(BackRootPolicy.eligible(ok()));
    }

    @Test
    public void withoutSessionOrChangedSessionRejected() {
        var f = ok();
        assertFalse(BackRootPolicy.eligible(new BackRootPolicy.Facts(false, true, false, false, false, false,
                false, false, false, false, false, "normal", true, false, true, false)));
        assertFalse(BackRootPolicy.eligible(new BackRootPolicy.Facts(true, false, false, false, false, false,
                false, false, false, false, false, "normal", true, false, true, false)));
    }

    @Test
    public void busyOrHiddenStatesRejected() {
        for (int i : new int[]{2, 3, 4, 5, 6, 7, 8, 9, 10}) {
            assertFalse("状态位 " + i + " 为真应拒绝", BackRootPolicy.eligible(withBit(i)));
        }
    }

    private static BackRootPolicy.Facts withBit(int index) {
        boolean[] b = new boolean[16];
        b[0] = true; b[1] = true; b[12] = true; b[14] = true; // active/same/leaseAlive/interactive
        b[index] = true;
        return new BackRootPolicy.Facts(b[0], b[1], b[2], b[3], b[4], b[5], b[6], b[7],
                b[8], b[9], b[10], "normal", b[12], b[13], b[14], b[15]);
    }

    @Test
    public void onlyNormalFrameQualifies() {
        for (String frame : new String[]{"mini", "full", "closed", null}) {
            BackRootPolicy.Facts f = new BackRootPolicy.Facts(true, true, false, false, false, false, false,
                    false, false, false, false, frame, true, false, true, false);
            assertFalse("形态 " + frame + " 不拦截", BackRootPolicy.eligible(f));
        }
    }

    @Test
    public void lockScreenOrScreenOffRejected() {
        assertFalse(BackRootPolicy.eligible(new BackRootPolicy.Facts(true, true, false, false, false, false,
                false, false, false, false, false, "normal", true, true, true, false)));
        assertFalse(BackRootPolicy.eligible(new BackRootPolicy.Facts(true, true, false, false, false, false,
                false, false, false, false, false, "normal", true, false, false, false)));
    }

    @Test
    public void topAndFocusChecks() {
        assertTrue(BackRootPolicy.sameTop(true, true, false));
        assertFalse(BackRootPolicy.sameTop(false, true, false));
        assertFalse("顶层不是任务根", BackRootPolicy.sameTop(true, false, false));
        assertFalse("正在结束", BackRootPolicy.sameTop(true, true, true));
        assertTrue(BackRootPolicy.focusOnWindow(true, true, true, true));
        assertFalse(BackRootPolicy.focusOnWindow(false, true, true, true));
        assertFalse(BackRootPolicy.focusOnWindow(true, false, true, true));
        assertFalse(BackRootPolicy.focusOnWindow(true, true, false, true));
        assertFalse("焦点不是 main window", BackRootPolicy.focusOnWindow(true, true, true, false));
    }
}
