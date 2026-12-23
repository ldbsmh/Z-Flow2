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
