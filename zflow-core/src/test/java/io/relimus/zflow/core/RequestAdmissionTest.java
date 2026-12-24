package io.relimus.zflow.core;

import org.junit.Test;

import static org.junit.Assert.*;

public class RequestAdmissionTest {

    @Test
    public void keyIgnoresTaskId() {
        assertEquals("com.a|0", RequestAdmission.key("com.a", 0));
        assertNotEquals(RequestAdmission.key("com.a", 0), RequestAdmission.key("com.a", 10));
    }

    @Test
    public void duplicateInsideWindowIsRejected() {
        RequestAdmission gate = new RequestAdmission(16);
        assertTrue(gate.acquire("k", 1000, 1200));
        gate.complete("k", false);
        assertFalse("1.2s 内重复提交被忽略", gate.acquire("k", 2199, 1200));
        assertTrue("满 1.2s 后可以再提交", gate.acquire("k", 2200, 1200));
    }

    @Test
    public void inFlightBlocksWithoutCompleting() {
        RequestAdmission gate = new RequestAdmission(16);
        assertTrue(gate.acquire("k", 1000, 1200));
        assertFalse("在途中的同一目标不重复排队", gate.acquire("k", 5000, 1200));
        assertEquals(1, gate.inFlightCount());
        gate.complete("k", false);
        assertEquals(0, gate.inFlightCount());
        assertTrue("完成后窗口已过可以再提交", gate.acquire("k", 5000, 1200));
    }

    @Test
    public void retryableCompletionClearsRecentWindow() {
        RequestAdmission gate = new RequestAdmission(16);
        gate.acquire("k", 1000, 1200);
        gate.complete("k", true);
        assertTrue("队列满等可重试失败清掉窗口记录", gate.acquire("k", 1001, 1200));
    }

    @Test
    public void rejectedDuplicateDoesNotTakeASlot() {
        RequestAdmission gate = new RequestAdmission(16);
        gate.acquire("a", 1000, 1200);
        gate.complete("a", false);
        assertFalse(gate.acquire("a", 1100, 1200));
        assertEquals("重复请求不占在途名额", 0, gate.inFlightCount());
        assertTrue(gate.acquire("b", 1100, 1200));
        assertEquals(1, gate.inFlightCount());
    }

    @Test
    public void recentMapIsBounded() {
        RequestAdmission gate = new RequestAdmission(2);
        gate.acquire("a", 1, 10); gate.complete("a", false);
        gate.acquire("b", 2, 10); gate.complete("b", false);
        gate.acquire("c", 3, 10); gate.complete("c", false);
        assertTrue("最早的键被挤出后可以立刻重提", gate.acquire("a", 4, 10));
    }

    @Test
    public void staleCompletionDoesNotClearNewerRequest() {
        RequestAdmission gate = new RequestAdmission(16);
        long first = gate.acquireToken("k", 1000, 100);
        assertTrue(first > 0);
        gate.complete("k", first, false);
        long second = gate.acquireToken("k", 2000, 100);
        assertTrue(second > first);
        gate.complete("k", first, false);
        assertEquals("旧 token 的迟到完成不能清掉新请求", 1, gate.inFlightCount());
        gate.complete("k", second, false);
        assertEquals(0, gate.inFlightCount());
    }

    @Test
    public void inFlightIsCapped() {
        RequestAdmission gate = new RequestAdmission(256);
        for (int i = 0; i < RequestAdmission.MAX_IN_FLIGHT; i++) {
            assertTrue(gate.acquireToken("k" + i, 1000, 100) > 0);
        }
        assertEquals(-1, gate.acquireToken("overflow", 1000, 100));
    }

}
