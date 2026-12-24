package io.relimus.zflow.xposed.hook

import de.robv.android.xposed.XC_MethodHook
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
import io.relimus.zflow.xposed.hook.utils.XLog

object HookMyself {

    @Synchronized
    fun init() {
        if (inited && hookGeneration == HookRegistry.generation) return
        // 失败时保持 inited=false：同代次再次 dispatch 可重试，
        // 不能把一次失败永久标记成已初始化。
        hookGeneration = HookRegistry.generation
        inited = false

        runCatching {
            val hookTestClazz = loadClass("io.relimus.zflow.xposed.hook.utils.HookTest")

            HookRegistry.findAndHookMethod(
                hookTestClazz,
                "checkXposed",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: XC_MethodHook.MethodHookParam) {
                        param.result = true
                    }
                }
            )

            XLog.d("HookMyself: hook checkXposed success")
        }.onSuccess {
            inited = true
        }.onFailure {
            inited = false
            XLog.e("HookMyself init failed", it)
        }
    }

    private var inited = false
    private var hookGeneration = -1L
}
