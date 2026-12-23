package dev.local.sunwindowdemo;

/** Lifecycle decisions over sampled values; clocks, task identity, leases and WM effects stay native. */
public final class WindowLifecycle {
    public enum Tick { STOP, HIDDEN, VISIBLE }
    public static Tick tick(boolean managed,boolean restoring,boolean recovering,boolean visible){
        return !managed||restoring||recovering?Tick.STOP:visible?Tick.VISIBLE:Tick.HIDDEN;
    }
    public enum Pause {
        HIDDEN(1000), PRIORITY(250), SCREEN(500), LIVE(250);
        final long delay;
        Pause(long delay){this.delay=delay;}
    public long delay(){return delay;}
    }
    public static Pause pause(boolean priority,boolean screen){return priority?Pause.PRIORITY:screen?Pause.SCREEN:Pause.LIVE;}
    public record Continuation(boolean installed,boolean available,boolean enabled,boolean visible,boolean restoring,
        boolean closing,boolean parked,boolean fullscreen,boolean priority,boolean edgeHidden,String form,int uid) {}
    /** This eligibility must succeed BEFORE reading the final native control lease. */
    public static boolean continuation(Continuation f){
        return f.installed&&f.available&&f.enabled&&f.visible&&!f.restoring&&!f.closing&&!f.parked
            &&!f.fullscreen&&!f.priority&&f.edgeHidden&&"mini".equals(f.form)&&f.uid>=10000;
    }
    public static int priority(boolean sameDisplay,boolean sameTask,int uid,int windowUid,boolean visible){
        return !visible||!sameDisplay||uid<0||windowUid<0||windowUid==uid?0:sameTask?1:2;
    }
    public record Priority(boolean blocked,boolean hide) {
        public boolean changed(boolean previousBlocked,boolean previousHide){return blocked!=previousBlocked||hide!=previousHide;}
        public boolean focusable(boolean previousFocusable,boolean parked,String form){
            return blocked?!hide:previousFocusable&&!parked&&"normal".equals(form);
        }
    }
    public static Priority priority(int priority){return new Priority(priority!=0,priority==2);}
    public enum Input { ALLOW, BLOCK, STATE }
    public static Input input(boolean managed,int priority){
        return !managed||priority==1?Input.ALLOW:priority!=0?Input.BLOCK:Input.STATE;
    }
    public record Content(boolean parked,boolean restoring,boolean priority,boolean screen,boolean rotation,boolean closing,String form,boolean startMask) {}
    public static boolean blocksContent(Content f){
        return f.parked||f.restoring||f.priority||f.screen||f.rotation||f.closing||"mini".equals(f.form)||f.startMask;
    }
    public record Resume(boolean visible,boolean restoring,boolean closing,boolean fullscreen,boolean parked,boolean priority) {}
    /** Screen/lease/sleep checks deliberately follow this cheap value gate in native order. */
    public static boolean resumeCandidate(Resume f){return f.visible&&!f.restoring&&!f.closing&&!f.fullscreen&&!f.parked&&!f.priority;}
    public record Top(boolean present,boolean finishing,boolean visible,boolean attached,int visibility) {}
    public static boolean retainTop(Top f){return f.present&&!f.finishing&&f.visible&&f.attached&&f.visibility==0;}
    public static boolean resumeMini(boolean installed,boolean visible,String form,boolean transitioning,boolean backRequested,boolean pendingStart){
        return installed&&visible&&"mini".equals(form)&&!transitioning&&!backRequested&&!pendingStart;
    }
    public static boolean resumableState(String state){
        return "PAUSED".equals(state)||"STARTED".equals(state)||"STOPPED".equals(state)||"STOPPING".equals(state);
    }
}
