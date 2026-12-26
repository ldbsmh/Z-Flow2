package io.relimus.zflow.xposed.hook

import android.util.Log
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.IXposedHookZygoteInit
import de.robv.android.xposed.callbacks.XC_LoadPackage
import io.github.kyuubiran.ezxhelper.xposed.EzXposed
import io.relimus.zflow.xposed.hook.utils.XLog

/**
 * Z-Flow 的功能分发入口。
 *
 * 这里只保留「按包名决定挂哪些 Hook」这一层，实际挂载放在 [dispatch] 里，
 * 因为它有两个调用方：
 *
 * 1. **经典入口**：`assets/xposed_init` + [IXposedHookLoadPackage]，老 LSPosed 走这条；
 * 2. **libxposed API 101 入口**：[ZFlowModule]，`META-INF/xposed/java_init.list`。
 *
 * 为什么必须两条都有：这个 APK 现在同时装了 NativeComplements 小窗引擎，
 * 它带 `META-INF/xposed/module.prop`。LSPosed 一旦看到这个文件，就把模块当成
 * 「新版模块」，**只读 java_init.list，忽略 assets/xposed_init** —— 于是
 * Z-Flow 原有的全部 Hook（上滑开小窗、轮盘、通知胶囊……）会一声不响地全停掉，
 * 现象就是「装了小窗内核之后，手势彻底没反应，日志里连一行都没有」。
 */
class MainHook : IXposedHookLoadPackage, IXposedHookZygoteInit {

    override fun initZygote(startupParam: IXposedHookZygoteInit.StartupParam) {
        EzXposed.initZygote(startupParam)
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        Log.i(TAG, "legacy entry pkg=${lpparam.packageName} process=${lpparam.processName}")

        runCatching { EzXposed.initHandleLoadPackage(lpparam) }
            .onFailure { XLog.e("EzXposed.initHandleLoadPackage failed", it) }

        dispatch(lpparam.packageName, lpparam.classLoader)
    }

    companion object {
        private const val TAG = "ZFlowMini"

        /**
         * 按包名分发 Hook。
         *
         * 两个入口理论上可能同时被调用，这里不做去重：每个 Hook 自己用
         * [HookRegistry.generation] 判重（`inited && hookGeneration == generation` 时直接返回），
         * 重复分发只会多走一次 reset + 重新挂载，不会挂两套回调。
         *
         * Z-Flow 自己只 hook 桌面、SystemUI 和本应用；system_server 侧的小窗引擎由
         * ncengine 的 `SunWindowModule` 独立接管，不经过这里。
         *
         * @param packageName 目标进程的包名。
         * @param classLoader 目标进程的 ClassLoader，用来解析 ROM 内部类。
         */
        /** 是否是 Z-Flow 要 hook 的包。非目标包绝不能触发 reset。 */
        internal fun isTargetPackage(packageName: String): Boolean =
            packageName == "io.relimus.zflow" ||
                packageName == "com.android.systemui" ||
                packageName == "com.android.launcher3" ||
                packageName == "com.google.android.apps.nexuslauncher"

        fun dispatch(packageName: String, classLoader: ClassLoader?) {
            // 非目标包直接返回：以前无条件 reset，任意应用进程加载都会
            // 把已挂好的桌面/SystemUI Hook 全部摘掉且无人重挂。
            if (!isTargetPackage(packageName)) return

            Log.i(TAG, "dispatch pkg=$packageName loader=${classLoader?.javaClass?.simpleName}")

            // 热重载：取消所有旧钩子，并标记各 Hook 重新初始化
            HookRegistry.reset()

            when (packageName) {
                "io.relimus.zflow" -> {
                    HookMyself.init()
                }

                "com.android.systemui" -> {
                    HookNotificationAction.init()
                }

                else -> {
                    // Match supported package identities, not arbitrary name substrings.
                    // A separate process still has the same packageName.
                    if (isTargetPackage(packageName)) {
                        if (classLoader != null) {
                            // 独立于长按菜单：厂商删改 SystemShortcut 不影响形状同步。
                            runCatching { LauncherIconShape.install(classLoader) }
                                .onFailure { XLog.w("Launcher icon shape unavailable", it) }
                            runCatching { HookLauncher.init(classLoader) }
                                .onFailure {
                                    XLog.e("HookLauncher.init failed", it)
                                }
                        }

                        runCatching { HookSwipeGesture.init() }
                            .onFailure {
                                XLog.e("HookSwipeGesture.init failed", it)
                            }
                    }
                }
            }
        }
    }
}
