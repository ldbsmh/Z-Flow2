package dev.local.sunwindowdemo;

/** Immutable lifecycle values. The Android session publishes each transition through one writer. */
public record WindowSessionState(String frame, boolean parked, boolean returning, boolean restoring,
        boolean closing, boolean entering, boolean transitioning, boolean fullTransition, int revision) {
    public enum Event {
        START_MINI, BEGIN_ENTRY, PARK, PARK_AND_CANCEL, PARK_FOR_SWITCH, UNPARK, ROLLBACK,
        ACTIVATE, RETURN_SELECTED, BEGIN_RETURN, RETIRE, TAKE_ENTRY_GESTURE, INTERRUPT_MOTION,
        CLOSE, BEGIN_VISIBILITY, APPEARED, MINIMIZE_PREVIOUS, NORMAL, MINI, REVISE,
        BEGIN_FULLSCREEN, BEGIN_ANIMATION, ANIMATION_FINISHED, REFRESH_GEOMETRY,
        COVER_READY, FAIL, LEASE_DIED, BEGIN_RESTORE, MANUAL_RESTORE
    }

    public static WindowSessionState initial() {
        return new WindowSessionState("normal", false, false, false, false, false, false, false, 0);
    }

    public WindowSessionState next(Event event) {
        String form=frame;
        boolean parked=this.parked, returning=this.returning, restoring=this.restoring;
        boolean closing=this.closing, entering=this.entering, transitioning=this.transitioning;
        boolean full=this.fullTransition;
        int revision=this.revision;
        switch(event) {
            case START_MINI -> form="mini";
            case BEGIN_ENTRY -> { entering=true; transitioning=true; }
            case PARK -> parked=true;
            case PARK_AND_CANCEL -> { parked=true; revision++; }
            case PARK_FOR_SWITCH -> { revision++; transitioning=false; entering=false; full=false; parked=true; }
            case UNPARK -> parked=false;
            case ROLLBACK -> { parked=false; entering=false; transitioning=false; }
            case ACTIVATE -> {
                parked=false; closing=false; returning=false; form="normal"; revision++;
                entering=true; transitioning=true; full=false;
            }
            case RETURN_SELECTED -> { parked=true; returning=false; closing=false; full=false; }
            case BEGIN_RETURN -> { returning=true; closing=true; full=true; entering=false; }
            case RETIRE -> { restoring=true; parked=true; revision++; }
            case TAKE_ENTRY_GESTURE -> { entering=false; revision++; transitioning=false; }
            case INTERRUPT_MOTION -> { revision++; transitioning=false; }
            case CLOSE -> { closing=true; full=true; entering=false; }
            case BEGIN_VISIBILITY -> { revision++; transitioning=true; }
            case APPEARED, COVER_READY -> { entering=false; transitioning=false; }
            case MINIMIZE_PREVIOUS -> { parked=false; entering=false; closing=false; }
            case NORMAL, MINI -> { form=event==Event.MINI?"mini":"normal"; revision++; full=false; }
            case REVISE -> revision++;
            case BEGIN_FULLSCREEN -> { full=true; revision++; }
            case BEGIN_ANIMATION -> transitioning=true;
            case ANIMATION_FINISHED -> transitioning=false;
            case REFRESH_GEOMETRY -> { revision++; transitioning=entering; full=false; }
            case FAIL -> restoring=true;
            case LEASE_DIED -> closing=true;
            case BEGIN_RESTORE -> { restoring=true; revision++; entering=false; transitioning=false; }
            case MANUAL_RESTORE -> { restoring=true; revision++; closing=false; }
        }
        return new WindowSessionState(form,parked,returning,restoring,closing,entering,transitioning,full,revision);
    }
}
