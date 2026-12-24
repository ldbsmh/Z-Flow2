package io.relimus.zflow.xposed.hook

import android.content.Context
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import io.relimus.zflow.gesture.DropTargetGeometry
import io.relimus.zflow.gesture.DropTargetRect

object LandscapeSwipeGestureHandler {

    /*
     * Bug2 坐标链（提示框落相邻角：充电口右→左上、充电口左→右下）：
     *
     * 输入侧一直是对的：MotionEvent.rawX/rawY 是显示坐标系，
     * 物理右上角即 raw 大 x、小 y，命中矩形按物理右上角直算，
     * 拖到右上角能触发。错的是视觉侧：提示框原是 recents 根布局
     * 的子 View，实际被摆在父容器右上角而没有旋转补偿（有效
     * 旋转解为 ROTATION_0，或横屏父容器物理分支摆缓冲区右上
     * 角），合成器把父容器转 ±90° 后右上角就转到相邻角——
     * 充电口右侧（映射 ROTATION_270）落左上、充电口左侧
     * （映射 ROTATION_90）落右下，与真机逐一吻合；「猜错
     * 180°」模型预测两种横屏都落左下，已被证伪。7795738 把
     * 旋转来源扩到四个仍不生效：recents 上下文里
     * context.display / windowConfiguration 是 recents 窗口
     * 自己的竖屏配置，DisplayManager / defaultDisplay 也可能
     * 报告 recents 强制的方向，靠报告值选角走不通。
     *
     * 现在横屏提示框挂独立悬浮窗（HintOverlayWindow），由
     * WindowManager 以 gravity=TOP|RIGHT 在显示坐标系锚定，
     * 摆放与命中都不再依赖旋转判定；本文件的旋转收集只保留
     * 给诊断日志对照、以及 overlay 挂载失败时父容器兜底摆放。
     */

    private val locationScreenRect = Rect()
    private val convertedScreenRect = Rect()
    private val naturalRect = Rect()

    @Volatile
    private var active = false

    @Volatile
    private var parentUsesNaturalCoordinates = false

    /** 各来源报告的旋转（按可信度排序），供兜底判定与诊断日志对照。 */
    @Volatile
    private var reportedRotations: List<Int> = emptyList()

    /** 各来源原值（带来源名），诊断日志里逐个对照，失败来源记 err。 */
    @Volatile
    private var reportedRotationSources: String = "-"

    @Volatile
    private var effectiveRotation =
        DropTargetGeometry.FALLBACK_LANDSCAPE_ROTATION

    /** 最近一次摆放用的边距；命中矩形按物理右上角直算时要用。 */
    @Volatile
    private var positionedMarginRight: Int? = null

    @Volatile
    private var positionedMarginTop: Int? = null

    @Volatile
    private var realScreenWidth = 0

    @Volatile
    private var realScreenHeight = 0

    @Volatile
    private var naturalWidth = 0

    @Volatile
    private var naturalHeight = 0

    /** 最近一次摆放的宿主状态（overlay 参数 / 父容器兜底），供诊断日志。 */
    @Volatile
    private var hostState: String = "-"

    /** 最近一次提示框实测屏幕位置（getLocationOnScreen），供诊断日志。 */
    @Volatile
    private var measuredLocation: String = "-"

    fun activate(context: Context) {
        active = true

        updateDisplayState(context)
        updateEffectiveRotation()

        clearHitRects()
    }

    fun reset() {
        active = false
        parentUsesNaturalCoordinates = false

        // 旋转/尺寸一并清掉，避免下一轮横屏沿用上一轮的坐标系判定。
        reportedRotations = emptyList()
        reportedRotationSources = "-"
        effectiveRotation =
            DropTargetGeometry.FALLBACK_LANDSCAPE_ROTATION
        positionedMarginRight = null
        positionedMarginTop = null
        realScreenWidth = 0
        realScreenHeight = 0
        naturalWidth = 0
        naturalHeight = 0
        hostState = "-"
        measuredLocation = "-"

        clearHitRects()
    }

