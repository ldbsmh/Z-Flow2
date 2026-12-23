package io.relimus.zflow.core;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 请求准入闸门：同一目标在途或短窗口内重复提交时拒绝。
 *
 * 拒绝的重复请求不占在途名额；可重试的失败（队列满）会清掉时间窗口记录，
 * 让调用方可以立刻再试。
 */
public final class RequestAdmission {
    private final int maxRecent;
    private final Set<String> inFlight = new LinkedHashSet<>();
    private final Map<String, Long> recent = new LinkedHashMap<>();

    public RequestAdmission(int maxRecent) {
        this.maxRecent = Math.max(1, maxRecent);
    }

    /** 去重键：按包名与用户，不含 taskId（任务号在切栈时会变）。 */
    public static String key(String packageName, int userId) {
        return packageName + "|" + userId;
    }

    public synchronized boolean acquire(String key, long now, long windowMs) {
        if (inFlight.contains(key)) return false;
        Long last = recent.get(key);
        if (last != null && now - last < windowMs) return false;
        inFlight.add(key);
        recent.remove(key);
        recent.put(key, now);
        while (recent.size() > maxRecent) {
            String oldest = recent.keySet().iterator().next();
            recent.remove(oldest);
        }
        return true;
    }

    public synchronized void complete(String key, boolean retryable) {
        inFlight.remove(key);
        if (retryable) recent.remove(key);
    }

    public synchronized int inFlightCount() {
        return inFlight.size();
    }
}
