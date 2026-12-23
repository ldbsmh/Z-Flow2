package dev.local.sunwindowdemo.features.diagnostics;

import org.junit.Test;

import static org.junit.Assert.*;

public class DiagnosticsPolicyTest {

    @Test
    public void validEventNeedsAllThreeInWhitelist() {
        assertTrue(DiagnosticsPolicy.valid("app", "window_opened", ""));
        assertTrue(DiagnosticsPolicy.valid("system", "hook_failed", "IllegalStateException"));
        assertFalse("未知来源", DiagnosticsPolicy.valid("gallery", "window_opened", ""));
        assertFalse("未知事件", DiagnosticsPolicy.valid("app", "window_exploded", ""));
        assertFalse("未知异常类", DiagnosticsPolicy.valid("app", "hook_failed", "OutOfMemoryError"));
        assertFalse("null 拒绝", DiagnosticsPolicy.valid(null, "window_opened", ""));
    }

    @Test
    public void durationAndRetentionBoundaries() {
        assertFalse(DiagnosticsPolicy.expired(DiagnosticsPolicy.MAX_DURATION_MS - 1, 0, true));
        assertTrue("满 10 分钟到期", DiagnosticsPolicy.expired(DiagnosticsPolicy.MAX_DURATION_MS, 0, true));
        assertFalse("未录制时不算到期", DiagnosticsPolicy.expired(Long.MAX_VALUE, 0, false));
        assertFalse(DiagnosticsPolicy.shouldClear(DiagnosticsPolicy.RETENTION_MS - 1, 1, false));
        assertTrue("停止满 24 小时清空", DiagnosticsPolicy.shouldClear(DiagnosticsPolicy.RETENTION_MS + 1, 1, false));
        assertFalse("从未停止（stopped=0）不清空", DiagnosticsPolicy.shouldClear(Long.MAX_VALUE, 0, false));
        assertFalse("录制中不清空", DiagnosticsPolicy.shouldClear(Long.MAX_VALUE, 1, true));
    }

    @Test
    public void byteBudget() {
        assertFalse(DiagnosticsPolicy.overBudget(0, DiagnosticsPolicy.MAX_BYTES));
        assertTrue("超过 256 KiB 即停止", DiagnosticsPolicy.overBudget(1, DiagnosticsPolicy.MAX_BYTES));
    }

    @Test
    public void batchValidatesSizeAndShape() {
        String[][] ok = DiagnosticsPolicy.batch("app", "app:window_opened:\napp:hook_failed:RuntimeException");
        assertEquals(2, ok.length);
        assertEquals(3, ok[0].length);
        assertEquals("hook_failed", ok[1][1]);
        assertThrows(IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("app", null));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 33; i++) sb.append("app:window_opened:\n");
        assertThrows("超过 32 行", IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("app", sb.toString()));
        assertThrows("caller 不一致", IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("system", "app:window_opened:"));
        assertThrows("字段数不对", IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("app", "app:window_opened"));
        assertThrows("事件不在白名单", IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("app", "app:nope:"));
        assertThrows("总长度超限", IllegalArgumentException.class, () -> DiagnosticsPolicy.batch("app", "x".repeat(5000)));
    }
}
