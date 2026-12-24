package io.relimus.zflow.room

import org.junit.Assert.assertEquals
import org.junit.Test

/** 新增收藏排序号：最大值 + 1 追加末尾，永不与已有项并列。 */
class NextSortNumTest {

    @Test
    fun emptyListStartsAtZero() {
        assertEquals(0, nextSortNum(emptyList()))
    }

    @Test
    fun appendsAfterCurrentMaximum() {
        assertEquals(1, nextSortNum(listOf(0)))
        assertEquals(6, nextSortNum(listOf(0, 2, 5, 3)))
    }

    @Test
    fun gapsDoNotCauseCollision() {
        // 删除中间项留下的空洞不复用，避免与拖拽顺序语义打架
        assertEquals(10, nextSortNum(listOf(0, 9)))
    }

    @Test
    fun negativeParkedValuesClampToZero() {
        assertEquals(0, nextSortNum(listOf(-1, -5)))
        assertEquals(3, nextSortNum(listOf(-1, 2)))
    }
}
