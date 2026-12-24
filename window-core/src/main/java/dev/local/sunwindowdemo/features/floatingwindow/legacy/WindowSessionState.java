package dev.local.sunwindowdemo;

/**
 * Immutable lifecycle values. The Android session publishes each transition through one writer.
 *
 * <p>Transition rules (illegal events are ignored, returning {@code this} unchanged, rather
 * than throwing into a window-manager caller):
 * <ul>
 *   <li>{@code restoring} is a phase with an explicit exit: only {@link Event#RESTORE_FINISHED}
 *       clears it. Form/entry/fullscreen/close commands are ignored while restoring, so a
 *       restoring session cannot be resurrected by a stray control event.</li>
 *   <li>Form/entry/fullscreen commands are ignored while {@code closing}; closing a mini
 *       window leaves the mini form ({@code frame} becomes {@code "normal"}), so the
 *       contradictory {@code mini && closing} combination can never be produced.
 *       {@code returning} always implies {@code closing}.</li>
 *   <li>{@code revision} is the animation generation: it increases by exactly one whenever
 *       any field changes, and also for generation-superseding commands (e.g.
 *       {@link Event#BEGIN_ANIMATION}, {@link Event#REVISE}) even if the flags happen to be
 *       unchanged, so a stale animation callback can never survive a state change.</li>
 * </ul>
 */
public record WindowSessionState(String frame, boolean parked, boolean returning, boolean restoring,
        boolean closing, boolean entering, boolean transitioning, boolean fullTransition, int revision) {
    public enum Event {
        START_MINI, BEGIN_ENTRY, PARK, PARK_AND_CANCEL, PARK_FOR_SWITCH, UNPARK, ROLLBACK,
        ACTIVATE, RETURN_SELECTED, BEGIN_RETURN, RETIRE, TAKE_ENTRY_GESTURE, INTERRUPT_MOTION,
        CLOSE, BEGIN_VISIBILITY, APPEARED, MINIMIZE_PREVIOUS, NORMAL, MINI, REVISE,
        BEGIN_FULLSCREEN, BEGIN_ANIMATION, ANIMATION_FINISHED, REFRESH_GEOMETRY,
        COVER_READY, FAIL, LEASE_DIED, BEGIN_RESTORE, MANUAL_RESTORE, RESTORE_FINISHED
    }

    public WindowSessionState {
        if (!"normal".equals(frame) && !"mini".equals(frame))
            throw new IllegalArgumentException("frame: " + frame);
        if ("mini".equals(frame) && closing)
            throw new IllegalArgumentException("mini window cannot be closing");
        if (returning && !closing)
            throw new IllegalArgumentException("returning implies closing");
        if (revision < 0)
            throw new IllegalArgumentException("revision: " + revision);
    }

    public static WindowSessionState initial() {
        return new WindowSessionState("normal", false, false, false, false, false, false, false, 0);
    }

    /** Events that supersede the current animation generation even if no flag changes. */
    private static boolean supersedesGeneration(Event event) {
        return switch (event) {
            case PARK_AND_CANCEL, PARK_FOR_SWITCH, ACTIVATE, RETIRE, TAKE_ENTRY_GESTURE,
                 INTERRUPT_MOTION, BEGIN_VISIBILITY, NORMAL, MINI, REVISE, BEGIN_FULLSCREEN,
                 BEGIN_ANIMATION, REFRESH_GEOMETRY, BEGIN_RESTORE, MANUAL_RESTORE -> true;
            default -> false;
        };
    }

    private boolean illegal(Event event) {
        if (event == Event.RESTORE_FINISHED) return !restoring;
        if (restoring) {
            // Cleanup/completion flags and re-entering recovery stay legal; anything that
            // would present, reshape or close the window again does not.
            return switch (event) {
                case START_MINI, BEGIN_ENTRY, ACTIVATE, RETURN_SELECTED, BEGIN_RETURN, CLOSE,
                     BEGIN_VISIBILITY, MINIMIZE_PREVIOUS, NORMAL, MINI, BEGIN_FULLSCREEN,
                     BEGIN_ANIMATION, REFRESH_GEOMETRY -> true;
                default -> false;
            };
        }
        if (closing) {
            // PARK is rejected so parking a closing window cannot bump the generation and
            // strand its hide animation before it can finish the session; the explicit
            // PARK_AND_CANCEL / PARK_FOR_SWITCH commands remain available for that.
            return switch (event) {
                case START_MINI, BEGIN_ENTRY, BEGIN_RETURN, PARK, NORMAL, MINI,
                     BEGIN_FULLSCREEN, BEGIN_ANIMATION, REFRESH_GEOMETRY -> true;
                default -> false;
            };
        }
        return false;
    }

    public WindowSessionState next(Event event) {
        if (illegal(event)) return this;
        String form = frame;
        boolean parked = this.parked, returning = this.returning, restoring = this.restoring;
        boolean closing = this.closing, entering = this.entering, transitioning = this.transitioning;
        boolean full = fullTransition;
        switch (event) {
            case START_MINI -> form = "mini";
            case BEGIN_ENTRY -> { entering = true; transitioning = true; }
            case PARK -> parked = true;
            case PARK_AND_CANCEL -> parked = true;
            case PARK_FOR_SWITCH -> { transitioning = false; entering = false; full = false; parked = true; }
            case UNPARK -> parked = false;
            case ROLLBACK -> { parked = false; entering = false; transitioning = false; }
            case ACTIVATE -> {
                parked = false; closing = false; returning = false; form = "normal";
                entering = true; transitioning = true; full = false;
            }
            case RETURN_SELECTED -> { parked = true; returning = false; closing = false; full = false; }
            case BEGIN_RETURN -> { returning = true; closing = true; full = true; entering = false; form = "normal"; }
            case RETIRE -> { restoring = true; parked = true; }
            case TAKE_ENTRY_GESTURE -> { entering = false; transitioning = false; }
            case INTERRUPT_MOTION -> transitioning = false;
            case CLOSE -> { closing = true; full = true; entering = false; form = "normal"; }
            case BEGIN_VISIBILITY -> transitioning = true;
            case APPEARED, COVER_READY -> { entering = false; transitioning = false; }
            case MINIMIZE_PREVIOUS -> { parked = false; entering = false; closing = false; returning = false; }
            case NORMAL, MINI -> { form = event == Event.MINI ? "mini" : "normal"; full = false; }
            case REVISE -> { }
            case BEGIN_FULLSCREEN -> full = true;
            case BEGIN_ANIMATION -> transitioning = true;
            case ANIMATION_FINISHED -> transitioning = false;
            case REFRESH_GEOMETRY -> { transitioning = entering; full = false; }
            case FAIL -> restoring = true;
            case LEASE_DIED -> { closing = true; entering = false; form = "normal"; }
            case BEGIN_RESTORE -> { restoring = true; entering = false; transitioning = false; }
            case MANUAL_RESTORE -> { restoring = true; closing = false; returning = false; }
            case RESTORE_FINISHED -> {
                restoring = false; closing = false; returning = false;
                entering = false; transitioning = false; full = false;
            }
        }
        boolean changed = !form.equals(frame) || parked != this.parked || returning != this.returning
                || restoring != this.restoring || closing != this.closing || entering != this.entering
                || transitioning != this.transitioning || full != fullTransition;
        int nextRevision = changed || supersedesGeneration(event) ? revision + 1 : revision;
        if (!changed && nextRevision == revision) return this;
        return new WindowSessionState(form, parked, returning, restoring, closing, entering,
                transitioning, full, nextRevision);
    }
}
