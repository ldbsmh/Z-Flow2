package io.relimus.zflow.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.os.UserHandle
import io.relimus.zflow.contracts.LaunchRequest
import io.relimus.zflow.contracts.OpenHandle
import io.relimus.zflow.contracts.OpenObservation
import io.relimus.zflow.contracts.OpenResult
import io.relimus.zflow.room.DatabaseRepository
import io.relimus.zflow.xposed.hook.utils.XLog
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * 小窗请求的统一出口。
 *
 * 所有入口（Xposed 手势/桌面长按广播、静态广播接收器、悬浮窗选择器、通知钩子）
 * 最终都走这里，直接交给 [NcWindowBackend] 开窗——NC 引擎是唯一内核，没有第二条路径。
 *
 * ## 队列策略（背压）
 * 开窗请求不能并发执行，因此固定单线程串行。但队列**有界**：客户端伪造或手势连发时，
 * 超出 [MAX_PENDING] 的请求直接丢弃并记日志，而不是无限堆积把进程内存吃光。
 *
 * 另外对相同 (component, userId) 的请求做**在途合并**：
 * 同一目标在小窗已经排队/创建时，重复请求不会再排一个。
 *
 * ## 线程模型
 * 除 [enqueueFromBroadcast] 外均为调用方线程；内部只做一次同步 DB 查询
 * （黑名单裁决，fail-closed），耗时在毫秒级。
 *
 * ## 关闭语义
 * [close] 后进入关闭态：已排队请求在**执行时**检查关闭标志并以失败收尾
 * （去重门与完成回调照常释放），绝不重新创建后端；新请求在入口即被拒绝。
 * 宿主重启后须显式调用 [reopen] 才能再接受请求。
 *
 * ## 目标保真
 * taskId / miniMode 透传到 [LaunchRequest] 并由后端转发给引擎；
 * 通知请求（PendingIntent 落点）不支持同时指定 taskId/miniMode，
 * 冲突时明确失败而不是静默丢弃。后端协议只按包名打开（无 Activity 字段），
 * 因此指定了非启动 Activity 且无 task 可接管的请求会被明确拒绝，
 * 不会假装成功却落到错误目标（见 [FreeformRequestPolicy]）。
 */
object FreeformRequestHandler {

    private const val TAG = "FreeformRequest"

    /** 队列上限：正常用户操作远达不到，只有异常连发才会触发丢弃。 */
    private const val MAX_PENDING = 16

    /** 侧边栏 / 应用选择器来源标记（与 StartFreeformReceiver 的 SOURCE_* 同一套字面值）。 */
    private const val SOURCE_SIDEBAR = "sidebar"

    private val requestGate = RequestGate()
    /** 通知落点凭据：content PendingIntent + 原生点击的 fill-in Intent（上游 launchFillIn 透传）。 */
    private val pendingNotifications = java.util.Collections.synchronizedMap(
        java.util.IdentityHashMap<LaunchRequest, Pair<PendingIntent, Intent?>>()
    )
    @Volatile private var backend: NcWindowBackend? = null

    /** 关闭标志：close() 置位、reopen() 清除；排队任务执行时与 open() 内部都检查。 */
    @Volatile private var closed = false

    /**
     * 在持有本对象锁时取得（必要时创建）后端。
     * 调用方必须已确认 !closed；与 [close] 同锁，保证关闭后不会再建出新后端。
     */
    private fun backendLocked(context: Context): NcWindowBackend =
        backend ?: NcWindowBackend.bind(context).also { backend = it }

    /**
     * 关闭后端并进入关闭态。幂等、不抛异常。
     * 已排队的请求不会被粗暴丢弃（那会泄漏去重门且完成回调永不触发），
     * 而是在执行时看到关闭标志后以失败收尾。
     */
    fun close() {
        val toClose = synchronized(this) {
            closed = true
            val current = backend
            backend = null
            pendingNotifications.clear()
            current
        }
        if (toClose != null) {
            runCatching { toClose.close() }
                .onFailure { XLog.e("$TAG backend close failed", it) }
        }
    }

