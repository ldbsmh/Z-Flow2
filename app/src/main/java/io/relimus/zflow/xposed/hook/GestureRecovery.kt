package io.relimus.zflow.xposed.hook

import android.view.ViewGroup
import io.relimus.zflow.gesture.SwipeProgressZone
import io.relimus.zflow.xposed.ui.radial.RadialTrace
import java.lang.ref.WeakReference

/**
 * 手势异常恢复（recoverFromGestureFailure）：把上一轮遗留的提示框、提交标记、
 * 轮盘状态全部清回初始态。
 *
 * 从 HookSwipeGesture 搬出（原 80 行）。View 的取消动画与摘除保留原样。
 */
internal class GestureRecovery(
    private val host: Host,
) {

    interface Host {
        var gestureGeneration: Long
        var activeGestureHandler: Any?
        var hintView: android.view.View?
        var dismissingHintView: android.view.View?
        var dropTargetShowing: Boolean
        var releaseInDropTarget: Boolean
        var hintCommittedThisGesture: Boolean
        var hintDismissed: Boolean
        var gestureArmed: Boolean
        var gestureDisplayMode: HintPresenter.GestureDisplayMode
        var lastProgressZoneHandler: Any?
        var lastProgressZone: SwipeProgressZone
        val radialController: RadialGestureController

        fun debugLog(message: String)
        fun stateSnapshot(): String
    }

    internal fun recoverFromGestureFailure() {
        host.debugLog(
            "RECOVER_ENTER " +
                host.stateSnapshot()
        )

        host.gestureGeneration += 1L
        host.activeGestureHandler = null

        host.radialController.clearRadialState()

        val activeView =
            host.hintView

        val dismissingView =
            host.dismissingHintView

        host.hintView = null
        host.dismissingHintView = null

        try {
            activeView?.animate()?.cancel()

            (activeView?.parent as? ViewGroup)
                ?.removeView(activeView)
        } catch (_: Throwable) {
        }

        try {
            if (
                dismissingView != null &&
                dismissingView !== activeView
            ) {
                dismissingView.animate().cancel()

                (dismissingView.parent as? ViewGroup)
                    ?.removeView(dismissingView)
            }
        } catch (_: Throwable) {
        }

        host.dropTargetShowing = false
        host.releaseInDropTarget = false
        host.hintCommittedThisGesture = false
        host.hintDismissed = false
        host.gestureArmed = true

        host.gestureDisplayMode =
            HintPresenter.GestureDisplayMode.NONE

        host.lastProgressZoneHandler = null
        host.lastProgressZone = SwipeProgressZone.UNKNOWN

        PortraitSwipeGestureHandler.reset()
        LandscapeSwipeGestureHandler.reset()

        host.debugLog(
            "RECOVER_FINISHED " +
                host.stateSnapshot()
        )
    }
}
