package dev.local.sunwindowdemo;

import java.util.*;

/** Snapshot-refresh bookkeeping for tasks that were windowed: an entry lives until a real
 * fullscreen frame is restored and re-snapshotted. Recents hiding itself is visibility-
 * driven (see RecentsPolicy) and no longer reads this history. */
public final class WindowHistory {
    public record Entry(int taskId,int userId,String pkg,String component,String baseId){}
    private final Map<Integer,Entry> entries=new LinkedHashMap<>();
    // Stability observations live and die with their entry: a taskId is reused by the
    // system, so a leftover timestamp would let a later task pass the stability window
    // instantly (and leak one entry per observed id forever).
    private final Map<Integer,Long> fullscreenSeen=new HashMap<>();
    // 后台快照刷新每个历史条目只做一次：轮询每 400ms 跑一轮，不设标记会
    // 反复 recordSnapshot 同一个后台任务。与条目同生共死，理由同上。
    private final Set<Integer> backgroundSnapshotRefreshed=new HashSet<>();
    /** 抢占一次后台快照刷新机会；条目不存在或已刷新过返回 false。 */
    public synchronized boolean claimBackgroundSnapshotRefresh(int id){
        return entries.containsKey(id)&&backgroundSnapshotRefreshed.add(id);
    }
    /** 刷新失败时归还机会，下一轮轮询可重试。 */
    public synchronized void releaseBackgroundSnapshotRefresh(int id){
        backgroundSnapshotRefreshed.remove(id);
    }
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
        backgroundSnapshotRefreshed.remove(e.taskId());
        entries.put(e.taskId(),e);
    }
    public synchronized Entry get(int id){return entries.get(id);}
    public synchronized boolean fullscreenReady(int id,boolean owned,boolean focused,boolean drawn,boolean correctBounds,boolean animating){
        if(owned||!focused||!drawn||!correctBounds||animating)return false;
        fullscreenSeen.remove(id);backgroundSnapshotRefreshed.remove(id);
        return entries.remove(id)!=null;
    }
    public synchronized void removed(int id){entries.remove(id);fullscreenSeen.remove(id);backgroundSnapshotRefreshed.remove(id);}
    public synchronized List<Entry> entries(){return new ArrayList<>(entries.values());}
    public synchronized int[] ids(){return entries.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();}
}
