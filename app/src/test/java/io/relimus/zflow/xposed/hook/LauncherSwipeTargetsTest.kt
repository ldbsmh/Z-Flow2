package io.relimus.zflow.xposed.hook

import org.junit.Assert.*
import org.junit.Test

class LauncherSwipeTargetsTest {
    open class Event
    class Motion : Event()
    class Handler {
        fun initStateCallbacks() {}
        fun initStateCallbacks(value: Int) {}
        fun updateSysUiFlags(value: Float) {}
        fun updateSysUiFlags(value: Double) {}
        fun onInputEvent(value: Event) {}
        fun onMotionEvent(value: Motion) {}
        fun renamedInput(value: Motion) {}
        fun onInputEvent(value: String) {}
        fun returningInput(value: Motion): Boolean = false
        companion object { @JvmStatic fun updateSysUiFlags(value: Int) {} }
    }
    abstract class AbstractHandler { abstract fun updateSysUiFlags(value: Float) }
    open class InputEventReceiver { fun onInputEvent(value: Event) {} }
    class DerivedReceiver : InputEventReceiver()

    @Test fun handlersRequireExactInstanceVoidAbi() {
        val init=LauncherSwipeTargets.handlerMethods(Handler::class.java,"initStateCallbacks")
        assertEquals(1,init.size);assertTrue(init.single().parameterTypes.isEmpty())
        val update=LauncherSwipeTargets.handlerMethods(Handler::class.java,"updateSysUiFlags")
        assertEquals(1,update.size);assertEquals(Float::class.javaPrimitiveType,update.single().parameterTypes.single())
        assertTrue(LauncherSwipeTargets.handlerMethods(AbstractHandler::class.java,"updateSysUiFlags").isEmpty())
    }
    @Test fun namedInputAndSignatureFallbackRemainSeparate() {
        val named=LauncherSwipeTargets.inputMethods(Handler::class.java,Event::class.java,true)
        assertEquals(setOf("onInputEvent","onMotionEvent"),named.map { it.name }.toSet())
        assertEquals(2,named.size)
        val fallback=LauncherSwipeTargets.inputMethods(Handler::class.java,Event::class.java,false)
        assertEquals(setOf("onInputEvent","onMotionEvent","renamedInput"),fallback.map { it.name }.toSet())
    }
    @Test fun receiverBodiesRemainNativeToPreserveFinishInputEvent() {
        assertTrue(LauncherSwipeTargets.isEventReceiverOwner(DerivedReceiver()))
        assertTrue(LauncherSwipeTargets.inputMethods(InputEventReceiver::class.java,Event::class.java,true).isEmpty())
        assertFalse(LauncherSwipeTargets.isEventReceiverOwner(Handler()))
        assertFalse(LauncherSwipeTargets.isEventReceiverOwner(null))
    }
}
