package io.relimus.zflow.ui.floating_apps_sort

import io.relimus.zflow.room.FreeFormAppsEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 排序页顺序：sortNum 为主，并列时按 (packageName, userId) 稳定定序。 */
class SortOrderTest {

    private fun entity(sortNum: Int, pkg: String, userId: Int = 0) =
        FreeFormAppsEntity(sortNum = sortNum, packageName = pkg, userId = userId)

    @Test
    fun sortsBySortNumAscending() {
        val sorted = sortedBySortNum(
            listOf(entity(2, "c.app"), entity(0, "a.app"), entity(1, "b.app"))
        )
        assertEquals(listOf("a.app", "b.app", "c.app"), sorted.map { it.packageName })
    }

    @Test
    fun tiedSortNumBreaksByPackageThenUser() {
        val sorted = sortedBySortNum(
            listOf(
                entity(0, "b.app", userId = 10),
                entity(0, "a.app", userId = 10),
                entity(0, "b.app", userId = 0),
            )
        )
        assertEquals(
            listOf("a.app" to 10, "b.app" to 0, "b.app" to 10),
            sorted.map { it.packageName to it.userId }
        )
    }

    @Test
    fun sortedCopyDoesNotMutateInput() {
        val input = listOf(entity(1, "b.app"), entity(0, "a.app"))
        sortedBySortNum(input)
        assertEquals(listOf("b.app", "a.app"), input.map { it.packageName })
    }

    @Test
    fun compareHandlesNulls() {
        assertTrue(compareFreeFormApps(null, entity(0, "a.app")) <= 0)
        assertEquals(0, compareFreeFormApps(null, null))
    }
}
