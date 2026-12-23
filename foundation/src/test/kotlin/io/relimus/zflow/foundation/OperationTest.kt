package io.relimus.zflow.foundation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationTest {

    @Test
    fun cancelIsIdempotent() {
        var calls = 0
        val op = Operation.create { calls++ }
        assertTrue("首次取消生效", op.cancel())
        assertFalse("重复取消不生效", op.cancel())
        assertEquals("取消回调只执行一次", 1, calls)
    }

    @Test
    fun inactiveAfterCancel() {
        val op = Operation.create()
        assertTrue(op.isActive)
        op.cancel()
        assertFalse(op.isActive)
    }

    @Test
    fun foreverNeverCancels() {
        val op = Operation.forever()
        assertTrue(op.isActive)
        assertTrue("没有回调时取消仍然生效", op.cancel())
        assertFalse(op.isActive)
    }
}
