package io.relimus.zflow.xposed.hook

/**
 * 手势 Hook 的共享常量（唯一来源）。
 *
 * 原来 `HookSwipeGesture` 与 `RadialGestureController` 各写一份 `DEBUG_TAG` /
 * `FLAG_CACHE_TTL_MS` / `RADIAL_*_TIMEOUT_MS`，数值虽相同但会漂移；现在都从这里取。
 */
internal object HookSwipeConstants {

    /** 诊断日志标签，logcat 过滤用。 */
    const val DEBUG_TAG = "ZFlowSwipe-Diag"

    /** 卡片上滑开小窗链路的 logcat 锚点标签，跨进程统一用它过滤。 */
    const val MINI_TAG = "ZFlowMini"

    /** 轮盘开关缓存有效期（毫秒）：用户在设置页关掉开关后最多 3 秒生效。 */
    const val FLAG_CACHE_TTL_MS = 3_000L

    /** 已按下但还没展开时，扣着事件的最长时间（毫秒）。 */
    const val RADIAL_ARMED_TIMEOUT_MS = 2_000L

    /** 轮盘展开后，无事件的最长时间（毫秒）；比 ARMED 宽松得多。 */
    const val RADIAL_REVEALED_TIMEOUT_MS = 6_000L

    /** 提示框出现/收起的动画时长（毫秒）。 */
    const val HINT_ANIM_DURATION = 150L

    /** 同一个 handler 在这么久之内只初始化一次（合并父子类同一次 initStateCallbacks）。 */
    const val INIT_DEDUPLICATION_MS = 600L

    /** 同一进度值在这么久之内重复到达时不重复处理（毫秒）。 */
    const val UPDATE_DEDUPLICATION_MS = 2L

    /** 进度心跳间隔（毫秒）。 */
    const val UPDATE_HEARTBEAT_INTERVAL_MS = 3_000L

    /** 上滑进度显示落点提示的阈值（与 SwipeProgressGate 的分区阈值一致）。 */
    const val PROGRESS_SHOW_THRESHOLD = 3f

    /** 低于该阈值视为「已收回」，收起提示框并重置提交标记。 */
    const val PROGRESS_HIDE_THRESHOLD = 2f

    /** 同一次上滑的重复启动去重窗口（毫秒），与 taskId 无关。 */
    const val MINI_LAUNCH_DEBOUNCE_MS = 1_000L

    /** 小窗启动广播的延迟（毫秒），给手势收尾留一帧。 */
    const val MINI_LAUNCH_DELAY_MS = 120L
}
