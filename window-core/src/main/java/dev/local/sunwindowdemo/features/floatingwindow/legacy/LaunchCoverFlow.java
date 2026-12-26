package dev.local.sunwindowdemo;

/** A bounded quiet interval shared by the task chain of one launch. */
public final class LaunchCoverFlow {
    public static final long QUIET_MS = 1000;
    public static final long TIMEOUT_MS = 5000;
    private long began;
    private long changed, readyAt = -1;
    private long hiddenAt = -1;
    private boolean finished;
    private Object target;
    public LaunchCoverFlow(long now) { began = changed = now; }
    public boolean active() { return !finished; }
    public boolean continuing(long now) { return !finished && !timedOut(now); }
    public void changed(long now) { if (!finished) { changed = now; readyAt = -1; } }
    /** The launch chain hopped to a new top activity: restart the quiet window for that exact target. */
    public void target(Object value, long now) { if (value != null && target != value) { target = value; changed(now); } }
    public void visibility(boolean visible, long now) {
        if (!visible) { if (hiddenAt < 0) hiddenAt = now; return; }
        if (hiddenAt < 0) return;
        long paused = Math.max(0, now - hiddenAt);
        began += paused; changed += paused;
        if (readyAt >= 0) readyAt += paused;
        hiddenAt = -1;
    }
    public boolean ready(boolean drawn, long now) {
        if (finished) return drawn;
        if (!drawn) { readyAt = -1; return false; }
        if (readyAt < 0) readyAt = now;
        return now - began >= TIMEOUT_MS || now - Math.max(changed, readyAt) >= QUIET_MS;
    }
    public boolean timedOut(long now) { return !finished && now - began >= TIMEOUT_MS; }
    public void finish() { finished = true; }
}
