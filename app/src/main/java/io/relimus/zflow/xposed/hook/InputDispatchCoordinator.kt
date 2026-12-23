package io.relimus.zflow.xposed.hook

import android.content.Context
import android.view.MotionEvent
import de.robv.android.xposed.XC_MethodHook
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.gesture.radial.RadialGestureGate
import io.relimus.zflow.xposed.ui.radial.RadialMenuController
import io.relimus.zflow.xposed.ui.radial.RadialTrace
import java.lang.ref.WeakReference

/**
 * 输入事件分发：同一物理事件只处理一次（eventKey 去重）、事件接收器兜底不吞、
 * 以及 DOWN/MOVE/UP/CANCEL 时轮盘与落点提示的协作。
 *
 * 从 HookSwipeGesture 搬出（原 handleInputEvent + processInputEvent ≈ 380 行）。
 */
internal class InputDispatchCoordinator(
    private val host: Host,
) {

    interface Host {
        var lastProcessedEventKey: Long
        var lastProcessedEventHandled: Boolean
        var receiverSwallowBlockedLogged: Boolean
        val loggedHookOwners: MutableSet<String>
        var cachedSwipeContext: WeakReference<Context>?
        var inputDownCount: Long
        var releaseInDropTarget: Boolean
        var hintView: android.view.View?
        var dismissingHintView: android.view.View?
        var dropTargetShowing: Boolean
        var hintDismissed: Boolean
        var gestureArmed: Boolean
        var gestureDisplayMode: HintPresenter.GestureDisplayMode
        val radialGate: RadialGestureGate
        val radialController: RadialGestureController

        fun isEventReceiverOwner(target: Any?): Boolean
        fun resolveContext(target: Any?): Context?
        fun appContext(): Context?
        fun lifecycleLog(message: String)
        fun identity(value: Any?): String
    }

    internal fun handleInputEvent(
        param: XC_MethodHook.MethodHookParam
    ): Boolean {
        // Android 17 起入口方法参数可能声明为 InputEvent，
        // 也可能出现在非首位参数上，这里逐个参数寻找 MotionEvent。
        val event =
            param.args
                ?.firstOrNull { it is MotionEvent }
                as? MotionEvent
                ?: return false

        val action = event.actionMasked

        if (
            action != MotionEvent.ACTION_DOWN &&
            action != MotionEvent.ACTION_MOVE &&
            action != MotionEvent.ACTION_UP &&
            action != MotionEvent.ACTION_CANCEL
        ) {
            return false
        }

        /*
         * 同一个物理事件会被多个入口各投递一次（TIS 的 handler、输入接收器…）。
         * 状态机只能跑一次：跑第二次时，第一条回调刚设好的 ARMED 会被当成
         * 「上一轮的残留」清掉（日志里的 "down: reap stale gesture state=ARMED" 就是它），
         * 顺手还会 dismiss 掉刚建好的悬浮窗。
         */
        val eventKey = event.eventTime * 31L + event.downTime * 7L + action
        if (eventKey == host.lastProcessedEventKey) return host.lastProcessedEventHandled

        /*
         * 兜底闸：即便候选名单里又混进了事件接收器，这里也绝不吞。
         * 吞掉它的方法体等于吞掉 `finishInputEvent`，5 秒后就是
         * 「进程 system 没有响应（recents_animation_input_consumer）」。
         */
        if (host.isEventReceiverOwner(param.thisObject)) {
            if (!host.receiverSwallowBlockedLogged) {
                host.receiverSwallowBlockedLogged = true
                RadialTrace.log(
                    "skip swallow: hook owner ${param.thisObject?.javaClass?.name} " +
                        "owns finishInputEvent"
                )
            }
            return false
        }

        // 首次见到某个入口时记一行，方便对照「到底是哪一层在收事件」。
        val owner = param.thisObject?.javaClass?.name ?: param.method?.declaringClass?.name
        if (owner != null && host.loggedHookOwners.add(owner)) {
            RadialTrace.log("hook owner=$owner method=${param.method?.name}")
        }

        val handled = processInputEvent(param, event, action)
        host.lastProcessedEventKey = eventKey
        host.lastProcessedEventHandled = handled
        return handled
    }

    private fun processInputEvent(
        param: XC_MethodHook.MethodHookParam,
        event: MotionEvent,
        action: Int,
    ): Boolean {
        // thisObject 不再保证是 TouchInteractionService 本身
        // （可能是 TISBinder / InputConsumer 等内部对象），
        // 因此从多个来源解析可用的 Context。
        val ctx = host.cachedSwipeContext?.get()
            ?: host.resolveContext(param.thisObject)
            ?: host.appContext()

        if (ctx != null) {
            host.cachedSwipeContext = java.lang.ref.WeakReference(ctx)
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                host.inputDownCount += 1L
                host.releaseInDropTarget = false

                /*
                 * 新的一条输入序列开始，先把上一轮的残留清干净。
                 *
                 * armRadialGesture 只会 reset 状态机，不会摘悬浮窗；而 UP 一旦丢失，
                 * 悬浮窗会一直挂在屏幕上、host.radialGate 也一直 active，
                 * 之后每条 MOVE 都会被当成「本轮轮盘」吞掉 —— 这就是
                 * 「进程 system 没有响应」的来源。
                 */
                if (host.radialGate.isActive || RadialMenuController.isShowing) {
                    RadialTrace.log(
                        "down: reap stale gesture state=${host.radialGate.state} " +
                            "showing=${RadialMenuController.isShowing}"
                    )
                    host.radialController.clearRadialState()
                }

                /*
                 * ACTION_DOWN 表示开始了一条新的输入序列。
                 *
                 * 某些情况下，上一轮手势结束后，活动 Handler 不会再报告
                 * progress < PROGRESS_HIDE_THRESHOLD，导致状态一直停留在：
                 *
                 * host.gestureArmed = false
                 * host.hintDismissed = true
                 *
                 * 当前没有活动提示框时，可以安全解除上一轮锁定。
                 */
                if (
                    host.hintView == null &&
                    host.dismissingHintView == null &&
                    !host.dropTargetShowing
                ) {
                    host.hintDismissed = false
                    host.gestureArmed = true

                    // 清理过期命中矩形
                    PortraitSwipeGestureHandler.reset()
                    LandscapeSwipeGestureHandler.reset()
                    host.gestureDisplayMode = HintPresenter.GestureDisplayMode.NONE
                }

                // 底角轮盘：只记录触发区命中，是否展开留给 MOVE 决定。
                host.radialController.armRadialGesture(ctx, event, param.thisObject)

                /*
                 * 热区命中就地吞掉这条手势。
                 *
                 * 只要把 DOWN 放给 Launcher，它就会自己跑一遍上滑手势，
                 * 轮盘会和最近任务卡片同时出现在屏幕上；而一旦 Launcher
                 * 开始跑手势，就没有干净的撤销手段了。
                 */
                if (host.radialGate.isActive) return true
            }

            MotionEvent.ACTION_MOVE -> {
                // 轮盘展开后，指针只喂给轮盘，不再走落点提示的命中测试。
                if (host.radialController.handleRadialMove(ctx, event)) return true

                if (host.radialGate.isActive) {
                    /*
                     * 状态还停在 ARMED、没到展开条件。
                     *
                     * 位移一旦越过判定阈值却又不满足「斜向上」
                     * （典型是沿底边横滑的返回手势、以及从底角往下拖），
                     * 就必须立刻放手。继续扣着这条 MOVE 的代价不是「手势失灵」，
                     * 而是 Launcher 的 recents_animation_input_consumer 永远等不到
                     * 后续事件，InputDispatcher 等满 5 秒后把 ANR 记到 system 进程上。
                     */
                    if (host.radialGate.shouldAbandon(event.rawX, event.rawY)) {
                        RadialTrace.log(
                            "abandon: direction rejected " +
                                "xy=(${event.rawX.toInt()},${event.rawY.toInt()}) " +
                                "down=(${host.radialGate.downX.toInt()},${host.radialGate.downY.toInt()})"
                        )
                        host.radialController.clearRadialState()
                        return false
                    }
                    // 位移还不到阈值：继续暂扣（手指刚动，事件极少），并顺延看门狗。
                    host.radialController.armRadialWatchdog()
                    return true
                }

                val target =
                    host.hintView ?: return false

                if (
                    !host.dropTargetShowing ||
                    !target.isAttachedToWindow
                ) {
                    return false
                }

                when (host.gestureDisplayMode) {
                    HintPresenter.GestureDisplayMode.PORTRAIT -> {
                        PortraitSwipeGestureHandler
                            .updateHitRect(target)
                    }

                    HintPresenter.GestureDisplayMode.LANDSCAPE -> {
                        LandscapeSwipeGestureHandler
                            .updateHitRects(target)
                    }

                    HintPresenter.GestureDisplayMode.NONE -> Unit
                }
            }

            MotionEvent.ACTION_UP -> {
                /*
                 * 一旦在 DOWN 阶段吞掉了事件，这条手势的 UP 也必须吞掉：
                 * Launcher 从没见过 DOWN，突然收到一个孤立 UP 更容易出问题。
                 */
                val wasHandled = host.radialGate.isActive || RadialMenuController.isShowing
                if (host.radialController.handleRadialUp(ctx)) return true
                if (wasHandled) return true

                val target = host.hintView

                val inside =
                    if (
                        host.dropTargetShowing &&
                        target != null &&
                        target.isAttachedToWindow
                    ) {
                        when (host.gestureDisplayMode) {
                            HintPresenter.GestureDisplayMode.PORTRAIT -> {
                                PortraitSwipeGestureHandler.updateHitRect(target)
                                PortraitSwipeGestureHandler.isPointerInside(event)
                            }

                            HintPresenter.GestureDisplayMode.LANDSCAPE -> {
                                LandscapeSwipeGestureHandler.updateHitRects(target)
                                LandscapeSwipeGestureHandler.isPointerInside(event)
                            }

                            HintPresenter.GestureDisplayMode.NONE -> false
                        }
                    } else {
                        false
                    }

                host.releaseInDropTarget = inside

                // 关键诊断：ACTION_UP 时抬手点与命中区域的关系。
                // 若 host.dropTargetShowing=false / target=null，说明提示框已被提前移除；
                // 若 inside=false 但坐标其实在 hitRect 内，说明坐标系不一致。
                host.lifecycleLog(
                    "INPUT_UP inside=$inside " +
                        "host.dropTargetShowing=$host.dropTargetShowing " +
                        "target=${host.identity(target)} " +
                        "targetAttached=${target?.isAttachedToWindow} " +
                        "mode=$host.gestureDisplayMode " +
                        "raw=(${event.rawX},${event.rawY}) " +
                        "local=(${event.x},${event.y}) " +
                        "pointerCount=${event.pointerCount} " +
                        "portraitHit=${PortraitSwipeGestureHandler.debugState()} " +
                        "downCount=$host.inputDownCount"
                )
            }

            MotionEvent.ACTION_CANCEL -> {
                val consumed = host.radialGate.isActive || RadialMenuController.isShowing
                host.releaseInDropTarget = false
                RadialMenuController.dismiss()
                host.radialGate.finish()
                        host.radialController.disarmRadialWatchdog()
                if (consumed) return true
            }
        }
        return false
    }
}
