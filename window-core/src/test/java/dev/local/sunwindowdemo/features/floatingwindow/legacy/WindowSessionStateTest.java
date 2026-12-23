package dev.local.sunwindowdemo;

import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.WindowSessionState.Event.*;

public class WindowSessionStateTest {
    @Test public void entryAndMiniKeepIndependentInputAndPresentationStages() {
        WindowSessionState initial=WindowSessionState.initial();
        WindowSessionState mini=initial.next(START_MINI).next(BEGIN_ENTRY);
        assertEquals("normal",initial.frame());assertEquals("mini",mini.frame());
        assertTrue(mini.entering());assertTrue(mini.transitioning());assertEquals(0,mini.revision());
        WindowSessionState visible=mini.next(COVER_READY);
        assertFalse(visible.entering());assertFalse(visible.transitioning());assertEquals("mini",visible.frame());
    }
    @Test public void closeAndRestoreInvalidateOnlyTheOldAnimationGeneration() {
        WindowSessionState entering=WindowSessionState.initial().next(BEGIN_ENTRY);
        WindowSessionState closing=entering.next(CLOSE).next(BEGIN_VISIBILITY);
        assertTrue(closing.closing());assertTrue(closing.fullTransition());assertFalse(closing.entering());
        assertTrue(closing.transitioning());assertEquals(1,closing.revision());
        WindowSessionState restore=closing.next(BEGIN_RESTORE);
        assertTrue(restore.restoring());assertTrue(restore.closing());assertTrue(restore.fullTransition());
        assertFalse(restore.transitioning());assertEquals(2,restore.revision());
        assertFalse(entering.restoring());assertEquals(0,entering.revision());
    }
    @Test public void linkedSwitchAndReturnRetainTheExistingCloseSemantics() {
        WindowSessionState state=WindowSessionState.initial().next(BEGIN_ENTRY).next(BEGIN_RETURN);
        assertTrue(state.returning());assertTrue(state.closing());assertTrue(state.fullTransition());
        WindowSessionState parked=state.next(RETURN_SELECTED);
        assertTrue(parked.parked());assertFalse(parked.returning());assertFalse(parked.closing());
        assertTrue("the native return path clears transition separately",parked.transitioning());
        WindowSessionState resumed=parked.next(ACTIVATE);
        assertFalse(resumed.parked());assertTrue(resumed.entering());assertTrue(resumed.transitioning());
        assertFalse(resumed.fullTransition());assertEquals("normal",resumed.frame());assertEquals(1,resumed.revision());
    }
    @Test public void parkingAndRollbackDoNotEraseUnrelatedRestorationFlags() {
        WindowSessionState state=WindowSessionState.initial().next(CLOSE).next(PARK_FOR_SWITCH);
        assertTrue(state.parked());assertTrue(state.closing());assertFalse(state.fullTransition());
        assertFalse(state.entering());assertFalse(state.transitioning());assertEquals(1,state.revision());
        WindowSessionState rollback=state.next(ROLLBACK);
        assertFalse(rollback.parked());assertTrue(rollback.closing());assertEquals(state.revision(),rollback.revision());
    }
    @Test public void refreshRestartsOnlyAnUnfinishedEntry() {
        WindowSessionState initial=WindowSessionState.initial();
        WindowSessionState idle=initial.next(BEGIN_FULLSCREEN).next(REFRESH_GEOMETRY);
        assertFalse(idle.transitioning());assertFalse(idle.fullTransition());assertEquals(2,idle.revision());
        WindowSessionState entry=initial.next(BEGIN_ENTRY).next(REFRESH_GEOMETRY);
        assertTrue(entry.entering());assertTrue(entry.transitioning());assertEquals(1,entry.revision());
    }
    @Test public void gestureInterruptionKeepsEntryCommitDistinctFromAnimationCompletion() {
        WindowSessionState entry=WindowSessionState.initial().next(BEGIN_ENTRY);
        WindowSessionState interrupted=entry.next(INTERRUPT_MOTION);
        assertTrue(interrupted.entering());assertFalse(interrupted.transitioning());
        WindowSessionState committed=entry.next(TAKE_ENTRY_GESTURE);
        assertFalse(committed.entering());assertFalse(committed.transitioning());assertEquals(1,committed.revision());
    }
    @Test public void nativeFailureAndManualRecoveryPreserveOriginalFlagDifferences() {
        WindowSessionState state=WindowSessionState.initial().next(BEGIN_ENTRY).next(CLOSE);
        WindowSessionState failed=state.next(FAIL);
        assertTrue(failed.restoring());assertTrue(failed.closing());assertTrue(failed.transitioning());
        assertEquals(state.revision(),failed.revision());
        WindowSessionState manual=state.next(MANUAL_RESTORE);
        assertTrue(manual.restoring());assertFalse(manual.closing());assertTrue(manual.transitioning());
        assertEquals(state.revision()+1,manual.revision());
        WindowSessionState retired=state.next(RETIRE);
        assertTrue(retired.restoring());assertTrue(retired.parked());assertTrue(retired.closing());
    }
    @Test public void formsAndVisibilityAdvanceRevisionWithoutChangingOwnership() {
        WindowSessionState state=WindowSessionState.initial().next(MINI).next(BEGIN_ANIMATION);
        assertEquals("mini",state.frame());assertTrue(state.transitioning());assertEquals(1,state.revision());
        WindowSessionState done=state.next(ANIMATION_FINISHED).next(REVISE).next(NORMAL);
        assertEquals("normal",done.frame());assertFalse(done.transitioning());assertFalse(done.restoring());
        assertEquals(3,done.revision());
    }
}
