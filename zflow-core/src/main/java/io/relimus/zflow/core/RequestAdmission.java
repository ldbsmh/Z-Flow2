package io.relimus.zflow.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 请求准入闸门：同一目标在途或短窗口内重复提交时拒绝。
 *
 * 拒绝的重复请求不占在途名额；可重试的失败（队列满）会清掉时间窗口记录，
 * 让调用方可以立刻再试。
 */
public final class RequestAdmission {
    /** 在途请求上限：超过直接拒绝，防止无界堆积。 */
    public static final int MAX_IN_FLIGHT = 64;

    private final int maxRecent;
    private final Map<String, Long> inFlight = new LinkedHashMap<>();
    private long nextGeneration = 0;
    private final Map<String, Long> recent = new LinkedHashMap<>();

    public RequestAdmission(int maxRecent) {
        this.maxRecent = Math.max(1, maxRecent);
    }

    /** 去重键：按包名与用户，不含 taskId（任务号在切栈时会变）。 */
    public static String key(String packageName, int userId) {
        return packageName + "|" + userId;
    }

    /**
     * 带所有权 token 的准入：成功返回 generation（>0），拒绝返回 -1。
     * 完成时必须带回同一 token，迟到的旧完成回调清不掉新请求的在途记录。
     */
    public synchronized long acquireToken(String key, long now, long windowMs) {
        if (inFlight.containsKey(key)) return -1;
        if (inFlight.size() >= MAX_IN_FLIGHT) return -1;
        Long last = recent.get(key);
        if (last != null && now - last < windowMs) return -1;
        long generation = ++nextGeneration;
        inFlight.put(key, generation);
        recent.remove(key);
        recent.put(key, now);
        while (recent.size() > maxRecent) {
            String oldest = recent.keySet().iterator().next();
            recent.remove(oldest);
        }
        return generation;
    }

    public synchronized boolean acquire(String key, long now, long windowMs) {
        return acquireToken(key, now, windowMs) > 0;
    }

    /** 只清掉 token 对应的那一代在途记录；token 不匹配时什么都不做。 */
    public synchronized void complete(String key, long generation, boolean retryable) {
        Long current = inFlight.get(key);
        if (current == null || current != generation) return;
        inFlight.remove(key);
        if (retryable) recent.remove(key);
    }

    /** 旧 API 兼容：无 token 时按当前在途记录完成（新调用方请用带 token 版本）。 */
    public synchronized void complete(String key, boolean retryable) {
        Long current = inFlight.get(key);
        if (current != null) complete(key, current, retryable);
        else if (retryable) recent.remove(key);
    }

    public synchronized int inFlightCount() {
        return inFlight.size();
    }
}
