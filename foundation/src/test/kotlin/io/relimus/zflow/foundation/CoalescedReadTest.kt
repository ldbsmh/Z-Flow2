package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoalescedReadTest {

    @Test
    fun burstRequestsCollapseToAtMostOneFollowUp() {
        val scheduled = mutableListOf<Runnable>()
        val read = CoalescedRead { scheduled += it }
        var reads = 0

        repeat(5) { read.request() }
        assertEquals("调度只发生一次", 1, scheduled.size)

        read.drain { reads++ }
        assertEquals("突发请求合并为一次读取", 1, reads)
        assertTrue("补读标记已清空", scheduled.isNotEmpty())

        read.drain { reads++ }
        assertEquals("没有新请求时不再读取", 1, reads)
    }

    @Test
    fun requestDuringReadTriggersOneFollowUp() {
        val scheduled = mutableListOf<Runnable>()
        val read = CoalescedRead { scheduled += it }
        var reads = 0

        read.request()
        read.drain {
            reads++
            if (reads == 1) read.request()
        }
        assertEquals("读完之后补读一次", 2, reads)
        read.drain { reads++ }
        assertEquals("补读之后不再重复", 2, reads)
    }

    @Test
    fun cancelPendingDropsFollowUp() {
        val scheduled = mutableListOf<Runnable>()
        val read = CoalescedRead { scheduled += it }
        var reads = 0
        read.request()
        read.cancelPending()
        read.drain { reads++ }
        assertEquals("取消后不读取", 0, reads)
    }

    @Test
    fun generationInvalidatesOldResults() {
        val gen = Generation()
        val token = gen.current()
        assertTrue(gen.isCurrent(token))
        gen.invalidate()
        assertFalse("宿主关闭后旧代次不得发布", gen.isCurrent(token))
        assertEquals(1L, gen.current())
        val next = gen.next()
        assertEquals(2L, next)
        assertTrue(gen.isCurrent(next))
    }
}
