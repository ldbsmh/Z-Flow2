package io.relimus.zflow.service

import android.content.Context
import android.content.Intent
import dev.local.sunwindowdemo.Engine
import io.relimus.zflow.contracts.BackendSettings
import io.relimus.zflow.contracts.LaunchRequest
import io.relimus.zflow.contracts.OpenResult
import io.relimus.zflow.contracts.WindowBackend
import io.relimus.zflow.xposed.hook.utils.XLog

/**
 * 小窗后端：把 Z-Flow 的入口接到 NativeComplements 内核（`WindowBackend` 的 app 侧实现）。
 *
 * 内核固定为 NC：经典虚拟屏已整体移除，没有第二条开窗路径。
 * 该对象只决定「开哪个应用、以什么形态」，结果统一为 [OpenResult]；
 * 窗口控件、迷你窗、贴边停靠由 ncengine 的 SystemUI 宿主负责。
 */
object NcWindowBackend : WindowBackend {

    private const val TAG = "NcWindowBackend"

    /**
     * 通知路径的启动凭据：Android 对象留在适配层，构造契约请求时不进入 [LaunchRequest]。
     * 由 [FreeformRequestHandler] 在一次派发前准备、[Engine.submit] 消费后清空。
     */
    fun prepareNotification(launch: android.app.PendingIntent?, fill: Intent?) {
        if (launch == null) {
            Engine.INSTANCE.clearNotification()
        } else {
            Engine.INSTANCE.prepareNotification(Engine.NotificationLaunch(launch, fill))
        }
    }

    /**
     * [WindowBackend.submit] 的无 Context 入口：契约接口不携带 Android 对象，
     * 因此单靠它无法发出广播，按「后端未就绪」返回；真正提交走 [submit] 的 Context 重载。
     */
    override fun submit(request: LaunchRequest): OpenResult {
        XLog.w("$TAG: submit(request) without context; use submit(context, request)")
        return OpenResult.UNAVAILABLE
    }

    /**
     * 带 Host Context 的提交入口：只有 app 进程能发出广播，因此 Context 必须由调用方给。
     *
     * 引擎在派发前就抛异常时是 [OpenResult.REJECTED]（调用方可安全退回原生）；
     * 派发过程中的异常由 [Engine] 自己翻译成 [OpenResult.FAILED_AFTER_DISPATCH]。
     * 这里不再捕获 Throwable 兜底，避免把「参数错误」误报成「已派发后失败」。
     */
    fun submit(context: Context?, request: LaunchRequest): OpenResult {
        if (context == null) return OpenResult.UNAVAILABLE
        val result = try {
            Engine.INSTANCE.submit(context, request)
        } catch (t: Throwable) {
            XLog.e("$TAG: submit threw for ${request.packageName}", t)
            OpenResult.FAILED_AFTER_DISPATCH
        }
        log(request, result)
        return result
    }

    /**
     * 引擎设置端口：从 app_settings 读一份不可变快照（见 WindowEngineSettings.snapshot）。
     * 契约上只暴露只读布尔/整型；调用方不需要知道背后是 SharedPreferences 或 corner 偏好。
     */
    fun settings(context: Context): BackendSettings =
        io.relimus.zflow.providers.WindowEngineSettings.snapshot(context)

    private fun log(request: LaunchRequest, result: OpenResult) {
        XLog.i("$TAG: ${request.source} pkg=${request.packageName} task=${request.taskId} mini=${request.isMini} -> $result")
        android.util.Log.i(
            "ZFlowMini",
            "open pkg=${request.packageName} task=${request.taskId} mini=${request.isMini} result=$result"
        )
    }
}