    /** 宿主重启后显式重新开放；后端在下一次请求时惰性重建。 */
    fun reopen() {
        synchronized(this) { closed = false }
    }

    @Volatile
    var duplicateWindowMs = 1_200L

    /** 单线程 + 有界队列：超出上限的请求由调用线程自己执行 CallerRuns 会阻塞主线程，故直接拒绝。 */
    val executor: ThreadPoolExecutor = ThreadPoolExecutor(
        1, 1,
        30L, TimeUnit.SECONDS,
        LinkedBlockingQueue(MAX_PENDING),
        { r -> Thread(r, "freeform-request").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }

    // ========== 入口 1：广播（hook 进程） ==========

    /**
     * 广播入口：解析 → 排队 → 后台串行开窗。
     *
     * @return 提交结果：[OpenResult.SUBMITTED] 表示已排队，最终结果经
     * [onResult] 恰好回调一次（对齐上游 ResultReceiver 回执，通知点击据此
     * 决定是否补发原生 PendingIntent）；其余结果表示未派发，[onResult]
     * 不回调，调用方按返回值立即回执——重复请求报 [OpenResult.SUPERSEDED]
     * （先行请求正在开窗，绝不能补发原生造成双开），已关闭/队列满报
     * [OpenResult.UNAVAILABLE]，目标缺失报 [OpenResult.REJECTED]。
     * [onComplete] 只管广播 goAsync 收尾，在排队任务执行完时调用，
     * 不等后端最终回执（回执最长 15 秒，超过广播时限）。
     */
    fun enqueueFromBroadcast(
        context: Context,
        target: Intent,
        packageName: String?,
        userId: Int,
        taskId: Int,
        miniMode: Boolean,
        pendingIntent: PendingIntent?,
        source: String,
        onComplete: (() -> Unit)? = null,
        fillIn: Intent? = null,
        onResult: ((OpenResult) -> Unit)? = null
    ): OpenResult {
        if (closed) {
            XLog.w("$TAG [source=$source] handler closed, drop broadcast request")
            return OpenResult.UNAVAILABLE
        }
        val resolvedComponent = target.component ?: resolveLauncherComponent(context, packageName)
        val pkg = resolvedComponent?.packageName ?: packageName
        if (pkg.isNullOrBlank()) {
            XLog.w("$TAG [source=$source] broadcast: missing target package")
            return OpenResult.REJECTED
        }

        /*
         * 去重键**故意不含 taskId**。
         *
         * 同一次上滑的重复提交之间只隔几十毫秒，而 getRunningTask 读到的 taskId
         * 在两次调用之间可能已经从 X 变成 X+1（最近任务正在切栈），
         * 带上 taskId 就等于把“同一个请求”算成两个不同请求，窗口会开两个。
         * 用户对同一个应用连点两次的场景由 [duplicateWindowMs] 的短窗口兜住。
         */
        val key = RequestGate.key(pkg, userId)
        val now = android.os.SystemClock.elapsedRealtime()
        val generation = requestGate.acquireToken(key, now, duplicateWindowMs)
        if (generation < 0) {
            XLog.w("$TAG [source=$source] duplicate request ignored $key")
            return OpenResult.SUPERSEDED
        }

        XLog.i(
            "$TAG [source=$source] enqueue component=$resolvedComponent user=$userId " +
                "taskId=$taskId mini=$miniMode"
        )
        XLog.ls(
            "in:enqueue source=$source component=$resolvedComponent user=$userId " +
                "taskId=$taskId mini=$miniMode",
            tag = "ZFlowDiag"
        )

        return try {
            executor.execute {
                // 最终结果恰好回调一次：同步结局在这里回调，异步结局由
                // OpenHandle.whenComplete 回调（后端回执/15 秒超时）。
                var asyncResult = false
                var finalResult: OpenResult? = null
                try {
                    finalResult = if (closed) {
                        // close() 后排队请求不再重建后端，明确以不可用收尾。
                        XLog.w("$TAG [source=$source] handler closed before execution, drop $key")
                        OpenResult.UNAVAILABLE
                    } else if (!activityAccepted(context, resolvedComponent, userId, taskId, pendingIntent, source)) {
                        OpenResult.REJECTED
                    } else {
                        val request = prepare(
                            componentName = resolvedComponent,
                            pendingIntent = pendingIntent,
                            userId = userId,
                            taskId = taskId,
                            miniMode = miniMode,
                            source = source,
                            fillIn = fillIn,
                        )
                        if (request == null) {
                            OpenResult.REJECTED
                        } else {
                            val handle = open(context, request)
                            val done = handle.result
                            if (done != null) {
                                done
                            } else {
                                asyncResult = true
                                handle.whenComplete { result ->
                                    if (!accepted(result)) {
                                        XLog.w("$TAG [source=$source] $result for $resolvedComponent user=$userId")
                                    }
                                    onResult?.invoke(result)
                                }
                                null
                            }
                        }
                    }
                    val settled = finalResult
                    if (settled != null && !accepted(settled)) {
                        XLog.w("$TAG [source=$source] $settled for $resolvedComponent user=$userId")
                    }
                } catch (t: Throwable) {
                    // 是否已派发无从确认：UNKNOWN 阻止调用方补发原生重发。
                    XLog.e("$TAG [source=$source] worker failed", t)
                    if (!asyncResult) finalResult = OpenResult.UNKNOWN
                } finally {
                    requestGate.complete(key, generation)
                    if (!asyncResult) onResult?.invoke(finalResult ?: OpenResult.UNKNOWN)
                    onComplete?.invoke()
                }
            }
            OpenResult.SUBMITTED
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            requestGate.complete(key, generation, retryable = true)
            XLog.w("$TAG [source=$source] queue full (${executor.queue.size}), drop $key")
            OpenResult.UNAVAILABLE
        } catch (t: Throwable) {
            requestGate.complete(key, generation, retryable = true)
            XLog.e("$TAG [source=$source] enqueue failed", t)
            OpenResult.UNAVAILABLE
        }
    }

    /** 广播只给了包名时，回退到该包的启动 Activity。 */
    private fun resolveLauncherComponent(context: Context, packageName: String?): ComponentName? {
        if (packageName.isNullOrBlank()) return null
        return try {
            context.packageManager.getLaunchIntentForPackage(packageName)?.component
        } catch (t: Throwable) {
            XLog.w("$TAG resolve launcher failed for $packageName")
            null
        }
    }

    /**
     * 解析某用户下该包的启动 Activity 类名（后端按包名打开时实际落到的目标）。
     * 解析不到返回 null（无法核实），由 [FreeformRequestPolicy] 决定放行与否。
     */
    private fun resolveLauncherActivity(context: Context, packageName: String, userId: Int): String? {
        try {
            val launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE) as? LauncherApps
            // UserHandle.of/getIdentifier 是隐藏 API；从 UserManager 的 profile 列表按 hashCode(==userId) 取
            val userManager = context.getSystemService(Context.USER_SERVICE) as? android.os.UserManager
            val handle = userManager?.userProfiles?.firstOrNull { it.hashCode() == userId }
                ?: android.os.Process.myUserHandle().takeIf { it.hashCode() == userId }
            val activity = if (handle == null) null else launcherApps
                ?.getActivityList(packageName, handle)
                ?.firstOrNull()?.componentName?.className
            if (!activity.isNullOrBlank()) return activity
        } catch (t: Throwable) {
            XLog.w("$TAG resolve launcher activity via LauncherApps failed for $packageName user=$userId")
        }
        if (userId != 0) return null
        return resolveLauncherComponent(context, packageName)?.className
    }

