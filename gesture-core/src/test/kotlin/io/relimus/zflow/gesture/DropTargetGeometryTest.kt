package io.relimus.zflow.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 覆盖落点提示框的坐标几何，重点是 Bug2：横屏时提示框落到左下角。
 *
 * 自然坐标系取竖屏父容器 1080x2400，提示框为正方形 216x216
 * （72dp @ density 3），边距 48（16dp）。物理尺寸：竖屏 1080x2400，
 * 横屏 2400x1080。
 */
class DropTargetGeometryTest {

    private val naturalWidth = 1080
    private val naturalHeight = 2400
    private val target = 216
    private val margin = 48

    private fun position(rotation: Int) =
        DropTargetGeometry.naturalTopRightPosition(
            rotation = rotation,
            naturalWidth = naturalWidth,
            naturalHeight = naturalHeight,
            targetWidth = target,
            targetHeight = target,
            marginRight = margin,
            marginTop = margin,
        )

    /** 摆放位置换算回物理坐标后，必须落在物理右上角（四种旋转）。 */
    @Test
    fun naturalPositionMapsToPhysicalTopRightForEveryRotation() {
        val expectedPhysical = mapOf(
            // 竖屏：物理宽 1080，右上角 x = 1080-48-216
            DropTargetGeometry.ROTATION_0 to
                DropTargetRect(816, 48, 1032, 264),
            // 横屏：物理宽 2400，右上角 x = 2400-48-216
            DropTargetGeometry.ROTATION_90 to
                DropTargetRect(2136, 48, 2352, 264),
            DropTargetGeometry.ROTATION_180 to
                DropTargetRect(816, 48, 1032, 264),
            DropTargetGeometry.ROTATION_270 to
                DropTargetRect(2136, 48, 2352, 264),
        )
        for ((rotation, expected) in expectedPhysical) {
            val pos = position(rotation)
            val physical = DropTargetGeometry.naturalRectToPhysical(
                rotation = rotation,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                rect = DropTargetRect(
                    left = pos.x,
                    top = pos.y,
                    right = pos.x + target,
                    bottom = pos.y + target,
                ),
            )
            assertEquals("rotation=$rotation", expected, physical)
        }
    }

    /**
     * Bug2 回归：实际映射 ROTATION_90 时若误用 ROTATION_270 摆放，
     * 提示框会落到物理左下角；用对旋转则在右上角。
     */
    @Test
    fun wrongRotationBy180LandsBottomLeftCorrectRotationTopRight() {
        val wrongPos = position(DropTargetGeometry.ROTATION_270)
        val wrongPhysical = DropTargetGeometry.naturalRectToPhysical(
            rotation = DropTargetGeometry.ROTATION_90,
            naturalWidth = naturalWidth,
            naturalHeight = naturalHeight,
            rect = DropTargetRect(
                wrongPos.x,
                wrongPos.y,
                wrongPos.x + target,
                wrongPos.y + target,
            ),
        )
        // 左下角：x 贴左、y 贴物理高 1080 的底部
        assertEquals(DropTargetRect(48, 816, 264, 1032), wrongPhysical)

        val rightPos = position(DropTargetGeometry.ROTATION_90)
        val rightPhysical = DropTargetGeometry.naturalRectToPhysical(
            rotation = DropTargetGeometry.ROTATION_90,
            naturalWidth = naturalWidth,
            naturalHeight = naturalHeight,
            rect = DropTargetRect(
                rightPos.x,
                rightPos.y,
                rightPos.x + target,
                rightPos.y + target,
            ),
        )
        assertEquals(DropTargetRect(2136, 48, 2352, 264), rightPhysical)
    }

