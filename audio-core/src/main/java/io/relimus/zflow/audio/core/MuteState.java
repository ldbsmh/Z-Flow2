package io.relimus.zflow.audio.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 按明确所有者保存 UID 静音需求，只记录已成功提交的独立 VolumeShaper。
 * 原生基准、应用音量和系统 duck/fade 由播放器保留；解除只终止本模块的 shaper。
 * 调用方在 worker 上执行 {@link #plan} 的结果，再报告实际提交结果。
 */
public final class MuteState {
    /** instance 是稳定的播放器端点身份（Android 适配层传 IPlayer Binder），不是配置快照。 */
    public record Player(int playerId, int uid, Object instance) {
        public Player {
            Objects.requireNonNull(instance, "player instance");
        }
    }

    public record Op(Kind kind, Player player) {
        public enum Kind { MUTE, RELEASE }
    }

    private final Map<Integer, Set<Object>> muted = new HashMap<>();
    private final Map<Integer, Player> shaped = new TreeMap<>();

    /** 同一所有者的重复申请/关闭均幂等，关闭不能移除其他所有者的需求。 */
    public synchronized void setMuted(int uid, Object owner, boolean value) {
        Objects.requireNonNull(owner, "mute owner");
        if (value) {
            muted.computeIfAbsent(uid, ignored -> new HashSet<>()).add(owner);
        } else {
            Set<Object> owners = muted.get(uid);
            if (owners == null) return;
            owners.remove(owner);
            if (owners.isEmpty()) muted.remove(uid);
        }
    }

    /** 表示需求，不能用来断言播放器已确认原生应用成功。 */
    public synchronized boolean isMuted(int uid) {
        return muted.containsKey(uid);
    }

    public synchronized boolean hasAnyDemand() {
        return !muted.isEmpty();
    }

    public synchronized boolean shouldListen() {
        return !muted.isEmpty() || !shaped.isEmpty();
    }

    public synchronized int shapedCount() {
        return shaped.size();
    }

    /**
     * 先解除旧端点，再处理新端点；同 id 换 UID 或换实例必须重新提交静音。
     * RELEASE 始终携带旧身份，不能按 id 从当前快照取对象。
     */
    public synchronized List<Op> plan(Map<Integer, Player> livePlayers) {
        List<Op> ops = new ArrayList<>();
        for (Player player : shaped.values()) {
            if (!player.equals(livePlayers.get(player.playerId())) || !isMuted(player.uid())) {
                ops.add(new Op(Op.Kind.RELEASE, player));
            }
        }
        for (Player player : livePlayers.values()) {
            if (isMuted(player.uid()) && !player.equals(shaped.get(player.playerId()))) {
                ops.add(new Op(Op.Kind.MUTE, player));
            }
        }
        return ops;
    }

    /** 非空端点调用成功返回后才记录；失败不记，下次同步可重试。 */
    public synchronized void committedMute(Player player) {
        shaped.put(player.playerId(), player);
    }

    /** 解除成功或失败都忘记该实例，旧 RELEASE 也不能删掉同 id 的新实例。 */
    public synchronized void committedRelease(Player player) {
        shaped.remove(player.playerId(), player);
    }
}
