package io.relimus.zflow.xposed.hook

import io.relimus.zflow.gesture.radial.RadialTriggerArea
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.broadcast.StartFreeformReceiver
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.LandscapeAppsProvider
import io.relimus.zflow.providers.RemoteSettings
import io.relimus.zflow.utils.cast
import io.relimus.zflow.xposed.hook.utils.InputPilfer
import io.relimus.zflow.xposed.hook.utils.XLog
import io.relimus.zflow.xposed.hook.HookSwipeConstants.DEBUG_TAG
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_TAG
import io.relimus.zflow.xposed.hook.HookSwipeConstants.HINT_ANIM_DURATION
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_LAUNCH_DELAY_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_LAUNCH_DEBOUNCE_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.INIT_DEDUPLICATION_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.UPDATE_DEDUPLICATION_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.UPDATE_HEARTBEAT_INTERVAL_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.PROGRESS_SHOW_THRESHOLD
import io.relimus.zflow.xposed.hook.HookSwipeConstants.PROGRESS_HIDE_THRESHOLD
import io.relimus.zflow.xposed.hook.HookSwipeConstants.RADIAL_ARMED_TIMEOUT_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.RADIAL_REVEALED_TIMEOUT_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.FLAG_CACHE_TTL_MS
import io.relimus.zflow.gesture.SwipeProgressZone
import io.relimus.zflow.gesture.radial.RadialCorner
import io.relimus.zflow.gesture.radial.RadialGestureGate
import io.relimus.zflow.xposed.ui.radial.RadialItem
import io.relimus.zflow.xposed.ui.radial.RadialMenuController
import io.relimus.zflow.xposed.ui.radial.RadialTrace
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object HookSwipeGesture {

    // 日志/身份函数在 SwipeLogging 对象里；这里保留同名包装，调用点不改。
    private fun debugLog(message: String) = SwipeLogging.debugLog(message)
    private fun lifecycleLog(message: String) = SwipeLogging.lifecycleLog(message)
    private fun miniLog(message: String) = SwipeLogging.miniLog(message)
    private fun reportUnavailable(operation: String, throwable: Throwable) = SwipeLogging.reportUnavailable(operation, throwable)
    private fun identity(value: Any?): String = SwipeLogging.identity(value)



    /**
     * 一次手势只允许产出一个窗口。
     *
     * Launcher3 在同一次上滑里可能把 runOnceAtState/onStateSetEndTarget 走两遍
     * （onSwipeUpAnimationComplete 与状态机各一次），且 taskId 在两次之间可能已经
     * 从 X 变成 X+1，导致下游按 "pkg|class|user|taskId" 去重拦不住。
     * 这里用一个与 taskId 无关的时间闸门兜底：
     * [MINI_LAUNCH_DEBOUNCE_MS] 内的重复提交直接丢弃，只认第一次。
     */


    /** 卡片上滑开小窗链路的 logcat 锚点标签，跨进程统一用它过滤。 */

    /*
     * 父类与子类的同一次 initStateCallbacks 调用可能均被 Hook。
     * 同一个 Handler 在该时间内只初始化一次。
     *
     * 32ms 太短：AbsSwipeUpHandler / LauncherSwipeHandlerV2 / FallbackSwipeHandler
     * 三个 Hook 入口之间存在帧间隔，一旦跨过 32ms 就会对同一个 handler 再走一次
     * beginGesture，gestureGeneration 递增，两代 runOnceAtState 回调各自成立，
     * 于是同一次上滑发出两次广播（表现为一次手势开两个小窗）。
     * 一个手势的完整生命周期远小于 600ms，取 600ms 只会合并同一次初始化。
     */

    /*
     * 父类与子类的 updateSysUiFlags Hook 可能在同一调用链中触发。
     */


    // 诊断日志总开关，默认关闭，避免刷屏
    private const val ENABLE_DIAGNOSTIC_LOGS = false

    /*
     * 触发区几何（摆放位置、尺寸、镜像）已经搬到
     * io.relimus.zflow.providers.RadialTriggerSettings：
     * 那边是纯函数，可以直接在 JVM 单测里覆盖「命中区随设置移动」，
     * 不必为一次几何改动跑真机。
     */

    /**
     * 已按下但还没展开时，扣着事件的最长时间（毫秒）。
     *
     * 这段时间里屏幕上什么都没有，用户看到的就是「按下去没反应」，
     * 扣久了等同于卡死。位移一旦越过判定阈值，MOVE 分支会立刻给出
     * 「展开」或「放弃」的结论，只有手指一直不动才会走到这个超时。
     */

    /**
     * 轮盘已经展开后，无事件的最长时间（毫秒）。
     *
     * 比 [RADIAL_ARMED_TIMEOUT_MS] 宽松得多：此时轮盘是可见的，用户看得懂
     * 自己在干什么，停下来挑一两秒很正常，不该被硬切掉。
     *
     * 它和 InputDispatcher 的 5 秒并不冲突：ANR 的前提是「有事件送不进去」，
     * 而按住不动本身不产生新事件；真要有新事件（手指动了）就会重挂看门狗。
     */

    /**
     * 轮盘开关缓存的有效期。
     *
     * 不能永久缓存：用户在设置页把开关关掉后，桌面进程（本 Hook 所在进程）
     * 如果不重新读一次，会一直按旧值放行。3 秒足够便宜，也能让开关很快生效。
     */

    @Volatile
    private var inited = false

    private var hookGeneration = -1L

    private var hintView: View? = null
    private var dismissingHintView: View? = null

    /** 提示框的展示状态规则在 zflow-core 的 HintState（可 JVM 测试）；下面三个字段是它的视图。 */
    private val hintState = io.relimus.zflow.core.HintState()

    private var hintDismissed: Boolean
        get() = hintState.dismissed()
        set(value) {
            if (value) hintState.markDismissed()
            // 「已忽略」只能由 markDismissed 置 true；置 false 的调用点都在手势 / 进度重置里，
            // 走 armState 的语义（清掉忽略标记，不动形态）。
            else hintState.resetsDismissed()
        }

    @Volatile
    private var gestureArmed = true

    @Volatile
    private var releaseInDropTarget = false

    private var dropTargetShowing: Boolean
        get() = hintState.isShowing()
        set(value) {
            // 只表示「正在展示」；置 false 不代表进入退场，退场由 removeHint 显式改成 dismissing。
            if (value) hintState.showing(hintState.displayMode()) else hintState.notShowing()
        }

    private val mainHandler =
        Handler(Looper.getMainLooper())





    /**
     * 三层去重规则（初始化窗口 / 提交标记消费 / 启动时间闸）在 gesture-core 的
     * SwipeLaunchGate 里；这里只保留它的实例与 Android 侧的调度（Handler / Runnable）。
     */
    private val launchGate = io.relimus.zflow.gesture.SwipeLaunchGate(
        initWindowMs = INIT_DEDUPLICATION_MS,
        launchWindowMs = MINI_LAUNCH_DEBOUNCE_MS,
    )

    /** 小窗启动广播的调度（Handler / Runnable）在 MiniLaunchScheduler。 */
    private val miniLaunchScheduler = MiniLaunchScheduler(
        mainHandler = mainHandler,
        launchGate = launchGate,
        miniLog = ::miniLog,
        reportUnavailable = ::reportUnavailable,
    )

    // 展示形态枚举定义在 HintPresenter；hook 内直接用 HintPresenter.GestureDisplayMode。

    private var gestureDisplayMode: HintPresenter.GestureDisplayMode
        get() = HintPresenter.GestureDisplayMode.valueOf(hintState.displayMode())
        set(value) {
            hintState.mode(value.name)
        }

    private var gestureGeneration = 0L
    private var activeGestureHandler: Any? = null

    private val callbackGate = io.relimus.zflow.gesture.SwipeCallbackGate()

    // 进度分区枚举在 gesture-core 的 SwipeProgressZone。

    /** 进度分区与更新去重的规则在 gesture-core 的 SwipeProgressGate（可 JVM 测试）。 */
    private val progressGate = io.relimus.zflow.gesture.SwipeProgressGate(
        hideThreshold = PROGRESS_HIDE_THRESHOLD,
        showThreshold = PROGRESS_SHOW_THRESHOLD,
        updateDeduplicationMs = UPDATE_DEDUPLICATION_MS,
    )

    private var lastProgressZone =
        SwipeProgressZone.UNKNOWN

    // 记录当前 progress zone 所属的 Handler，避免被不同 Handler 污染
    private var lastProgressZoneHandler: Any? = null

    private var lastUpdateHeartbeatTime = 0L
    private var updateCallbackCount = 0L
    private var inputDownCount = 0L

    /**
     * 标记当前手势已进入“可提交启动”状态。
     *
     * 在 Android 17 上，自绘的提示框（drop target）会正常显示（日志 SHOW_HINT_ADDED /
     * SHOW_HINT_POSITIONED 可见，dropTargetShowing=true 且 hintView 已 attach），
     * 但 Launcher3 的原始输入流不再把抬手 ACTION_UP 送到我们 Hook 的入口
     * （INPUT_UP 诊断永远不出现）。于是依赖 Action_UP 命中测试的 releaseInDropTarget
     * 恒为 false，handleGestureEnd 的 shouldLaunch 恒为 false，小窗永远不会启动。
     *
     * 因此把手势“是否提交”的判决从脆弱的 raw-motion 命中测试，
     * 改为：提示框确实显示出来了（用户上滑足够高，已展示 drop target），
     * 且本次手势没有中途被取消。抬手时若提示框正显示，即视为提交。
     */
    @Volatile
    private var hintCommittedThisGesture = false

    // ===== 底角轮盘 =====

    /**
     * 轮盘手势状态机。每次 ACTION_DOWN 按当前 touch slop 重新创建，
     * 因此这里不是 val。
     */
    private var radialGate = RadialGestureGate(revealSlopPx = 24f)

    /** 本次手势的圆心内缩量（px）：由触发区的中心决定，展开时原样传给轮盘。 */
    @Volatile
    private var radialOriginInsetX = 0f

    @Volatile
    private var radialOriginInsetY = 0f

    /** 本次手势是否已经把输入从桌面窗口手里抢过来（只抢一次，UP 时不用重复）。 */
    @Volatile
    private var radialPilferedThisGesture = false

    /** 输入回调的 thisObject，抢输入时要用它当反射起点。 */
    @Volatile
    private var radialHookTarget: Any? = null

    /**
     * 上一条已处理事件的身份，用于「同一事件被多个 hook 各投递一次」时只跑一遍状态机。
     * 键由 eventTime/downTime/action 组成，够区分不同事件。
     */
    @Volatile
    private var lastProcessedEventKey = 0L

    @Volatile
    private var lastProcessedEventHandled = false

    /** 「因为入口是事件接收器而拒绝吞事件」只记一次日志，避免每个事件都刷屏。 */
    @Volatile
    private var receiverSwallowBlockedLogged = false

    /** 已经打印过日志的入口类名（每个进程每种入口一行）。 */
    private val loggedHookOwners = HashSet<String>()

    /** 上一次成功读到的触发点配置；Provider 短暂不可用时沿用它，避免触发点跳变。 */
    @Volatile
    private var radialTriggerConfig = RadialTriggerArea.Config()

    /** 触发点配置读取失败后的退避时间戳（避免每条 DOWN 都去撞一次 Binder）。 */
    @Volatile
    private var radialTriggerRetryAt = 0L

    /** 本次手势是否已经尝试过展开（用于只记一次失败原因，避免每个 MOVE 刷日志）。 */
    @Volatile
    private var radialRevealAttempted = false

    /** 起手日志的节流时间戳：每次 DOWN 都记录，但相邻两次至少间隔 200ms。 */
    @Volatile
    private var lastRadialDownTraceAt = 0L

    /** 「轮盘没有可显示应用」的提示每个进程只弹一次。 */
    @Volatile
    private var radialEmptyToastShown = false

    /**
     * 上一次成功用于挂载浮层的父容器。
     *
     * 轮盘靠 activeGestureHandler 反查 mRecentsView 来定位父容器，
     * 但 Handler 在某些 ROM 上可能已被回收/替换；落点提示成功挂过一次后，
     * 这里留一份弱引用作为兜底，避免「提示能显示、轮盘却挂不上去」。
     */
    private var radialParentRef: java.lang.ref.WeakReference<ViewGroup>? = null

    /** 本次手势是否由轮盘接管（已展开过）。 */
    @Volatile
    private var radialUsedThisGesture = false

    /** 本次手势是否真的启动了轮盘里的小窗（决定要不要把落点改成 HOME）。 */
    @Volatile
    private var radialLaunchedThisGesture = false

    /**
     * 轮盘开关的读值缓存。
     *
     * 跨进程读 SharedPreferences（模块进程 → Provider）刚开机或刚安装的那一小段时间里
     * 可能拿不到结果，此时不能把它当成「关闭」——否则刚打开开关的用户会看到
     * 手势完全没反应，而重启后又好了。三态语义：null = 未知。
     */
    @Volatile
    private var radialFlagCache: Boolean? = null

    /** [radialFlagCache] 的写入时刻，用于 TTL 失效。 */
    @Volatile
    private var radialFlagAt = 0L

    /** 后台补读开关的节流时间戳，避免每次 DOWN 都起线程。 */
    @Volatile
    private var radialFlagRetryAt = 0L

    /**
     * 轮盘手势的看门狗。
     *
     * 为什么非有不可：这条 ROM 上 `ACTION_UP` 并不可靠，而我们又在 DOWN 阶段
     * 就把事件吞掉了 —— Launcher 因此根本不会创建 `AbsSwipeUpHandler`，
     * `handleGestureEnd` 里的那次「补提交」永远不会执行。两件事叠起来就是：
     * UP 一丢，`radialGate` 永久停在 ARMED/REVEALED，悬浮窗也一直挂着，
     * 之后任何一条 MOVE 都会被当成「轮盘还在展开」吞掉。
     *
     * Launcher 的 `recents_animation_input_consumer` 收不到后续事件，
     * InputDispatcher 等满 5 秒后报 `Input dispatching timed out`；
     * 因为这个 consumer 注册在 system 侧，ANR 会归到 system 进程，
     * 用户看到的就是「进程 system 没有响应」。
     *
     * 超时只清理、不提交：输入流已经断了，用户并没有完成「滑到目标再松手」，
     * 这时替他启动一个应用属于误操作。
     */
    private val radialWatchdogHandler by lazy { Handler(Looper.getMainLooper()) }

    private val radialWatchdog = Runnable {
        if (radialGate.isActive || RadialMenuController.isShowing) {
            RadialTrace.log(
                "watchdog: gesture never finished state=${radialGate.state} " +
                    "showing=${RadialMenuController.isShowing}"
            )
            radialController.clearRadialState()
        }
    }

    /**
     * resolveContext 解析出的可用 Context 缓存，避免每次手势结束后
     * 还要再反射一遍。用弱引用持有：解析兜底可能拿到 Activity，
     * 强引用会把 Launcher 的旧 Activity 连同视图树钉到进程生命周期。
     */
    @Volatile
    private var cachedSwipeContext: java.lang.ref.WeakReference<Context>? = null




    /**
     * 关键节点日志。与 debugLog 一样受 ENABLE_DIAGNOSTIC_LOGS 控制，
     * 默认关闭。真实错误仍通过 reportUnavailable（XLog.e）输出到 LSPosed。
     */


    /**
     * 「上滑卡片开小窗」链路的 logcat 锚点（`adb logcat -s ZFlowMini`）。
     *
     * 这条链路横跨三个进程：桌面（hook）→ Z-Flow 应用进程（接收器 + 后端）→ 引擎宿主。
     * 原先唯一的诊断是 [debugLog]/[lifecycleLog]，两者都受 [ENABLE_DIAGNOSTIC_LOGS]
     * 控制且写进 LSPosed 日志（要 root 才能读），于是「松手没反应」时在 logcat 里
     * 一行线索都没有 —— 分不清是没装 hook、没显示提示、没发广播，还是后端拒绝。
     *
     * 每次手势最多三行，开销可以忽略，所以常开。
     */






    private fun progressZone(
        progress: Float
    ): SwipeProgressZone = progressGate.zone(progress)

    private fun stateSnapshot(): String {
        val activeView = hintView

        return buildString {
            append("generation=")
            append(gestureGeneration)

            append(" activeHandler=")
            append(identity(activeGestureHandler))

            append(" armed=")
            append(gestureArmed)

            append(" dismissed=")
            append(hintDismissed)

            append(" mode=")
            append(gestureDisplayMode)

            append(" showing=")
            append(dropTargetShowing)

            append(" releaseInside=")
            append(releaseInDropTarget)

            append(" hintView=")
            append(identity(activeView))

            append(" hintAttached=")
            append(activeView?.isAttachedToWindow)

            append(" hintParent=")
            append(identity(activeView?.parent))

            append(" hintSize=")
            append(activeView?.width ?: -1)
            append('x')
            append(activeView?.height ?: -1)

            append(" hintXY=(")
            append(activeView?.x ?: Float.NaN)
            append(',')
            append(activeView?.y ?: Float.NaN)
            append(')')

            append(" dismissingView=")
            append(identity(dismissingHintView))

            append(" portrait={")
            append(
                PortraitSwipeGestureHandler
                    .debugState()
            )
            append('}')

            append(" landscape={")
            append(
                LandscapeSwipeGestureHandler
                    .debugState()
            )
            append('}')

            append(" pendingLaunch=")
            append(miniLaunchScheduler.hasPending)
        }
    }

    @Synchronized
    fun init() {
        if (inited && hookGeneration == HookRegistry.generation) {
            lifecycleLog("init() skipped: already inited")
            return
        }
        hookGeneration = HookRegistry.generation
        inited = false

        swipeAdapter.close()
        miniLaunchScheduler.cancel()
        callbackGate.reset()
        gestureGeneration += 1L

        // 热重载时清理手势运行态，避免旧状态残留；
        // 横屏提示框是独立悬浮窗，只清引用会让它常驻屏幕，必须摘窗。
        HintOverlayWindow.detachAll()
        hintView = null
        dismissingHintView = null
        dropTargetShowing = false
        releaseInDropTarget = false
        hintCommittedThisGesture = false
        activeGestureHandler = null

        // 轮盘：视图与图标缓存都要放掉，否则热重载后仍持有上一份位图
        radialController.clearRadialState()
        RadialMenuController.clearIconCache()

        lifecycleLog("init() enter")

        try {
            swipeAdapter.install()
            inited = true
            lifecycleLog("init() SUCCESS")
            val classes = swipeAdapter.installedHandlerClasses
            miniLog("hook ready classes=${classes.size} $classes")
        } catch (throwable: Throwable) {
            inited = false

            lifecycleLog(
                "init() FAILED: ${throwable.javaClass.name}: " +
                    throwable.message.orEmpty()
            )

            miniLog(
                "hook init failed: ${throwable.javaClass.simpleName}:${throwable.message}"
            )

            reportUnavailable(
                operation = "initialization",
                throwable = throwable
            )
        }
    }

    /** Hook ABI 和安装生命周期由适配器持有；回调仍在原生调用栈内执行。 */
    private val swipeAdapter = LauncherSwipeAdapter(
        callbacks = object : LauncherSwipeAdapter.Callbacks {
            override fun onInit(handler: Any, sourceClass: String) =
                initializeHandlerFromInit(handler, sourceClass)

            override fun onUpdate(handler: Any, sourceClass: String) =
                handleHandlerUpdate(handler, sourceClass)

            override fun onInput(param: XC_MethodHook.MethodHookParam): Boolean =
                inputDispatchCoordinator.handleInputEvent(param)

            override fun onFailure(operation: String, throwable: Throwable) {
                gestureRecovery.recoverFromGestureFailure()
                reportUnavailable(operation, throwable)
            }
        },
        log = ::lifecycleLog,
    )

    private fun handleHandlerUpdate(handler: Any, sourceClass: String) {
        val progress = SwipeHandleQueries.readProgress(handler)
        if (!shouldProcessUpdate(handler, progress)) return

        // 保持去重先于接管：非活动 Handler 只有达到显示阈值才补初始化。
        if (activeGestureHandler !== handler) {
            if (progress < PROGRESS_SHOW_THRESHOLD || progress.isNaN()) return
            debugLog(
                "ADOPT_HANDLER_FROM_UPDATE old=${identity(activeGestureHandler)} " +
                    "new=${identity(handler)} progress=$progress sourceClass=$sourceClass"
            )
            initializeGestureHandler(handler, source = "updateFallback")
        }
        if (activeGestureHandler !== handler) return
        updateFlowCoordinator.handleUpdateSysUiFlags(handler, progress)
    }

    private fun initializeHandlerFromInit(
        handler: Any,
        sourceClass: String
    ) {
        val now =
            SystemClock.uptimeMillis()

        val shouldInitialize =
            synchronized(launchGate) {
                launchGate.allowInit(handler, now)
            }

        if (!shouldInitialize) {
            debugLog(
                "DUPLICATE_INIT_IGNORED " +
                    "handler=${identity(handler)} " +
                    "sourceClass=$sourceClass"
            )
            return
        }

        initializeGestureHandler(
            handler = handler,
            source = "init:$sourceClass"
        )
    }

    private fun initializeGestureHandler(
        handler: Any,
        source: String
    ) {
        val generation =
            beginGesture(handler)

        swipeAdapter.runOnEndTargetSet(
            handler = handler,
            beforeRegister = { callbackGate.register(handler, generation) },
        ) { gestureState, homeTarget ->
            if (!callbackGate.isCurrent(handler, generation, gestureGeneration, activeGestureHandler)) {
                debugLog(
                    "STALE_GESTURE_END callbackGeneration=$generation " +
                        "currentGeneration=$gestureGeneration " +
                        "registeredGeneration=${callbackGate.registeredGeneration(handler)} " +
                        "handler=${identity(handler)} activeHandler=${identity(activeGestureHandler)}"
                )
                return@runOnEndTargetSet
            }
            try {
                gestureEndCoordinator.handleGestureEnd(handler, gestureState, homeTarget)
            } catch (throwable: Throwable) {
                gestureRecovery.recoverFromGestureFailure()
                reportUnavailable(operation = "gestureEnd", throwable = throwable)
            } finally {
                callbackGate.complete(handler, generation)
            }
        }

        debugLog(
            "HANDLER_INITIALIZED " +
                "source=$source " +
                "handler=${identity(handler)} " +
                "generation=$generation"
        )
    }

    private fun beginGesture(
        handler: Any
    ): Long {
        gestureGeneration += 1L
        activeGestureHandler = handler

        hintDismissed = false
        gestureArmed = true
        releaseInDropTarget = false
        hintCommittedThisGesture = false

        gestureDisplayMode =
            HintPresenter.GestureDisplayMode.NONE

        lastProgressZone =
            SwipeProgressZone.UNKNOWN
        lastProgressZoneHandler = handler  // 重置关联
        progressGate.reset(handler)

        hintPresenter.removeHint(
            immediate = true,
            reason = "beginGesture"
        )

        PortraitSwipeGestureHandler.reset()
        LandscapeSwipeGestureHandler.reset()

        /*
         * 只清掉上一轮可能残留的轮盘视图。
         *
         * 不能在这里 reset 轮盘状态机：本方法由 initStateCallbacks 触发，
         * 时机在 ACTION_DOWN 之后，而热区正是在 DOWN 里记录的 ——
         * 这里重置等于把本轮手势刚记下的底角信息抹掉，轮盘永远展不开。
         */
        RadialMenuController.dismiss(immediate = true)

        debugLog(
            "BEGIN " +
                "handler=${identity(handler)} " +
                stateSnapshot()
        )

        return gestureGeneration
    }

    private fun shouldProcessUpdate(
        handler: Any,
        progress: Float
    ): Boolean {
        val now =
            SystemClock.uptimeMillis()

        return progressGate.shouldProcess(handler, progress, now)
    }





    /** 提示框的展示/收起/定位逻辑已搬到 HintPresenter；这里只保留一个实例。 */
    private val presenterHost: HintPresenter.Host = object : HintPresenter.Host {
        override var hintView: View?
            get() = this@HookSwipeGesture.hintView
            set(value) { this@HookSwipeGesture.hintView = value }

        override var dismissingHintView: View?
            get() = this@HookSwipeGesture.dismissingHintView
            set(value) { this@HookSwipeGesture.dismissingHintView = value }

        override val hintState: io.relimus.zflow.core.HintState
            get() = this@HookSwipeGesture.hintState

        override var dropTargetShowing: Boolean
            get() = this@HookSwipeGesture.dropTargetShowing
            set(value) { this@HookSwipeGesture.dropTargetShowing = value }

        override var gestureDisplayMode: HintPresenter.GestureDisplayMode
            get() = HintPresenter.GestureDisplayMode.valueOf(this@HookSwipeGesture.gestureDisplayMode.name)
            set(value) { this@HookSwipeGesture.gestureDisplayMode = HintPresenter.GestureDisplayMode.valueOf(value.name) }

        override var hintCommittedThisGesture: Boolean
            get() = this@HookSwipeGesture.hintCommittedThisGesture
            set(value) { this@HookSwipeGesture.hintCommittedThisGesture = value }

        override var radialParentRef: java.lang.ref.WeakReference<ViewGroup>?
            get() = this@HookSwipeGesture.radialParentRef
            set(value) { this@HookSwipeGesture.radialParentRef = value }

        override fun debugLog(message: String) = this@HookSwipeGesture.debugLog(message)
        override fun miniLog(message: String) = this@HookSwipeGesture.miniLog(message)
        override fun reportUnavailable(operation: String, throwable: Throwable) =
            this@HookSwipeGesture.reportUnavailable(operation, throwable)
        override fun recoverFromGestureFailure() = this@HookSwipeGesture.gestureRecovery.recoverFromGestureFailure()
        override fun identity(value: Any?): String = this@HookSwipeGesture.identity(value)
        override fun dp(context: Context, value: Float): Int = io.relimus.zflow.xposed.hook.dp(context, value)
        override fun getRunningTask(handler: Any): Any? = SwipeHandleQueries.getRunningTask(handler)
        override fun isInLandscapeAppList(context: Context, packageName: String): Boolean =
            SwipeListCache.isInLandscapeAppList(context, packageName)
    }

    private val hintPresenter = HintPresenter(presenterHost)

    /** 手势收尾的协调在 GestureEndCoordinator；这里提供它需要的状态视图。 */
    private val gestureEndHost: GestureEndCoordinator.Host = object : GestureEndCoordinator.Host {
        override var radialUsedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialUsedThisGesture
            set(value) { this@HookSwipeGesture.radialUsedThisGesture = value }
        override var radialLaunchedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialLaunchedThisGesture
            set(value) { this@HookSwipeGesture.radialLaunchedThisGesture = value }
        override var hintCommittedThisGesture: Boolean
            get() = this@HookSwipeGesture.hintCommittedThisGesture
            set(value) { this@HookSwipeGesture.hintCommittedThisGesture = value }
        override var releaseInDropTarget: Boolean
            get() = this@HookSwipeGesture.releaseInDropTarget
            set(value) { this@HookSwipeGesture.releaseInDropTarget = value }
        override var hintDismissed: Boolean
            get() = this@HookSwipeGesture.hintDismissed
            set(value) { this@HookSwipeGesture.hintDismissed = value }
        override var gestureArmed: Boolean
            get() = this@HookSwipeGesture.gestureArmed
            set(value) { this@HookSwipeGesture.gestureArmed = value }
        override var dropTargetShowing: Boolean
            get() = this@HookSwipeGesture.dropTargetShowing
            set(value) { this@HookSwipeGesture.dropTargetShowing = value }

        override val radialController: RadialGestureController
            get() = this@HookSwipeGesture.radialController
        override val hintPresenter: HintPresenter
            get() = this@HookSwipeGesture.hintPresenter
        override val miniLaunchScheduler: MiniLaunchScheduler
            get() = this@HookSwipeGesture.miniLaunchScheduler

        override fun resolveLauncherContext(handler: Any?): Context? =
            this@HookSwipeGesture.resolveLauncherContext(handler)
        override fun getRunningTask(handler: Any): Any? = SwipeHandleQueries.getRunningTask(handler)
        override fun resolveTaskId(task: Any, key: Any): Int = SwipeHandleQueries.resolveTaskId(task, key)
        override fun isBlacklisted(context: Context, componentName: ComponentName?, userId: Int): Boolean =
            SwipeListCache.isBlacklisted(context, componentName, userId)
        override fun miniLog(message: String) = this@HookSwipeGesture.miniLog(message)
        override fun lifecycleLog(message: String) = this@HookSwipeGesture.lifecycleLog(message)
        override fun debugLog(message: String) = this@HookSwipeGesture.debugLog(message)
        override fun identity(value: Any?): String = this@HookSwipeGesture.identity(value)
        override fun stateSnapshot(): String = this@HookSwipeGesture.stateSnapshot()
    }

    private val gestureEndCoordinator = GestureEndCoordinator(gestureEndHost)

    /** updateSysUiFlags 回调的流程协调在 UpdateFlowCoordinator。 */
    private val updateFlowHost: UpdateFlowCoordinator.Host = object : UpdateFlowCoordinator.Host {
        override var activeGestureHandler: Any?
            get() = this@HookSwipeGesture.activeGestureHandler
            set(value) { this@HookSwipeGesture.activeGestureHandler = value }
        override var updateCallbackCount: Long
            get() = this@HookSwipeGesture.updateCallbackCount
            set(value) { this@HookSwipeGesture.updateCallbackCount = value }
        override val progressGate: io.relimus.zflow.gesture.SwipeProgressGate
            get() = this@HookSwipeGesture.progressGate
        override var lastProgressZone: SwipeProgressZone
            get() = this@HookSwipeGesture.lastProgressZone
            set(value) { this@HookSwipeGesture.lastProgressZone = value }
        override var lastProgressZoneHandler: Any?
            get() = this@HookSwipeGesture.lastProgressZoneHandler
            set(value) { this@HookSwipeGesture.lastProgressZoneHandler = value }
        override var lastUpdateHeartbeatTime: Long
            get() = this@HookSwipeGesture.lastUpdateHeartbeatTime
            set(value) { this@HookSwipeGesture.lastUpdateHeartbeatTime = value }
        override var hintView: View?
            get() = this@HookSwipeGesture.hintView
            set(value) { this@HookSwipeGesture.hintView = value }
        override var hintDismissed: Boolean
            get() = this@HookSwipeGesture.hintDismissed
            set(value) { this@HookSwipeGesture.hintDismissed = value }
        override var gestureArmed: Boolean
            get() = this@HookSwipeGesture.gestureArmed
            set(value) { this@HookSwipeGesture.gestureArmed = value }
        override var releaseInDropTarget: Boolean
            get() = this@HookSwipeGesture.releaseInDropTarget
            set(value) { this@HookSwipeGesture.releaseInDropTarget = value }
        override var dropTargetShowing: Boolean
            get() = this@HookSwipeGesture.dropTargetShowing
            set(value) { this@HookSwipeGesture.dropTargetShowing = value }
        override var radialUsedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialUsedThisGesture
            set(value) { this@HookSwipeGesture.radialUsedThisGesture = value }
        override val radialGate: io.relimus.zflow.gesture.radial.RadialGestureGate
            get() = this@HookSwipeGesture.radialGate
        override val hintPresenter: HintPresenter
            get() = this@HookSwipeGesture.hintPresenter

        override fun debugLog(message: String) = this@HookSwipeGesture.debugLog(message)
        override fun identity(value: Any?): String = this@HookSwipeGesture.identity(value)
        override fun stateSnapshot(): String = this@HookSwipeGesture.stateSnapshot()
        override fun getRunningTask(handler: Any): Any? = SwipeHandleQueries.getRunningTask(handler)
        override fun isBlacklisted(context: Context, componentName: ComponentName?, userId: Int): Boolean =
            SwipeListCache.isBlacklisted(context, componentName, userId)
    }

    private val updateFlowCoordinator = UpdateFlowCoordinator(updateFlowHost)

    /** 输入事件分发在 InputDispatchCoordinator。 */
    private val inputDispatchHost: InputDispatchCoordinator.Host = object : InputDispatchCoordinator.Host {
        override var lastProcessedEventKey: Long
            get() = this@HookSwipeGesture.lastProcessedEventKey
            set(value) { this@HookSwipeGesture.lastProcessedEventKey = value }
        override var lastProcessedEventHandled: Boolean
            get() = this@HookSwipeGesture.lastProcessedEventHandled
            set(value) { this@HookSwipeGesture.lastProcessedEventHandled = value }
        override var receiverSwallowBlockedLogged: Boolean
            get() = this@HookSwipeGesture.receiverSwallowBlockedLogged
            set(value) { this@HookSwipeGesture.receiverSwallowBlockedLogged = value }
        override val loggedHookOwners: MutableSet<String>
            get() = this@HookSwipeGesture.loggedHookOwners
        override var cachedSwipeContext: java.lang.ref.WeakReference<Context>?
            get() = this@HookSwipeGesture.cachedSwipeContext
            set(value) { this@HookSwipeGesture.cachedSwipeContext = value }
        override var inputDownCount: Long
            get() = this@HookSwipeGesture.inputDownCount
            set(value) { this@HookSwipeGesture.inputDownCount = value }
        override var releaseInDropTarget: Boolean
            get() = this@HookSwipeGesture.releaseInDropTarget
            set(value) { this@HookSwipeGesture.releaseInDropTarget = value }
        override var hintCommittedThisGesture: Boolean
            get() = this@HookSwipeGesture.hintCommittedThisGesture
            set(value) { this@HookSwipeGesture.hintCommittedThisGesture = value }
        override var hintView: View?
            get() = this@HookSwipeGesture.hintView
            set(value) { this@HookSwipeGesture.hintView = value }
        override var dismissingHintView: View?
            get() = this@HookSwipeGesture.dismissingHintView
            set(value) { this@HookSwipeGesture.dismissingHintView = value }
        override var dropTargetShowing: Boolean
            get() = this@HookSwipeGesture.dropTargetShowing
            set(value) { this@HookSwipeGesture.dropTargetShowing = value }
        override var hintDismissed: Boolean
            get() = this@HookSwipeGesture.hintDismissed
            set(value) { this@HookSwipeGesture.hintDismissed = value }
        override var gestureArmed: Boolean
            get() = this@HookSwipeGesture.gestureArmed
            set(value) { this@HookSwipeGesture.gestureArmed = value }
        override var gestureDisplayMode: HintPresenter.GestureDisplayMode
            get() = this@HookSwipeGesture.gestureDisplayMode
            set(value) { this@HookSwipeGesture.gestureDisplayMode = value }
        override val radialGate: io.relimus.zflow.gesture.radial.RadialGestureGate
            get() = this@HookSwipeGesture.radialGate
        override val radialController: RadialGestureController
            get() = this@HookSwipeGesture.radialController

        override fun isEventReceiverOwner(target: Any?): Boolean =
            LauncherSwipeTargets.isEventReceiverOwner(target)
        override fun resolveContext(target: Any?): Context? =
            this@HookSwipeGesture.resolveContext(target)
        override fun appContext(): Context? = this@HookSwipeGesture.appContext()
        override fun lifecycleLog(message: String) = this@HookSwipeGesture.lifecycleLog(message)
        override fun identity(value: Any?): String = this@HookSwipeGesture.identity(value)
    }

    private val inputDispatchCoordinator = InputDispatchCoordinator(inputDispatchHost)

    /** 输入事件分发里的 Context 解析走 SwipeContextResolver。 */
    private fun resolveContext(target: Any?): Context? = SwipeContextResolver.resolveContext(target)
    private fun appContext(): Context? = SwipeContextResolver.appContext()

    /** 手势异常恢复在 GestureRecovery。 */
    private val gestureRecoveryHost: GestureRecovery.Host = object : GestureRecovery.Host {
        override var gestureGeneration: Long
            get() = this@HookSwipeGesture.gestureGeneration
            set(value) { this@HookSwipeGesture.gestureGeneration = value }
        override var activeGestureHandler: Any?
            get() = this@HookSwipeGesture.activeGestureHandler
            set(value) { this@HookSwipeGesture.activeGestureHandler = value }
        override var hintView: View?
            get() = this@HookSwipeGesture.hintView
            set(value) { this@HookSwipeGesture.hintView = value }
        override var dismissingHintView: View?
            get() = this@HookSwipeGesture.dismissingHintView
            set(value) { this@HookSwipeGesture.dismissingHintView = value }
        override var dropTargetShowing: Boolean
            get() = this@HookSwipeGesture.dropTargetShowing
            set(value) { this@HookSwipeGesture.dropTargetShowing = value }
        override var releaseInDropTarget: Boolean
            get() = this@HookSwipeGesture.releaseInDropTarget
            set(value) { this@HookSwipeGesture.releaseInDropTarget = value }
        override var hintCommittedThisGesture: Boolean
            get() = this@HookSwipeGesture.hintCommittedThisGesture
            set(value) { this@HookSwipeGesture.hintCommittedThisGesture = value }
        override var hintDismissed: Boolean
            get() = this@HookSwipeGesture.hintDismissed
            set(value) { this@HookSwipeGesture.hintDismissed = value }
        override var gestureArmed: Boolean
            get() = this@HookSwipeGesture.gestureArmed
            set(value) { this@HookSwipeGesture.gestureArmed = value }
        override var gestureDisplayMode: HintPresenter.GestureDisplayMode
            get() = this@HookSwipeGesture.gestureDisplayMode
            set(value) { this@HookSwipeGesture.gestureDisplayMode = value }
        override var lastProgressZoneHandler: Any?
            get() = this@HookSwipeGesture.lastProgressZoneHandler
            set(value) { this@HookSwipeGesture.lastProgressZoneHandler = value }
        override var lastProgressZone: SwipeProgressZone
            get() = this@HookSwipeGesture.lastProgressZone
            set(value) { this@HookSwipeGesture.lastProgressZone = value }
        override val radialController: RadialGestureController
            get() = this@HookSwipeGesture.radialController
        override val miniLaunchScheduler: MiniLaunchScheduler
            get() = this@HookSwipeGesture.miniLaunchScheduler

        override fun debugLog(message: String) = this@HookSwipeGesture.debugLog(message)
        override fun stateSnapshot(): String = this@HookSwipeGesture.stateSnapshot()
    }

    private val gestureRecovery = GestureRecovery(gestureRecoveryHost)

    // ===== 底角轮盘 =====
    // 轮盘的手势逻辑在 RadialGestureController（Host 适配见下）；这里只保留运行态字段与委托。

    private val radialHost: RadialGestureController.Host = object : RadialGestureController.Host {
        override var radialGate: RadialGestureGate
            get() = this@HookSwipeGesture.radialGate
            set(value) { this@HookSwipeGesture.radialGate = value }
        override var radialOriginInsetX: Float
            get() = this@HookSwipeGesture.radialOriginInsetX
            set(value) { this@HookSwipeGesture.radialOriginInsetX = value }
        override var radialOriginInsetY: Float
            get() = this@HookSwipeGesture.radialOriginInsetY
            set(value) { this@HookSwipeGesture.radialOriginInsetY = value }
        override var radialPilferedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialPilferedThisGesture
            set(value) { this@HookSwipeGesture.radialPilferedThisGesture = value }
        override var radialHookTarget: Any?
            get() = this@HookSwipeGesture.radialHookTarget
            set(value) { this@HookSwipeGesture.radialHookTarget = value }
        override var radialRevealAttempted: Boolean
            get() = this@HookSwipeGesture.radialRevealAttempted
            set(value) { this@HookSwipeGesture.radialRevealAttempted = value }
        override var lastRadialDownTraceAt: Long
            get() = this@HookSwipeGesture.lastRadialDownTraceAt
            set(value) { this@HookSwipeGesture.lastRadialDownTraceAt = value }
        override var radialEmptyToastShown: Boolean
            get() = this@HookSwipeGesture.radialEmptyToastShown
            set(value) { this@HookSwipeGesture.radialEmptyToastShown = value }
        override var radialParentRef: java.lang.ref.WeakReference<ViewGroup>?
            get() = this@HookSwipeGesture.radialParentRef
            set(value) { this@HookSwipeGesture.radialParentRef = value }
        override var radialUsedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialUsedThisGesture
            set(value) { this@HookSwipeGesture.radialUsedThisGesture = value }
        override var radialLaunchedThisGesture: Boolean
            get() = this@HookSwipeGesture.radialLaunchedThisGesture
            set(value) { this@HookSwipeGesture.radialLaunchedThisGesture = value }
        override val radialWatchdogHandler: android.os.Handler
            get() = this@HookSwipeGesture.radialWatchdogHandler
        override val radialWatchdog: Runnable
            get() = this@HookSwipeGesture.radialWatchdog
        override var radialFlagCache: Boolean?
            get() = this@HookSwipeGesture.radialFlagCache
            set(value) { this@HookSwipeGesture.radialFlagCache = value }
        override var radialFlagAt: Long
            get() = this@HookSwipeGesture.radialFlagAt
            set(value) { this@HookSwipeGesture.radialFlagAt = value }
        override var radialFlagRetryAt: Long
            get() = this@HookSwipeGesture.radialFlagRetryAt
            set(value) { this@HookSwipeGesture.radialFlagRetryAt = value }
        override var radialTriggerConfig: RadialTriggerArea.Config
            get() = this@HookSwipeGesture.radialTriggerConfig
            set(value) { this@HookSwipeGesture.radialTriggerConfig = value }
        override var radialTriggerRetryAt: Long
            get() = this@HookSwipeGesture.radialTriggerRetryAt
            set(value) { this@HookSwipeGesture.radialTriggerRetryAt = value }
        override var activeGestureHandler: Any?
            get() = this@HookSwipeGesture.activeGestureHandler
            set(value) { this@HookSwipeGesture.activeGestureHandler = value }
        override fun debugLog(message: String) = this@HookSwipeGesture.debugLog(message)
        override fun identity(value: Any?): String = this@HookSwipeGesture.identity(value)
        override fun resolveLauncherContext(handler: Any?): Context? =
            this@HookSwipeGesture.resolveLauncherContext(handler)
    }

    private val radialController = RadialGestureController(radialHost)

    /** 从被 hook 的 Handler 上取 Launcher 的 Activity Context（广播鉴权需要真实调用方 UID）。 */
    private fun resolveLauncherContext(handler: Any?): Context? {
        if (handler == null) return null
        return runCatching {
            val recentsView = ObjectUtil.getObjectUntilSuperclass(handler, "mRecentsView")
                ?: return null
            XposedHelpers.callMethod(recentsView, "getContext") as? Context
        }.getOrNull()
    }

    /**
     * 输入事件的统一入口：先做「只处理一次」与「绝不在接收器上吞事件」两道闸，
     * 再交给 [processInputEvent] 跑轮盘状态机。
     *
     * @return true 表示事件已被轮盘消费，调用方必须阻止 Launcher 继续处理。
     */




    /**
     * 从 Hook 到的对象上尽力解析出一个可用 Context。
     *
     * Android 17 的输入回调可能落在 TISBinder / InputConsumer 等内部对象上，
     * 它们本身不是 Context，需要顺着外层引用或已知字段找。
     */


    /**
     * 兜底 Context：当前进程的 Application。
     *
     * `TouchInteractionHandler` 本身不是 Context，也没有直接持有 Context 字段
     * （构造参数里的 Context 没有落成成员），第一次 DOWN 时可能拿不到 Context，
     * 于是轮盘会静默跳过整条手势。Launcher 进程的 Application 足够用来取
     * 屏幕尺寸、density、ContentResolver 与 PackageManager。
     */














    /**
     * 主动让两份名单缓存立即失效。
     *
     * 设置页写入后会经由 Provider 自增版本号；同进程内（设置页与 hook 同属本应用
     * 进程时）还可以直接调用这里把时间窗口清零，下一次判断立刻重新拉取，
     * 不必等 [CACHE_REVALIDATE_MS] 自然过期。
     */
    fun invalidateListCaches() = SwipeListCache.invalidate()
}
