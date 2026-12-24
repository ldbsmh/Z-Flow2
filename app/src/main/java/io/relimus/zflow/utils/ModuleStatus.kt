package io.relimus.zflow.utils

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.relimus.zflow.xposed.hook.utils.HookTest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * 模块 / 小窗引擎状态判定（主页与权限页共用）。
 *
 * 旧判定只有一个信号：[HookTest.checkXposed]，靠 HookMyself 在本应用进程里
 * 自 hook 改成 true。这条路在 libxposed 新入口下不可靠——框架不保证把模块
 * 注入模块自身进程（API 102 起明确不再注入，101 下也取决于 LSPosed 版本与
 * scope），注入了也可能因 legacy de.robv API 缺失或 ClassLoader 副本不一致
 * 而没命中。结果就是引擎在 system_server 里正常工作、主页却一直黄着
 * 「Xposed 没有激活」。
 *
 * 现在用两个互相独立的真实信号，任一成立都不误报：
 *
 * 1. **引擎探活（主信号）**：向 system_server 里的引擎发一条已有的
 *    `STATUS` 命令（ncengine `Wire.COMMAND` / `WindowEngine.command`），
 *    带随机 `requestId`；引擎回 `Wire.RESULT` 广播并原样回声 requestId。
 *    只有模块被 LSPosed 启用且 system 作用域生效、引擎真的在
 *    system_server 里跑着，才会有回声。STATUS 是 SystemUI 宿主每 750ms
 *    心跳用的同一条只读命令：不带 `hideRecents` 等配置项时引擎只回状态，
 *    不开窗、不改任何窗口状态。回声还要求发送方持有签名级
 *    `io.relimus.zflow.CONTROL` 权限（注册接收器时指定），加上随机
 *    requestId，第三方应用伪造不出来。
 * 2. **自注入信号（辅信号）**：[HookTest.moduleLoaded] 标记 /
 *    [HookTest.checkXposed] 自 hook。命中说明模块代码确实在本进程跑过，
 *    但引擎可能没连上（比如没勾系统框架、没重启），所以单独命中时
 *    只报 [State.XPOSED_ACTIVE]，不冒充引擎已连接。
 *
 * 两个信号都没有且探活超时，才报 [State.INACTIVE]（文案是「未检测到」，
 * 不断言框架里一定没启用）。探活在后台线程发广播、回调切回主线程；
 * 并发调用合并为一次探活，[CACHE_MS] 内的引擎回声直接复用。
 */
object ModuleStatus {

    enum class State {
        /** 探活进行中，尚无任何信号。 */
        CHECKING,

        /** 引擎回声且 preflightReady（已 attach、Hook 就绪）。 */
        ENGINE_CONNECTED,

        /** 引擎回声但尚未就绪（attached/hooksReady 为假）。 */
        ENGINE_NOT_READY,

        /** 只有自注入信号：模块已激活，但引擎未连通。 */
        XPOSED_ACTIVE,

        /** 无自注入信号且探活超时：未检测到激活。 */
        INACTIVE,
    }

    /** 探活结果；与自注入信号组合出 [State]，纯逻辑可单测。 */
    sealed interface ProbeOutcome {
        data object Pending : ProbeOutcome
        data class Replied(val preflightReady: Boolean) : ProbeOutcome
        data object TimedOut : ProbeOutcome
    }

    fun resolve(selfActive: Boolean, outcome: ProbeOutcome): State = when (outcome) {
        is ProbeOutcome.Replied ->
            if (outcome.preflightReady) State.ENGINE_CONNECTED else State.ENGINE_NOT_READY
        ProbeOutcome.Pending -> if (selfActive) State.XPOSED_ACTIVE else State.CHECKING
        ProbeOutcome.TimedOut -> if (selfActive) State.XPOSED_ACTIVE else State.INACTIVE
    }

    /** 是否已有真实信号证明模块被启用（引擎任一回声，或自注入命中）。 */
    fun isModuleActive(state: State): Boolean = when (state) {
        State.ENGINE_CONNECTED, State.ENGINE_NOT_READY, State.XPOSED_ACTIVE -> true
        State.CHECKING, State.INACTIVE -> false
    }

    /** 自注入信号：标记字段（反射写入，不依赖 hook 成功）或自 hook 命中。 */
    fun selfActive(): Boolean = HookTest.moduleLoaded || HookTest.checkXposed()

    // 以下常量与 ncengine 的 Wire 保持一致（Wire 是包级私有类，无法直接引用）：
    // Wire.PKG=io.relimus.zflow，COMMAND/RESULT/PERMISSION 由它拼出，PROTOCOL=16。
    // 引擎协议升级时必须同步这里，否则探活只会超时报未检测到，不会误报已连接。
    private const val COMMAND_ACTION = "io.relimus.zflow.COMMAND"
    private const val RESULT_ACTION = "io.relimus.zflow.RESULT"
    private const val CONTROL_PERMISSION = "io.relimus.zflow.CONTROL"
    private const val PROTOCOL = 16

