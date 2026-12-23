package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LatestOperationTest {

    @Test
    fun newRequestSupersedesPrevious() {
        val superseded = mutableListOf<String>()
        val latest = LatestOperation<String> { superseded += it }
        val first = latest.start("a")
        assertTrue(first.isActive)

        val second = latest.start("b")
        assertFalse("旧操作应被取消", first.isActive)
        assertTrue(second.isActive)
        assertEquals(listOf("a"), superseded)
    }

    @Test
    fun staleCompletionCannotAdvanceNewRequest() {
        val latest = LatestOperation<String>()
        latest.start("a")
        latest.start("b")
        assertFalse("a 的完成不能结束 b", latest.complete("a"))
        assertTrue("b 仍是当前请求", latest.isCurrent("b"))
        assertTrue(latest.complete("b"))
        assertNull(latest.active())
    }

    @Test
    fun cancelCurrentReturnsTokenAndStopsIt() {
        val latest = LatestOperation<String>()
        val op = latest.start("a")
        assertEquals("a", latest.cancelCurrent())
        assertFalse(op.isActive)
        assertNull("重复取消返回 null", latest.cancelCurrent())
    }

    @Test
    fun externalCancelDetachesCurrent() {
        val latest = LatestOperation<String>()
        val op = latest.start("a")
        op.cancel()
        assertFalse(latest.hasActive)
        assertFalse("已被摘掉的 token 不再算当前", latest.isCurrent("a"))
    }

    @Test
    fun onSupersededRunsAfterPreviousIsCancelled() {
        val latest = LatestOperation<String>()
        var sawInactive = false
        var previous: Operation? = null
        val watched = LatestOperation<String> { sawInactive = previous?.isActive == false }
        previous = watched.start("a")
        watched.start("b")
        assertTrue("回调触发时前一个操作已经取消", sawInactive)
    }

    @Test
    fun completeClearsSoNextStartIsIndependent() {
        val latest = LatestOperation<String>()
        val first = latest.start("a")
        assertTrue(latest.complete("a"))
        assertFalse(first.isActive)
        val second = latest.start("a")
        assertTrue(second.isActive)
        assertTrue("旧句柄已被取消，再 cancel 也不影响新一次同名请求", !first.cancel())
        assertTrue(second.isActive)
        assertTrue(latest.isCurrent("a"))
    }
}
