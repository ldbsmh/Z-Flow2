package io.relimus.zflow.gesture

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 覆盖落点提示框的坐标几何，重点是 Bug2：横屏时提示框落相邻角（左上/右下）。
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

    /**
     * 真机落点复现（Bug2 最终形态）：充电口在右侧横屏提示框落
     * 左上角、充电口在左侧落右下角——相邻角，不是左下角对角。
     *
     * 模型：提示框实际被摆在父容器右上角、没有旋转补偿（有效
     * 旋转 ROTATION_0 的摆放，或横屏父容器物理分支的缓冲区
     * 右上角），合成器把父容器转 ±90°：
     * - 映射 ROTATION_270（充电口右）：自然右上 → 物理左上
     * - 映射 ROTATION_90 （充电口左）：自然右上 → 物理右下
     * 两个落点都精确复现。对比之下「猜错 180°」模型（按 90 摆、
     * 实际 270，或反之）两种横屏都预测左下角，与真机不符，
     * 这就是上一轮四来源判定救不回来的原因：问题不在选哪个
     * 旋转，而在摆放根本没进入旋转补偿（或补偿方向与合成
     * 映射相反），只能把落点移出父容器坐标系（overlay 锚定）。
     */
    @Test
    fun uncompensatedTopRightReproducesObservedAdjacentCorners() {
        val uncompensated = position(DropTargetGeometry.ROTATION_0)
        val naturalRect = DropTargetRect(
            uncompensated.x,
            uncompensated.y,
            uncompensated.x + target,
            uncompensated.y + target,
        )
        // 充电口在右侧 → 左上角
        assertEquals(
            DropTargetRect(48, 48, 264, 264),
            DropTargetGeometry.naturalRectToPhysical(
                rotation = DropTargetGeometry.ROTATION_270,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                rect = naturalRect,
            ),
        )
        // 充电口在左侧 → 右下角
        assertEquals(
            DropTargetRect(2136, 816, 2352, 1032),
            DropTargetGeometry.naturalRectToPhysical(
                rotation = DropTargetGeometry.ROTATION_90,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                rect = naturalRect,
            ),
        )
    }

    /**
     * 新策略（overlay + gravity 锚定）：落点只由当前方向显示宽决定，
     * 公式没有旋转输入。横屏左右两侧（ROTATION_90 / 270）显示宽相同，
     * 落点必须相同且在右上角；竖屏同一公式也不回归。
     */
    @Test
    fun anchoredRectIsTopRightOnBothLandscapeSidesAndPortrait() {
        val landscape = DropTargetGeometry.anchoredTopRightScreenRect(
            displayWidth = 2400,
            targetWidth = target,
            targetHeight = target,
            marginRight = margin,
            marginTop = margin,
        )
        assertEquals(DropTargetRect(2136, 48, 2352, 264), landscape)

        // 两侧横屏经 physicalSize 得到的显示宽一致 → 锚定落点一致，
        // 与各来源报告什么旋转无关（这正是四来源判定救不回来的那一环）。
        for (rotation in listOf(
            DropTargetGeometry.ROTATION_90,
            DropTargetGeometry.ROTATION_270,
        )) {
            val (displayWidth, _) = DropTargetGeometry.physicalSize(
                rotation = rotation,
                naturalWidth = naturalWidth,
                naturalHeight = naturalHeight,
                realWidth = 2400,
                realHeight = 1080,
            )
            assertEquals(
                "rotation=$rotation",
                landscape,
                DropTargetGeometry.anchoredTopRightScreenRect(
                    displayWidth = displayWidth,
                    targetWidth = target,
                    targetHeight = target,
                    marginRight = margin,
                    marginTop = margin,
                ),
            )
        }

        // 竖屏不回归：同一公式落到竖屏右上角。
        assertEquals(
            DropTargetRect(816, 48, 1032, 264),
            DropTargetGeometry.anchoredTopRightScreenRect(
                displayWidth = naturalWidth,
                targetWidth = target,
                targetHeight = target,
                marginRight = margin,
                marginTop = margin,
            ),
        )
    }

    /**
     * 锚定落点与命中矩形同源：extra=0 时两者完全重合，
     * extra>0 时命中区是视觉框的均匀外扩，不会再出现
     * 「触发区在右上、提示框在相邻角」的分离。
     */
    @Test
    fun anchoredRectMatchesHitRectAndMeasuredLocation() {
        val extra = 96
        val anchored = DropTargetGeometry.anchoredTopRightScreenRect(
            displayWidth = 2400,
            targetWidth = target,
            targetHeight = target,
            marginRight = margin,
            marginTop = margin,
        )
        assertEquals(
            DropTargetRect(
                anchored.left - extra,
                anchored.top - extra,
                anchored.right + extra,
                anchored.bottom + extra,
            ),
            DropTargetGeometry.physicalTopRightHitRect(
                physicalWidth = 2400,
                targetWidth = target,
                targetHeight = target,
                marginRight = margin,
                marginTop = margin,
                extra = extra,
            ),
        )
        // overlay 实测位置（getLocationOnScreen）扩出的命中区与期望一致。
        assertEquals(
            DropTargetRect(
                anchored.left - extra,
                anchored.top - extra,
                anchored.right + extra,
                anchored.bottom + extra,
            ),
            DropTargetGeometry.hitRectAroundScreenLocation(
                locationX = anchored.left,
                locationY = anchored.top,
                targetWidth = target,
                targetHeight = target,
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