    /**
     * 核实请求指定的 Activity 是否就是后端实际会打开的目标。
     * 明确不一致时记日志并返回 false（调用方以 REJECTED 收尾），不静默改落点。
     */
    private fun activityAccepted(
        context: Context,
        componentName: ComponentName?,
        userId: Int,
        taskId: Int,
        pendingIntent: PendingIntent?,
        source: String,
    ): Boolean {
        val requested = componentName?.className
        // 只有「指定了 Activity、无 task 接管、非通知落点」才需要解析启动 Activity 核对。
        val launcher = if (!requested.isNullOrBlank() && taskId < 0 && pendingIntent == null) {
            resolveLauncherActivity(context, componentName.packageName, userId)
        } else {
            null
        }
        return when (FreeformRequestPolicy.activityVerdict(
            requestedActivity = requested,
            launcherActivity = launcher,
            taskId = taskId,
            isNotification = pendingIntent != null,
        )) {
            FreeformRequestPolicy.ActivityVerdict.ACCEPT -> true
            FreeformRequestPolicy.ActivityVerdict.ACCEPT_UNVERIFIED -> {
                XLog.w(
                    "$TAG [source=$source] activity $componentName user=$userId unverified " +
                        "(launcher unresolved); backend opens by package"
                )
                true
            }
            FreeformRequestPolicy.ActivityVerdict.REJECT -> {
                XLog.w(
                    "$TAG [source=$source] requested activity $componentName user=$userId " +
                        "is not the launcher activity ($launcher) and backend cannot target it; reject"
                )
                false
            }
        }
    }

