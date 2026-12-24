package io.relimus.zflow.xposed.hook

import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

/**
 * 横屏落点提示框的独立悬浮窗宿主（Bug2）。
 *
 * 坐标链（修复前）：卡片拖动 MotionEvent.rawX/rawY 是显示坐标系
 * （原点为当前方向左上角，右上角触发区即 raw 大 x、小 y，命中
 * 判定一直是对的）；但提示框是 recents 根布局（DecorView）的
 * 子 View，普通 ViewGroup.LayoutParams、无 gravity，靠
 * target.x/y 在父容器坐标系里选角落。真机落点是相邻角而非
 * 对角：充电口在右侧横屏落左上角、充电口在左侧落右下角。
 * 这精确复现「提示框实际被摆在父容器右上角、没有做旋转
 * 补偿，合成器把父容器转 ±90° 后右上角转到相邻角」的模型
 * （见 DropTargetGeometryTest 的复现用例）；而「猜错 180°」
 * 模型预测两种横屏都落左下角，已被真机证伪。没做补偿的
 * 可能分支：各来源报告 0 且真实尺寸也是竖屏时有效旋转解为
 * ROTATION_0 走自然右上角，或父容器横屏尺寸走物理分支摆
 * 缓冲区右上角。7795738 把旋转来源扩到四个仍不生效，说明
 * 在 HyperOS recents 上下文里靠报告值选角这条路走不通。
 *
 * 修复后：横屏提示框挂到自己的 WindowManager 窗口，
 * gravity=TOP|RIGHT、x=右边距、y=上边距，由系统在显示坐标系
 * （与 raw 同系）锚定右上角，显示旋转到 90/270 任一侧都会
 * 重新锚定。落点不再经过父容器坐标系，也不需要知道旋转。
 * 窗口类型与轮盘悬浮窗相同（桌面进程持有
 * INTERNAL_SYSTEM_WINDOW，TYPE_SYSTEM_OVERLAY 已真机实测能
 * 挂上，失败再试 TYPE_APPLICATION_OVERLAY）；两种都失败时
 * 返回 false，调用方退回旧的父容器摆放，至少还有提示框。
 *
 * gravity 用 RIGHT 不用 END：END 随 RTL 布局方向翻到左上角，
 * 而触发区是物理右上角，与布局方向无关。
 */
internal object HintOverlayWindow {

    /** 已挂到悬浮窗的提示框 → 其 WindowManager（弱引用防泄漏）。 */
    private val hosted: MutableMap<View, WeakReference<WindowManager>> =
        Collections.synchronizedMap(WeakHashMap())

    /** 实际生效的窗口类型，仅用于诊断日志；-1 表示未挂上过。 */
    @Volatile
    var windowType: Int = -1
        private set

    fun isHosted(view: View): Boolean = hosted.containsKey(view)

    /**
     * 把提示框挂到右上角锚定的悬浮窗上。
     *
     * @return true 表示已挂上（之后用 [detach] 摘除）；
     *         false 表示两种窗口类型都失败，调用方走父容器兜底。
     */
    fun attach(
        view: View,
        sizePx: Int,
        marginRightPx: Int,
        marginTopPx: Int,
    ): Boolean {
        val windowManager = runCatching {
            view.context.getSystemService(WindowManager::class.java)
        }.getOrNull() ?: run {
            SwipeLogging.miniLog("hint overlay attach failed: no_window_manager")
            return false
        }

        for (type in intArrayOf(
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        )) {
            val params = buildParams(type, sizePx, marginRightPx, marginTopPx)
            val added = runCatching { windowManager.addView(view, params) }
            if (added.isSuccess) {
                hosted[view] = WeakReference(windowManager)
                windowType = type
                SwipeLogging.miniLog(
                    "hint overlay attached type=$type size=${sizePx}x$sizePx " +
                        "gravity=TOP|RIGHT x=$marginRightPx y=$marginTopPx " +
                        "flags=0x${params.flags.toString(16)}"
                )
                return true
            }
            SwipeLogging.miniLog(
                "hint overlay type=$type failed: " +
                    "${added.exceptionOrNull()?.javaClass?.simpleName}:" +
                    "${added.exceptionOrNull()?.message}"
            )
        }
        return false
    }

    /**
     * 确认悬浮窗参数仍是右上角锚定（尺寸/边距变化时更新布局）。
     * 旋转本身不需要处理：WindowManager 会按新显示方向重新锚定。
     */
    fun ensureAnchored(
        view: View,
        sizePx: Int,
        marginRightPx: Int,
        marginTopPx: Int,
    ) {
        val windowManager = hosted[view]?.get() ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        val gravity = Gravity.TOP or Gravity.RIGHT
        if (
            params.gravity == gravity &&
            params.x == marginRightPx &&
            params.y == marginTopPx &&
            params.width == sizePx &&
            params.height == sizePx
        ) {
            return
        }
        params.gravity = gravity
        params.x = marginRightPx
        params.y = marginTopPx
        params.width = sizePx
        params.height = sizePx
        runCatching { windowManager.updateViewLayout(view, params) }
            .onFailure {
                SwipeLogging.miniLog(
                    "hint overlay relayout failed: " +
                        "${it.javaClass.simpleName}:${it.message}"
                )
            }
    }

    /** 当前 LayoutParams 的诊断串；不是悬浮窗宿主时返回 "-"。 */
    fun paramsState(view: View): String {
        if (!isHosted(view)) return "-"
        val params = view.layoutParams as? WindowManager.LayoutParams
            ?: return "type=$windowType params=null"
        return "type=${params.type} gravity=0x${params.gravity.toString(16)} " +
            "xy=(${params.x},${params.y}) size=${params.width}x${params.height} " +
            "flags=0x${params.flags.toString(16)}"
    }

    /**
     * 从悬浮窗摘除提示框。
     *
     * @return true 表示该 View 确实由悬浮窗宿主（已摘除）；
     *         false 表示不是，调用方应走父容器摘除。
     */
    fun detach(view: View): Boolean {
        val windowManager = hosted.remove(view)?.get() ?: return false
        runCatching { windowManager.removeViewImmediate(view) }
        return true
    }

    /** 摘除全部悬浮窗提示框（热重载清理，避免窗口泄漏常驻屏幕）。 */
    fun detachAll() {
        val views = synchronized(hosted) { hosted.keys.toList() }
        views.forEach { detach(it) }
    }

    private fun buildParams(
        type: Int,
        sizePx: Int,
        marginRightPx: Int,
        marginTopPx: Int,
    ): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            sizePx,
            sizePx,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            // 与轮盘相同：RGBA_8888，避免 TRANSLUCENT 在部分 ROM 上整窗半透明。
            PixelFormat.RGBA_8888,
        ).apply {
            gravity = Gravity.TOP or Gravity.RIGHT
            // gravity=RIGHT 时 x 为距右边缘的内缩量，TOP 时 y 为距上边缘内缩量。
            x = marginRightPx
            y = marginTopPx
            alpha = 1f
            setTitle("ZFlowDropTarget")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                fitInsetsTypes = 0
            }
        }
}