    fun isActive(): Boolean = active

    /**
     * 当前显示是否横屏（按真实屏幕尺寸判定，不看应用名单）。
     *
     * 提示框形态不能只看横屏名单：屏幕已横屏但应用不在名单里时，
     * 若仍走竖屏定位，提示框会按竖屏坐标摆、命中也对不上 raw 坐标。
     * 顺带刷新旋转/尺寸状态，后续摆放直接复用。
     */
    fun isDisplayLandscape(context: Context): Boolean {
        updateDisplayState(context)
        updateEffectiveRotation()
        return realScreenWidth > realScreenHeight
    }

    fun debugState(): String {
        return buildString {
            append("active=")
            append(active)

            append(" parentNatural=")
            append(parentUsesNaturalCoordinates)

            append(" host=")
            append(hostState)

            append(" measuredLocation=")
            append(measuredLocation)

            append(" reportedRotations=")
            append(
                reportedRotations.joinToString(
                    prefix = "[",
                    postfix = "]"
                ) { rotationName(it) }
            )

            append(" rotationSources={")
            append(reportedRotationSources)
            append('}')

            append(" effectiveRotation=")
            append(rotationName(effectiveRotation))

            append(" realScreen=")
            append(realScreenWidth)
            append('x')
            append(realScreenHeight)

            append(" natural=")
            append(naturalWidth)
            append('x')
            append(naturalHeight)

            append(" locationRect=")
            append(locationScreenRect)

            append(" convertedRect=")
            append(convertedScreenRect)

            append(" naturalRect=")
            append(naturalRect)
        }
    }

    fun positionTopRight(
        target: View,
        parent: ViewGroup,
        marginRight: Int,
        marginTop: Int
    ) {
        if (!target.isAttachedToWindow) {
            return
        }

        updateDisplayState(target.context)
        updateEffectiveRotation()

        positionedMarginRight = marginRight
        positionedMarginTop = marginTop

        // 父容器尺寸只作诊断对照（横屏时它可能是竖屏自然尺寸），
        // overlay 路径的落点与它无关。
        naturalWidth = parent.width
        naturalHeight = parent.height

        if (HintOverlayWindow.isHosted(target)) {
            /*
             * 主路径：独立窗口 + gravity=TOP|RIGHT 系统锚定。
             * 这里只确认锚定参数、清掉父容器时代的平移，落点由
             * WindowManager 在显示坐标系决定，90/270 两侧都成立。
             */
            parentUsesNaturalCoordinates = false
            target.translationX = 0f
            target.translationY = 0f
            val sizePx = when {
                target.width > 0 -> target.width
                else ->
                    (target.layoutParams as? WindowManager.LayoutParams)
                        ?.width ?: 0
            }
            if (sizePx > 0) {
                HintOverlayWindow.ensureAnchored(
                    view = target,
                    sizePx = sizePx,
                    marginRightPx = marginRight,
                    marginTopPx = marginTop
                )
            }
            hostState = "overlay(${HintOverlayWindow.paramsState(target)})"
            updateHitRects(target)
            return
        }

        if (
            target.width <= 0 ||
            target.height <= 0 ||
            parent.width <= 0 ||
            parent.height <= 0
        ) {
            return
        }

        hostState = "parentFallback"

        /*
         * 兜底路径（overlay 挂载失败）：Quickstep 根布局仍然
         * 宽小于高，表示它继续使用竖屏自然坐标系，只能按
         * effectiveRotation 逆变换选角——这正是 Bug2 的旧链路，
         * 仅在悬浮窗不可用时退回，日志 host=parentFallback 可辨。
         */
        parentUsesNaturalCoordinates =
            parent.width < parent.height

        if (parentUsesNaturalCoordinates) {
            positionInNaturalCoordinates(
                target = target,
                parent = parent,
                marginRight = marginRight,
                marginTop = marginTop
            )
        } else {
            positionInPhysicalCoordinates(
                target = target,
                parent = parent,
                marginRight = marginRight,
                marginTop = marginTop
            )
        }

        updateHitRects(target)
    }