    // ========== 入口 2：悬浮窗 / 列表直接点选 ==========

    /**
     * [launch] 的异步版本，供 UI（主线程）调用。
     *
     * [create] 内部要同步查一次 Room（黑名单裁决，fail-closed）。主线程查库在
     * MyDatabase 移除 allowMainThreadQueries() 之后会直接抛异常，于是查询“失败即拒绝”，
     * 表现为「点应用打不开小窗」。这里把整个 create 丢到 request executor 串行执行，
     * 结果再回主线程回调，避免 UI 线程碰数据库。
     */
    fun launchAsync(
        context: Context,
        packageName: String,
        activityName: String?,
        userId: Int,
        onResult: (Boolean) -> Unit
    ) {
        val appContext = context.applicationContext ?: context
        val component = activityName?.let { ComponentName(packageName, it) }
        if (component == null) {
            XLog.w("$TAG launchAsync: empty activityName for $packageName")
            postResult(onResult, false)
            return
        }
        if (closed) {
            XLog.w("$TAG launchAsync: handler closed, drop $component")
            postResult(onResult, false)
            return
        }

        try {
            executor.execute {
                val ok = try {
                    if (closed) {
                        XLog.w("$TAG launchAsync: handler closed before execution, drop $component")
                        false
                    } else if (!activityAccepted(appContext, component, userId, taskId = -1, pendingIntent = null, source = SOURCE_SIDEBAR)) {
                        false
                    } else {
                        val request = prepare(
                            componentName = component,
                            pendingIntent = null,
                            userId = userId,
                            taskId = -1,
                            miniMode = false,
                            source = SOURCE_SIDEBAR,
                        )
                        request != null && accepted(dispatch(appContext, request))
                    }
                } catch (t: Throwable) {
                    XLog.e("$TAG launchAsync: create failed for $component", t)
                    false
                }
                postResult(onResult, ok)
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            XLog.w("$TAG launchAsync: queue full (${executor.queue.size}), drop $component")
            postResult(onResult, false)
        } catch (t: Throwable) {
            XLog.e("$TAG launchAsync: enqueue failed", t)
            postResult(onResult, false)
        }
    }

    private fun postResult(onResult: (Boolean) -> Unit, value: Boolean) {
        android.os.Handler(android.os.Looper.getMainLooper()).post { onResult(value) }
    }

    // ========== 核心：prepare → dispatch → await ==========

    /**
     * 把请求规范化成契约值，并把 Android 对象（PendingIntent）留在适配层。
     *
     * 纯值转换，不碰数据库、不发广播；失败返回 null 由调用方记日志。
     * taskId / miniMode 原样透传到 [LaunchRequest]；通知请求不支持同时
     * 指定 taskId/miniMode（落点由 PendingIntent 决定），冲突时返回 null
     * 明确失败，绝不静默丢弃后假装成功。componentName 的 Activity 部分
     * 无法透传到后端，由各入口在 prepare 前用 [activityAccepted] 核实。
     */
    fun prepare(
        componentName: ComponentName?,
        pendingIntent: PendingIntent?,
        userId: Int,
        taskId: Int,
        miniMode: Boolean,
        source: String,
        fillIn: Intent? = null,
    ): LaunchRequest? {
        if (closed) {
            XLog.w("$TAG prepare: handler closed")
            return null
        }
        val packageName = componentName?.packageName
        if (packageName.isNullOrBlank()) {
            XLog.w("$TAG prepare: missing component")
            return null
        }
        if (FreeformRequestPolicy.notificationConflict(pendingIntent != null, taskId, miniMode)) {
            XLog.w(
                "$TAG prepare: notification request for $packageName cannot honor " +
                    "taskId=$taskId mini=$miniMode; reject instead of silently dropping"
            )
            return null
        }
        val request = if (pendingIntent != null) {
            LaunchRequest.notification(packageName, userId, LaunchRequest.Source.of(source))
        } else {
            LaunchRequest.app(packageName, userId, taskId, miniMode, LaunchRequest.Source.of(source))
        }
        if (!request.isValid()) {
            XLog.w("$TAG prepare: invalid request $request")
            return null
        }
        // 通知的启动凭据在派发前准备；Engine.submit 消费后即清空。
        if (pendingIntent != null) synchronized(pendingNotifications) {
            if (pendingNotifications.size >= MAX_PENDING) return null
            pendingNotifications[request] = pendingIntent to fillIn
        }
        return request
    }

    /**
     * 提交准备好的请求，返回后端结果。
     *
     * fail-closed：黑名单查询失败或命中都直接 [OpenResult.REJECTED]，不退回原生；
     * 不抛异常，异常一律翻译成结果枚举。
     */
    fun dispatch(context: Context, request: LaunchRequest): OpenResult =
        open(context, request).submissionResult

    /**
     * 打开小窗，**不抛异常**：一切失败都翻译成已完成的 [OpenHandle]。
     *
     * - 已关闭 / 后端创建失败 → [OpenResult.UNAVAILABLE]（确认未派发，可退回原生）
     * - 请求非法 / 黑名单 / 通知准备失败 → [OpenResult.REJECTED]（确认未派发）
     * - 后端 open 本身抛异常 → [OpenResult.UNKNOWN]（可能已派发，不得重发/退回原生）
     */
    fun open(context: Context, request: LaunchRequest): OpenHandle {
        // 先摘掉通知凭据，任何失败路径都不泄漏 pendingNotifications 条目。
        val notification = try {
            pendingNotifications.remove(request)
        } catch (t: Throwable) {
            XLog.e("$TAG open: pending notification lookup failed", t)
            null
        }
        return try {
            if (closed) {
                XLog.w("$TAG open: handler closed, reject ${request.packageName}")
                return OpenObservation.finished(OpenResult.UNAVAILABLE)
            }
            if (!request.isValid()) {
                XLog.w("$TAG open: invalid request $request")
                return OpenObservation.finished(OpenResult.REJECTED)
            }
            val packageName = request.packageName
            val blacklisted = try {
                DatabaseRepository(context).isBlacklistedOrBlock(packageName, request.userId)
            } catch (t: Throwable) {
                XLog.e("$TAG dispatch: blacklist check failed for $packageName", t)
                true
            }
            if (blacklisted) {
                XLog.w("$TAG dispatch: $packageName user=${request.userId} blacklisted or db unavailable")
                return OpenObservation.finished(OpenResult.REJECTED)
            }
            // 与 close() 同锁完成「查关闭标志 → 建/取后端 → 派发」，
            // 保证 close() 返回之后不会再有后端被创建或请求被派发。
            synchronized(this) {
                if (closed) {
                    XLog.w("$TAG open: handler closed during dispatch, reject $packageName")
                    return OpenObservation.finished(OpenResult.UNAVAILABLE)
                }
                val target = try {
                    backendLocked(context)
                } catch (t: Throwable) {
                    XLog.e("$TAG open: backend creation failed for $packageName", t)
                    return OpenObservation.finished(OpenResult.UNAVAILABLE)
                }
                if (notification != null) {
                    try {
                        target.prepareNotification(request, notification.first, notification.second)
                    } catch (t: Throwable) {
                        XLog.e("$TAG open: prepare notification failed for $packageName", t)
                        runCatching { target.discardNotification(request) }
                        return OpenObservation.finished(OpenResult.REJECTED)
                    }
                }
                try {
                    target.open(request)
                        ?: OpenObservation.finished(OpenResult.UNKNOWN)
                } catch (t: Throwable) {
                    // 派发是否已发生无从确认：UNKNOWN 阻止调用方退回原生重发。
                    XLog.e("$TAG open: backend open threw for $packageName", t)
                    if (notification != null) runCatching { target.discardNotification(request) }
                    OpenObservation.finished(OpenResult.UNKNOWN)
                }
            }
        } catch (t: Throwable) {
            // 派发段已有自己的 UNKNOWN 处理；走到这里的都是派发前失败。
            XLog.e("$TAG open: unexpected failure before dispatch", t)
            OpenObservation.finished(OpenResult.REJECTED)
        }
    }

    /**
     * 兼容入口：prepare + dispatch 一步完成。
     *
     * 返回 true 表示后端已接受（[OpenResult.SUBMITTED] 或 [OpenResult.HANDLED]）；
     * false 表示被拒绝、已派发后失败、超时或未知——是否允许退回原生由调用方看
     * [OpenResult] 判断，不再用布尔压缩语义。
     */
    fun create(
        context: Context,
        componentName: ComponentName?,
        pendingIntent: PendingIntent?,
        userId: Int,
        taskId: Int,
        miniMode: Boolean,
    ): Boolean {
        if (!activityAccepted(context, componentName, userId, taskId, pendingIntent, source = "")) {
            return false
        }
        val request = prepare(componentName, pendingIntent, userId, taskId, miniMode, source = "") ?: return false
        return accepted(dispatch(context, request))
    }

    /** 后端「已接受」的结果集合；其余（拒绝/未就绪/已派发后失败/超时/未知）都不算成功。 */
    private fun accepted(result: OpenResult): Boolean =
        result == OpenResult.SUBMITTED || result == OpenResult.HANDLED
}

/**
 * 请求目标保真的纯裁决逻辑（可单测，不碰 Android）。
 *
 * 后端协议（LaunchRequest → Engine → Wire）只携带 packageName / userId /
 * taskId / mini / 通知 PendingIntent，没有 Activity 字段：按包名打开时
 * 落点是该包的启动 Activity，或接管 taskId 指定的既有任务。
 */
internal object FreeformRequestPolicy {

