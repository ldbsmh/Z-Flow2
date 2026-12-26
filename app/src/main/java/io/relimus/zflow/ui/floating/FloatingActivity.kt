package io.relimus.zflow.ui.floating

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.edit
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.service.ForegroundService
import io.relimus.zflow.service.KeepAliveService
import io.relimus.zflow.utils.PermissionUtils

/**
 * 通过活动打开侧边栏应用选择（快捷磁贴 / 前台通知 / ASSIST 入口）。
 *
 * 这是侧边栏功能：侧边栏关闭时不打开、不启动保活服务，提示先在
 * 设置中打开侧边栏；打开时才按保活模式检查权限。
 */
class FloatingActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 本页的职责是「翻转一次开关就 finish」：重建（旋转/进程恢复）时
        // savedInstanceState 非空说明已经翻转过，再翻一次会把开关翻回去。
        if (savedInstanceState != null) {
            finish()
            return
        }
        setContentView(R.layout.activity_floating)

        val sp = getSharedPreferences(ZFlow.APP_SETTINGS_NAME, MODE_PRIVATE)
        if (!sp.getBoolean("show_floating", false)) {
            Toast.makeText(this, getString(R.string.sidebar_not_enabled), Toast.LENGTH_SHORT)
                .show()
            finish()
            return
        }
        when (sp.getInt("service_type", KeepAliveService.SERVICE_TYPE)) {
            KeepAliveService.SERVICE_TYPE -> {
                if (PermissionUtils.isAccessibilitySettingsOn(this)) {
                    sp.edit {
                        putBoolean(
                            "to_show_floating",
                            !sp.getBoolean("to_show_floating", false)
                        )
                    }
                } else {
                    Toast.makeText(
                        this,
                        getString(R.string.sidebar_requires_accessibility),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            ForegroundService.SERVICE_TYPE -> {
                // 先写开关再启动服务：startForegroundService 是异步的，立刻读
                // isRunning 必为 false；服务起来后按 to_show_floating 自行显示
                sp.edit {putBoolean("to_show_floating", !sp.getBoolean("to_show_floating", false))}
                if (!ForegroundService.isRunning) {
                    startForegroundService(Intent(this, ForegroundService::class.java))
                }
            }
        }

        finish()
    }
}