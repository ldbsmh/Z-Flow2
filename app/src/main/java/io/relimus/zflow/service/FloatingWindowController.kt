package io.relimus.zflow.service

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import io.relimus.zflow.R
import io.relimus.zflow.ui.floating.ChooseAppFloatingView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 侧边悬浮按钮 + 应用选择浮层的全部 UI 逻辑。
 *
 * 原先 KeepAliveService（无障碍）和 ForegroundService（前台服务）
 * 各自维护了一份逐行雷同的实现，行为已出现细微分歧。
 * 现在两个 Service 只负责保活方式本身，悬浮窗相关状态与手势统一到这里。
 *
 * 使用方需在 onServiceConnected / onCreate 中调用 [attach]，
 * 在 onDestroy 中调用 [detach]。
 *
 * ## 失败恢复
 * [attach] 是事务式的：中途任何一步失败都会回滚已注册的监听、已添加的
 * View 和全部状态标记，[attached] 保持 false，下次调用 [attach] 可重试，
 * 不会因为半成品状态永久失效。[detach] 同样可从任意中间状态调用并幂等，
 * 且会清掉全部状态残留（包括「选择浮层正在显示」标记），保证重新 attach
 * 后按钮能再次显示。
 */
class FloatingWindowController(
    private val context: Context,
    private val onTapFloating: (() -> Unit)? = null
) : SharedPreferences.OnSharedPreferenceChangeListener,
    View.OnTouchListener,
    GestureDetector.OnGestureListener,
    ChooseAppFloatingView.OnWindowRemoveCallback {

    private companion object {
        const val TAG = "FloatingWindow"
    }

    private val sp: SharedPreferences =
        context.getSharedPreferences(io.relimus.zflow.app.ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)

    private lateinit var windowManager: WindowManager
    private lateinit var windowLayoutParams: WindowManager.LayoutParams
    private lateinit var gestureDetector: GestureDetector
    private lateinit var displayManager: DisplayManager
    private lateinit var defaultDisplay: Display

    // 可空而非 lateinit：attach 部分失败 / detach 后这些引用必须能被安全清理与判空，
    // 否则回滚路径自己就会抛 UninitializedPropertyAccessException。
    private var floatView: View? = null
    private var chooseAppFloatingView: ChooseAppFloatingView? = null

    private var config = FloatingConfig(-1, 0, 0, 1f)
    private var isShowingFloating = false
    private var isShowingChooseApp = false
    private val touchTracker = FloatingTouchTracker()
    private val overlayPromptGate = OverlayPromptGate()
    private var screenWidth = 0
    private var screenHeight = 0
    private var screenRotation = 0
    private var displayRotation = Surface.ROTATION_0
    private var attached = false
    private var spListenerRegistered = false
    private var displayListenerRegistered = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}

        override fun onDisplayChanged(displayId: Int) {
            if (!attached) return
            if (displayId != Display.DEFAULT_DISPLAY) return
            val newRotation = defaultDisplay.rotation
            if (newRotation == displayRotation) return
            displayRotation = newRotation

            val tempRotation = if (
                displayRotation == Surface.ROTATION_0 ||
                displayRotation == Surface.ROTATION_180
            ) {
                Configuration.ORIENTATION_PORTRAIT
            } else {
                Configuration.ORIENTATION_LANDSCAPE
            }

            if (tempRotation == screenRotation) return
            screenRotation = tempRotation
            updateScreenSize()
            removeFloating()
            initConfig()
            runCatching { chooseAppFloatingView?.onScreenRotationChanged(screenRotation) }
                .onFailure { Log.w(TAG, "choose-app rotation callback failed", it) }
        }
    }

    /**
     * 建立悬浮窗。失败时回滚全部已完成步骤并保持未 attach 状态，
     * 调用方（Service 重连 / 再次 onCreate）可直接重试；不抛异常，
     * 避免保活 Service 因悬浮窗问题崩溃。
     */
    fun attach() {
        if (attached) return
        try {
            displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            defaultDisplay = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
                ?: throw IllegalStateException("default display unavailable")

            windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            windowLayoutParams = WindowManager.LayoutParams()
            gestureDetector = GestureDetector(context, this)

            screenWidth = context.resources.displayMetrics.widthPixels
            screenHeight = context.resources.displayMetrics.heightPixels
            screenRotation = context.resources.configuration.orientation
            displayRotation = defaultDisplay.rotation

            config = getFloatingConfig()
            // 重新 attach 时重建视图（上一次 detach 已经 release，不能复用）
            chooseAppFloatingView = ChooseAppFloatingView(context, config.positionX, this)

            // 监听最后注册：回调里会碰 chooseAppFloatingView 等字段，
            // 注册时它们必须已经就绪。
            displayManager.registerDisplayListener(displayListener, null)
            displayListenerRegistered = true
            sp.registerOnSharedPreferenceChangeListener(this)
            spListenerRegistered = true

            attached = true
            initConfig()
        } catch (t: Throwable) {
            Log.e(TAG, "attach failed, rolled back; next attach may retry", t)
            detach()
        }
    }

    /**
     * 拆除悬浮窗并清掉全部状态残留。可从 attach 失败的中间状态调用，幂等。
     * 清理后重新 [attach] 时按钮可正常再显示（尤其 isShowingChooseApp
     * 不能残留为 true，否则 initConfig 永远跳过显示按钮）。
     */
    fun detach() {
        // 先置 false，挡住注销竞态中迟到的监听回调复活窗口。
        attached = false

        removeFloating()
        isShowingChooseApp = false
        touchTracker.reset()
        overlayPromptGate.reset()
        config = FloatingConfig(-1, 0, 0, 1f)
        screenWidth = 0
        screenHeight = 0
        screenRotation = 0
        displayRotation = Surface.ROTATION_0

        // 释放悬浮视图：取消其内部协程并删除窗口，避免 detach 后仍有任务操作 View
        val chooseView = chooseAppFloatingView
        chooseAppFloatingView = null
        if (chooseView != null) {
            runCatching { chooseView.release() }
                .onFailure { Log.w(TAG, "choose-app release failed", it) }
        }
        if (displayListenerRegistered) {
            displayListenerRegistered = false
            runCatching { displayManager.unregisterDisplayListener(displayListener) }
                .onFailure { Log.w(TAG, "unregister display listener failed", it) }
        }
        if (spListenerRegistered) {
            spListenerRegistered = false
            runCatching { sp.unregisterOnSharedPreferenceChangeListener(this) }
                .onFailure { Log.w(TAG, "unregister sp listener failed", it) }
        }
    }

    private fun updateScreenSize() {
        val metrics = context.resources.displayMetrics
        if (screenRotation == Configuration.ORIENTATION_PORTRAIT) {
            screenHeight = max(metrics.widthPixels, metrics.heightPixels)
            screenWidth = min(metrics.widthPixels, metrics.heightPixels)
        } else {
            screenWidth = max(metrics.widthPixels, metrics.heightPixels)
            screenHeight = min(metrics.widthPixels, metrics.heightPixels)
        }
    }

    // ---- SharedPreferences ----

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        if (!attached) return
        when (key) {
            "show_floating" -> {
                if (getBooleanSp(key) && !isShowingFloating && !isShowingChooseApp) {
                    // 用户在设置里主动打开开关：允许再提示一次悬浮窗权限。
                    overlayPromptGate.reset()
                    initConfig()
                } else {
                    removeFloating()
                }
            }

            "floating_position_x" -> {
                removeFloating()
                initConfig()
                chooseAppFloatingView?.showPositionX = config.positionX
            }

            // Activity 传来的打开小窗监听
            "to_show_floating" -> {
                if (!isShowingChooseApp) {
                    val chooseView = chooseAppFloatingView ?: return
                    if (!Settings.canDrawOverlays(context)) {
                        // 没权限时浮层加不上窗口、移除回调也不会来，
                        // 若仍置 isShowingChooseApp=true 按钮将永不恢复。
                        promptOverlayPermissionOnce()
                        return
                    }
                    removeFloating()
                    isShowingChooseApp = true
                    chooseView.showFloatingView()
                }
            }

            "floating_alpha" -> {
                config.alpha = getIntSp("floating_alpha", 10) / 10f
                val view = floatView
                if (isShowingFloating && view != null) {
                    runCatching {
                        windowManager.updateViewLayout(
                            view,
                            windowLayoutParams.apply { alpha = config.alpha }
                        )
                    }.onFailure { Log.w(TAG, "update floating alpha failed", it) }
                }
            }
        }
    }

    private fun getBooleanSp(key: String): Boolean = sp.getBoolean(key, false)
    private fun getIntSp(key: String, default: Int): Int = sp.getInt(key, default)
    private fun setIntSp(key: String, value: Int) = sp.edit { putInt(key, value) }

    // ---- 悬浮按钮 ----

    private fun initConfig() {
        config = getFloatingConfig()
        if (getBooleanSp("show_floating") && !isShowingFloating && !isShowingChooseApp) {
            showFloating()
        }
    }

    private fun getFloatingConfig() = FloatingConfig(
        getIntSp("floating_position_x", -1),
        getIntSp("floating_position_portrait_y", 0),
        getIntSp("floating_position_landscape_y", 0),
        getIntSp("floating_alpha", 10) / 10f
    )

    /**
     * 显示悬浮按钮。任何失败（无权限、inflate 失败、addView 被系统拒绝）
     * 都只记日志并保持 isShowingFloating=false，下次触发可重试，不抛异常。
     */
    private fun showFloating() {
        if (!attached || isShowingFloating) return

        if (!Settings.canDrawOverlays(context)) {
            promptOverlayPermissionOnce()
            return
        }

        val view = try {
            val inflated = if (config.positionX == 1) {
                LayoutInflater.from(context)
                    .inflate(R.layout.view_floating_button_right, FrameLayout(context), false)
            } else {
                LayoutInflater.from(context)
                    .inflate(R.layout.view_floating_button_left, FrameLayout(context), false)
            }
            inflated.findViewById<View>(R.id.root).setOnTouchListener(this)
            inflated
        } catch (t: Throwable) {
            Log.e(TAG, "inflate floating button failed", t)
            return
        }

        val buttonWidth = context.resources.getDimension(R.dimen.floating_button_width).toInt()
        val buttonHeight = context.resources.getDimension(R.dimen.floating_button_height).toInt()

        try {
            windowManager.addView(view, windowLayoutParams.apply {
                x = (screenWidth - buttonWidth) / 2 * config.positionX
                y = if (screenRotation == Configuration.ORIENTATION_PORTRAIT) {
                    config.positionPortraitY
                } else {
                    config.positionLandscapeY
                }
                width = buttonWidth
                height = buttonHeight
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.TRANSLUCENT
                flags = flags or
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                windowAnimations = android.R.style.Animation_Dialog
                alpha = config.alpha
            })
        } catch (t: Throwable) {
            // 权限在检查与 addView 之间被撤销、token 失效等都会走到这里。
            // 回滚可能已部分添加的 View，状态保持未显示以便下次重试。
            Log.e(TAG, "add floating button failed", t)
            runCatching { windowManager.removeViewImmediate(view) }
            if (!Settings.canDrawOverlays(context)) promptOverlayPermissionOnce()
            return
        }

        floatView = view
        isShowingFloating = true
    }

    /**
     * 无悬浮窗权限时提示并跳系统设置页，但每个 attach 周期只做一次：
     * 旋转、浮层关闭等自动重显路径不能反复把用户拽进设置页。
     * 用户主动在设置里重新打开开关（或重新 attach）后才允许再提示。
     */
    private fun promptOverlayPermissionOnce() {
        if (!overlayPromptGate.tryAcquire()) {
            Log.w(TAG, "overlay permission missing; prompt already shown this session")
            return
        }
        runCatching {
            Toast.makeText(
                context,
                context.getString(R.string.request_overlay_permission),
                Toast.LENGTH_LONG
            ).show()
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri()
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Log.w(TAG, "open overlay permission settings failed", it)
            runCatching {
                Toast.makeText(
                    context,
                    context.getString(R.string.request_overlay_permission_fail),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun removeFloating() {
        val view = floatView
        floatView = null
        isShowingFloating = false
        touchTracker.reset()
        if (view != null && ::windowManager.isInitialized) {
            runCatching { windowManager.removeViewImmediate(view) }
                .onFailure { Log.w(TAG, "remove floating button failed", it) }
        }
    }

    // ---- 手势 ----

    private fun handleMove(dy: Float) {
        val view = floatView ?: return
        if (!isShowingFloating) return
        if (screenRotation == Configuration.ORIENTATION_PORTRAIT) {
            config.positionPortraitY = max(
                screenHeight / -2,
                min(screenHeight / 2, config.positionPortraitY + dy.roundToInt())
            )
        } else {
            config.positionLandscapeY = max(
                screenHeight / -2,
                min(screenHeight / 2, config.positionLandscapeY + dy.roundToInt())
            )
        }

        runCatching {
            windowManager.updateViewLayout(
                view,
                windowLayoutParams.apply {
                    y = max(screenHeight / -2, min(screenHeight / 2, y + dy.roundToInt()))
                }
            )
        }.onFailure {
            // 拖拽途中窗口被旋转/detach 摘掉时 updateViewLayout 会抛；
            // 结束本次拖拽而不是让异常冒泡到输入分发。
            Log.w(TAG, "move floating button failed, end drag", it)
            touchTracker.reset()
        }
    }

    private fun persistFloatingPosition() {
        if (screenRotation == Configuration.ORIENTATION_PORTRAIT) {
            setIntSp("floating_position_portrait_y", config.positionPortraitY)
        } else {
            setIntSp("floating_position_landscape_y", config.positionLandscapeY)
        }
    }

    override fun onTouch(v: View, event: MotionEvent): Boolean {
        if (!attached) return false
        // GestureDetector 自己会处理 ACTION_CANCEL 并放弃待定的 tap，
        // 因此取消不会误触发 onSingleTapUp。
        gestureDetector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> touchTracker.onDown(event.rawY)

            MotionEvent.ACTION_MOVE -> {
                touchTracker.onMove(event.rawY)?.let { dy -> handleMove(dy) }
            }

            MotionEvent.ACTION_UP -> {
                when (touchTracker.onUp()) {
                    FloatingTouchTracker.End.PERSIST_POSITION -> persistFloatingPosition()
                    FloatingTouchTracker.End.CLICK -> v.performClick()
                    FloatingTouchTracker.End.NONE -> Unit
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                // 系统中断手势（来电、窗口被摘、多指接管等）：重置拖拽/按下态，
                // 绝不触发点击。已拖到的位置照常落盘，避免下次显示跳回旧位置。
                if (touchTracker.onCancel() == FloatingTouchTracker.End.PERSIST_POSITION) {
                    persistFloatingPosition()
                }
            }
        }
        return true
    }

    override fun onDown(e: MotionEvent) = false
    override fun onShowPress(e: MotionEvent) {}
    override fun onLongPress(e: MotionEvent) {}
    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float) = false

    override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        touchTracker.onScroll()
        return false
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (!attached) return false
        val chooseView = chooseAppFloatingView ?: return false
        onTapFloating?.invoke()
        chooseView.showFloatingView()
        removeFloating()
        isShowingChooseApp = true
        return false
    }

    override fun onChooseAppWindowRemove() {
        isShowingChooseApp = false
        // detach 后迟到的移除回调不能把按钮复活。
        if (!attached) return
        if (getBooleanSp("show_floating") && !isShowingFloating) {
            showFloating()
        }
    }

    data class FloatingConfig(
        // 垂直按钮横坐标，-1左，1右
        var positionX: Int,
        // 竖屏状态悬浮按钮纵坐标
        var positionPortraitY: Int,
        var positionLandscapeY: Int,
        // 侧边栏透明度
        var alpha: Float
    )
}

/**
 * 悬浮窗权限提示节流：每个周期只放行一次，[reset] 后可再提示。
 * 纯逻辑，可单测。
 */
internal class OverlayPromptGate {
    private var shown = false

    /** @return true 表示本次可以提示（并占用本周期名额）。 */
    fun tryAcquire(): Boolean {
        if (shown) return false
        shown = true
        return true
    }

    fun reset() {
        shown = false
    }
}

/**
 * 悬浮按钮触摸状态机：按下 →（滚动拖拽）→ 抬起/取消。
 * 纯逻辑，可单测；尤其保证 ACTION_CANCEL 只重置状态、永不产生点击。
 */
internal class FloatingTouchTracker {

    enum class End { CLICK, PERSIST_POSITION, NONE }

    var scrolling: Boolean = false
        private set
    private var lastY = -1f
    private var down = false

    fun onDown(y: Float) {
        down = true
        scrolling = false
        lastY = y
    }

    fun onScroll() {
        if (down) scrolling = true
    }

    /** @return 本次移动的 dy（仅拖拽中），非拖拽返回 null。 */
    fun onMove(y: Float): Float? {
        if (!down || !scrolling) return null
        val dy = y - lastY
        lastY = y
        return dy
    }

    fun onUp(): End {
        if (!down) return End.NONE
        val end = if (scrolling) End.PERSIST_POSITION else End.CLICK
        reset()
        return end
    }

    /** 取消：拖拽中则落盘当前位置，否则什么都不做；永不点击。 */
    fun onCancel(): End {
        if (!down) return End.NONE
        val end = if (scrolling) End.PERSIST_POSITION else End.NONE
        reset()
        return end
    }

    fun reset() {
        down = false
        scrolling = false
        lastY = -1f
    }
}
