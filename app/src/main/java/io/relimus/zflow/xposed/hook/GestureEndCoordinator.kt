package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.utils.cast
import io.relimus.zflow.xposed.hook.utils.XLog
import io.relimus.zflow.xposed.hook.HookSwipeConstants.DEBUG_TAG
import io.relimus.zflow.xposed.ui.radial.RadialMenuController

/**
 * 手势收尾（handleGestureEnd）的协调：轮盘已接管则走轮盘提交，
 * 否则按提示框提交结果决定要不要排一次小窗启动。
 *
 * 从 HookSwipeGesture 搬出（原 171 行）。纯判定（shouldLaunch）在 gesture-core 的
 * SwipeLaunchGate 里；这里负责把几块协作对象（轮盘控制器、提示框、启动调度、黑名单查询）
 * 按原顺序串起来。
 */
internal class GestureEndCoordinator(
    private val host: Host,
) {

    interface Host {
        var radialUsedThisGesture: Boolean
        var radialLaunchedThisGesture: Boolean
        var hintCommittedThisGesture: Boolean
        var releaseInDropTarget: Boolean
        var hintDismissed: Boolean
        var gestureArmed: Boolean
        var dropTargetShowing: Boolean

        val radialController: RadialGestureController
        val hintPresenter: HintPresenter
        val miniLaunchScheduler: MiniLaunchScheduler

        fun resolveLauncherContext(handler: Any?): Context?
        fun getRunningTask(handler: Any): Any?
        fun resolveTaskId(task: Any, key: Any): Int
        fun isBlacklisted(context: Context, componentName: ComponentName?, userId: Int): Boolean

        fun miniLog(message: String)
        fun lifecycleLog(message: String)
        fun debugLog(message: String)
        fun identity(value: Any?): String
        fun stateSnapshot(): String
    }

    /**
     * 上一次手势结束因反射失败没能启动时留下的待重试提交。
     *
     * runOnceAtState 回调在同一手势里可能触发两次：第一次反射失败时
     * 把提交记在这里（带时间窗和次数上限），第二次进来直接重试解析，
     * 不依赖已被清掉的 hint 标记。超窗/超次则放弃并清掉，避免串到
     * 下一次手势误启动。
     */
    private var pendingRetryAtMs = 0L
    private var pendingRetryAttempts = 0

    private fun armPendingRetry() {
        val now = SystemClock.uptimeMillis()
        if (pendingRetryAtMs == 0L || now - pendingRetryAtMs > PENDING_RETRY_WINDOW_MS) {
            pendingRetryAttempts = 0
        }
        pendingRetryAtMs = now
        pendingRetryAttempts += 1
    }

    private fun consumePendingRetry(): Boolean {
        if (pendingRetryAtMs == 0L) return false
        val fresh = SystemClock.uptimeMillis() - pendingRetryAtMs <= PENDING_RETRY_WINDOW_MS &&
            pendingRetryAttempts <= MAX_PENDING_RETRY_ATTEMPTS
        if (!fresh) clearPendingRetry()
        return fresh
    }

    private fun clearPendingRetry() {
        pendingRetryAtMs = 0L
        pendingRetryAttempts = 0
    }

    internal fun handleGestureEnd(
        handler: Any,
        gestureState: Any,
        homeTarget: Any
    ) {
        /*
         * 轮盘已经接管过这次手势：无论如何都不再走「把当前应用变常窗」的老路径，
         * 否则用户滑轮盘选中 A 应用，当前应用 B 也会被顺手开成小窗。
         *
         * 若轮盘真的启动了某个应用，把落点改成 HOME，避免源应用被手势带进
         * 最近任务动画里和新开的小窗抢焦点；没选中任何东西时不动落点，
         * 让 Launcher 按自己原本的语义收尾（通常就是回到桌面）。
         */
        if (host.radialUsedThisGesture || host.radialLaunchedThisGesture || RadialMenuController.isShowing) {
            clearPendingRetry()
            // ACTION_UP 可能没送达输入 Hook（Android 17），在这里补一次提交；
            // finish() 保证与 ACTION_UP 那次互斥，不会重复启动。
            // 反射/提交失败也要把状态清干净，不能把异常抛回 Launcher 状态机。
            runCatching {
                host.radialController.commitRadialSelection(host.resolveLauncherContext(handler))
            }.onFailure {
                XLog.e("$DEBUG_TAG radial commit failed", it)
            }
            val launched = host.radialLaunchedThisGesture
            runCatching { host.radialController.clearRadialState() }
                .onFailure { XLog.e("$DEBUG_TAG radial clear failed", it) }
            host.hintCommittedThisGesture = false
            host.releaseInDropTarget = false
            host.hintDismissed = true
            host.gestureArmed = false
            host.hintPresenter.removeHint(immediate = true, reason = "radialConsumed")
            if (launched) {
                runCatching {
                    XposedHelpers.callMethod(gestureState, "setEndTarget", homeTarget)
                }.onFailure {
                    XLog.e("$DEBUG_TAG radial setEndTarget failed", it)
                }
            }
            host.lifecycleLog("GESTURE_END_RADIAL launched=$launched")
            return
        }

        // Android 17：抬手 ACTION_UP 不再可靠地送达我们的输入 Hook，
        // host.releaseInDropTarget（raw-motion 命中测试）恒为 false。
        // 改以“提示框已展示（用户确实上滑到了提交区）”为准，
        // 同时保留 raw-motion 命中作为附加条件但不强制。
        val hintCommitted = host.hintCommittedThisGesture
        val releaseInDropTarget = host.releaseInDropTarget
        val dropTargetShowing = host.dropTargetShowing
        val retrying = consumePendingRetry()
        val shouldLaunch = retrying || io.relimus.zflow.gesture.SwipeLaunchGate.shouldLaunch(
            hintCommitted = hintCommitted,
            dropTargetShowing = dropTargetShowing,
            releaseInDropTarget = releaseInDropTarget,
        )
        val commitByHint = hintCommitted && dropTargetShowing

        host.miniLog(
            "gesture_end shouldLaunch=$shouldLaunch commitByHint=$commitByHint " +
                "hintShowing=$dropTargetShowing releaseInDropTarget=$releaseInDropTarget " +
                "retrying=$retrying"
        )
        host.lifecycleLog(
            "GESTURE_END " +
                "shouldLaunch=$shouldLaunch " +
                "commitByHint=$commitByHint " +
                "hintCommittedThisGesture=$hintCommitted " +
                "dropTargetShowing=$dropTargetShowing " +
                "releaseInDropTarget=$releaseInDropTarget"
        )
        host.debugLog(
            "GESTURE_END_ENTER " +
                "handler=${host.identity(handler)} " +
                "shouldLaunch=$shouldLaunch " +
                host.stateSnapshot()
        )

        if (!shouldLaunch) {
            // 没有提交：消费标记并收尾。第二次回调进来只会读到 false，
            // 不会重复处理。
            host.hintCommittedThisGesture = false
            host.releaseInDropTarget = false
            finishGestureUi()
            return
        }

        /*
         * ⚠️ 顺序：先反射解析、成功后再消费提交标记。
         *
         * 以前先把 hintCommitted/releaseInDropTarget 清零再反射，
         * getTopComponent/key/userId 任一反射抛异常，提交就永久丢失
         * （异常还冒泡到恢复路径把状态全清）。现在解析全程 runCatching：
         * - 成功：消费标记、排启动，第二次回调读到 false 不重复发广播；
         * - 黑名单（确定性拒绝）：消费标记，不重试；
         * - 反射失败/任务暂不可见：标记转入 pendingRetry，第二次回调
         *   在时间窗内重试；超窗超次放弃。
         */
        val resolved = runCatching { resolveLaunchTarget(handler) }
            .onFailure { XLog.e("$DEBUG_TAG gesture end resolve failed", it) }
            .getOrNull()

        // 无论成败先收 UI：提示框不能因为等重试而留在屏幕上。
        finishGestureUi()

        when (resolved) {
            is LaunchTarget.Ready -> {
                host.hintCommittedThisGesture = false
                host.releaseInDropTarget = false
                clearPendingRetry()
                host.debugLog(
                    "LAUNCH_ACCEPTED " +
                        "component=${resolved.topComponent} " +
                        "userId=${resolved.userId} " +
                        "taskId=${resolved.taskId}"
                )
                // setEndTarget 失败不阻断启动：落点没改成 HOME 只是
                // 动画语义差异，不能因此丢掉已确认的启动。
                runCatching {
                    XposedHelpers.callMethod(gestureState, "setEndTarget", homeTarget)
                }.onFailure {
                    XLog.e("$DEBUG_TAG setEndTarget failed", it)
                }
                runCatching {
                    host.miniLaunchScheduler.schedule(
                        context = resolved.context,
                        topComponent = resolved.topComponent,
                        userId = resolved.userId,
                        taskId = resolved.taskId
                    )
                }.onFailure {
                    XLog.e("$DEBUG_TAG schedule mini launch failed", it)
                    armPendingRetry()
                }
            }

            LaunchTarget.Blocked -> {
                host.hintCommittedThisGesture = false
                host.releaseInDropTarget = false
                clearPendingRetry()
            }

            null -> {
                // 解析失败：不丢提交，留待同一手势的第二次回调重试。
                host.hintCommittedThisGesture = false
                host.releaseInDropTarget = false
                armPendingRetry()
                host.miniLog(
                    "gesture_end resolve failed, pending retry " +
                        "attempt=$pendingRetryAttempts"
                )
            }
        }
    }

    private fun finishGestureUi() {
        host.hintDismissed = true
        host.gestureArmed = false
        host.hintPresenter.removeHint(
            immediate = true,
            reason = "gestureEnd"
        )
    }

    private sealed interface LaunchTarget {
        data class Ready(
            val context: Context,
            val topComponent: ComponentName,
            val userId: Int,
            val taskId: Int,
        ) : LaunchTarget

        /** 黑名单等确定性拒绝：消费提交，不重试。 */
        data object Blocked : LaunchTarget
    }

    /**
     * 反射解析启动目标。返回 null 表示暂时解析不了（可重试），
     * 抛异常同样按可重试处理（调用方 runCatching）。
     */
    private fun resolveLaunchTarget(handler: Any): LaunchTarget? {
        val task = host.getRunningTask(handler) ?: return null

        val topComponent =
            XposedHelpers.callMethod(task, "getTopComponent").cast<ComponentName?>()
                ?: return null

        val key = XposedHelpers.getObjectField(task, "key") ?: return null
        val userId = XposedHelpers.getIntField(key, "userId")
        val taskId = host.resolveTaskId(task = task, key = key)

        val recentsView =
            ObjectUtil.getObjectUntilSuperclass(handler, "mRecentsView") ?: return null

        val context =
            XposedHelpers.callMethod(recentsView, "getContext") as? Context
                ?: return null

        if (host.isBlacklisted(
                context = context,
                componentName = topComponent,
                userId = userId
            )
        ) {
            return LaunchTarget.Blocked
        }

        return LaunchTarget.Ready(context, topComponent, userId, taskId)
    }

    private companion object {
        /** 同一手势第二次回调的等待窗；超过则认为提交已过期。 */
        const val PENDING_RETRY_WINDOW_MS = 3_000L
        const val MAX_PENDING_RETRY_ATTEMPTS = 3
    }
}
