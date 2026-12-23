package io.relimus.zflow.contracts;

import org.junit.Test;

import static org.junit.Assert.*;

public class OpenResultTest {

    @Test
    public void dispatchedResultsNeverAllowNativeFallback() {
        assertTrue(OpenResult.HANDLED.dispatched());
        assertTrue(OpenResult.FAILED_AFTER_DISPATCH.dispatched());
        assertFalse("确认未派发时才允许退回原生", OpenResult.HANDLED.mayFallbackToNative());
        assertFalse(OpenResult.FAILED_AFTER_DISPATCH.mayFallbackToNative());
    }

    @Test
    public void rejectedAndUnavailableMayFallBack() {
        assertFalse(OpenResult.REJECTED.dispatched());
        assertTrue(OpenResult.REJECTED.mayFallbackToNative());
        assertTrue(OpenResult.UNAVAILABLE.mayFallbackToNative());
    }

    @Test
    public void submittedSupersededTimeoutUnknownHaveNoEvidence() {
        for (OpenResult r : new OpenResult[]{OpenResult.SUBMITTED, OpenResult.SUPERSEDED,
                OpenResult.TIMED_OUT, OpenResult.UNKNOWN}) {
            assertFalse(r.name(), r.dispatched());
            assertFalse(r.name(), r.mayFallbackToNative());
        }
    }
}
