package io.relimus.zflow.xposed.hook

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Only the existing Quickstep ABI is accepted; discovery never widens the supported ROM list. */
internal object LauncherSwipeTargets {
    val handlerClassNames = listOf(
        "com.android.quickstep.AbsSwipeUpHandler",
        "com.android.quickstep.LauncherSwipeHandlerV2",
        "com.android.quickstep.FallbackSwipeHandler",
    )

    val inputClassNames = listOf(
        "com.android.quickstep.TouchInteractionHandler",
        "com.android.quickstep.TouchInteractionService",
        "com.android.quickstep.TouchInteractionService\$TISBinder",
        "com.android.quickstep.inputconsumers.TouchInteractionInputConsumer",
        "com.android.quickstep.TouchInteractionInputConsumer",
        "com.android.quickstep.InputConsumerController",
    )

    fun handlerMethods(clazz: Class<*>, name: String): List<Method> =
        clazz.declaredMethods.filter { method ->
            method.name == name && isInstanceVoid(method) && when (name) {
                "initStateCallbacks" -> method.parameterTypes.isEmpty()
                "updateSysUiFlags" -> method.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))
                else -> false
            }
        }

    fun inputMethods(clazz: Class<*>, inputEventType: Class<*>, namedOnly: Boolean): List<Method> {
        if (isEventReceiverClass(clazz)) return emptyList()
        return runCatching {
            clazz.declaredMethods.filter { method ->
                isInstanceVoid(method) && method.parameterTypes.size == 1 &&
                    inputEventType.isAssignableFrom(method.parameterTypes[0]) &&
                    (!namedOnly || method.name == "onInputEvent" || method.name == "onMotionEvent")
            }
        }.getOrDefault(emptyList())
    }

    // Skipping an InputEventReceiver body also skips finishInputEvent and leaves input unacknowledged.
    fun isEventReceiverOwner(target: Any?): Boolean = target != null && isEventReceiverClass(target.javaClass)

    private fun isEventReceiverClass(targetClass: Class<*>): Boolean {
        var clazz: Class<*>? = targetClass
        while (clazz != null && clazz != Any::class.java) {
            if (clazz.name.endsWith("InputEventReceiver") || clazz.name.contains("InputEventReceiver\$")) return true
            clazz = runCatching { clazz.superclass }.getOrNull()
        }
        return false
    }

    private fun isInstanceVoid(method: Method): Boolean =
        method.returnType == Void.TYPE && !Modifier.isStatic(method.modifiers) &&
            !Modifier.isAbstract(method.modifiers)
}
