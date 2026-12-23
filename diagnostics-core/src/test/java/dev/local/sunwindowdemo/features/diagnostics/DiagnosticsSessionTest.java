package dev.local.sunwindowdemo.features.diagnostics;

import org.junit.Test;
import static org.junit.Assert.*;

public class DiagnosticsSessionTest {
    @Test public void recordingStopsOnceAtDurationAndDataExpiresAfterRetention() {
        DiagnosticsSession session=new DiagnosticsSession();
        session.start(0,1234);session.seen("system");assertTrue(session.add(5,"system","window_opened",""));
        assertFalse(session.recordingStopped(DiagnosticsPolicy.MAX_DURATION_MS-1));
        assertTrue(session.recordingStopped(DiagnosticsPolicy.MAX_DURATION_MS));
        assertFalse(session.recordingStopped(DiagnosticsPolicy.MAX_DURATION_MS+1));
        assertTrue(session.snapshot(DiagnosticsPolicy.MAX_DURATION_MS).events().contains("window_opened"));
        assertEquals("",session.snapshot(DiagnosticsPolicy.MAX_DURATION_MS+DiagnosticsPolicy.RETENTION_MS).events());
    }
    @Test public void explicitStopAtZeroStillExpiresAndUnknownInputsNeverEnterBuffer() {
        DiagnosticsBuffer buffer=new DiagnosticsBuffer();buffer.start(0);
        assertFalse(buffer.add(0,"system","message body",""));assertEquals(0,buffer.size(0));
        assertTrue(buffer.add(0,"system","process_loaded",""));buffer.stop(0);
        assertEquals("",buffer.snapshot(DiagnosticsPolicy.RETENTION_MS));
    }
    @Test public void budgetStopsWithoutExceedingCapacity() {
        DiagnosticsBuffer buffer=new DiagnosticsBuffer();buffer.start(100);
        int count=0;
        while(buffer.add(100,"system","operation_failed","IllegalStateException"))count++;
        assertTrue(count>0);assertTrue(buffer.size(100)<=DiagnosticsPolicy.MAX_BYTES);
        assertFalse(buffer.active(100));assertFalse(buffer.add(101,"system","operation_ok",""));
    }
    @Test public void snapshotIsImmutableAndCannotMixWithTheNextSession() {
        DiagnosticsSession session=new DiagnosticsSession();session.setting("floating_window",true);
        session.start(10,1000);session.seen("system");session.add(11,"system","window_opened","");session.stop(12);
        DiagnosticsSession.Snapshot before=session.snapshot(13);
        session.start(20,2000);session.seen("launcher");session.setting("floating_window",false);
        assertEquals(1000,before.startedWall());assertEquals(10,before.startedElapsed());
        assertEquals(java.util.List.of("system"),before.seen());assertTrue(before.settings().get("floating_window"));
        assertTrue(before.events().contains("window_opened"));assertEquals("",session.snapshot(20).events());
        try{before.settings().put("other",true);fail();}catch(UnsupportedOperationException expected){}
        try{session.setting("private setting",true);fail();}catch(IllegalArgumentException expected){}
    }
    @Test public void failureCooldownIsBoundedAndSuccessResetsIt() {
        DiagnosticsBackoff state=new DiagnosticsBackoff();assertTrue(state.ready(0));
        long now=0;
        for(int i=0;i<10;i++){
            state.failed(now);long delay=Math.min(30_000L,500L<<Math.min(i,6));
            assertFalse(state.ready(now+delay-1));assertTrue(state.ready(now+delay));now+=delay;
        }
        state.succeeded();assertFalse(state.retrying());assertTrue(state.ready(now));
        state.failed(now);assertFalse(state.ready(now+499));assertTrue(state.ready(now+500));
    }
}
