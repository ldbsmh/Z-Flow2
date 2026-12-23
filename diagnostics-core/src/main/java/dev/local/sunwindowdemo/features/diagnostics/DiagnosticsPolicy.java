package dev.local.sunwindowdemo.features.diagnostics;

import java.util.Set;

/**
 * 诊断数据的边界与白名单（纯值）。
 *
 * 规则来自 DiagnosticsBuffer：最长录制 10 分钟、停止后保留 24 小时、
 * 单次会话最多 256 KiB、事件只允许白名单内的 源:事件:异常类。
 */
public final class DiagnosticsPolicy {

    public static final long MAX_DURATION_MS = 10 * 60_000L;
    public static final long RETENTION_MS = 24 * 60 * 60_000L;
    public static final int MAX_BYTES = 256 * 1024;
    public static final int MAX_BATCH = 32;
    public static final int MAX_BATCH_CHARS = 4096;

    public static final Set<String> SOURCES = Set.of("app", "system", "systemui", "launcher");
    public static final Set<String> EVENTS = Set.of("process_loaded", "hook_installed", "hook_failed",
            "enabled", "disabled", "operation_ok", "operation_failed",
            "rotation_proposed", "rotation_shown", "rotation_cancelled", "rotation_clicked",
            "window_opened", "window_closed",
            "call_allowed", "call_blocked", "contacts_unavailable", "fan_shown");
    public static final Set<String> EXCEPTIONS = Set.of("", "SecurityException", "IllegalStateException",
            "IllegalArgumentException", "NoSuchMethodException", "ClassNotFoundException",
            "UnsupportedOperationException", "RuntimeException", "OtherException");

    private DiagnosticsPolicy() {}

    public static boolean valid(String source, String event, String exception) {
        return source != null && event != null && exception != null
                && SOURCES.contains(source) && EVENTS.contains(event) && EXCEPTIONS.contains(exception);
    }

    /** 会话是否因为时长到期应当停止。 */
    public static boolean expired(long now, long started, boolean recording) {
        return recording && now - started >= MAX_DURATION_MS;
    }

    /** 停止后是否应清空（保留期到了）。 */
    public static boolean shouldClear(long now, long stopped, boolean recording) {
        return !recording && stopped != 0 && now - stopped >= RETENTION_MS;
    }

    /** 追加一行后是否超过字节上限。 */
    public static boolean overBudget(int currentBytes, int lineBytes) {
        return currentBytes + lineBytes > MAX_BYTES;
    }

    /** 校验整批事件：批大小、总长度、每行三字段且 caller 一致。 */
    public static String[][] batch(String caller, String value) {
        if (value == null || value.length() > MAX_BATCH_CHARS) throw new IllegalArgumentException("events");
        String[] lines = value.split("\n");
        if (lines.length == 0 || lines.length > MAX_BATCH) throw new IllegalArgumentException("batch size");
        String[][] batch = new String[lines.length][];
        for (int i = 0; i < lines.length; i++) {
            batch[i] = lines[i].split(":", -1);
            String[] parts = batch[i];
            if (parts.length != 3 || !caller.equals(parts[0]) || !valid(parts[0], parts[1], parts[2]))
                throw new IllegalArgumentException("event policy");
        }
        return batch;
    }
}
