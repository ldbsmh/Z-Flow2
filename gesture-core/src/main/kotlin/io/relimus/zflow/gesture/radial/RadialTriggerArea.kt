package io.relimus.zflow.gesture.radial

/**
 * 轮盘触发区的纯几何与默认值（不含 SharedPreferences）。
 *
 * 这是原来 `providers.RadialTriggerSettings.Config` 的值部分：中心点（横/纵）+
 * 宽/高都按屏幕百分比表示，再加一个「镜像到另一侧」开关。读写 SharedPreferences
 * 留在 app 的适配器里，这里只保留能在 JVM 上验证的规则。
 */
object RadialTriggerArea {

    const val DEFAULT_CENTER_X = 91
    const val LEGACY_DEFAULT_CENTER_X = 9
    const val DEFAULT_CENTER_Y = 95
    const val DEFAULT_WIDTH = 20
    const val DEFAULT_HEIGHT = 12

    const val MIN_CENTER_X = 0
    const val MAX_CENTER_X = 100
    const val MIN_CENTER_Y = 50
    const val MAX_CENTER_Y = 100
    const val MIN_WIDTH = 6
    const val MAX_WIDTH = 60
    const val MIN_HEIGHT = 4
    const val MAX_HEIGHT = 40
    const val DEFAULT_MIRROR = true

    /** 屏幕坐标系下的一块矩形（px）。 */
    data class Area(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val centerX: Float get() = (left + right) * 0.5f
        val centerY: Float get() = (top + bottom) * 0.5f
        val width: Float get() = right - left
        val height: Float get() = bottom - top

        fun contains(x: Float, y: Float): Boolean =
            x >= left && x <= right && y >= top && y <= bottom
    }

    /** 一次命中的结果；圆心内缩量就是轮盘圆心的位置。 */
    data class Hit(
        val area: Area,
        val leftSide: Boolean,
        val originInsetX: Float,
        val originInsetY: Float,
    )

    data class Config(
        val centerXPercent: Int = DEFAULT_CENTER_X,
        val centerYPercent: Int = DEFAULT_CENTER_Y,
        val widthPercent: Int = DEFAULT_WIDTH,
        val heightPercent: Int = DEFAULT_HEIGHT,
        val mirror: Boolean = DEFAULT_MIRROR,
    ) {

        /** 用户配置的这块区（未镜像）。 */
        fun area(widthPx: Float, heightPx: Float): Area {
            val w = widthPx.takeIf { it.isFinite() && it > 0f } ?: 1f
            val h = heightPx.takeIf { it.isFinite() && it > 0f } ?: 1f
            val halfW = w * widthPercent / 200f
            val halfH = h * heightPercent / 200f
            val cx = w * centerXPercent / 100f
            val cy = h * centerYPercent / 100f
            return Area(
                left = (cx - halfW).coerceAtLeast(0f),
                top = (cy - halfH).coerceAtLeast(0f),
                right = (cx + halfW).coerceAtMost(w),
                bottom = (cy + halfH).coerceAtMost(h),
            )
        }

        /** 镜像区：以屏幕中轴线对称。 */
        fun mirrored(widthPx: Float, heightPx: Float): Area {
            val base = area(widthPx, heightPx)
            return Area(
                left = (widthPx - base.right).coerceAtLeast(0f),
                top = base.top,
                right = (widthPx - base.left).coerceAtMost(widthPx),
                bottom = base.bottom,
            )
        }

        fun areas(widthPx: Float, heightPx: Float): List<Area> {
            val primary = area(widthPx, heightPx)
            if (!mirror) return listOf(primary)
            val flipped = mirrored(widthPx, heightPx)
            // 居中且不贴边时两块区可能重合：只留一块，避免同一个点被数两次。
            if (flipped.left == primary.left && flipped.right == primary.right) {
                return listOf(primary)
            }
            return listOf(primary, flipped)
        }

        /** 命中判定；返回扇形要依附的那一侧和圆心内缩量。 */
        fun hit(x: Float, y: Float, widthPx: Float, heightPx: Float): Hit? {
            if (!x.isFinite() || !y.isFinite()) return null
            if (widthPx <= 0f || heightPx <= 0f) return null
            val hit = areas(widthPx, heightPx).firstOrNull { it.contains(x, y) } ?: return null
            val leftSide = hit.centerX <= widthPx / 2f
            val insetX = if (leftSide) hit.centerX else widthPx - hit.centerX
            return Hit(
                area = hit,
                leftSide = leftSide,
                originInsetX = insetX.coerceAtLeast(0f),
                originInsetY = (heightPx - hit.centerY).coerceAtLeast(0f),
            )
        }

        fun sanitized(): Config = Config(
            centerXPercent = centerXPercent.coerceIn(MIN_CENTER_X, MAX_CENTER_X),
            centerYPercent = centerYPercent.coerceIn(MIN_CENTER_Y, MAX_CENTER_Y),
            widthPercent = widthPercent.coerceIn(MIN_WIDTH, MAX_WIDTH),
            heightPercent = heightPercent.coerceIn(MIN_HEIGHT, MAX_HEIGHT),
            mirror = mirror,
        )
    }
}
