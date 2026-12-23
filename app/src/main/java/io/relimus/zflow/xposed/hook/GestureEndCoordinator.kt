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
            // ACTION_UP 可能没送达输入 Hook（Android 17），在这里补一次提交；
            // finish() 保证与 ACTION_UP 那次互斥，不会重复启动。
            host.radialController.commitRadialSelection(host.resolveLauncherContext(handler))
            val launched = host.radialLaunchedThisGesture
            host.radialController.clearRadialState()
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
        //
        // ⚠️ 这两个标记必须**先读后清零**（下面的赋值就是消费动作）。
        // runOnceAtState 的回调在同一个手势里可能被触发两次，如果只在函数出口
        // 或 finally 里清理，第二次进来仍会读到 true 再发一次广播 —— 用户看到的就是
        // “一次上滑弹出两个小窗”。
        val shouldLaunch = io.relimus.zflow.gesture.SwipeLaunchGate.shouldLaunch(
            hintCommitted = host.hintCommittedThisGesture,
            dropTargetShowing = host.dropTargetShowing,
            releaseInDropTarget = host.releaseInDropTarget,
        )
        val commitByHint = host.hintCommittedThisGesture && host.dropTargetShowing

        host.hintCommittedThisGesture = false
        host.releaseInDropTarget = false

        host.miniLog(
            "gesture_end shouldLaunch=$shouldLaunch commitByHint=$commitByHint " +
                "hintShowing=$host.dropTargetShowing releaseInDropTarget=$host.releaseInDropTarget"
        )

        host.lifecycleLog(
            "GESTURE_END " +
                "shouldLaunch=$shouldLaunch " +
                "commitByHint=$commitByHint " +
                "hintCommittedThisGesture=$host.hintCommittedThisGesture " +
                "dropTargetShowing=$host.dropTargetShowing " +
                "releaseInDropTarget=$host.releaseInDropTarget " +
                "component=${
                    runCatching {
                        host.getRunningTask(handler)
                            ?.let {
                                XposedHelpers.callMethod(
                                    it,
                                    "getTopComponent"
                                )
                            }
                    }.getOrNull()
                }"
        )

        host.debugLog(
            "GESTURE_END_ENTER " +
                "handler=${host.identity(handler)} " +
                "shouldLaunch=$shouldLaunch " +
                host.stateSnapshot()
        )

        host.hintDismissed = true
        host.gestureArmed = false
        host.releaseInDropTarget = false
        host.hintCommittedThisGesture = false

        host.hintPresenter.removeHint(
            immediate = true,
            reason = "gestureEnd"
        )

        if (!shouldLaunch) {
            return
        }

        val task =
            host.getRunningTask(handler)
                ?: return

        val topComponent =
            XposedHelpers.callMethod(
                task,
                "getTopComponent"
            ).cast<ComponentName?>()
                ?: return

        val key =
            XposedHelpers.getObjectField(
                task,
                "key"
            )

        val userId =
            XposedHelpers.getIntField(
                key,
                "userId"
            )

        val taskId =
            host.resolveTaskId(
                task = task,
                key = key
            )

        val recentsView =
            ObjectUtil.getObjectUntilSuperclass(
                handler,
                "mRecentsView"
            ) ?: return

        val context =
            XposedHelpers.callMethod(
                recentsView,
                "getContext"
            ) as? Context
                ?: return

        if (
            host.isBlacklisted(
                context = context,
                componentName = topComponent,
                userId = userId
            )
        ) {
            return
        }

        host.debugLog(
            "LAUNCH_ACCEPTED " +
                "component=$topComponent " +
                "userId=$userId " +
                "taskId=$taskId"
        )

        XposedHelpers.callMethod(
            gestureState,
            "setEndTarget",
            homeTarget
        )

        host.miniLaunchScheduler.schedule(
            context = context,
            topComponent = topComponent,
            userId = userId,
            taskId = taskId
        )
    }
}