    private fun positionInPhysicalCoordinates(
        target: View,
        parent: ViewGroup,
        marginRight: Int,
        marginTop: Int
    ) {
        val visibleFrame = Rect()
        parent.getWindowVisibleDisplayFrame(visibleFrame)

        val parentLocation = IntArray(2)
        parent.getLocationOnScreen(parentLocation)

        val targetLocation = IntArray(2)
        target.getLocationOnScreen(targetLocation)

        val desiredScreenX = if (!visibleFrame.isEmpty) {
            visibleFrame.right -
                target.width -
                marginRight
        } else if (realScreenWidth > 0) {
            realScreenWidth -
                target.width -
                marginRight
        } else {
            parentLocation[0] +
                parent.width -
                target.width -
                marginRight
        }

        val desiredScreenY = if (!visibleFrame.isEmpty) {
            visibleFrame.top + marginTop
        } else {
            parentLocation[1] + marginTop
        }

        target.translationX +=
            (desiredScreenX - targetLocation[0]).toFloat()

        target.translationY +=
            (desiredScreenY - targetLocation[1]).toFloat()
    }

    private fun positionInNaturalCoordinates(
        target: View,
        parent: ViewGroup,
        marginRight: Int,
        marginTop: Int
    ) {
        target.translationX = 0f
        target.translationY = 0f

        naturalWidth = parent.width
        naturalHeight = parent.height

        /*
         * 按当前 effectiveRotation 把「物理右上角」换算回自然坐标系。
         * 几何在 gesture-core 的 DropTargetGeometry 里，四种旋转的
         * 摆放↔物理换算互逆性有单测覆盖；这里只负责把结果写到 View。
         * effectiveRotation 的来源见 updateDisplayState：多来源报告，
         * 不再在报告 ROTATION_0 时盲猜 270（Bug2 的左下角来源）。
         */
        val position =
            DropTargetGeometry.naturalTopRightPosition(
                rotation = effectiveRotation,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                targetWidth = target.width,
                targetHeight = target.height,
                marginRight = marginRight,
                marginTop = marginTop
            )

        target.x = position.x.toFloat()
        target.y = position.y.toFloat()
    }

