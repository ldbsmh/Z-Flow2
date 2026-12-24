package dev.local.sunwindowdemo;

/** Recovery decisions only. Native task lookup, verification and durable writes stay with the adapter. */
public final class WindowRecoveryPolicy {
    public enum Eligibility { WAIT, COMPLETE, RELEASE_STALE, RESTORE, REJECT }
    public static Eligibility eligibility(boolean live,boolean ready,boolean found,boolean identity,boolean sameObject,boolean baseId){
        if(!found)return ready?Eligibility.RELEASE_STALE:live?Eligibility.COMPLETE:Eligibility.WAIT;
        if(!identity||live&&!sameObject)return ready?Eligibility.RELEASE_STALE:Eligibility.REJECT;
        return !live&&!baseId&&!ready?Eligibility.WAIT:Eligibility.RESTORE;
    }
    public static final int MAX_ATTEMPTS=100;
    public static final long RETRY_DELAY_MS=100;
    public static boolean retry(int attempt){return attempt<MAX_ATTEMPTS;}
    public static boolean foregroundEndpoint(boolean selected,String reason){
        return selected&&("小窗动画进入全屏".equals(reason)||"手动恢复".equals(reason));
    }
    /** A queued move-to-back request has no completion evidence until both facts agree. */
    public static boolean waitingForBackground(boolean foreground,boolean requested,boolean complete,boolean visibleRequested){
        return !foreground&&(requested&&!complete||visibleRequested);
    }
    public static final class Retry {
        private int waits;
        private boolean readyRechecked;
        public int waits(){return waits;}
        public void resetWaits(){waits=0;}
        public void begin(){resetWaits();readyRechecked=false;}
        public boolean failed(){return ++waits<=MAX_ATTEMPTS;}
        public boolean needsReadinessCheck(){return !readyRechecked;}
        public boolean becameReady(){
            if(readyRechecked)return false;
            // Readiness arriving while ordinary retries are still running must not spend
            // the one recheck: those retries will observe it themselves. Only once the
            // waits are exhausted does this become the last chance to restart recovery,
            // and only then is the recheck consumed.
            if(waits<=MAX_ATTEMPTS)return false;
            readyRechecked=true;
            resetWaits();return true;
        }
    }
}
