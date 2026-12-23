package io.relimus.zflow.contracts;

import java.util.function.Consumer;

/** One request observation; closing it never replays or rolls back a dispatched native action. */
public interface OpenHandle extends AutoCloseable {
    OpenResult getSubmissionResult();
    /** Null until the backend replies, the wait times out, or observation is closed. */
    OpenResult getResult();
    boolean isDone();
    /** May run inline when already complete. Every registered observer runs at most once. */
    void whenComplete(Consumer<OpenResult> observer);
    @Override void close();
}
