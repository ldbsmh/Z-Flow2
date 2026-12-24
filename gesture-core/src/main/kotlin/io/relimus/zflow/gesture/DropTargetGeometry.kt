package io.relimus.zflow.gesture

/** 自然坐标系（父容器坐标）或物理坐标系（raw 坐标）下的矩形，单位 px。 */
public data class DropTargetRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/** 提示框左上角在父容器自然坐标系中的位置，单位 px。 */
public data class DropTargetPosition(
    val x: Int,
    val y: Int,
)

/**
 * 落点提示框（热区提示框）的纯坐标几何：不依赖 Android，可在 JVM 单测里
 * 覆盖四种旋转。
 *
 * 背景：横屏时 Quickstep 根布局仍可能是竖屏尺寸（宽 < 高），提示框挂在
 * 这个「自然坐标系」父容器里，但用户看到的物理屏幕、以及 MotionEvent 的
 * rawX/rawY 是横屏坐标。把提示框放到物理右上角，需要先按当前旋转把
 * 「物理右上角」换算回自然坐标系；换算用的旋转一旦与实际映射差 180°
 * （例如报告 ROTATION_0 时盲猜 ROTATION_270、实际是 ROTATION_90），
 * 提示框就会落到物理左下角——正是真机反馈的 Bug2。
 *
 * 因此这里把三件事拆开、各自可测：
 * 1. [resolveEffectiveRotation]：从多个来源的报告值里选可信旋转，
 *    任一来源报告了明确的非零旋转就以它为准，不再盲猜回退值；
 * 2. [naturalTopRightPosition] / [naturalRectToPhysical]：同一套
 *    自然↔物理映射，摆放与换算必须互逆；
 * 3. [physicalTopRightHitRect]：命中矩形直接用 raw 坐标系 +
 *    当前方向的物理尺寸算，不经过旋转换算，触发区永远在物理右上角，
 *    与视觉位置的换算误差解耦。
 *
 * 真机复验说明第 1、2 条不够：7795738 四来源判定后提示框仍
 * 落相邻角（充电口右→左上、充电口左→右下），这是「摆在父
 * 容器右上角、未做旋转补偿、被合成器转 ±90°」的落点，不是
 * 猜错 180° 的对角落点。只要视觉位置还挂在父容器里靠报告
 * 旋转选角，HyperOS recents 上下文里来源一致地给不出可用值
 * 时就会重演。所以横屏视觉位置改走第 4 条：
 * 4. [anchoredTopRightScreenRect]：提示框挂独立窗口、由
 *    WindowManager 以 gravity=TOP|RIGHT 在显示（raw）坐标系锚定
 *    右上角，系统随显示旋转重新锚定；落点公式的输入里根本没有
 *    旋转，ROTATION_90 / 270 两侧与竖屏是同一条公式。第 1、2 条
 *    只保留给 overlay 挂载失败时的父容器兜底与诊断对照。
 *
 * 旋转常量与 android.view.Surface.ROTATION_* 的数值一致（0/1/2/3），
 * 调用方直接传 Display.rotation 即可。
 */
public object DropTargetGeometry {

    public const val ROTATION_0: Int = 0
    public const val ROTATION_90: Int = 1
    public const val ROTATION_180: Int = 2
    public const val ROTATION_270: Int = 3

    /**
     * 报告值全为 ROTATION_0 但真实屏幕是横屏时的最后回退。
     *
     * 当前设备实测 Quickstep 横屏 Surface 映射符合 ROTATION_270；
     * 但这只是无任何来源能区分 90/270 时的猜测，猜错 180° 就会把
     * 提示框放到左下角，所以只要有来源报告了明确旋转就绝不用它。
     */
    public const val FALLBACK_LANDSCAPE_ROTATION: Int = ROTATION_270

    /**
     * 从多个来源的报告旋转中选有效旋转。
     *
     * [reportedRotations] 按可信度排序（调用方决定顺序）。规则：
     * - 第一个合法的非零报告（90/180/270）直接采用：某个来源报告
     *   ROTATION_0 可能只是该来源在横屏下不更新，不能盖掉其他来源
     *   的明确报告；
     * - 全部报告 ROTATION_0 / 无效值时，看真实屏幕尺寸：横屏说明
     *   报告不可信，用 [FALLBACK_LANDSCAPE_ROTATION]；竖屏则就是
     *   ROTATION_0。
     */
    public fun resolveEffectiveRotation(
        reportedRotations: List<Int>,
        realWidth: Int,
        realHeight: Int,
    ): Int {
        for (reported in reportedRotations) {
            if (
                reported == ROTATION_90 ||
                reported == ROTATION_180 ||
                reported == ROTATION_270
            ) {
                return reported
            }
        }
        return if (realWidth > realHeight) {
            FALLBACK_LANDSCAPE_ROTATION
        } else {
            ROTATION_0
        }
    }

