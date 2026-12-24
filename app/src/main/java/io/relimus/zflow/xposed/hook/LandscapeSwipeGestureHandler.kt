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
     * 当前设备的 Quickstep 在横屏时某个来源仍可能报告 ROTATION_0，
     * 以前只看 WindowManager.defaultDisplay.rotation 一个来源，
     * 报告 0 就盲猜 ROTATION_270；手机转到另一侧横屏（实际
     * ROTATION_90）时猜错 180°，提示框落到物理左下角（Bug2）。
     *
     * 现在从多个来源收集报告旋转，任一来源报告了明确的非零旋转
     * 就以它为准（见 DropTargetGeometry.resolveEffectiveRotation），
     * 全部报告 0 时才回退到实测的 ROTATION_270。
     */

    private val locationScreenRect = Rect()
    private val convertedScreenRect = Rect()
    private val naturalRect = Rect()

    @Volatile
    private var active = false

    @Volatile
    private var parentUsesNaturalCoordinates = false

    /** 各来源报告的旋转（按可信度排序），供判定与诊断日志对照。 */
    @Volatile
    private var reportedRotations: List<Int> = emptyList()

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
        effectiveRotation =
            DropTargetGeometry.FALLBACK_LANDSCAPE_ROTATION
        positionedMarginRight = null
        positionedMarginTop = null
        realScreenWidth = 0
        realScreenHeight = 0
        naturalWidth = 0
        naturalHeight = 0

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

            append(" reportedRotations=")
            append(
                reportedRotations.joinToString(
                    prefix = "[",
                    postfix = "]"
                ) { rotationName(it) }
            )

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
        if (
            !target.isAttachedToWindow ||
            target.width <= 0 ||
            target.height <= 0 ||
            parent.width <= 0 ||
            parent.height <= 0
        ) {
            return
        }

        updateDisplayState(target.context)
        updateEffectiveRotation()

        positionedMarginRight = marginRight
        positionedMarginTop = marginTop

        naturalWidth = parent.width
        naturalHeight = parent.height

        /*
         * 横屏名单应用中，如果 Quickstep 根布局仍然宽小于高，
         * 表示它继续使用竖屏自然坐标系。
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
         * MotionEvent.rawX/rawY 是物理屏幕坐标。父容器用自然坐标系时，
         * 唯一可信的命中矩形是按物理右上角直算的 convertedScreenRect
         * （raw 坐标 + 当前方向物理尺寸）；父容器已是物理坐标系时用
         * getLocationOnScreen 的 locationScreenRect。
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
         * 从多个来源收集旋转，按可信度排序。单个来源在横屏下报告
         * ROTATION_0 是已知怪癖（Bug2），不能让它盖掉其他来源的
         * 明确报告；全部来源都失败时保留上次结果。
         */
        val rotations = mutableListOf<Int>()
        var metricsWidth = 0
        var metricsHeight = 0

        // 1) DisplayManager 的默认显示：系统侧的显示状态。
        runCatching {
            val displayManager =
                context.getSystemService(DisplayManager::class.java)
            val display =
                displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
            if (display != null) {
                rotations.add(display.rotation)
                val metrics = DisplayMetrics()
                display.getRealMetrics(metrics)
                metricsWidth = metrics.widthPixels
                metricsHeight = metrics.heightPixels
            }
        }

        // 2) 当前 Context 关联的 Display。
        runCatching {
            rotations.add(context.display.rotation)
        }

        // 3) 旧来源 WindowManager.defaultDisplay（保留兼容与尺寸兜底）。
        runCatching {
            val windowManager =
                context.getSystemService(
                    Context.WINDOW_SERVICE
                ) as WindowManager
            rotations.add(windowManager.defaultDisplay.rotation)
            if (metricsWidth <= 0 || metricsHeight <= 0) {
                val metrics = DisplayMetrics()
                windowManager.defaultDisplay.getRealMetrics(metrics)
                metricsWidth = metrics.widthPixels
                metricsHeight = metrics.heightPixels
            }
        }

        // 4) 窗口配置里的旋转（隐藏 API，反射读取；失败就跳过）。
        //    竖屏锁定的 recents 窗口被合成器旋转时，这里可能正是
        //    能区分 90/270 的那个值。
        runCatching {
            val configuration = context.resources.configuration
            val windowConfiguration = configuration.javaClass
                .getField("windowConfiguration")
                .get(configuration)
            val rotation = windowConfiguration?.javaClass
                ?.getMethod("getRotation")
                ?.invoke(windowConfiguration) as? Int
            if (rotation != null) {
                rotations.add(rotation)
            }
        }

        if (rotations.isNotEmpty()) {
            reportedRotations = rotations
        }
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
