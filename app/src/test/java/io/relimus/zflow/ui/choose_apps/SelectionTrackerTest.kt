package io.relimus.zflow.ui.choose_apps

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 勾选态内存权威源：乐观操作折叠、失败只回滚该次、连点与全选交错不错位。
 */
class SelectionTrackerTest {

    private fun trackerOf(vararg keys: String) = SelectionTracker().apply { reset(keys.toList()) }

    @Test
    fun resetSnapshotIsLoadedSelection() {
        assertEquals(setOf("a|0", "b|10"), trackerOf("a|0", "b|10").snapshot().toSet())
    }

    @Test
    fun optimisticToggleVisibleBeforeResolve() {
        val tracker = trackerOf("a|0")
        tracker.applyToggle("b|0", checked = true)
        tracker.applyToggle("a|0", checked = false)
        assertEquals(setOf("b|0"), tracker.snapshot().toSet())
    }

    @Test
    fun failedToggleRollsBackOnlyItself() {
        val tracker = trackerOf("a|0")
        val failed = tracker.applyToggle("a|0", checked = false)
        val later = tracker.applyToggle("b|0", checked = true)
        tracker.resolve(failed, success = false)
        // a 恢复勾选，之后对 b 的操作不受回滚影响
        assertEquals(setOf("a|0", "b|0"), tracker.snapshot().toSet())
        tracker.resolve(later, success = true)
        assertEquals(setOf("a|0", "b|0"), tracker.snapshot().toSet())
    }

    @Test
    fun rapidSameKeyTogglesSettleToLastIntent() {
        val tracker = trackerOf()
        val first = tracker.applyToggle("a|0", checked = true)
        val second = tracker.applyToggle("a|0", checked = false)
        val third = tracker.applyToggle("a|0", checked = true)
        tracker.resolve(first, success = true)
        tracker.resolve(second, success = true)
        assertEquals(setOf("a|0"), tracker.snapshot().toSet())
        tracker.resolve(third, success = false)
        // 最后一次失败后回到已确认状态（未勾选）
        assertEquals(emptySet<String>(), tracker.snapshot().toSet())
    }

    @Test
    fun failedSelectAllRestoresPreviousSelection() {
        val tracker = trackerOf("a|0")
        val selectAll = tracker.applyReplace(listOf("a|0", "b|0", "c|10"))
        assertEquals(setOf("a|0", "b|0", "c|10"), tracker.snapshot().toSet())
        tracker.resolve(selectAll, success = false)
        assertEquals(setOf("a|0"), tracker.snapshot().toSet())
    }

    @Test
    fun toggleAfterFailedSelectAllIsKept() {
        val tracker = trackerOf("a|0")
        val selectAll = tracker.applyReplace(listOf("a|0", "b|0"))
        val toggle = tracker.applyToggle("c|0", checked = true)
        tracker.resolve(selectAll, success = false)
        // 全选回滚到 {a}，其后勾选的 c 保留
        assertEquals(setOf("a|0", "c|0"), tracker.snapshot().toSet())
        tracker.resolve(toggle, success = true)
        assertEquals(setOf("a|0", "c|0"), tracker.snapshot().toSet())
    }

    @Test
    fun doubleFailureOfSelectAllThenDeselectAllRestoresOriginal() {
        val tracker = trackerOf("a|0", "b|0")
        val selectAll = tracker.applyReplace(listOf("a|0", "b|0", "c|0"))
        val deselectAll = tracker.applyReplace(emptyList())
        tracker.resolve(selectAll, success = false)
        tracker.resolve(deselectAll, success = false)
        assertEquals(setOf("a|0", "b|0"), tracker.snapshot().toSet())
    }

    @Test
    fun successfulReplaceBecomesNewBaseline() {
        val tracker = trackerOf("a|0")
        val replace = tracker.applyReplace(listOf("b|0"))
        tracker.resolve(replace, success = true)
        val toggle = tracker.applyToggle("b|0", checked = false)
        tracker.resolve(toggle, success = false)
        assertEquals(setOf("b|0"), tracker.snapshot().toSet())
    }
}
