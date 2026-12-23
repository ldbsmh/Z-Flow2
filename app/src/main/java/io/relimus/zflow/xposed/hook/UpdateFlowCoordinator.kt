package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.gesture.SwipeProgressGate
import io.relimus.zflow.gesture.SwipeProgressRules
import io.relimus.zflow.gesture.SwipeProgressZone
import io.relimus.zflow.gesture.radial.RadialGestureGate
import io.relimus.zflow.utils.cast
import io.relimus.zflow.xposed.hook.HookSwipeConstants.PROGRESS_HIDE_THRESHOLD
import io.relimus.zflow.xposed.hook.HookSwipeConstants.PROGRESS_SHOW_THRESHOLD
import io.relimus.zflow.xposed.hook.HookSwipeConstants.UPDATE_HEARTBEAT_INTERVAL_MS

/**
 * updateSysUiFlags 回调的流程协调：进度分区变化/心跳日志、提示框的显示与收起判定。
 *
 * 从 HookSwipeGesture 搬出（原 235 行）。纯规则在 gesture-core 的 SwipeProgressGate /
 * SwipeProgressRules；这里只负责按原顺序调用并读写 hook 的状态。
 */
internal class UpdateFlowCoordinator(
    private val host: Host,
) {

    interface Host {
        var activeGestureHandler: Any?
        var updateCallbackCount: Long
        val progressGate: SwipeProgressGate
        var lastProgressZone: SwipeProgressZone
        var lastProgressZoneHandler: Any?
        var lastUpdateHeartbeatTime: Long
        var hintView: android.view.View?
        var hintDismissed: Boolean
        var gestureArmed: Boolean
        var releaseInDropTarget: Boolean
        var dropTargetShowing: Boolean
        var radialUsedThisGesture: Boolean
        val radialGate: RadialGestureGate
        val hintPresenter: HintPresenter

        fun debugLog(message: String)
        fun identity(value: Any?): String
        fun stateSnapshot(): String
        fun getRunningTask(handler: Any): Any?
        fun isBlacklisted(context: Context, componentName: ComponentName?, userId: Int): Boolean
    }

    internal fun handleUpdateSysUiFlags(
        handler: Any,
        progress: Float
    ) {
        /*
         * 二次保护：非当前活动 Handler 不允许修改全局手势和提示框状态。
         */
        if (!io.relimus.zflow.gesture.SwipeProgressRules.allowsUpdate(host.activeGestureHandler, handler)) {
            return
        }

        host.updateCallbackCount += 1L

        val now =
            SystemClock.uptimeMillis()

        val observation = host.progressGate.observe(
            handler = handler,
            progress = progress,
            now = now,
            heartbeatIntervalMs = UPDATE_HEARTBEAT_INTERVAL_MS,
        )

        if (observation.handlerChanged) {
            host.lastProgressZoneHandler = handler
            host.lastProgressZone = SwipeProgressZone.UNKNOWN
        }

        val zone = observation.zone

        if (observation.zoneChanged) {
            host.debugLog(
                "PROGRESS_ZONE " +
                    "$host.lastProgressZone->$zone " +
                    "progress=$progress " +
                    "handler=${host.identity(handler)} " +
                    "isActiveHandler=true " +
                    host.stateSnapshot()
            )

            host.lastProgressZone = zone
            host.lastUpdateHeartbeatTime = now
        } else if (observation.heartbeatDue) {
            host.lastUpdateHeartbeatTime = now

            host.debugLog(
                "UPDATE_HEARTBEAT " +
                    "progress=$progress " +
                    "zone=$zone " +
                    "callbackCount=$host.updateCallbackCount " +
                    "handler=${host.identity(handler)} " +
                    "isActiveHandler=true " +
                    host.stateSnapshot()
            )
        }

        if (!progress.isFinite()) {
            return
        }

        /*
         * 轮盘手势进行中不再显示落点提示：
         * 两套浮层同时出现会让用户不知道松手会发生什么。
         */
        if (host.radialUsedThisGesture || host.radialGate.isActive) {
            if (host.hintView != null) {
                host.hintPresenter.removeHint(immediate = true, reason = "radialActive")
            }
            return
        }

        val existingHint =
            host.hintView

        if (
            existingHint != null &&
            !existingHint.isAttachedToWindow
        ) {
            host.debugLog(
                "DETACHED_HINT_DETECTED " +
                    "view=${host.identity(existingHint)}"
            )

            existingHint.animate().cancel()

            if (host.hintView === existingHint) {
                host.hintView = null
            }

            host.dropTargetShowing = false
        }

        val hintShowing =
            host.hintView?.isAttachedToWindow == true

        // 进度分区 → 提示框动作的规则在 gesture-core 的 SwipeProgressRules 里。
        when (io.relimus.zflow.gesture.SwipeProgressRules.action(
            progress = progress,
            hideThreshold = PROGRESS_HIDE_THRESHOLD,
            showThreshold = PROGRESS_SHOW_THRESHOLD,
            hintDismissed = host.hintDismissed,
            gestureArmed = host.gestureArmed,
            zone = zone,
        )) {
            io.relimus.zflow.gesture.SwipeProgressAction.RESET_AND_REMOVE_HINT -> {
                host.hintDismissed = false
                host.gestureArmed = true
                host.releaseInDropTarget = false

                /*
                 * 只处理活动提示框，不重复处理已经消失中的 View。
                 */
                if (host.hintView != null) {
                    host.hintPresenter.removeHint(
                        immediate = false,
                        reason = "progressLow"
                    )
                }

                return
            }

            io.relimus.zflow.gesture.SwipeProgressAction.NOTHING -> return

            io.relimus.zflow.gesture.SwipeProgressAction.BLOCKED_BY_STATE -> {
                host.debugLog(
                    "SHOW_BLOCKED_BY_STATE " +
                        "progress=$progress " +
                        host.stateSnapshot()
                )
                return
            }

            io.relimus.zflow.gesture.SwipeProgressAction.SHOW_HINT -> Unit
        }

        val task =
            host.getRunningTask(handler)

        if (task == null) {
            host.debugLog(
                "SHOW_BLOCKED_NO_TASK " +
                    "handler=${host.identity(handler)} " +
                    "progress=$progress"
            )

            if (hintShowing) {
                host.hintPresenter.removeHint(
                    immediate = false,
                    reason = "noTask"
                )
            }

            return
        }

        val topComponent =
            runCatching {
                XposedHelpers.callMethod(
                    task,
                    "getTopComponent"
                ).cast<ComponentName?>()
            }.getOrNull()

        val userId =
            runCatching {
                val key =
                    XposedHelpers.getObjectField(
                        task,
                        "key"
                    )

                XposedHelpers.getIntField(
                    key,
                    "userId"
                )
            }.getOrDefault(0)

        val recentsView =
            ObjectUtil.getObjectUntilSuperclass(
                handler,
                "mRecentsView"
            )

        val context =
            recentsView?.let {
                XposedHelpers.callMethod(
                    it,
                    "getContext"
                ) as? Context
            }

        if (
            recentsView == null ||
            context == null
        ) {
            host.debugLog(
                "SHOW_BLOCKED_NO_RECENTS_CONTEXT " +
                    "handler=${host.identity(handler)}"
            )
            return
        }

        if (
            host.isBlacklisted(
                context = context,
                componentName = topComponent,
                userId = userId
            )
        ) {
            if (hintShowing) {
                host.hintPresenter.removeHint(
                    immediate = false,
                    reason = "blacklisted"
                )
            }

            return
        }

        if (
            host.hintView?.isAttachedToWindow ==
            true
        ) {
            return
        }

        host.debugLog(
            "SHOW_REQUEST " +
                "handler=${host.identity(handler)} " +
                "progress=$progress " +
                "component=$topComponent"
        )

        host.hintPresenter.showHint(handler)
    }
}
