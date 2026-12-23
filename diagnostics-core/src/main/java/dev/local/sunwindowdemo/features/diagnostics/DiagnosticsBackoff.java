package dev.local.sunwindowdemo.features.diagnostics;

/** Bounded failure cooldown; no queue, executor or clock ownership. */
public final class DiagnosticsBackoff {
    private int failures;
    private long nextAttempt;
    public synchronized boolean ready(long now){return now>=nextAttempt;}
    public synchronized boolean retrying(){return failures>0;}
    public synchronized void failed(long now){
        failures=Math.min(7,failures+1);
        nextAttempt=now+Math.min(30_000L,500L<<(failures-1));
    }
    public synchronized void succeeded(){failures=0;nextAttempt=0;}
}
