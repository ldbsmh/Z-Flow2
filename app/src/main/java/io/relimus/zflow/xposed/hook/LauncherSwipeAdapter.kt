package io.relimus.zflow.xposed.hook

import android.view.InputEvent
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import java.lang.reflect.Method

/** Owns the existing Quickstep targets, native callback timing, and their revocation lifetime. */
internal class LauncherSwipeAdapter(
    private val callbacks: Callbacks,
    private val log: (String) -> Unit,
) : AutoCloseable {
    interface Callbacks {
        fun onInit(handler: Any, sourceClass: String)
        fun onUpdate(handler: Any, sourceClass: String)
        fun onInput(param: XC_MethodHook.MethodHookParam): Boolean
        fun onFailure(operation: String, throwable: Throwable)
    }

    private var installation: HookRegistry.Installation? = null
    private var gestureStateClass: Class<*>? = null
    private var endTargetClass: Class<*>? = null
    private val handlerClasses = linkedSetOf<String>()
    val installedHandlerClasses: Set<String> get() = handlerClasses.toSet()

    fun install() {
        check(installation == null) { "Swipe hooks already installed" }
        val scope = HookRegistry.beginInstallation()
        installation = scope
        try {
            gestureStateClass = optionalClass("com.android.quickstep.GestureState")
            endTargetClass = optionalClass("com.android.quickstep.GestureState\$GestureEndTarget")
            installInput(scope)
            var initCount = 0
            var updateCount = 0
            for (name in LauncherSwipeTargets.handlerClassNames) {
                val clazz = optionalClass(name) ?: continue
                val initMethods = LauncherSwipeTargets.handlerMethods(clazz, "initStateCallbacks")
                val updateMethods = LauncherSwipeTargets.handlerMethods(clazz, "updateSysUiFlags")
                for (method in initMethods) {
                    scope.hookMethod(method, after(scope, "$name.initStateCallbacks") { param ->
                        param.thisObject?.let { callbacks.onInit(it, name) }
                    })
                    initCount++
                }
                for (method in updateMethods) {
                    scope.hookMethod(method, after(scope, "$name.updateSysUiFlags") { param ->
                        param.thisObject?.let { callbacks.onUpdate(it, name) }
                    })
                    updateCount++
                }
                if (initMethods.isNotEmpty() || updateMethods.isNotEmpty()) handlerClasses += name
                log("HOOK_CLASS class=$name initMethods=${initMethods.size} updateMethods=${updateMethods.size}")
            }
            check(updateCount > 0) { "No updateSysUiFlags method was hooked" }
            log("HOOKS_INSTALLED initHookCount=$initCount updateHookCount=$updateCount")
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** Registration stays inline: runOnceAtState may call back before this method returns. */
    fun runOnEndTargetSet(handler: Any, beforeRegister: () -> Unit, onEnd: (Any, Any) -> Unit) {
        val scope = checkNotNull(installation) { "Swipe hooks unavailable" }
        check(scope.isActive) { "Swipe hooks were reset" }
        val stateClass = checkNotNull(gestureStateClass) { "GestureState class unavailable" }
        val targetClass = checkNotNull(endTargetClass) { "GestureEndTarget class unavailable" }
        val stateMask = XposedHelpers.getStaticIntField(stateClass, "STATE_END_TARGET_SET")
        val homeTarget = targetClass.enumConstants?.firstOrNull { it.toString() == "HOME" }
            ?: error("GestureEndTarget has no HOME constant")
        val state = ObjectUtil.getObjectUntilSuperclass(handler, "mGestureState")
            ?: error("mGestureState not found")
        beforeRegister()
        XposedHelpers.callMethod(state, "runOnceAtState", stateMask, Runnable {
            if (scope.isActive) onEnd(state, homeTarget)
        })
    }

    private fun after(
        scope: HookRegistry.Installation,
        operation: String,
        action: (XC_MethodHook.MethodHookParam) -> Unit,
    ) = object : XC_MethodHook() {
        override fun afterHookedMethod(param: MethodHookParam) {
            if (!scope.isActive) return
            try {
                action(param)
            } catch (failure: Throwable) {
                callbacks.onFailure(operation, failure)
            }
        }
    }

    private fun installInput(scope: HookRegistry.Installation) {
        val callback = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!scope.isActive) return
                try {
                    if (callbacks.onInput(param)) param.result = null
                } catch (failure: Throwable) {
                    callbacks.onFailure("onInputEvent", failure)
                }
            }
        }
        val attempted = HashSet<Method>()
        val installed = mutableListOf<String>()
        fun installMethod(method: Method, fallback: Boolean) {
            if (!attempted.add(method)) return
            runCatching { scope.hookMethod(method, callback) }.onSuccess {
                installed += "${method.declaringClass.name}.${method.name}" +
                    if (fallback) "(signature)" else "(${method.parameterTypes[0].simpleName})"
            }
        }

        // Named entries include up to four declaring classes, in the same candidate order as before.
        for (name in LauncherSwipeTargets.inputClassNames) {
            var clazz = optionalClass(name)
            var depth = 0
            while (clazz != null && depth < 4) {
                LauncherSwipeTargets.inputMethods(clazz, InputEvent::class.java, namedOnly = true)
                    .forEach { installMethod(it, fallback = false) }
                val current = clazz
                clazz = runCatching { current.superclass }.getOrNull()
                depth++
            }
        }
        // A renamed one-argument input entry is used only when every named installation failed.
        if (installed.isEmpty()) {
            for (name in LauncherSwipeTargets.inputClassNames) {
                val clazz = optionalClass(name) ?: continue
                LauncherSwipeTargets.inputMethods(clazz, InputEvent::class.java, namedOnly = false)
                    .forEach { installMethod(it, fallback = true) }
            }
        }
        if (installed.isEmpty()) {
            val dump = LauncherSwipeTargets.inputClassNames.joinToString(" ") { name ->
                val clazz = optionalClass(name)
                val methods = if (clazz == null) "CLASS_NOT_FOUND" else runCatching {
                    clazz.declaredMethods.joinToString(",") { method ->
                        "${method.name}(${method.parameterTypes.joinToString("|") { it.simpleName }})"
                    }
                }.getOrDefault("<dump failed>")
                "[$name => $methods]"
            }
            log("INPUT_HOOK_DUMP $dump")
            error("No touch input entry point was hooked (tried onInputEvent/onMotionEvent and single InputEvent/MotionEvent parameter methods)")
        }
        log("INPUT_HOOKS_INSTALLED count=${installed.size} ${installed.joinToString(",")}")
    }

    private fun optionalClass(name: String): Class<*>? = runCatching { loadClass(name) }.getOrNull()

    override fun close() {
        installation?.close()
        installation = null
        gestureStateClass = null
        endTargetClass = null
        handlerClasses.clear()
    }
}
