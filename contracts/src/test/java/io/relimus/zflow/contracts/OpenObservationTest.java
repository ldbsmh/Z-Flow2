package io.relimus.zflow.contracts;

import org.junit.Test;
import java.util.*;
import static org.junit.Assert.*;

public class OpenObservationTest {
    @Test public void callbackBeforeSubmissionIsNotOverwrittenBySubmitted() {
        OpenObservation handle=new OpenObservation();List<OpenResult> seen=new ArrayList<>();
        handle.whenComplete(seen::add);assertTrue(handle.complete(OpenResult.HANDLED));
        handle.submitted(OpenResult.SUBMITTED);
        assertEquals(OpenResult.SUBMITTED,handle.getSubmissionResult());assertEquals(OpenResult.HANDLED,handle.getResult());
        assertEquals(List.of(OpenResult.HANDLED),seen);assertFalse(handle.complete(OpenResult.REJECTED));
    }
    @Test public void duplicateCloseAndLateCompletionAffectOnlyTheirOwnObservation() {
        int[] cleanups={0};OpenObservation old=new OpenObservation(()->cleanups[0]++),current=new OpenObservation();
        old.close();old.close();assertFalse(old.complete(OpenResult.HANDLED));
        assertEquals(1,cleanups[0]);assertEquals(OpenResult.CANCELLED,old.getResult());assertFalse(current.isDone());
        assertFalse(old.getResult().mayFallbackToNative());
    }
    @Test public void throwingCleanupIsLoggedAndDoesNotEscapeOrSkipObservers() {
        java.util.logging.Logger logger=java.util.logging.Logger.getLogger(OpenObservation.class.getName());
        List<java.util.logging.LogRecord> records=new ArrayList<>();
        java.util.logging.Handler capture=new java.util.logging.Handler(){
            @Override public void publish(java.util.logging.LogRecord record){records.add(record);}
            @Override public void flush(){}
            @Override public void close(){}
        };
        boolean parentHandlers=logger.getUseParentHandlers();
        logger.addHandler(capture);logger.setUseParentHandlers(false);
        try{
            OpenObservation handle=new OpenObservation(()->{throw new IllegalStateException("cleanup boom");});
            List<OpenResult> seen=new ArrayList<>();
            handle.whenComplete(seen::add);
            assertTrue(handle.complete(OpenResult.HANDLED));
            assertEquals(OpenResult.HANDLED,handle.getResult());
            assertEquals(List.of(OpenResult.HANDLED),seen);
            assertFalse(handle.complete(OpenResult.REJECTED));
            handle.close(); // must not throw either
            assertEquals(1,records.size());
            assertEquals(java.util.logging.Level.WARNING,records.get(0).getLevel());
            assertTrue(records.get(0).getThrown() instanceof IllegalStateException);
        }finally{
            logger.removeHandler(capture);logger.setUseParentHandlers(parentHandlers);
        }
    }
    @Test public void nullCleanupIsTolerated() {
        OpenObservation handle=new OpenObservation(null);
        assertTrue(handle.complete(OpenResult.HANDLED));
        assertEquals(OpenResult.HANDLED,handle.getResult());
    }
    @Test public void reentrantAndThrowingObserversCannotStrandLaterObservers() {
        OpenObservation handle=new OpenObservation();List<String> seen=new ArrayList<>();
        handle.whenComplete(result->{seen.add("first");handle.whenComplete(late->seen.add("inline"));throw new IllegalStateException();});
        handle.whenComplete(result->seen.add("last"));handle.complete(OpenResult.TIMED_OUT);
        assertEquals(List.of("first","inline","last"),seen);assertFalse(handle.getResult().mayFallbackToNative());
    }
}
