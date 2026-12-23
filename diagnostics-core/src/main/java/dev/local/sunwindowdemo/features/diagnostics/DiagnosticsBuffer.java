package dev.local.sunwindowdemo.features.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Pure Java memory-only bounded session; no raw message or Throwable input. */
public final class DiagnosticsBuffer {
    public static final long MAX_DURATION_MS=DiagnosticsPolicy.MAX_DURATION_MS;
    public static final long RETENTION_MS=DiagnosticsPolicy.RETENTION_MS;
    public static final int MAX_BYTES=DiagnosticsPolicy.MAX_BYTES;
    public static final Set<String> SOURCES=DiagnosticsPolicy.SOURCES;
    public static final Set<String> EVENTS=DiagnosticsPolicy.EVENTS;
    public static final Set<String> EXCEPTIONS=DiagnosticsPolicy.EXCEPTIONS;
    public static final Set<String> SETTINGS=Set.of("floating_window","barrage","call_blocking",
        "edge_touch","suggestions","motion","icon_layers","shade");
    private final StringBuilder lines=new StringBuilder();
    private boolean recording,retained;
    private int bytes;
    private long started,stopped;

    public static boolean valid(String source,String event,String exception){return DiagnosticsPolicy.valid(source,event,exception);}
    public static String[][] batch(String caller,String value){return DiagnosticsPolicy.batch(caller,value);}
    public synchronized void start(long now){lines.setLength(0);bytes=0;started=now;stopped=0;recording=true;retained=true;}
    public synchronized void stop(long now){if(recording){recording=false;stopped=now;}}
    public synchronized void clear(){lines.setLength(0);bytes=0;recording=false;retained=false;started=stopped=0;}
    public synchronized void expire(long now){
        if(recording&&now-started>=MAX_DURATION_MS)stop(started+MAX_DURATION_MS);
        if(!recording&&retained&&now-stopped>=RETENTION_MS)clear();
    }
    public synchronized boolean active(long now){expire(now);return recording;}
    public synchronized int size(long now){expire(now);return bytes;}
    public synchronized boolean add(long now,String source,String event,String exception){
        if(!valid(source,event,exception)||!active(now))return false;
        String line=(now-started)+"\t"+source+"\t"+event+"\t"+exception+"\n";
        int length=line.getBytes(StandardCharsets.UTF_8).length;
        if(DiagnosticsPolicy.overBudget(bytes,length)){stop(now);return false;}
        lines.append(line);bytes+=length;return true;
    }
    public synchronized String snapshot(long now){expire(now);return lines.toString();}
}
