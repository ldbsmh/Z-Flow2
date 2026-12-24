package io.relimus.zflow.audio.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * 按明确所有者保存 UID 静音需求，只记录已成功提交的独立 VolumeShaper。
 * 原生基准、应用音量和系统 duck/fade 由播放器保留；解除只终止本模块的 shaper。
 * 调用方在 worker 上执行 {@link #plan} 的结果，再报告实际提交结果。
 *
 * 所有者与播放器端点都按引用同一性（==）比较，不用 equals：两个 equals 相等
 * 但并非同一对象的 owner / IPlayer 端点是两个不同的所有者 / 端点，互相不能
 * 顶替、清除或冒充对方的记录。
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

    /** 同一端点：同 id、同 UID 且 instance 为同一引用（不用 Player.equals）。 */
    private static boolean sameEndpoint(Player a, Player b) {
        return a != null && b != null
                && a.playerId() == b.playerId() && a.uid() == b.uid()
                && a.instance() == b.instance();
    }

    private final Map<Integer, Set<Object>> muted = new HashMap<>();
    private final Map<Integer, Player> shaped = new TreeMap<>();
    /**
     * 已被同 id 新端点覆盖提交、但原生 shaper 还没释放的旧端点。
     * 不记下来 plan 就再也发不出它的 RELEASE，播放器会被永久静音（泄漏）；
     * 记下后由后续 plan 发 RELEASE，调用方执行后以 committedRelease 确认。
     */
    private final List<Player> pendingReleases = new ArrayList<>();

    /** 同一所有者（同一引用）的重复申请/关闭均幂等，关闭不能移除其他所有者的需求。 */
    public synchronized void setMuted(int uid, Object owner, boolean value) {
        Objects.requireNonNull(owner, "mute owner");
        if (value) {
            muted.computeIfAbsent(uid,
                    ignored -> Collections.newSetFromMap(new IdentityHashMap<>())).add(owner);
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
        return !muted.isEmpty() || !shaped.isEmpty() || !pendingReleases.isEmpty();
    }

    /** 仍被本模块 shaper 作用的端点数，含已覆盖、待释放的旧端点。 */
    public synchronized int shapedCount() {
        return shaped.size() + pendingReleases.size();
    }

    /**
     * 先解除被覆盖的旧端点与已失效的旧端点，再处理新端点；
     * 同 id 换 UID 或换实例（引用不同）必须重新提交静音。
     * RELEASE 始终携带旧身份，不能按 id 从当前快照取对象。
     */
    public synchronized List<Op> plan(Map<Integer, Player> livePlayers) {
        List<Op> ops = new ArrayList<>();
        for (Player player : pendingReleases) {
            ops.add(new Op(Op.Kind.RELEASE, player));
        }
        for (Player player : shaped.values()) {
            if (!sameEndpoint(player, livePlayers.get(player.playerId())) || !isMuted(player.uid())) {
                ops.add(new Op(Op.Kind.RELEASE, player));
            }
        }
        for (Player player : livePlayers.values()) {
            if (isMuted(player.uid()) && !sameEndpoint(player, shaped.get(player.playerId()))) {
                ops.add(new Op(Op.Kind.MUTE, player));
            }
        }
        return ops;
    }

    /**
     * 非空端点调用成功返回后才记录；失败不记，下次同步可重试。
     * 覆盖同 id 的不同端点时，旧端点的 shaper 尚未释放，转入待释放队列
     * 由后续 plan 发 RELEASE，绝不直接丢弃记录造成泄漏。
     */
    public synchronized void committedMute(Player player) {
        Objects.requireNonNull(player, "player");
        // 该端点若正待释放，现在它又是当前记录，其 shaper 不该再被释放。
        pendingReleases.removeIf(pending -> sameEndpoint(pending, player));
        Player displaced = shaped.put(player.playerId(), player);
        if (displaced != null && !sameEndpoint(displaced, player)
                && pendingReleases.stream().noneMatch(pending -> sameEndpoint(pending, displaced))) {
            pendingReleases.add(displaced);
        }
    }

    /** 解除成功或失败都忘记该实例，旧 RELEASE 也不能删掉同 id 的新实例。 */
    public synchronized void committedRelease(Player player) {
        Objects.requireNonNull(player, "player");
        pendingReleases.removeIf(pending -> sameEndpoint(pending, player));
        if (sameEndpoint(shaped.get(player.playerId()), player)) {
            shaped.remove(player.playerId());
        }
    }
}