    enum class ActivityVerdict {
        /** 落点与请求一致（或请求未指定 Activity / 由 task / 通知决定落点）。 */
        ACCEPT,

        /** 无法核实启动 Activity（如工作资料解析不到）；放行但必须记日志，不得静默。 */
        ACCEPT_UNVERIFIED,

        /** 明确指定了非启动 Activity 且无 task 可接管：后端做不到，明确拒绝。 */
        REJECT,
    }

    fun activityVerdict(
        requestedActivity: String?,
        launcherActivity: String?,
        taskId: Int,
        isNotification: Boolean,
    ): ActivityVerdict {
        // 通知落点由 PendingIntent 决定，Activity 只是描述信息。
        if (isNotification) return ActivityVerdict.ACCEPT
        // 指定 task 时后端接管该任务，Activity 是任务顶部描述而非启动目标。
        if (taskId >= 0) return ActivityVerdict.ACCEPT
        if (requestedActivity.isNullOrBlank()) return ActivityVerdict.ACCEPT
        if (launcherActivity.isNullOrBlank()) return ActivityVerdict.ACCEPT_UNVERIFIED
        return if (requestedActivity == launcherActivity) {
            ActivityVerdict.ACCEPT
        } else {
            ActivityVerdict.REJECT
        }
    }

    /**
     * 通知请求不支持同时指定 taskId/miniMode（Wire.openNotification 固定
     * taskId=-1 且无 mini 字段）：冲突即明确失败，不静默丢弃。
     */
    fun notificationConflict(hasPendingIntent: Boolean, taskId: Int, miniMode: Boolean): Boolean =
        hasPendingIntent && (taskId >= 0 || miniMode)
}
