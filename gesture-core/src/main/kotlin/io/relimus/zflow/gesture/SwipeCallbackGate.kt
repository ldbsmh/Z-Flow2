package io.relimus.zflow.gesture

import java.util.WeakHashMap

/** Native state callbacks may outlive their gesture; ownership is checked before any end effects. */
class SwipeCallbackGate {
    private val registrations = WeakHashMap<Any, Long>()

    @Synchronized
    fun register(handler: Any, generation: Long) {
        registrations[handler] = generation
    }

    @Synchronized
    fun registeredGeneration(handler: Any): Long? = registrations[handler]

    @Synchronized
    fun isCurrent(
        handler: Any,
        callbackGeneration: Long,
        currentGeneration: Long,
        activeHandler: Any?,
    ): Boolean = callbackGeneration == currentGeneration &&
        registrations[handler] == callbackGeneration && activeHandler === handler

    /** An inline callback may register a newer generation before its older finally block runs. */
    @Synchronized
    fun complete(handler: Any, generation: Long) {
        if (registrations[handler] == generation) registrations.remove(handler)
    }

    @Synchronized
    fun reset() {
        registrations.clear()
    }
}
