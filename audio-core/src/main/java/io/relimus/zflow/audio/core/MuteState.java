package io.relimus.zflow.audio.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.HashSet;
import java.util.Set;

/**
 * 按 UID 的小窗静音需求与已生效播放器的状态。
 *
 * 规则对应 WindowAudio 现有行为（协议 16 的 VolumeShaper 方案）：
 * - 静音需求按 UID 保存（可重复增删）；没有需求且没有已压住的播放器时才注销监听；
 * - 已压住的播放器按「播放器接口 id」记录，恢复时用当时拿到的那个对象；
 * - 只有「UID 有需求」且「这个播放器还没压过」才会被压；不再满足条件的播放器会被恢复；
 * - 恢复失败也把该播放器从记录里去掉（不反复重试同一个坏实例）。
 *
 * 这里只做判定，不碰 Android 对象；WindowAudio 每次拿到活跃播放器列表后调用 {@link #sync}，
 * 再按返回的指令逐个执行并报告结果。
 */
public final class MuteState {

    /** 一条待执行的形状变更：压住（mute）或恢复（release）。 */
    public static final class Op {
        public enum Kind { MUTE, RELEASE }
        private final Kind kind;
        private final int playerId;
        private final int uid;

        private Op(Kind kind, int playerId, int uid) {
            this.kind = kind;
            this.playerId = playerId;
            this.uid = uid;
        }

        public Kind kind() { return kind; }
        public int playerId() { return playerId; }
        public int uid() { return uid; }
    }

    /** UID -> 静音需求计数：两个窗口可能先后对同一个 UID 提要求，释放一个不能清掉另一个。 */
    private final Map<Integer, Integer> muted = new HashMap<>();
    private final Map<Integer, Integer> shaped = new TreeMap<>(); // playerId -> uid（按 id 稳定排序）

    /** 增加一个 UID 的静音需求（重复调用累加计数）。 */
    public void mute(int uid) {
        muted.merge(uid, 1, Integer::sum);
    }

    /** 释放一个 UID 的一次静音需求；计数归零才真的解除。 */
    public void release(int uid) {
        Integer count = muted.get(uid);
        if (count == null) return;
        if (count <= 1) muted.remove(uid);
        else muted.put(uid, count - 1);
    }

    /** 该 UID 是否还有任何静音需求。 */
    public boolean isMuted(int uid) {
        return muted.containsKey(uid);
    }

    public boolean hasAnyDemand() {
        return !muted.isEmpty();
    }

    /** 需要/不再需要监听播放器变化。 */
    public boolean shouldListen() {
        return !muted.isEmpty() || !shaped.isEmpty();
    }

    public int shapedCount() {
        return shaped.size();
    }

    /**
     * 给定当前活跃播放器（playerId -> uid），算出这次要做的形状变更。
     *
     * 按传入顺序处理新播放器；恢复顺序按插入顺序，与 WindowAudio 的遍历一致。
     */
    public List<Op> plan(Map<Integer, Integer> livePlayers) {
        List<Op> ops = new ArrayList<>();
        Set<Integer> live = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : livePlayers.entrySet()) {
            int playerId = e.getKey();
            int uid = e.getValue();
            live.add(playerId);
            if (muted.containsKey(uid) && !shaped.containsKey(playerId)) {
                ops.add(new Op(Op.Kind.MUTE, playerId, uid));
            }
        }
        for (Map.Entry<Integer, Integer> e : shaped.entrySet()) {
            int playerId = e.getKey();
            int uid = e.getValue();
            if (live.contains(playerId) && muted.containsKey(uid)) continue;
            ops.add(new Op(Op.Kind.RELEASE, playerId, uid));
        }
        return ops;
    }

    /** 压住成功后才记录；失败不记，下次 sync 会再试。 */
    public void committedMute(int playerId, int uid) {
        shaped.put(playerId, uid);
    }

    /** 恢复成功或失败都移除记录（失败的实例不再重试）。 */
    public void committedRelease(int playerId) {
        shaped.remove(playerId);
    }
}