    fun updateHitRects(
        view: View,
        extra: Int = dp(view, 32f)
    ) {
        if (
            !view.isAttachedToWindow ||
            view.width <= 0 ||
            view.height <= 0
        ) {
            clearHitRects()
            return
        }

        updateDisplayState(view.context)
        updateEffectiveRotation()

        val location = IntArray(2)
        view.getLocationOnScreen(location)
        measuredLocation = "(${location[0]},${location[1]})"

        if (HintOverlayWindow.isHosted(view)) {
            /*
             * overlay 窗口的实测屏幕位置与 raw 坐标同系（轮盘
             * 悬浮窗已用同一换算），命中区直接由实测位置扩出，
             * 与视觉落点永远重合。刚挂上还没布局时实测可能是
             * (0,0)（右上角不可能是原点），此时用锚定公式按
             * 当前方向显示宽算期望矩形兜底，MOVE/UP 时会再刷新。
             */
            parentUsesNaturalCoordinates = false
            val marginRight = positionedMarginRight
            val marginTop = positionedMarginTop
            val hitRect = if (
                location[0] == 0 && location[1] == 0 &&
                marginRight != null && marginTop != null &&
                realScreenWidth > 0
            ) {
                DropTargetGeometry.anchoredTopRightScreenRect(
                    displayWidth = realScreenWidth,
                    targetWidth = view.width,
                    targetHeight = view.height,
                    marginRight = marginRight,
                    marginTop = marginTop,
                    extra = extra
                )
            } else {
                DropTargetGeometry.hitRectAroundScreenLocation(
                    locationX = location[0],
                    locationY = location[1],
                    targetWidth = view.width,
                    targetHeight = view.height,
                    extra = extra
                )
            }
            locationScreenRect.set(
                hitRect.left,
                hitRect.top,
                hitRect.right,
                hitRect.bottom
            )
            convertedScreenRect.set(locationScreenRect)
            naturalRect.setEmpty()
            return
        }

        locationScreenRect.set(
            location[0] - extra,
            location[1] - extra,
            location[0] + view.width + extra,
            location[1] + view.height + extra
        )

        val parent =
            view.parent as? ViewGroup

        if (
            !parentUsesNaturalCoordinates ||
            parent == null ||
            parent.width <= 0 ||
            parent.height <= 0
        ) {
            naturalRect.setEmpty()
            convertedScreenRect.set(locationScreenRect)
            return
        }

        naturalWidth = parent.width
        naturalHeight = parent.height

        naturalRect.set(
            view.x.toInt() - extra,
            view.y.toInt() - extra,
            (view.x + view.width).toInt() + extra,
            (view.y + view.height).toInt() + extra
        )

        /*
         * 命中矩形直接按 raw 坐标系的物理右上角算（当前方向的物理
         * 尺寸 + 摆放边距），不把自然矩形按 effectiveRotation 换算：
         * 触发区位置因此不依赖旋转判定，手指拖到物理右上角必然命中，
         * 视觉位置则由摆放换算负责，两者不再互相掩盖误差。
         *
         * 还没摆放过（边距未知）时退回旧的自然→物理换算。
         */
        val marginRight = positionedMarginRight
        val marginTop = positionedMarginTop
        val hitRect = if (marginRight != null && marginTop != null) {
            val (physicalWidth, _) =
                DropTargetGeometry.physicalSize(
                    rotation = effectiveRotation,
                    naturalWidth = naturalWidth,
                    naturalHeight = naturalHeight,
                    realWidth = realScreenWidth,
                    realHeight = realScreenHeight
                )
            DropTargetGeometry.physicalTopRightHitRect(
                physicalWidth = physicalWidth,
                targetWidth = view.width,
                targetHeight = view.height,
                marginRight = marginRight,
                marginTop = marginTop,
                extra = extra
            )
        } else {
            DropTargetGeometry.naturalRectToPhysical(
                rotation = effectiveRotation,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                rect = DropTargetRect(
                    left = naturalRect.left,
                    top = naturalRect.top,
                    right = naturalRect.right,
                    bottom = naturalRect.bottom
                )
            )
        }
        convertedScreenRect.set(
            hitRect.left,
            hitRect.top,
            hitRect.right,
            hitRect.bottom
        )
    }

    fun isPointerInside(event: MotionEvent): Boolean {
        if (!active) {
            return false
        }

        /*
         * 单一坐标系命中，不取并集：
         *
         * MotionEvent.rawX/rawY 是显示坐标。overlay 宿主时命中矩形
         * 由提示框实测屏幕位置扩出（locationScreenRect，与 raw 同系）；
         * 只有父容器兜底且父容器用自然坐标系时，才用按物理右上角
         * 直算的 convertedScreenRect。
         *
         * 以前把 location/converted/natural 三个矩形分别与 raw、local、
         * 换算后的坐标取并集，镜像角落也会误命中（手指在左下角却判定
         * 落在右上角提示框内）。local 坐标的原点取决于接收事件的 View，
         * 不是屏幕坐标，一并弃用。
         */
        val hitRect = if (parentUsesNaturalCoordinates) {
            convertedScreenRect
        } else {
            locationScreenRect
        }
        return contains(hitRect, event.rawX, event.rawY)
    }

