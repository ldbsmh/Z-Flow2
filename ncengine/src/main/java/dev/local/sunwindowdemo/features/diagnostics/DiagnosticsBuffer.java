package dev.local.sunwindowdemo.features.diagnostics;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** Pure Java policy and memory-only bounded session; no raw message/throwable input. */
final class DiagnosticsBuffer {
    static final long MAX_DURATION_MS = DiagnosticsPolicy.MAX_DURATION_MS;
    static final long RETENTION_MS = DiagnosticsPolicy.RETENTION_MS;
    static final int MAX_BYTES = DiagnosticsPolicy.MAX_BYTES;
    // 边界与白名单在 diagnostics-core 的 DiagnosticsPolicy（可 JVM 测试）；这里只保留会话状态。
    static final Set<String> SOURCES = DiagnosticsPolicy.SOURCES;
    static final Set<String> EVENTS = DiagnosticsPolicy.EVENTS;
    static final Set<String> EXCEPTIONS = DiagnosticsPolicy.EXCEPTIONS;
    static final Set<String> SETTINGS = Set.of("floating_window", "barrage", "call_blocking",
            "edge_touch", "suggestions", "motion", "icon_layers", "shade");
    private final StringBuilder lines = new StringBuilder();
    private boolean recording;
    private int bytes;
    private long started, stopped;

    static boolean valid(String source, String event, String exception) {
        return DiagnosticsPolicy.valid(source, event, exception);
    }
    /** Validate the entire value-only batch before the provider publishes any event. */
    static String[][] batch(String caller, String value) {
        return DiagnosticsPolicy.batch(caller, value);
    }
    synchronized void start(long now) {
        lines.setLength(0); bytes = 0; started = now; stopped = 0; recording = true;
    }
    synchronized void stop(long now) { if (recording) { recording = false; stopped = now; } }
    synchronized void clear() { lines.setLength(0); bytes = 0; recording = false; started = stopped = 0; }
    synchronized void expire(long now) {
        if (recording && now - started >= MAX_DURATION_MS) stop(started + MAX_DURATION_MS);
        if (!recording && stopped != 0 && now - stopped >= RETENTION_MS) clear();
    }
    synchronized boolean active(long now) { expire(now); return recording; }
    synchronized int size(long now) { expire(now); return bytes; }
    synchronized boolean add(long now, String source, String event, String exception) {
        if (!valid(source, event, exception) || !active(now)) return false;
        String line = (now - started) + "\t" + source + "\t" + event + "\t" + exception + "\n";
        int length = line.getBytes(StandardCharsets.UTF_8).length;
        if (DiagnosticsPolicy.overBudget(bytes, length)) { stop(now); return false; }
        lines.append(line); bytes += length; return true;
    }
    synchronized String snapshot(long now) { expire(now); return lines.toString(); }
}
