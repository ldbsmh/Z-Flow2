package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import io.relimus.zflow.broadcast.StartFreeformReceiver
import io.relimus.zflow.gesture.SwipeLaunchGate
import io.relimus.zflow.xposed.hook.utils.XLog
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_LAUNCH_DEBOUNCE_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_LAUNCH_DELAY_MS

/**
 * 卡片上滑开小窗的启动调度（从 HookSwipeGesture 搬出）。
 *
 * 只做「排一次广播」：去重判定在 gesture-core 的 SwipeLaunchGate 里，这里负责
 * Android 侧的 Handler / Runnable，以及被丢弃时清掉待发回调（避免它延迟到窗口外再补一枪）。
 */
internal class MiniLaunchScheduler(
    private val mainHandler: Handler,
    private val launchGate: SwipeLaunchGate,
    private val miniLog: (String) -> Unit,
    private val reportUnavailable: (operation: String, throwable: Throwable) -> Unit,
) {
    internal var pendingMiniLaunch: Runnable? = null
        private set

    internal var lastMiniLaunchAt: Long = 0L
        private set

    internal val hasPending: Boolean
        get() = pendingMiniLaunch != null

    internal fun cancel() {
        pendingMiniLaunch?.let { mainHandler.removeCallbacks(it) }
        pendingMiniLaunch = null
    }

    internal fun schedule(
        context: Context,
        topComponent: ComponentName,
        userId: Int,
        taskId: Int
    ) {
        /*
         * 同一个手势的重复提交闸门。
         *
         * 为什么不能只靠 handleGestureEnd 里的标记：Launcher3 的
         * runOnceAtState(STATE_END_TARGET_SET) 回调在同一次上滑中会被
         * onSwipeUpAnimationComplete 与状态机各触发一次，两次之间
         * beginGesture 可能已经把 hintCommittedThisGesture 重新置为 true，
         * 于是“消费式读取”也拦不住第二次。
         *
         * 这里用与 taskId 无关的时间窗口做最后一道闸：上一个窗口内已经排过启动，
         * 本次直接丢弃（并清掉待发的回调，避免它延迟到窗口外再补一枪）。
         */
        val now = SystemClock.uptimeMillis()
        if (!launchGate.allowLaunch(now)) {
            pendingMiniLaunch?.let { mainHandler.removeCallbacks(it) }
            pendingMiniLaunch = null
            XLog.w(
                "[ZFlowSwipe] duplicate mini launch suppressed " +
                    "(${now - lastMiniLaunchAt}ms < ${MINI_LAUNCH_DEBOUNCE_MS}ms) " +
                    "component=$topComponent taskId=$taskId"
            )
            return
        }
        lastMiniLaunchAt = now

        miniLog.invoke(
            "schedule launch component=$topComponent taskId=$taskId userId=$userId " +
                "delay=${MINI_LAUNCH_DELAY_MS}ms"
        )

        pendingMiniLaunch?.let {
            mainHandler.removeCallbacks(it)
        }

        pendingMiniLaunch =
            Runnable {
                try {
                    // 统一出口构造广播：必须带 StartFreeformReceiver.EXTRA_SENDER，
                    // 否则接收端会按“伪造请求”丢弃。
                    val intent = StartFreeformReceiver.newIntent(
                        context = context,
                        packageName = topComponent.packageName,
                        activityName = topComponent.className,
                        userId = userId,
                        miniMode = true,
                        taskId = taskId,
                        source = StartFreeformReceiver.SOURCE_RECENT_SWIPE
                    )

                    context.sendBroadcast(intent)

                    miniLog.invoke(
                        "broadcast sent pkg=${topComponent.packageName} " +
                            "taskId=$taskId userId=$userId"
                    )

                    XLog.d(
                        "[ZFlowSwipe] broadcast sent component=$topComponent userId=$userId taskId=$taskId"
                    )
                } catch (
                    throwable: Throwable
                ) {
                    reportUnavailable(
                        "sendMiniWindowBroadcast",
                        throwable
                    )
                } finally {
                    pendingMiniLaunch = null
                }
            }.also {
                mainHandler.postDelayed(
                    it,
                    MINI_LAUNCH_DELAY_MS
                )
            }
    }
}
