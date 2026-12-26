package io.relimus.zflow.broadcast

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.service.ForegroundService
import io.relimus.zflow.service.KeepAliveService

/**
 * 开机恢复侧边栏保活：仅侧边栏已打开且保活模式为前台服务时才启动。
 * 侧边栏关闭时不保活，核心功能靠静态接收器/Provider 冷启动。
 *
 * @author sunshine
 * @date 2021/3/8
 */
class BootBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val sp = context.getSharedPreferences(ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)
        if (intent.action == action_boot) {
            val shouldRun = io.relimus.zflow.utils.PermissionGate
                .shouldRunForegroundKeepAlive(
                    sidebarEnabled = sp.getBoolean("show_floating", false),
                    foregroundMode = sp.getInt(
                        "service_type",
                        KeepAliveService.SERVICE_TYPE,
                    ) == ForegroundService.SERVICE_TYPE,
                )
            if (shouldRun)
                context.startForegroundService(Intent(context, ForegroundService::class.java))
        }
    }

    companion object {
        const val action_boot = "android.intent.action.BOOT_COMPLETED"
    }
}
