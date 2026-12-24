package io.relimus.zflow.gesture

/**
 * 卡片上滑开小窗的三层去重规则（Launcher 进程，主线程调用）。
 *
 * 背景见 `docs/notes/duplicate-window.md`：一次上滑可能同时命中
 * `initializeHandlerFromInit` 两次、`handleGestureEnd` 两次，而下游去重键又不带 taskId。
 * 三层规则在这里：
 *
 * 1. **初始化去重**：同一个 handler 在 [initWindowMs] 内只初始化一次
 *    （一次手势的生命周期远短于窗口，只会合并同一次初始化）；
 * 2. **提交标记消费**：`hintCommittedThisGesture` / `releaseInDropTarget` 先读后立刻清零，
 *    第二次进入 `handleGestureEnd` 读不到 true；
 * 3. **启动时间闸**：与 taskId 无关的窗口内已排过启动就丢弃重复提交（保留第一次）。
 *
 * 任何一层生效都不会出现两个窗口。这里是纯值规则，Android 侧的 Runnable / Handler 留在 hook 里。
 */
class SwipeLaunchGate(
    private val initWindowMs: Long,
    private val launchWindowMs: Long,
) {

    /** 每个 handler 上一次初始化的时间（握手对象用外部 map 存，键就是调用方给的 key）。 */
    private val lastInitAt = HashMap<Any, Long>()

    private var lastLaunchAt = -1L

    /**
     * 是否允许这次初始化。允许时会记录时间；被合并的初始化不刷新时间戳。
     */
    fun allowInit(handler: Any, now: Long): Boolean {
        val last = lastInitAt[handler]
        if (last != null && now - last < initWindowMs) return false
        lastInitAt[handler] = now
        return true
    }

    companion object {
        /**
         * `handleGestureEnd` 的提交判定：提示框已展示且本次手势提交过标记，或原始抬手命中过落点。
         * 两个标记都是消费式：读到的状态由调用方立刻清掉，重复进入读不到 true。
         */
        fun shouldLaunch(hintCommitted: Boolean, dropTargetShowing: Boolean, releaseInDropTarget: Boolean): Boolean =
            (hintCommitted && dropTargetShowing) || releaseInDropTarget
    }

    /**
     * 是否允许这次启动。拒绝时调用方只丢弃本次重复提交，
     * 不能取消已排队的第一次启动。
     */
    fun allowLaunch(now: Long): Boolean {
        if (lastLaunchAt >= 0 && now - lastLaunchAt < launchWindowMs) return false
        lastLaunchAt = now
        return true
    }

    /**
     * 手势结束时清空初始化去重。启动时间戳故意保留：重复回调可能在
     * 手势结束后才到达，清空它会让去重窗口失效、补出第二个窗口。
     */
    fun reset() {
        lastInitAt.clear()
    }
}
