package dev.local.sunwindowdemo;

import java.util.*;

/** A closed floating task stays hidden until a real fullscreen frame has been restored. */
public final class WindowHistory {
    public record Entry(int taskId,int userId,String pkg,String component,String baseId){}
    private final Map<Integer,Entry> entries=new LinkedHashMap<>();
    // Stability observations live and die with their entry: a taskId is reused by the
    // system, so a leftover timestamp would let a later task pass the stability window
    // instantly (and leak one entry per observed id forever).
    private final Map<Integer,Long> fullscreenSeen=new HashMap<>();
    /** Observe stability without removing history: the adapter must snapshot before committing release. */
    public synchronized boolean observeFullscreen(int id,boolean ready,long now){
        if(!ready||!entries.containsKey(id)){fullscreenSeen.remove(id);return false;}
        Long seen=fullscreenSeen.putIfAbsent(id,now);
        return seen!=null&&now-seen>=120;
    }
    public synchronized void clearFullscreen(int id){fullscreenSeen.remove(id);}
    public synchronized void windowed(Entry e){
        // (Re-)windowing starts a fresh observation for this taskId, even if an earlier
        // incarnation of the id was already seen fullscreen.
        fullscreenSeen.remove(e.taskId());
        entries.put(e.taskId(),e);
    }
    public synchronized Entry get(int id){return entries.get(id);}
    public synchronized boolean fullscreenReady(int id,boolean owned,boolean focused,boolean drawn,boolean correctBounds,boolean animating){
        if(owned||!focused||!drawn||!correctBounds||animating)return false;
        fullscreenSeen.remove(id);
        return entries.remove(id)!=null;
    }
    public synchronized void removed(int id){entries.remove(id);fullscreenSeen.remove(id);}
    public synchronized List<Entry> entries(){return new ArrayList<>(entries.values());}
    public synchronized int[] ids(){return entries.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();}
}
