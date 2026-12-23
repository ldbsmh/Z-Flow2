package dev.local.sunwindowdemo.features.diagnostics;

import java.util.*;

/** One owner for recording, observed processes, settings and an atomic export snapshot. */
public final class DiagnosticsSession {
    public record Snapshot(boolean recording,int bytes,String events,List<String> seen,
            Map<String,Boolean> settings,long startedWall,long startedElapsed) {}
    private final DiagnosticsBuffer buffer=new DiagnosticsBuffer();
    private final Set<String> seen=new TreeSet<>();
    private final Map<String,Boolean> settings=new LinkedHashMap<>();
    private long startedWall,startedElapsed;
    private boolean previousActive;

    public synchronized void start(long now,long wall){
        startedWall=wall;startedElapsed=now;seen.clear();buffer.start(now);previousActive=true;
    }
    public synchronized void stop(long now){buffer.stop(now);previousActive=false;}
    public synchronized void clear(){buffer.clear();seen.clear();startedWall=startedElapsed=0;previousActive=false;}
    public synchronized void seen(String source){if(DiagnosticsPolicy.SOURCES.contains(source))seen.add(source);}
    public synchronized void setting(String name,boolean enabled){
        if(name==null||!DiagnosticsBuffer.SETTINGS.contains(name))throw new IllegalArgumentException("setting");
        settings.put(name,enabled);
    }
    public synchronized boolean add(long now,String source,String event,String exception){return buffer.add(now,source,event,exception);}
    public synchronized boolean recordingStopped(long now){
        boolean active=buffer.active(now),changed=previousActive&&!active;
        previousActive=active;return changed;
    }
    public synchronized Snapshot snapshot(long now){
        boolean active=buffer.active(now);
        return new Snapshot(active,buffer.size(now),buffer.snapshot(now),List.copyOf(seen),
            Collections.unmodifiableMap(new LinkedHashMap<>(settings)),startedWall,startedElapsed);
    }
}