    /** 任一来源报告明确旋转时，不许被 ROTATION_0 的来源盖掉去盲猜回退。 */
    @Test
    fun explicitReportedRotationWinsOverZeroReports() {
        // Bug2 场景：旧代码只看一个来源、报告 0 就回退 270；
        // 现在只要有来源报告 90，就必须用 90。
        assertEquals(
            DropTargetGeometry.ROTATION_90,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(0, 0, DropTargetGeometry.ROTATION_90),
                realWidth = 2400,
                realHeight = 1080,
            ),
        )
        assertEquals(
            DropTargetGeometry.ROTATION_270,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(DropTargetGeometry.ROTATION_270, 0),
                realWidth = 2400,
                realHeight = 1080,
            ),
        )
        // 第一个明确报告优先（调用方按可信度排序）
        assertEquals(
            DropTargetGeometry.ROTATION_90,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(
                    DropTargetGeometry.ROTATION_90,
                    DropTargetGeometry.ROTATION_270,
                ),
                realWidth = 2400,
                realHeight = 1080,
            ),
        )
        // 无效值跳过
        assertEquals(
            DropTargetGeometry.ROTATION_180,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(99, -1, DropTargetGeometry.ROTATION_180),
                realWidth = 1080,
                realHeight = 2400,
            ),
        )
    }

    /** 全部报告 0 时才回退：横屏猜 270，竖屏就是 0（竖屏不回归）。 */
    @Test
    fun allZeroReportsFallBackByRealSize() {
        assertEquals(
            DropTargetGeometry.FALLBACK_LANDSCAPE_ROTATION,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(0, 0, 0),
                realWidth = 2400,
                realHeight = 1080,
            ),
        )
        assertEquals(
            DropTargetGeometry.ROTATION_0,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = listOf(0, 0),
                realWidth = 1080,
                realHeight = 2400,
            ),
        )
        assertEquals(
            DropTargetGeometry.ROTATION_0,
            DropTargetGeometry.resolveEffectiveRotation(
                reportedRotations = emptyList(),
                realWidth = 0,
                realHeight = 0,
            ),
        )
    }

    /** 物理尺寸：真实尺寸与旋转一致时用真实尺寸，矛盾时按自然尺寸推导。 */
    @Test
    fun physicalSizePrefersConsistentRealSize() {
        assertEquals(
            2400 to 1080,
            DropTargetGeometry.physicalSize(
                rotation = DropTargetGeometry.ROTATION_90,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                realWidth = 2400,
                realHeight = 1080,
            ),
        )
        // 来源给的是自然（竖屏）尺寸、旋转却是横屏：宽高互换推导
        assertEquals(
            2400 to 1080,
            DropTargetGeometry.physicalSize(
                rotation = DropTargetGeometry.ROTATION_270,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                realWidth = 1080,
                realHeight = 2400,
            ),
        )
        assertEquals(
            1080 to 2400,
            DropTargetGeometry.physicalSize(
                rotation = DropTargetGeometry.ROTATION_0,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                realWidth = 1080,
                realHeight = 2400,
            ),
        )
        assertEquals(
            1080 to 2400,
            DropTargetGeometry.physicalSize(
                rotation = DropTargetGeometry.ROTATION_180,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                realWidth = 0,
                realHeight = 0,
            ),
        )
    }

    /** 命中矩形只用物理尺寸：横竖屏都在右上角，与旋转判定解耦。 */
    @Test
    fun hitRectIsPhysicalTopRightInBothOrientations() {
        val extra = 96
        assertEquals(
            DropTargetRect(2136 - extra, 48 - extra, 2352 + extra, 264 + extra),
            DropTargetGeometry.physicalTopRightHitRect(
                physicalWidth = 2400,
                targetWidth = target,
                targetHeight = target,
                marginRight = margin,
                marginTop = margin,
                extra = extra,
            ),
        )
        assertEquals(
            DropTargetRect(816 - extra, 48 - extra, 1032 + extra, 264 + extra),
            DropTargetGeometry.physicalTopRightHitRect(
                physicalWidth = 1080,
                targetWidth = target,
                targetHeight = target,
                marginRight = margin,
                marginTop = margin,
                extra = extra,
            ),
        )
    }

    /** 边距不对称时 90/270 的边距互换不能写反。 */
    @Test
    fun asymmetricMarginsSwapUnderQuarterTurns() {
        val marginRight = 30
        val marginTop = 70
        // ROTATION_270：自然 x 用 marginTop，y 用 marginRight
        assertEquals(
            DropTargetPosition(
                naturalWidth - target - marginTop,
                naturalHeight - target - marginRight,
            ),
            DropTargetGeometry.naturalTopRightPosition(
                rotation = DropTargetGeometry.ROTATION_270,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                targetWidth = target,
                targetHeight = target,
                marginRight = marginRight,
                marginTop = marginTop,
            ),
        )
        // ROTATION_90：自然 x 用 marginTop，y 用 marginRight（左上角）
        assertEquals(
            DropTargetPosition(marginTop, marginRight),
            DropTargetGeometry.naturalTopRightPosition(
                rotation = DropTargetGeometry.ROTATION_90,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                targetWidth = target,
                targetHeight = target,
                marginRight = marginRight,
                marginTop = marginTop,
            ),
        )
        // ROTATION_0 不互换
        assertEquals(
            DropTargetPosition(naturalWidth - target - marginRight, marginTop),
            DropTargetGeometry.naturalTopRightPosition(
                rotation = DropTargetGeometry.ROTATION_0,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                targetWidth = target,
                targetHeight = target,
                marginRight = marginRight,
                marginTop = marginTop,
            ),
        )
    }
}
