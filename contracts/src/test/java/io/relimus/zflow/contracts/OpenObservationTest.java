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
    @Test public void reentrantAndThrowingObserversCannotStrandLaterObservers() {
        OpenObservation handle=new OpenObservation();List<String> seen=new ArrayList<>();
        handle.whenComplete(result->{seen.add("first");handle.whenComplete(late->seen.add("inline"));throw new IllegalStateException();});
        handle.whenComplete(result->seen.add("last"));handle.complete(OpenResult.TIMED_OUT);
        assertEquals(List.of("first","inline","last"),seen);assertFalse(handle.getResult().mayFallbackToNative());
    }
}
