package io.relimus.zflow.gesture

/**
 * 上滑进度分区与更新去重（Launcher 进程，主线程调用）。
 *
 * 对应 `HookSwipeGesture` 的 `progressZone` 与 `shouldProcessUpdate`：
 * 进度只在变化时记日志，重复的进度值在 2ms 内被合并；分区切换会立刻记一条。
 */
enum class SwipeProgressZone { UNKNOWN, LOW, MIDDLE, HIGH }

class SwipeProgressGate(
    private val hideThreshold: Float,
    private val showThreshold: Float,
    private val updateDeduplicationMs: Long,
) {

    private val lastTime = HashMap<Any, Long>()
    private val lastBits = HashMap<Any, Int>()

    /** 进度分区：非有限值归 UNKNOWN，不到隐藏阈值是 LOW，不到展示阈值是 MIDDLE，其余 HIGH。 */
    fun zone(progress: Float): SwipeProgressZone = when {
        !progress.isFinite() -> SwipeProgressZone.UNKNOWN
        progress < hideThreshold -> SwipeProgressZone.LOW
        progress < showThreshold -> SwipeProgressZone.MIDDLE
        else -> SwipeProgressZone.HIGH
    }

    /**
     * 这次 update 是否需要处理：同一个 handler 的同一进度值在窗口内重复到达时返回 false。
     * 被合并的重复不刷新时间戳（与原实现一致）。
     */
    @Synchronized
    fun shouldProcess(handler: Any, progress: Float, now: Long): Boolean {
        val bits = progress.toRawBits()
        val previous = lastTime[handler] ?: 0L
        val previousBits = lastBits[handler]
        val duplicate = previousBits == bits && now - previous <= updateDeduplicationMs
        if (!duplicate) {
            lastTime[handler] = now
            lastBits[handler] = bits
        }
        return !duplicate
    }

    /**
     * 一次 update 的观测结果：handler 切换时重置分区并记一条 `PROGRESS_ZONE`；
     * 分区变化记一条 `PROGRESS_ZONE`，否则按心跳间隔记 `UPDATE_HEARTBEAT`。
     */
    data class Observation(
        val zone: SwipeProgressZone,
        val handlerChanged: Boolean,
        val zoneChanged: Boolean,
        val heartbeatDue: Boolean,
    )

    private var lastZone: SwipeProgressZone = SwipeProgressZone.UNKNOWN
    private var lastZoneHandler: Any? = null
    private var lastHeartbeatAt: Long = 0L

    @Synchronized
    fun observe(handler: Any, progress: Float, now: Long, heartbeatIntervalMs: Long): Observation {
        val zone = zone(progress)
        val handlerChanged = lastZoneHandler !== handler
        if (handlerChanged) {
            lastZoneHandler = handler
            lastZone = SwipeProgressZone.UNKNOWN
        }
        val changed = zone != lastZone
        if (changed) {
            lastZone = zone
            // 分区变化本身已经记过日志：心跳从这一刻重新计时（与 hook 原实现一致）。
            lastHeartbeatAt = now
        }
        val heartbeat = !changed && now - lastHeartbeatAt >= heartbeatIntervalMs
        if (heartbeat) lastHeartbeatAt = now
        return Observation(zone, handlerChanged, changed, heartbeat)
    }

    /** 手势重新开始时清掉该 handler 的记录。 */
    @Synchronized
    fun reset(handler: Any) {
        lastTime.remove(handler)
        lastBits.remove(handler)
    }

    @Synchronized
    fun resetAll() {
        lastTime.clear()
        lastBits.clear()
    }
}

/**
 * 进度驱动的提示框动作（纯规则）。
 *
 * 对应 hook 里 `handleUpdateSysUiFlags` 的三个分支：
 * - 低于隐藏阈值：重置「已忽略 / 已触发撤销」，并收起提示框；
 * - 还没到展示阈值：什么都不做；
 * - 到了展示阈值但要被 `hintDismissed` / `!gestureArmed` 挡住：记一条 `SHOW_BLOCKED_BY_STATE`。
 */
enum class SwipeProgressAction { RESET_AND_REMOVE_HINT, NOTHING, BLOCKED_BY_STATE, SHOW_HINT }

object SwipeProgressRules {

    fun action(
        progress: Float,
        hideThreshold: Float,
        showThreshold: Float,
        hintDismissed: Boolean,
        gestureArmed: Boolean,
        zone: SwipeProgressZone,
    ): SwipeProgressAction = when (zone) {
        SwipeProgressZone.UNKNOWN, SwipeProgressZone.LOW -> SwipeProgressAction.RESET_AND_REMOVE_HINT
        SwipeProgressZone.MIDDLE -> SwipeProgressAction.NOTHING
        SwipeProgressZone.HIGH ->
            if (hintDismissed || !gestureArmed) SwipeProgressAction.BLOCKED_BY_STATE
            else SwipeProgressAction.SHOW_HINT
    }

    /** 非活动 handler 不允许修改全局手势状态与提示框状态。 */
    fun allowsUpdate(activeHandler: Any?, handler: Any): Boolean = activeHandler === handler
}
