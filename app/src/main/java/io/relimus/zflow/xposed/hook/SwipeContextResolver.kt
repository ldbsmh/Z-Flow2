package io.relimus.zflow.xposed.hook

import android.content.Context
import de.robv.android.xposed.XposedHelpers

/**
 * Context 解析助手：被 hook 的输入对象上尽力找 Context，找不到时退回
 * ActivityThread.currentApplication()（Launcher 进程的 Application）。
 *
 * 从 HookSwipeGesture 搬出（原约 100 行）；调用方把缓存 WeakReference 传进来。
 */
internal object SwipeContextResolver {

    private var cachedAppContext: java.lang.ref.WeakReference<Context>? = null

    fun resolveContext(target: Any?): Context? {
        if (target == null) {
            return null
        }

        if (target is Context) {
            return target
        }

        // 内部类持有的外部实例：this$0
        runCatching {
            val outer =
                XposedHelpers.getObjectField(target, "this$0")

            if (outer is Context) {
                return outer
            }
        }

        // 常见的 Context 字段名（mContainer 是 AbsSwipeUpHandler 持有的 Launcher Context）
        for (fieldName in listOf("mContext", "context", "mService", "mContainer")) {
            runCatching {
                val value =
                    XposedHelpers.getObjectField(target, fieldName)

                if (value is Context) {
                    return value
                }
            }
        }

        // 遍历声明字段，找第一个 Context
        runCatching {
            for (field in target.javaClass.declaredFields) {
                if (!Context::class.java.isAssignableFrom(field.type)) {
                    continue
                }

                field.isAccessible = true

                val value = field.get(target)

                if (value is Context) {
                    return value
                }
            }
        }

        return null
    }

    fun appContext(): Context? {
        cachedAppContext?.get()?.let { return it }
        val resolved = runCatching {
            XposedHelpers.callStaticMethod(
                Class.forName("android.app.ActivityThread"),
                "currentApplication"
            ) as? Context
        }.getOrNull() ?: return null
        cachedAppContext = java.lang.ref.WeakReference(resolved)
        return resolved
    }
}
