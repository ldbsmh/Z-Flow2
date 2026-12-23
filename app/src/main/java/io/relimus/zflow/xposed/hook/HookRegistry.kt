package io.relimus.zflow.xposed.hook

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.relimus.zflow.xposed.hook.utils.XLog
import java.lang.reflect.Method

/**
 * 强引用持有可撤销 Hook；安装与 reset 串行，generation 单调递增。
 * [beginInstallation] 支持局部适配器成组安装和失败回滚。
 *
 * HookNotificationAction 的四处 DSL Hook 同样登记返回的 Unhook。
 * 视图上已绑定的监听器由原生视图生命周期持有，reset 不会重建现有通知行。
 */
object HookRegistry {
    private const val TAG = "HookRegistry"
    private val allUnhooks = HashSet<XC_MethodHook.Unhook>()

    @Volatile
    var generation: Long = 0L
        private set

    @Synchronized
    fun register(unhook: XC_MethodHook.Unhook) {
        allUnhooks.add(unhook)
    }

    @Synchronized
    fun hookAll(clazz: Class<*>, methodName: String, callback: XC_MethodHook): Int {
        val unhooks = XposedBridge.hookAllMethods(clazz, methodName, callback)
        allUnhooks.addAll(unhooks)
        return unhooks.size
    }

    @Synchronized
    fun hookMethod(method: Method, callback: XC_MethodHook): XC_MethodHook.Unhook {
        val unhook = XposedBridge.hookMethod(method, callback)
        allUnhooks.add(unhook)
        return unhook
    }

    @Synchronized
    fun findAndHookMethod(
        clazz: Class<*>,
        methodName: String,
        vararg parameterTypesAndCallback: Any?
    ): XC_MethodHook.Unhook {
        val unhook = XposedHelpers.findAndHookMethod(clazz, methodName, *parameterTypesAndCallback)
        allUnhooks.add(unhook)
        return unhook
    }

    @Synchronized
    internal fun beginInstallation(): Installation = Installation(generation)

    /** 关闭后回调失效，包含已经留在 Launcher 原生状态机里、无法 unhook 的 Runnable。 */
    internal class Installation internal constructor(private val installedGeneration: Long) : AutoCloseable {
        private val unhooks = mutableListOf<XC_MethodHook.Unhook>()
        @Volatile private var closed = false

        val isActive: Boolean
            get() = !closed && installedGeneration == generation

        fun hookMethod(method: Method, callback: XC_MethodHook) {
            synchronized(HookRegistry) {
                check(isActive) { "Hook installation is closed or reset" }
                unhooks += HookRegistry.hookMethod(method, callback)
            }
        }

        override fun close() {
            synchronized(HookRegistry) {
                closed = true
                unhooks.asReversed().forEach { unhook ->
                    if (allUnhooks.remove(unhook)) cancel(unhook)
                }
                unhooks.clear()
            }
        }
    }

    private fun cancel(unhook: XC_MethodHook.Unhook) {
        runCatching { unhook.unhook() }.onFailure { XLog.e("$TAG: unhook failed", it) }
    }

    /** 先使旧代回调失效，再撤销；单个失败不能阻止其余清理。 */
    @Synchronized
    fun reset() {
        generation += 1L
        val count = allUnhooks.size
        if (count > 0) {
            XLog.d("$TAG: unhooking $count hooks")
            allUnhooks.forEach(::cancel)
            allUnhooks.clear()
        }
        XLog.d("$TAG: reset completed, generation=$generation")
    }
}
