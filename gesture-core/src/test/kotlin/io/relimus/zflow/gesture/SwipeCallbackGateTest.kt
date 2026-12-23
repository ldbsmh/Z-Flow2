package io.relimus.zflow.gesture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeCallbackGateTest {
    @Test
    fun callbackCanRunSynchronouslyInsideNativeRegistration() {
        val gate = SwipeCallbackGate()
        val handler = Any()
        val order = mutableListOf<String>()
        gate.register(handler, 1)
        order += "register"
        val nativeRunOnceAtState: (Runnable) -> Unit = { it.run() }
        nativeRunOnceAtState(Runnable {
            assertTrue(gate.isCurrent(handler, 1, 1, handler))
            order += "end"
            gate.complete(handler, 1)
        })
        order += "returned"
        assertEquals(listOf("register", "end", "returned"), order)
        assertFalse(gate.isCurrent(handler, 1, 1, handler))
    }

    @Test
    fun delayedOlderGenerationCannotEndTheNewGesture() {
        val gate = SwipeCallbackGate()
        val handler = Any()
        gate.register(handler, 1)
        gate.register(handler, 2)
        assertFalse(gate.isCurrent(handler, 1, 2, handler))
        assertTrue(gate.isCurrent(handler, 2, 2, handler))
        gate.complete(handler, 1)
        assertTrue("older finally must not remove a newer registration", gate.isCurrent(handler, 2, 2, handler))
    }

    @Test
    fun distinctActiveHandlerAndRecoveredGestureRejectOldCallbacks() {
        val gate = SwipeCallbackGate()
        val first = Any()
        val second = Any()
        gate.register(first, 1)
        assertFalse(gate.isCurrent(first, 1, 1, second))
        assertFalse(gate.isCurrent(first, 1, 2, null))
        gate.register(second, 2)
        gate.complete(first, 1)
        assertTrue(gate.isCurrent(second, 2, 2, second))
    }

    @Test
    fun resetInvalidatesNativeCallbacksEvenIfTheHandlerIsReused() {
        val gate = SwipeCallbackGate()
        val handler = Any()
        gate.register(handler, 1)
        gate.reset()
        assertNull(gate.registeredGeneration(handler))
        assertFalse(gate.isCurrent(handler, 1, 1, handler))
        gate.register(handler, 2)
        assertTrue(gate.isCurrent(handler, 2, 2, handler))
    }

    @Test
    fun activeHandlerUsesIdentityEvenWhenHandlersCompareEqual() {
        data class Handler(val id: Int)
        val gate = SwipeCallbackGate()
        val first = Handler(1)
        val equalButDifferent = Handler(1)
        gate.register(first, 1)
        assertFalse(gate.isCurrent(equalButDifferent, 1, 1, first))
        assertTrue(gate.isCurrent(first, 1, 1, first))
    }
}
