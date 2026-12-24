package dev.local.sunwindowdemo;

import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.WindowSessionState.Event.*;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;

public class WindowSessionStateTest {
    @Test public void entryAndMiniKeepIndependentInputAndPresentationStages() {
        WindowSessionState initial=WindowSessionState.initial();
        WindowSessionState mini=initial.next(START_MINI).next(BEGIN_ENTRY);
        assertEquals("normal",initial.frame());assertEquals("mini",mini.frame());
        assertTrue(mini.entering());assertTrue(mini.transitioning());assertEquals(2,mini.revision());
        WindowSessionState visible=mini.next(COVER_READY);
        assertFalse(visible.entering());assertFalse(visible.transitioning());assertEquals("mini",visible.frame());
        assertEquals(3,visible.revision());
    }
    @Test public void closeAndRestoreInvalidateOnlyTheOldAnimationGeneration() {
        WindowSessionState entering=WindowSessionState.initial().next(BEGIN_ENTRY);
        WindowSessionState closing=entering.next(CLOSE).next(BEGIN_VISIBILITY);
        assertTrue(closing.closing());assertTrue(closing.fullTransition());assertFalse(closing.entering());
        assertTrue(closing.transitioning());assertEquals(3,closing.revision());
        WindowSessionState restore=closing.next(BEGIN_RESTORE);
        assertTrue(restore.restoring());assertTrue(restore.closing());assertTrue(restore.fullTransition());
        assertFalse(restore.transitioning());assertEquals(4,restore.revision());
        assertFalse(entering.restoring());assertEquals(1,entering.revision());
    }
    @Test public void linkedSwitchAndReturnRetainTheExistingCloseSemantics() {
        WindowSessionState state=WindowSessionState.initial().next(BEGIN_ENTRY).next(BEGIN_RETURN);
        assertTrue(state.returning());assertTrue(state.closing());assertTrue(state.fullTransition());
        WindowSessionState parked=state.next(RETURN_SELECTED);
        assertTrue(parked.parked());assertFalse(parked.returning());assertFalse(parked.closing());
        assertTrue("the native return path clears transition separately",parked.transitioning());
        WindowSessionState resumed=parked.next(ACTIVATE);
        assertFalse(resumed.parked());assertTrue(resumed.entering());assertTrue(resumed.transitioning());
        assertFalse(resumed.fullTransition());assertEquals("normal",resumed.frame());assertEquals(4,resumed.revision());
    }
    @Test public void parkingAndRollbackDoNotEraseUnrelatedRestorationFlags() {
        WindowSessionState state=WindowSessionState.initial().next(CLOSE).next(PARK_FOR_SWITCH);
        assertTrue(state.parked());assertTrue(state.closing());assertFalse(state.fullTransition());
        assertFalse(state.entering());assertFalse(state.transitioning());assertEquals(2,state.revision());
        WindowSessionState rollback=state.next(ROLLBACK);
        assertFalse(rollback.parked());assertTrue(rollback.closing());
        assertEquals(state.revision()+1,rollback.revision());
    }
    @Test public void refreshRestartsOnlyAnUnfinishedEntry() {
        WindowSessionState initial=WindowSessionState.initial();
        WindowSessionState idle=initial.next(BEGIN_FULLSCREEN).next(REFRESH_GEOMETRY);
        assertFalse(idle.transitioning());assertFalse(idle.fullTransition());assertEquals(2,idle.revision());
        WindowSessionState entry=initial.next(BEGIN_ENTRY).next(REFRESH_GEOMETRY);
        assertTrue(entry.entering());assertTrue(entry.transitioning());assertEquals(2,entry.revision());
    }
    @Test public void gestureInterruptionKeepsEntryCommitDistinctFromAnimationCompletion() {
        WindowSessionState entry=WindowSessionState.initial().next(BEGIN_ENTRY);
        WindowSessionState interrupted=entry.next(INTERRUPT_MOTION);
        assertTrue(interrupted.entering());assertFalse(interrupted.transitioning());
        assertEquals(2,interrupted.revision());
        WindowSessionState committed=entry.next(TAKE_ENTRY_GESTURE);
        assertFalse(committed.entering());assertFalse(committed.transitioning());assertEquals(2,committed.revision());
    }
    @Test public void nativeFailureAndManualRecoveryPreserveOriginalFlagDifferences() {
        WindowSessionState state=WindowSessionState.initial().next(BEGIN_ENTRY).next(CLOSE);
        WindowSessionState failed=state.next(FAIL);
        assertTrue(failed.restoring());assertTrue(failed.closing());assertTrue(failed.transitioning());
        assertEquals(state.revision()+1,failed.revision());
        WindowSessionState manual=state.next(MANUAL_RESTORE);
        assertTrue(manual.restoring());assertFalse(manual.closing());assertTrue(manual.transitioning());
        assertEquals(state.revision()+1,manual.revision());
        WindowSessionState retired=state.next(RETIRE);
        assertTrue(retired.restoring());assertTrue(retired.parked());assertTrue(retired.closing());
    }
    @Test public void formsAndVisibilityAdvanceRevisionWithoutChangingOwnership() {
        WindowSessionState state=WindowSessionState.initial().next(MINI).next(BEGIN_ANIMATION);
        assertEquals("mini",state.frame());assertTrue(state.transitioning());assertEquals(2,state.revision());
        WindowSessionState done=state.next(ANIMATION_FINISHED).next(REVISE).next(NORMAL);
        assertEquals("normal",done.frame());assertFalse(done.transitioning());assertFalse(done.restoring());
        assertEquals(5,done.revision());
    }
    @Test public void restoringHasAnExplicitExitAndRejectsResurrection() {
        WindowSessionState restoring=WindowSessionState.initial().next(CLOSE).next(BEGIN_RESTORE);
        for(WindowSessionState.Event event:new WindowSessionState.Event[]{
                START_MINI,BEGIN_ENTRY,ACTIVATE,RETURN_SELECTED,BEGIN_RETURN,CLOSE,
                MINIMIZE_PREVIOUS,NORMAL,MINI,BEGIN_FULLSCREEN,BEGIN_ANIMATION,REFRESH_GEOMETRY})
            assertSame("restoring 时忽略 "+event,restoring,restoring.next(event));
        WindowSessionState finished=restoring.next(RESTORE_FINISHED);
        assertFalse(finished.restoring());assertFalse(finished.closing());
        assertFalse(finished.fullTransition());assertFalse(finished.transitioning());
        assertEquals(restoring.revision()+1,finished.revision());
        assertEquals("恢复结束后可再次进入 mini","mini",finished.next(MINI).frame());
        assertSame("非 restoring 时 RESTORE_FINISHED 是 no-op",finished,finished.next(RESTORE_FINISHED));
        // FAIL/RETIRE 入口同样能退出，而不是永久卡在 restoring。
        assertFalse(WindowSessionState.initial().next(FAIL).next(RESTORE_FINISHED).restoring());
        assertFalse(WindowSessionState.initial().next(RETIRE).next(RESTORE_FINISHED).restoring());
    }
    @Test public void miniAndClosingNeverCoexist() {
        WindowSessionState mini=WindowSessionState.initial().next(START_MINI);
        WindowSessionState closing=mini.next(CLOSE);
        assertTrue(closing.closing());assertEquals("关闭即离开 mini 形态","normal",closing.frame());
        assertSame("closing 时不能再切 mini",closing,closing.next(MINI));
        assertSame("closing 时不能 START_MINI",closing,closing.next(START_MINI));
        assertSame("closing 时不能 BEGIN_ENTRY",closing,closing.next(BEGIN_ENTRY));
        assertSame("closing 时普通 PARK 被拒，避免取消隐藏动画后无人收尾",closing,closing.next(PARK));
        WindowSessionState returning=mini.next(BEGIN_RETURN);
        assertTrue(returning.returning());assertEquals("normal",returning.frame());
        WindowSessionState leaseDied=mini.next(BEGIN_ENTRY).next(LEASE_DIED);
        assertTrue(leaseDied.closing());assertFalse(leaseDied.entering());
        assertEquals("normal",leaseDied.frame());
        assertThrows(IllegalArgumentException.class,
            ()->new WindowSessionState("mini",false,false,false,true,false,false,false,0));
        assertThrows(IllegalArgumentException.class,
            ()->new WindowSessionState("normal",false,true,false,false,false,false,false,0));
        assertThrows(IllegalArgumentException.class,
            ()->new WindowSessionState("full",false,false,false,false,false,false,false,0));
    }
    @Test public void revisionAdvancesOnEveryChangeAndOnlyByOne() {
        // 幂等事件不递增；代际命令即使标志不变也递增。
        WindowSessionState parked=WindowSessionState.initial().next(PARK);
        assertSame(parked,parked.next(PARK));
        WindowSessionState animating=WindowSessionState.initial().next(BEGIN_ANIMATION);
        assertEquals(animating.revision()+1,animating.next(BEGIN_ANIMATION).revision());
        // 穷举所有可达状态 × 所有事件：字段变化必递增、增量至多 1、不产生矛盾组合。
        Set<String> seen=new HashSet<>();
        ArrayDeque<WindowSessionState> queue=new ArrayDeque<>();
        queue.add(WindowSessionState.initial());
        seen.add(signature(WindowSessionState.initial()));
        while(!queue.isEmpty()){
            WindowSessionState state=queue.remove();
            for(WindowSessionState.Event event:WindowSessionState.Event.values()){
                WindowSessionState next=state.next(event);
                assertFalse(state+" + "+event+" 产生 mini+closing",
                    "mini".equals(next.frame())&&next.closing());
                assertFalse(state+" + "+event+" 产生 returning 无 closing",
                    next.returning()&&!next.closing());
                int delta=next.revision()-state.revision();
                assertTrue(state+" + "+event+" revision 增量 "+delta,delta==0||delta==1);
                if(!signature(next).equals(signature(state)))
                    assertEquals(state+" + "+event+" 字段变化必须递增 revision",1,delta);
                if(seen.add(signature(next)))queue.add(next);
            }
        }
        assertTrue("应覆盖到 restoring 状态",seen.stream().anyMatch(s->s.contains("restoring")));
    }
    private static String signature(WindowSessionState s){
        return s.frame()+(s.parked()?" parked":"")+(s.returning()?" returning":"")
            +(s.restoring()?" restoring":"")+(s.closing()?" closing":"")
            +(s.entering()?" entering":"")+(s.transitioning()?" transitioning":"")
            +(s.fullTransition()?" full":"");
    }
}
