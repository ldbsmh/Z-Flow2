package dev.local.sunwindowdemo;

/** Presentation timing only: this gate never changes a task, focus or Activity lifecycle. */
public final class RotationGate {
    private boolean active,fading;
    private int generation;
    private long deadline,stableSince,fadeSince;
    private Object signature;
    // A null signature is a real (if uninformative) sample value, not "no sample yet":
    // tracking presence separately keeps a consistently-null signature from looking
    // like it changes on every probe and waiting out the full 3s timeout.
    private boolean hasSignature;
    public boolean active(){return active;}
    public boolean fading(){return fading;}
    public int generation(){return generation;}
    public void begin(long now){
        generation++;active=true;fading=false;deadline=now+3000;stableSince=-1;signature=null;hasSignature=false;
    }
    public void defer(long now){deadline=now+3000;stableSince=-1;signature=null;hasSignature=false;}
    public boolean expired(long now){return active&&now>=deadline;}
    public boolean sample(long now,boolean ready,Object value){
        if(!active||fading)return false;
        if(!ready){stableSince=-1;signature=null;hasSignature=false;return false;}
        if(!hasSignature||!java.util.Objects.equals(signature,value)){
            signature=value;hasSignature=true;stableSince=now;return false;
        }
        return stableSince>=0&&now-stableSince>=64;
    }
    public int startFade(long now){fading=true;fadeSince=now;return generation;}
    public float alpha(long now){return !active?1:!fading?0:Math.max(0,Math.min(1,(now-fadeSince)/150f));}
    public void clear(){generation++;active=false;fading=false;signature=null;hasSignature=false;}
}
