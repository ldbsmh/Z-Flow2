package io.relimus.zflow.service

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.utils.PermissionGate
import io.relimus.zflow.utils.cast

/**
 * 侧边栏的无障碍保活。
 *
 * 悬浮按钮 / 应用选择浮层的全部逻辑已移至 [FloatingWindowController]，
 * 本类只负责：无障碍服务生命周期、1x1 保活层、以及配置变更时
 * 在无障碍模式与前台服务模式之间切换。
 *
 * 保活只服务侧边栏：侧边栏关闭或保活模式不是无障碍时，即使系统
 * 无障碍开关开着、服务已连接，也不 attach 侧边栏、不挂保活层，
 * 核心功能不依赖本服务。关闭侧边栏不 disableSelf——不替用户关
 * 系统无障碍开关，用户重新打开侧边栏时服务可直接恢复保活。
 */
@SuppressLint("AccessibilityPolicy")
class KeepAliveService : AccessibilityService(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var sp: SharedPreferences
    private lateinit var windowManager: WindowManager
    private var floatingController: FloatingWindowController? = null
    private var listenerRegistered = false

    // 无障碍 1x1 保活 View
    private var aliveView: View? = null

    // 启动状态
    private var connected = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private val connectTimeoutRunnable = Runnable {
        // 侧边栏关闭 / 非无障碍模式时本就不保活，连接慢不提示。
        if (!connected && shouldKeepAlive()) {
            Toast.makeText(
                this,
                getString(R.string.accessibility_start_timeout),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        isServiceRunning = false
        connected = false
        sp = getSharedPreferences(ZFlow.APP_SETTINGS_NAME, MODE_PRIVATE)
        mainHandler.postDelayed(connectTimeoutRunnable, 3000)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()

        connected = true
        isServiceRunning = true
        instance = this
        mainHandler.removeCallbacks(connectTimeoutRunnable)

        if (!listenerRegistered) {
            sp.registerOnSharedPreferenceChangeListener(this)
            listenerRegistered = true
        }
        windowManager = getSystemService(WINDOW_SERVICE).cast()

        // 广播接收统一走 manifest 静态 FreeformRequestReceiver（冷/热启动都可达），
        // 这里不再动态注册，避免与服务间重复注册导致的投递竞争。
        applyKeepAliveState(announce = true)
    }

    /** 是否应保活：侧边栏已打开且保活模式为无障碍。 */
    private fun shouldKeepAlive(): Boolean =
        PermissionGate.shouldRunAccessibilityKeepAlive(
            sidebarEnabled = sp.getBoolean("show_floating", false),
            accessibilityMode = sp.getInt("service_type", SERVICE_TYPE) == SERVICE_TYPE,
        )

    /**
     * 按当前配置 attach / detach 侧边栏与保活层。
     * 侧边栏关闭或模式不是无障碍时保持最小化：不挂层、不 attach，
     * 也不覆盖用户选择的保活模式。
     */
    private fun applyKeepAliveState(announce: Boolean = false) {
        if (!connected) return
        if (shouldKeepAlive()) {
            stopService(Intent(this, ForegroundService::class.java))
            addAliveOverlayView()
            val controller = floatingController
                ?: FloatingWindowController(this).also { floatingController = it }
            controller.attach()
            if (announce) {
                Toast.makeText(this, getString(R.string.accessibility_start), Toast.LENGTH_SHORT)
                    .show()
            }
        } else {
            floatingController?.detach()
            removeAliveOverlayView()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        // 当前仅用于保活和悬浮功能，不处理具体无障碍事件
    }

    override fun onInterrupt() {
        // no-op
    }

    override fun onDestroy() {
        super.onDestroy()

        connected = false
        isServiceRunning = false
        instance = null
        mainHandler.removeCallbacks(connectTimeoutRunnable)

        floatingController?.detach()
        floatingController = null
        removeAliveOverlayView()

        if (listenerRegistered) {
            runCatching { sp.unregisterOnSharedPreferenceChangeListener(this) }
            listenerRegistered = false
        }
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        // 侧边栏开关与保活模式决定是否保活；其余悬浮窗 key 由
        // FloatingWindowController 自行监听。
        if (key == "show_floating" || key == "service_type") {
            applyKeepAliveState()
        }
    }

    /**
     * 添加 1x1 无障碍保活层
     */
    private fun addAliveOverlayView() {
        removeAliveOverlayView()

        val tempView = View(this)
        val lp = WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
            gravity = Gravity.START or Gravity.TOP
            width = 1
            height = 1
            packageName = this@KeepAliveService.packageName
        }

        try {
            windowManager.addView(tempView, lp)
            aliveView = tempView
        } catch (_: Throwable) {
            aliveView = null
            Toast.makeText(
                this,
                getString(R.string.accessibility_keep_alive_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * 移除 1x1 无障碍保活层
     */
    private fun removeAliveOverlayView() {
        try {
            aliveView?.let { windowManager.removeView(it) }
        } catch (_: Throwable) {
        }
        aliveView = null
    }

    companion object {
        const val SERVICE_TYPE = 0

        @Volatile
        var instance: KeepAliveService? = null
            private set

        @Volatile
        var isServiceRunning = false
            private set
    }
}