    private fun updateEffectiveRotation() {
        // 判定规则在 gesture-core：任一来源报告明确旋转就用它，
        // 全部报告 ROTATION_0 时才按真实尺寸回退（横屏猜 270）。
        effectiveRotation =
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = reportedRotations,
                realWidth = realScreenWidth,
                realHeight = realScreenHeight
            )
    }

    @Suppress("DEPRECATION")
    private fun updateDisplayState(context: Context) {
        /*
         * 从多个来源收集旋转原值，按可信度排序并带来源名记录。
         * 现在只用于诊断对照与 overlay 失败时的兜底摆放：
         * 真机已证明这些来源在 recents 上下文里可能一致地与
         * 合成映射不符（Bug2），主路径落点不再依赖它们。
         * 全部来源都失败时保留上次结果。
         */
        val rotations = mutableListOf<Int>()
        val sources = mutableListOf<String>()
        var metricsWidth = 0
        var metricsHeight = 0

        fun record(name: String, block: () -> Int?) {
            val rotation = runCatching(block).getOrNull()
            if (rotation != null) {
                rotations.add(rotation)
                sources.add("$name=${rotationName(rotation)}")
            } else {
                sources.add("$name=err")
            }
        }

        // 1) DisplayManager 的默认显示：系统侧的显示状态。
        record("displayManager") {
            val displayManager =
                context.getSystemService(DisplayManager::class.java)
            val display =
                displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?: return@record null
            val metrics = DisplayMetrics()
            display.getRealMetrics(metrics)
            metricsWidth = metrics.widthPixels
            metricsHeight = metrics.heightPixels
            display.rotation
        }

        // 2) 当前 Context 关联的 Display（recents 窗口自己的配置）。
        record("contextDisplay") {
            context.display.rotation
        }

        // 3) 旧来源 WindowManager.defaultDisplay（保留兼容与尺寸兜底）。
        record("wmDefaultDisplay") {
            val windowManager =
                context.getSystemService(
                    Context.WINDOW_SERVICE
                ) as WindowManager
            if (metricsWidth <= 0 || metricsHeight <= 0) {
                val metrics = DisplayMetrics()
                windowManager.defaultDisplay.getRealMetrics(metrics)
                metricsWidth = metrics.widthPixels
                metricsHeight = metrics.heightPixels
            }
            windowManager.defaultDisplay.rotation
        }

        // 4) 窗口配置里的旋转（隐藏 API，反射读取；失败记 err）。
        record("windowConfiguration") {
            val configuration = context.resources.configuration
            val windowConfiguration = configuration.javaClass
                .getField("windowConfiguration")
                .get(configuration)
            windowConfiguration?.javaClass
                ?.getMethod("getRotation")
                ?.invoke(windowConfiguration) as? Int
        }

        if (rotations.isNotEmpty()) {
            reportedRotations = rotations
        }
        reportedRotationSources = sources.joinToString(" ")
        if (metricsWidth > 0 && metricsHeight > 0) {
            realScreenWidth = metricsWidth
            realScreenHeight = metricsHeight
        }
    }

    private fun clearHitRects() {
        locationScreenRect.setEmpty()
        convertedScreenRect.setEmpty()
        naturalRect.setEmpty()
    }

    private fun contains(
        rect: Rect,
        x: Float,
        y: Float
    ): Boolean {
        if (
            rect.isEmpty ||
            !x.isFinite() ||
            !y.isFinite()
        ) {
            return false
        }

        return rect.contains(
            x.toInt(),
            y.toInt()
        )
    }

    private fun rotationName(rotation: Int): String {
        return when (rotation) {
            Surface.ROTATION_0 ->
                "ROTATION_0"

            Surface.ROTATION_90 ->
                "ROTATION_90"

            Surface.ROTATION_180 ->
                "ROTATION_180"

            Surface.ROTATION_270 ->
                "ROTATION_270"

            else ->
                "UNKNOWN($rotation)"
        }
    }

    private fun dp(
        view: View,
        value: Float
    ): Int {
        return (
            value *
                view.resources.displayMetrics.density +
                0.5f
            ).toInt()
    }
}
