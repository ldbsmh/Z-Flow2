package io.relimus.zflow.xposed.hook

import android.net.Uri
import android.os.Handler
import android.os.Looper
import de.robv.android.xposed.XC_MethodHook
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.contracts.EngineKeys
import io.relimus.zflow.foundation.StaleCache
import io.relimus.zflow.xposed.hook.utils.XLog

/** 只观察桌面解析好的 IconState，不回调 parseIconState，也不改桌面自身的图标。 */
internal object LauncherIconShape {
    private const val MANAGER = "com.android.launcher3.graphics.ThemeManager"

    fun install(loader: ClassLoader) {
        val manager = loader.loadClass(MANAGER)
        val state = loader.loadClass("$MANAGER\$IconState")
        val parse = manager.getDeclaredMethod("parseIconState", state)
        val scope = HookRegistry.beginInstallation()
        scope.hookMethod(parse, object : XC_MethodHook() {
            @Volatile private var latest: String? = null
            private var sent: String? = null // 仅由串行后台队列访问

            override fun afterHookedMethod(param: MethodHookParam) {
                if (!scope.isActive || param.hasThrowable()) return
                val mask = snapshot(param.result ?: return) ?: return
                latest = mask
                publish(mask, retry = true)
            }

            private fun publish(mask: String, retry: Boolean) {
                StaleCache.sharedExecutor.execute {
                    if (!scope.isActive || latest != mask || sent == mask) return@execute
                    runCatching {
                        val app = checkNotNull(SwipeContextResolver.appContext())
                        val uri = Uri.parse("content://${ZFlow.PACKAGE_NAME}.settings")
                        checkNotNull(app.contentResolver.call(uri, EngineKeys.DOCK_ICON_MASK, mask, null))
                        sent = mask
                    }.onFailure {
                        // 冷启动时 Application 或模块 Provider 可能还没就绪。旧快照不能覆盖新选择。
                        if (retry && it !is SecurityException) {
                            Handler(Looper.getMainLooper()).postDelayed({ publish(mask, false) }, 2000)
                        } else XLog.w("Dock icon shape sync failed", it)
                    }
                }
            }
        })
    }

    internal fun snapshot(state: Any): String? {
        val shape = field(state, "iconShape")
        if (field(state, "isCircle") == true || shape?.javaClass?.name?.contains("ShapeDelegate\$Circle") == true) {
            // 圆形也要显式发布，否则从花朵切回默认时宿主会一直沿用旧路径。
            return EngineKeys.CIRCLE_MASK
        }
        return (field(shape, "pathString") as? String)?.takeIf { it.isNotBlank() }
            ?: (field(state, "iconMask") as? String)?.takeIf { it.isNotBlank() }
    }

    private fun field(owner: Any?, name: String): Any? = runCatching {
        owner?.javaClass?.getDeclaredField(name)?.apply { isAccessible = true }?.get(owner)
    }.getOrNull()
}
