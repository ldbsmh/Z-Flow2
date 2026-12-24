package io.relimus.zflow.xposed.hook

import android.util.Log
import de.robv.android.xposed.XC_MethodHook
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass

/**
 * 在本应用进程里留下「模块已注入」信号，供主页状态判定（辅信号）。
 *
 * 旧实现只有一条路：ezxhelper loadClass 解析 HookTest，再用 de.robv
 * findAndHookMethod hook checkXposed。真机上没命中，原因可能叠加：
 * - libxposed 新入口下框架不保证注入模块自身进程（scope.list 里有
 *   io.relimus.zflow 也不保证），本函数可能根本没被调用；
 * - 即使注入，模块代码由模块自己的 ClassLoader 加载，与应用进程的
 *   HookTest 是两个副本，loadClass 解析到哪一份不确定，hook 可能落在
 *   UI 永远读不到的那一份上；
 * - 新入口下 legacy de.robv API 不一定提供，findAndHookMethod 可能
 *   直接 NoClassDefFoundError；旧失败路径还走 XLog.e，它内部引用
 *   XposedBridge，同样可能抛错把失败吞掉。
 *
 * 因此这里改成：先用应用进程的系统 ClassLoader 显式解析 UI 读的那一份
 * HookTest，反射置 moduleLoaded 标记（不依赖 de.robv），再尽力 hook
 * checkXposed 作为第二信号。日志走 android.util.Log，不碰 XLog。
 * 主信号是引擎探活（utils/ModuleStatus），这里没命中不等于未激活。
 */
object HookMyself {

    private const val TAG = "ZFlowMini"
    private const val HOOK_TEST = "io.relimus.zflow.xposed.hook.utils.HookTest"

    @Synchronized
    fun init() {
        val appCopy = resolveAppCopy()
        if (appCopy == null) {
            Log.e(TAG, "HookMyself: HookTest not resolvable in own process")
            return
        }

        // 标记先行且幂等：每次 dispatch 都置一遍，hook 失败也不影响信号。
        val markerSet = runCatching {
            appCopy.getField("moduleLoaded").setBoolean(null, true)
            true
        }.getOrElse {
            Log.e(TAG, "HookMyself: set moduleLoaded failed", it)
            false
        }

        // hook 只需按代次装一次；HookRegistry 本身可能因 de.robv 缺失加载失败，
        // 读取 generation 也要兜底，失败时保持可重试。
        val generation = runCatching { HookRegistry.generation }.getOrNull()
        if (generation != null && hooked && hookGeneration == generation) {
            if (markerSet) Log.d(TAG, "HookMyself: marker set (hook already installed)")
            return
        }
        if (generation != null) hookGeneration = generation
        hooked = false

        val hookInstalled = runCatching {
            HookRegistry.findAndHookMethod(
                appCopy,
                "checkXposed",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        param.result = true
                    }
                }
            )
            true
        }.getOrElse {
            // de.robv 缺失等情况下到这里；标记已置，信号不丢。
            Log.w(TAG, "HookMyself: hook checkXposed failed, marker=$markerSet", it)
            false
        }
        hooked = hookInstalled
        Log.i(TAG, "HookMyself: marker=$markerSet hook=$hookInstalled loader=${appCopy.classLoader}")
    }

    /**
     * 解析应用进程自己那一份 HookTest。
     * 本应用进程里 ClassLoader.getSystemClassLoader() 就是应用的
     * PathClassLoader，UI 读的正是这一份；模块副本由 LSPosed 的模块
     * ClassLoader 加载，不能用 HookMyself 自己的 ClassLoader 解析。
     * 系统 ClassLoader 解析失败时才回退 ezxhelper（它走 ClassLoaderProvider，
     * 由 ZFlowModule 设置为目标包的 defaultClassLoader）。
     */
    private fun resolveAppCopy(): Class<*>? =
        runCatching { Class.forName(HOOK_TEST, false, ClassLoader.getSystemClassLoader()) }
            .getOrNull()
            ?: runCatching { loadClass(HOOK_TEST) }.getOrNull()

    private var hooked = false
    private var hookGeneration = -1L
}
