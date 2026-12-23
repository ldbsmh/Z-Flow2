package dev.local.sunwindowdemo;

/** Recovery decisions only. Native task lookup, verification and durable writes stay with the adapter. */
public final class WindowRecoveryPolicy {
    public enum Eligibility { WAIT, COMPLETE, RELEASE_STALE, RESTORE, REJECT }
    public static Eligibility eligibility(boolean live,boolean ready,boolean found,boolean identity,boolean sameObject,boolean baseId){
        if(!found)return ready?Eligibility.RELEASE_STALE:live?Eligibility.COMPLETE:Eligibility.WAIT;
        if(!identity||live&&!sameObject)return ready?Eligibility.RELEASE_STALE:Eligibility.REJECT;
        return !live&&!baseId&&!ready?Eligibility.WAIT:Eligibility.RESTORE;
    }
    public static final class Retry {
        private int waits;
        private boolean readyRechecked;
        public int waits(){return waits;}
        public void resetWaits(){waits=0;}
        public void begin(){resetWaits();readyRechecked=false;}
        public boolean failed(){return ++waits<=100;}
        public boolean needsReadinessCheck(){return !readyRechecked;}
        public boolean becameReady(){
            if(readyRechecked)return false;
            readyRechecked=true;
            if(waits<=100)return false;
            resetWaits();return true;
        }
    }
}
