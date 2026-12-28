package dev.local.sunwindowdemo;

/**
 * Double-buffered presentation state for one launch chain (e.g. a notification
 * PendingIntent landing on a splash activity that then hops to the real page).
 *
 * <p>The invariant: a frame that is already presented is never withdrawn
 * before its replacement is drawn. The chain therefore has two live phases:
 *
 * <ul>
 *   <li><b>covering</b> – an opaque cover (placeholder) is presented while the
 *       current target activity draws and stays quiet for {@link #QUIET_MS};
 *   <li><b>armed</b> – the target has been revealed, but the chain is not over:
 *       if the revealed activity hops again within {@link #ARMED_MS}, the
 *       caller must synchronously re-cover (the hop event arrives before the
 *       native transition plays, so the window never disappears) and the flow
 *       returns to covering until the new target is drawn and quiet.
 * </ul>
 *
 * <p>Revealing no longer finishes the chain. The chain finishes when the armed
 * window expires without a hop, when the hop budget is spent, when a hop comes
 * from an activity that is not the chain target (ordinary user navigation), or
 * when the caller finishes it (user gesture/close). Each leg is bounded by
 * {@link #TIMEOUT_MS} and the whole chain by {@link #TOTAL_MS}, so a target
 * that never draws still reveals/fails through the existing watchdogs instead
 * of being covered forever.
 *
 * <p>{@link #QUIET_MS} matches upstream (80 ms): with re-covering in place the
 * quiet interval only decides how promptly the first frame is revealed, it no
 * longer has to out-wait a possible splash hop, so a long quiet period would
 * just be placeholder dwell time.
 */
public final class LaunchCoverFlow {
    public static final long QUIET_MS = 80;
    public static final long TIMEOUT_MS = 5000;
    public static final long TOTAL_MS = 12000;
    public static final long ARMED_MS = 3000;
    public static final int MAX_HOPS = 3;

    private enum Phase { COVERING, ARMED, FINISHED }

    private Phase phase = Phase.COVERING;
    private long began;
    private long changed, readyAt = -1;
    private long revealedAt = -1;
    private long deadline, totalCap;
    private long hiddenAt = -1;
    private int hops;
    private Object target;

    public LaunchCoverFlow(long now) {
        began = changed = now;
        deadline = now + TIMEOUT_MS;
        totalCap = now + TOTAL_MS;
    }

    public boolean active() { return phase != Phase.FINISHED; }
    public boolean covering() { return phase == Phase.COVERING; }
    public boolean armed() { return phase == Phase.ARMED; }
    public boolean continuing(long now) { return active() && !timedOut(now); }
    public int hops() { return hops; }

    /** Generic chain change while covering; from armed it is a re-cover hop. */
    public boolean changed(long now) {
        if (phase == Phase.FINISHED) return false;
        if (phase == Phase.ARMED) return hop(target, target, now);
        changed = hiddenAt < 0 ? now : hiddenAt;
        readyAt = -1;
        return false;
    }

    /** Set/retarget the chain activity while covering (initial target, hops). */
    public boolean target(Object value, long now) {
        if (value == null || phase == Phase.FINISHED || target == value) return false;
        if (phase == Phase.ARMED) return hop(target, value, now);
        target = value;
        changed(now);
        return false;
    }

    /** The cover is fading out over a drawn target; stay armed for a hop. */
    public void reveal(long now) {
        if (phase != Phase.COVERING) return;
        phase = Phase.ARMED;
        revealedAt = now;
        readyAt = -1;
    }

    public boolean armedExpired(long now) {
        return phase == Phase.ARMED && now - revealedAt > ARMED_MS;
    }

    /**
     * The chain activity started another activity. Returns true when the
     * caller must synchronously re-cover: the previous frame was already
     * revealed, so without an instant opaque cover the window would vanish
     * until the new target draws. While still covering, the existing cover
     * simply stays up and only the quiet window restarts.
     */
    public boolean hop(Object source, Object started, long now) {
        if (phase == Phase.FINISHED) return false;
        if (source != null && target != null && source != target) {
            // Navigation from some other activity is not this launch chain.
            finish();
            return false;
        }
        return hopInternal(started, now);
    }

    /**
     * Hop whose identity the caller verified by exact task object plus
     * (uid, package) instead of the source activity record. The source
     * record is not always the chain target: a splash may start the real
     * page from a helper activity, or the starter may report no source at
     * all, and rejecting those hops left the native transition unmasked
     * for a frame or two (WPS long-press open still flashed after the
     * chain was armed). Exact-task verification is the stronger invariant:
     * a cross-app start lands in a different task and never reaches here.
     */
    public boolean hopVerified(Object started, long now) {
        if (phase == Phase.FINISHED) return false;
        return hopInternal(started, now);
    }

    private boolean hopInternal(Object started, long now) {
        if (phase == Phase.ARMED && (armedExpired(now) || hops >= MAX_HOPS)) {
            finish();
            return false;
        }
        boolean recover = phase == Phase.ARMED;
        phase = Phase.COVERING;
        if (started != null) target = started;
        hops++;
        changed = hiddenAt < 0 ? now : hiddenAt;
        readyAt = -1;
        revealedAt = -1;
        deadline = Math.min(now + TIMEOUT_MS, totalCap);
        return recover;
    }

    public void visibility(boolean visible, long now) {
        if (!visible) { if (hiddenAt < 0) hiddenAt = now; return; }
        if (hiddenAt < 0) return;
        long paused = Math.max(0, now - hiddenAt);
        began += paused; changed += paused;
        deadline += paused; totalCap += paused;
        if (readyAt >= 0) readyAt += paused;
        if (revealedAt >= 0) revealedAt += paused;
        hiddenAt = -1;
    }

    public boolean ready(boolean drawn, long now) {
        if (phase != Phase.COVERING) return drawn;
        if (!drawn) { readyAt = -1; return false; }
        if (readyAt < 0) readyAt = now;
        return timedOut(now) || now - Math.max(changed, readyAt) >= QUIET_MS;
    }

    public boolean timedOut(long now) { return now >= deadline; }

    public void finish() {
        phase = Phase.FINISHED;
        target = null;
    }
}
