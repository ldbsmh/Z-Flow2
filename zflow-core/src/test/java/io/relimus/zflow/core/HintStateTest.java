package io.relimus.zflow.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class HintStateTest {

    @Test
    public void startsIdleAndNotDismissed() {
        HintState state = new HintState();
        assertTrue(state.phase() == HintState.Phase.IDLE);
        assertFalse(state.isShowing());
        assertFalse(state.isDismissing());
        assertFalse(state.dismissed());
        assertEquals("NONE", state.displayMode());
    }

    @Test
    public void showingClearsDismissedAndRemembersMode() {
        HintState state = new HintState();
        state.markDismissed();
        state.showing("PORTRAIT");
        assertTrue(state.isShowing());
        assertFalse("展示即清掉已忽略标记", state.dismissed());
        assertEquals("PORTRAIT", state.displayMode());
    }

    @Test
    public void dismissingAndIdleTransitions() {
        HintState state = new HintState();
        state.showing("PORTRAIT");
        state.dismissing();
        assertTrue(state.isDismissing());
        assertFalse(state.isShowing());
        state.idle();
        assertTrue(state.phase() == HintState.Phase.IDLE);
    }

    @Test
    public void armResetsDismissedAndMode() {
        HintState state = new HintState();
        state.markDismissed();
        state.showing("LANDSCAPE");
        state.arm("PORTRAIT");
        assertFalse(state.dismissed());
        assertEquals("PORTRAIT", state.displayMode());
    }

    @Test
    public void modeChangeIsReportedOnlyWhenDifferent() {
        HintState state = new HintState();
        state.showing("PORTRAIT");
        assertFalse(state.modeChanged("PORTRAIT"));
        assertTrue(state.modeChanged("LANDSCAPE"));
        state.mode("LANDSCAPE");
        assertFalse(state.modeChanged("LANDSCAPE"));
        assertFalse("null 不算变化", state.modeChanged(null));
    }

    @Test
    public void modeIgnoresNull() {
        HintState state = new HintState();
        state.showing("PORTRAIT");
        state.mode(null);
        assertEquals("PORTRAIT", state.displayMode());
    }
}