    private const val TAG = "ModuleStatus"
    private const val PROBE_TIMEOUT_MS = 2_000L
    private const val CACHE_MS = 5_000L

    /** 最近一次判定结果，供权限页放行等同步场景读取；探活完成时更新。 */
    @Volatile
    var lastState: State = State.CHECKING
        private set

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val executor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "module-status-probe").apply { isDaemon = true }
        }
    }

    private val lock = Any()
    private var inFlightRequestId: String? = null
    private var inFlightReceiver: BroadcastReceiver? = null
    private var pendingCallbacks = mutableListOf<(State) -> Unit>()
    private var lastEngineReplyAt = 0L
    private var lastPreflightReady = false

    /**
     * 异步判定一次状态：先立刻回调当前已知状态（自注入命中或检测中），
     * 探活有结果后再回调最终状态。回调都在主线程。
     * 调用方应在 onResume 等时机重复调用，状态变化（如刚在 LSPosed 里
     * 启用、引擎刚起来）才能被复查到。
     */
    fun check(context: Context, callback: (State) -> Unit) {
        val appContext = context.applicationContext
        val self = selfActive()

        synchronized(lock) {
            val cachedAge = SystemClock.elapsedRealtime() - lastEngineReplyAt
            if (lastEngineReplyAt > 0 && cachedAge in 0 until CACHE_MS) {
                val state = resolve(self, ProbeOutcome.Replied(lastPreflightReady))
                lastState = state
                mainHandler.post { callback(state) }
                return
            }
            if (inFlightRequestId != null) {
                pendingCallbacks += callback
                val interim = resolve(self, ProbeOutcome.Pending)
                mainHandler.post { callback(interim) }
                return
            }
            inFlightRequestId = UUID.randomUUID().toString()
            pendingCallbacks += callback
        }

        val interim = resolve(self, ProbeOutcome.Pending)
        lastState = interim
        mainHandler.post { callback(interim) }
        startProbe(appContext)
    }

    private fun startProbe(appContext: Context) {
        val requestId = synchronized(lock) { inFlightRequestId } ?: return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != RESULT_ACTION) return
                if (intent.getStringExtra("event") != "STATUS") return
                if (intent.getIntExtra("protocol", 0) != PROTOCOL) return
                if (intent.getStringExtra("requestId") != requestId) return
                finish(appContext, ProbeOutcome.Replied(intent.getBooleanExtra("preflightReady", false)))
            }
        }
        synchronized(lock) { inFlightReceiver = receiver }

        // 注册接收器与发广播都是 Binder IPC，放后台线程；回声经 mainHandler 交付。
        executor.execute {
            // 超时可能先于本任务执行收尾；探活已结束就不要再注册/发送，
            // 否则接收器无人注销、回声也无人处理。
            val stillInFlight = synchronized(lock) { inFlightRequestId == requestId }
            if (!stillInFlight) return@execute
            runCatching {
                appContext.registerReceiver(
                    receiver,
                    IntentFilter(RESULT_ACTION),
                    CONTROL_PERMISSION,
                    mainHandler,
                    Context.RECEIVER_EXPORTED,
                )
                // 与 Wire.sendRequest 一致：setPackage("android") 直达 system_server，
                // shareIdentity 让引擎的 getSentFromUid 校验拿到本应用 UID。
                // 只带 protocol/op/requestId，不带 hideRecents 等配置项，避免任何副作用。
                val command = Intent(COMMAND_ACTION).setPackage("android")
                    .putExtra("protocol", PROTOCOL)
                    .putExtra("op", "STATUS")
                    .putExtra("requestId", requestId)
                appContext.sendBroadcast(
                    command,
                    null,
                    BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle(),
                )
            }.onFailure {
                Log.w(TAG, "engine probe send failed", it)
                finish(appContext, ProbeOutcome.TimedOut)
            }
        }
        mainHandler.postDelayed({
            // 只有仍是同一次探活才超时收尾，避免误杀后续探活。
            val stillInFlight = synchronized(lock) { inFlightRequestId == requestId }
            if (stillInFlight) finish(appContext, ProbeOutcome.TimedOut)
        }, PROBE_TIMEOUT_MS)
    }

    private fun finish(appContext: Context, outcome: ProbeOutcome) {
        val callbacks: List<(State) -> Unit>
        val receiver: BroadcastReceiver?
        synchronized(lock) {
            if (inFlightRequestId == null) return
            inFlightRequestId = null
            receiver = inFlightReceiver
            inFlightReceiver = null
            callbacks = pendingCallbacks
            pendingCallbacks = mutableListOf()
            if (outcome is ProbeOutcome.Replied) {
                lastEngineReplyAt = SystemClock.elapsedRealtime()
                lastPreflightReady = outcome.preflightReady
            }
        }
        if (receiver != null) {
            executor.execute {
                runCatching { appContext.unregisterReceiver(receiver) }
            }
        }
        val state = resolve(selfActive(), outcome)
        lastState = state
        Log.i(TAG, "state=$state outcome=$outcome selfActive=${selfActive()}")
        mainHandler.post { callbacks.forEach { it(state) } }
    }
}