    /**
     * 物理右上角在自然坐标系中的左上角位置（已钳制在父容器内）。
     *
     * 映射与 [naturalRectToPhysical] 互逆：
     * - ROTATION_270：自然右下角 → 物理右上角
     * - ROTATION_90 ：自然左上角 → 物理右上角
     * - ROTATION_180：自然左下角 → 物理右上角
     * - ROTATION_0  ：自然右上角 → 物理右上角
     *
     * 注意 90/270 时 marginRight/marginTop 互换：物理右边距对应
     * 自然坐标的上下边距，物理上边距对应自然坐标的左右边距。
     */
    public fun naturalTopRightPosition(
        rotation: Int,
        naturalWidth: Int,
        naturalHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        marginRight: Int,
        marginTop: Int,
    ): DropTargetPosition {
        val (x, y) = when (rotation) {
            ROTATION_90 ->
                marginTop to marginRight

            ROTATION_180 ->
                marginRight to
                    (naturalHeight - targetHeight - marginTop)

            ROTATION_270 ->
                (naturalWidth - targetWidth - marginTop) to
                    (naturalHeight - targetHeight - marginRight)

            else ->
                (naturalWidth - targetWidth - marginRight) to marginTop
        }
        return DropTargetPosition(
            x = x.coerceIn(0, (naturalWidth - targetWidth).coerceAtLeast(0)),
            y = y.coerceIn(0, (naturalHeight - targetHeight).coerceAtLeast(0)),
        )
    }

    /** 把自然坐标系矩形换算到物理（raw）坐标系。 */
    public fun naturalRectToPhysical(
        rotation: Int,
        naturalWidth: Int,
        naturalHeight: Int,
        rect: DropTargetRect,
    ): DropTargetRect {
        return when (rotation) {
            ROTATION_90 -> DropTargetRect(
                left = naturalHeight - rect.bottom,
                top = rect.left,
                right = naturalHeight - rect.top,
                bottom = rect.right,
            )

            ROTATION_270 -> DropTargetRect(
                left = rect.top,
                top = naturalWidth - rect.right,
                right = rect.bottom,
                bottom = naturalWidth - rect.left,
            )

            ROTATION_180 -> DropTargetRect(
                left = naturalWidth - rect.right,
                top = naturalHeight - rect.bottom,
                right = naturalWidth - rect.left,
                bottom = naturalHeight - rect.top,
            )

            else -> rect
        }
    }

    /**
     * 当前方向的物理屏幕尺寸（宽 to 高）。
     *
     * 优先用真实屏幕尺寸（getRealMetrics 已按当前方向给出宽高）；
     * 但若它与旋转矛盾（例如横屏旋转却报告竖屏尺寸，说明该来源
     * 给的是自然尺寸），则按自然尺寸 + 旋转推导：90/270 时宽高互换。
     */
    public fun physicalSize(
        rotation: Int,
        naturalWidth: Int,
        naturalHeight: Int,
        realWidth: Int,
        realHeight: Int,
    ): Pair<Int, Int> {
        val rotated = rotation == ROTATION_90 || rotation == ROTATION_270
        if (realWidth > 0 && realHeight > 0 && (realWidth > realHeight) == rotated) {
            return realWidth to realHeight
        }
        return if (rotated) {
            naturalHeight to naturalWidth
        } else {
            naturalWidth to naturalHeight
        }
    }

    /**
     * 物理右上角的命中矩形（raw 坐标系），[extra] 为四周外扩量。
     *
     * 只用当前方向的物理尺寸算，不经过自然坐标换算：触发区位置
     * 因此不依赖旋转判定是否正确，手指拖到物理右上角必然命中。
     */
    public fun physicalTopRightHitRect(
        physicalWidth: Int,
        targetWidth: Int,
        targetHeight: Int,
        marginRight: Int,
        marginTop: Int,
        extra: Int,
    ): DropTargetRect = anchoredTopRightScreenRect(
        displayWidth = physicalWidth,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        marginRight = marginRight,
        marginTop = marginTop,
        extra = extra,
    )

    /**
     * 独立窗口以 gravity=TOP|RIGHT、x=[marginRight]、y=[marginTop]
     * 锚定后，提示框在显示（raw）坐标系中的矩形，[extra] 为外扩量。
     *
     * [displayWidth] 是当前方向的显示宽（横屏 2400、竖屏 1080 这类），
     * 已经包含方向信息，所以公式不需要、也不接受旋转参数：
     * ROTATION_90 与 ROTATION_270 的显示宽相同，落点必然相同，
     * 不存在「未补偿/猜错旋转落到相邻角」的输入。WindowManager 负责
     * 在旋转时把窗口重新锚到用户看到的右上角；这里算出的矩形
     * 同时是命中矩形的期望值，可与 getLocationOnScreen 实测对照。
     */
    public fun anchoredTopRightScreenRect(
        displayWidth: Int,
        targetWidth: Int,
        targetHeight: Int,
        marginRight: Int,
        marginTop: Int,
        extra: Int = 0,
    ): DropTargetRect {
        val right = displayWidth - marginRight
        return DropTargetRect(
            left = right - targetWidth - extra,
            top = marginTop - extra,
            right = right + extra,
            bottom = marginTop + targetHeight + extra,
        )
    }

    /**
     * 由提示框实测屏幕位置（getLocationOnScreen，显示坐标系）
     * 扩出的命中矩形。overlay 窗口的实测位置与 raw 坐标同系
     * （轮盘悬浮窗已用同一换算推入 raw 坐标），命中直接用它，
     * 视觉落点与触发区永远重合，不再各算一套。
     */
    public fun hitRectAroundScreenLocation(
        locationX: Int,
        locationY: Int,
        targetWidth: Int,
        targetHeight: Int,
        extra: Int,
    ): DropTargetRect = DropTargetRect(
        left = locationX - extra,
        top = locationY - extra,
        right = locationX + targetWidth + extra,
        bottom = locationY + targetHeight + extra,
    )
}
