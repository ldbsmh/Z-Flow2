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

    /** 本条输入序列的主指针（ACTION_DOWN 的那根手指）；-1 表示没有进行中的序列。 */
    private var primaryPointerId = -1

    /**
     * 已被多指 / CANCEL 作废的输入序列的 downTime。
     *
     * 这条序列后续的 MOVE/UP 只放行给 Launcher、我们自己不再处理：
     * 主指针抬起后 index 0 会换成另一根手指，raw 坐标随之跳变，
     * 继续拿它判轮盘选中 / 落点命中等于替用户乱选。
     */
    private var cancelledDownTime = Long.MIN_VALUE

    interface Host {
        var lastProcessedEventKey: Long
        var lastProcessedEventHandled: Boolean
        var receiverSwallowBlockedLogged: Boolean
        val loggedHookOwners: MutableSet<String>
        var cachedSwipeContext: WeakReference<Context>?
        var inputDownCount: Long
        var releaseInDropTarget: Boolean
        var hintCommittedThisGesture: Boolean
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
            action != MotionEvent.ACTION_CANCEL &&
            action != MotionEvent.ACTION_POINTER_DOWN &&
            action != MotionEvent.ACTION_POINTER_UP
        ) {
            return false
        }

        /*
         * 兜底闸：即便候选名单里又混进了事件接收器，这里也绝不吞。
         * 吞掉它的方法体等于吞掉 `finishInputEvent`，5 秒后就是
         * 「进程 system 没有响应（recents_animation_input_consumer）」。
         *
         * 必须排在去重**之前**：同一事件先经 TIS 入口被吞（handled=true 已记录），
         * 再经接收器入口进来时，去重会把 true 原样返回，等于还是吞了接收器。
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

        /*
         * 同一个物理事件会被多个入口各投递一次（TIS 的 handler、输入接收器…）。
         * 状态机只能跑一次：跑第二次时，第一条回调刚设好的 ARMED 会被当成
         * 「上一轮的残留」清掉（日志里的 "down: reap stale gesture state=ARMED" 就是它），
         * 顺手还会 dismiss 掉刚建好的悬浮窗。
         */
        val eventKey = eventKey(event)
        if (eventKey == host.lastProcessedEventKey) return host.lastProcessedEventHandled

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

    /**
     * 物理事件的去重键。
     *
     * 只用 eventTime/downTime/action 不够：高刷新率下同一毫秒能来两条坐标不同的
     * MOVE（批量采样 / 不同入口的投递时序），只看时间会把第二条当重复误杀，
     * 表现为轮盘选中跳格、落点命中少算一步。因此把 actionIndex、指针数以及
     * 每根指针的 id 与坐标都混进来；同一物理事件被多个入口重复投递时这些字段
     * 完全一致，仍能正确去重。
     */
    private fun eventKey(event: MotionEvent): Long {
        var hash = -3750763034362895579L // FNV-1a 64 offset basis
        fun mix(value: Long) {
            hash = (hash xor value) * 1099511628211L // FNV prime
        }
        mix(event.eventTime)
        mix(event.downTime)
        mix(event.action.toLong())
        mix(event.actionIndex.toLong())
        mix(event.pointerCount.toLong())
        mix(event.deviceId.toLong())
        mix(event.source.toLong())
        for (index in 0 until event.pointerCount) {
            mix(event.getPointerId(index).toLong())
            // 用 raw（屏幕）坐标不用 local：同一事件经不同窗口投递时 local
            // 坐标带窗口偏移，混进去会让重复投递算出不同键、去重失效。
            mix(event.getRawX(index).toRawBits().toLong())
            mix(event.getRawY(index).toRawBits().toLong())
        }
        // 初始 lastProcessedEventKey 为 0，键恰好算出 0 时第一条事件会被误判重复。
        return if (hash == 0L) 1L else hash
    }

    /**
     * 作废本条输入序列：轮盘不提交、提示框提交标记清掉，后续事件只放行不处理。
     *
     * 多指（第二根手指按下 / 主指针先抬起）和 ACTION_CANCEL 都走这里。
     * hintDismissed/gestureArmed 一并置成手势结束态，挡住 UpdateFlow 在
     * 取消之后又把提示框重新 show 出来、把 hintCommitted 重新置 true；
     * 下一条 DOWN / beginGesture 会把它们复位。
     */
    private fun cancelGestureSequence(event: MotionEvent, reason: String, immediate: Boolean) {
        RadialTrace.log(
            "cancel sequence reason=$reason downTime=${event.downTime} " +
                "pointers=${event.pointerCount} gate=${host.radialGate.state} " +
                "showing=${RadialMenuController.isShowing}"
        )
        cancelledDownTime = event.downTime
        host.hintCommittedThisGesture = false
        host.releaseInDropTarget = false
        host.dropTargetShowing = false
        host.hintDismissed = true
        host.gestureArmed = false
        host.radialController.cancelRadialGesture(immediate = immediate)
    }

    /** 这条序列是否已经作废（多指 / CANCEL 后只放行、不再处理）。 */
    private fun isCancelledSequence(event: MotionEvent): Boolean =
        event.downTime == cancelledDownTime

    /** 轮盘或提示框是否正在接管这条序列（决定多指时要不要作废）。 */
    private fun hasGestureState(): Boolean =
        host.radialGate.isActive ||
            RadialMenuController.isShowing ||
            host.dropTargetShowing ||
            host.hintCommittedThisGesture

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
                // 新序列：主指针以这根手指为准；上一轮的提交标记/作废标记不许串过来。
                primaryPointerId =
                    if (event.pointerCount > 0) event.getPointerId(0) else -1
                cancelledDownTime = Long.MIN_VALUE
                host.hintCommittedThisGesture = false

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

            MotionEvent.ACTION_POINTER_DOWN -> {
                /*
                 * 第二根手指落下：这条序列不再是单指上滑。
                 * 轮盘/提示框正在接管时整条作废（不提交），后续事件放行给
                 * Launcher 自己处理多指；没接管时（桌面捏合等）完全不插手。
                 */
                if (isCancelledSequence(event)) return false
                if (hasGestureState()) {
                    cancelGestureSequence(event, "pointer_down", immediate = true)
                }
                return false
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (isCancelledSequence(event)) return false
                val liftingId =
                    if (event.pointerCount > 0) {
                        event.getPointerId(event.actionIndex.coerceIn(0, event.pointerCount - 1))
                    } else {
                        -1
                    }
                /*
                 * 主指针先抬起、还有手指留在屏幕上：index 0 换人，raw 坐标跳变。
                 * 与其跟踪新主指针继续判选中，不如整条作废——保守且不会误启动。
                 * 抬起的是副指针时主指针没变，但 POINTER_DOWN 时序列通常已作废。
                 */
                if (liftingId == primaryPointerId && hasGestureState()) {
                    cancelGestureSequence(event, "primary_pointer_up", immediate = true)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                // 已作废的序列只放行，不再喂轮盘/提示框（坐标可能已换手指）。
                if (isCancelledSequence(event)) return false
                /*
                 * POINTER_DOWN/UP 可能没送达这个入口（不同 ROM 的投递差异），
                 * MOVE 时再兜一层：多指、或主指针已经不在事件里，都作废。
                 */
                if (hasGestureState() &&
                    (event.pointerCount > 1 ||
                        (primaryPointerId >= 0 &&
                            event.findPointerIndex(primaryPointerId) < 0))
                ) {
                    cancelGestureSequence(event, "move_multi_pointer", immediate = true)
                    return false
                }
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
                // 已作废的序列：抬手不提交任何东西，只放行并收尾主指针记录。
                if (isCancelledSequence(event)) {
                    primaryPointerId = -1
                    return false
                }
                /*
                 * 抬起的不是主指针（主指针的 POINTER_UP 没送达这里）：
                 * 这根手指的坐标和起手点无关，拿它提交轮盘/落点都会误启动，整条作废。
                 */
                val liftingId =
                    if (event.pointerCount > 0) event.getPointerId(0) else -1
                if (primaryPointerId >= 0 && liftingId != primaryPointerId &&
                    hasGestureState()
                ) {
                    cancelGestureSequence(event, "up_wrong_pointer", immediate = true)
                    primaryPointerId = -1
                    return false
                }
                primaryPointerId = -1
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
                        "landscapeHit=${LandscapeSwipeGestureHandler.debugState()} " +
                        "downCount=$host.inputDownCount"
                )
            }

            MotionEvent.ACTION_CANCEL -> {
                /*
                 * 取消手势绝不能启动任何东西：除了摘轮盘，还必须清提示框提交状态。
                 * 以前这里只清 releaseInDropTarget，hintCommittedThisGesture 还留着，
                 * 之后 handleGestureEnd 读到 hintCommitted && dropTargetShowing
                 * 仍会把已取消的手势当成提交，顺手开一个小窗。
                 */
                val consumed = host.radialGate.isActive || RadialMenuController.isShowing
                primaryPointerId = -1
                cancelGestureSequence(event, "action_cancel", immediate = false)
                if (consumed) return true
            }
        }
        return false
    }
}
