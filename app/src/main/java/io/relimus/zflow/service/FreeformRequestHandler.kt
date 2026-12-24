package io.relimus.zflow.service

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import io.relimus.zflow.contracts.LaunchRequest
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
 */
object FreeformRequestHandler {

    private const val TAG = "FreeformRequest"

    /** 队列上限：正常用户操作远达不到，只有异常连发才会触发丢弃。 */
    private const val MAX_PENDING = 16

    /** 侧边栏 / 应用选择器来源标记（与 StartFreeformReceiver 的 SOURCE_* 同一套字面值）。 */
    private const val SOURCE_SIDEBAR = "sidebar"

    private val requestGate = RequestGate()
    private val pendingNotifications = java.util.Collections.synchronizedMap(
        java.util.IdentityHashMap<LaunchRequest, PendingIntent>()
    )
    @Volatile private var backend: NcWindowBackend? = null
    private fun backend(context: Context): NcWindowBackend = backend ?: synchronized(this) {
        backend ?: NcWindowBackend.bind(context).also { backend = it }
    }

    /** Cancels only outstanding observations when the owning host is torn down. */
    fun close() = synchronized(this) {
        backend?.close()
        backend = null
        pendingNotifications.clear()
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
     * @return false 表示被丢弃（队列已满或重复请求），调用方只需记日志。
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
        onComplete: (() -> Unit)? = null
    ): Boolean {
        val resolvedComponent = target.component ?: resolveLauncherComponent(context, packageName)
        val pkg = resolvedComponent?.packageName ?: packageName
        if (pkg.isNullOrBlank()) {
            XLog.w("$TAG [source=$source] broadcast: missing target package")
            return false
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
            return false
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
                try {
                    val request = prepare(
                        componentName = resolvedComponent,
                        pendingIntent = pendingIntent,
                        userId = userId,
                        taskId = taskId,
                        miniMode = miniMode,
                        source = source,
                    )
                    val result = if (request == null) OpenResult.REJECTED else dispatch(context, request)
                    if (!accepted(result)) {
                        XLog.w("$TAG [source=$source] $result for $resolvedComponent user=$userId")
                    }
                } catch (t: Throwable) {
                    XLog.e("$TAG [source=$source] worker failed", t)
                } finally {
                    requestGate.complete(key, generation)
                    onComplete?.invoke()
                }
            }
            true
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            requestGate.complete(key, generation, retryable = true)
            XLog.w("$TAG [source=$source] queue full (${executor.queue.size}), drop $key")
            false
        } catch (t: Throwable) {
            requestGate.complete(key, generation, retryable = true)
            XLog.e("$TAG [source=$source] enqueue failed", t)
            false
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

        try {
            executor.execute {
                val ok = try {
                    val request = prepare(
                        componentName = component,
                        pendingIntent = null,
                        userId = userId,
                        taskId = -1,
                        miniMode = false,
                        source = SOURCE_SIDEBAR,
                    )
                    request != null && accepted(dispatch(appContext, request))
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
     */
    fun prepare(
        componentName: ComponentName?,
        pendingIntent: PendingIntent?,
        userId: Int,
        taskId: Int,
        miniMode: Boolean,
        source: String,
    ): LaunchRequest? {
        val packageName = componentName?.packageName
        if (packageName.isNullOrBlank()) {
            XLog.w("$TAG prepare: missing component")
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
            pendingNotifications[request] = pendingIntent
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

    fun open(context: Context, request: LaunchRequest): io.relimus.zflow.contracts.OpenHandle {
        val notification = pendingNotifications.remove(request)
        val packageName = request.packageName
        val blacklisted = try {
            DatabaseRepository(context).isBlacklistedOrBlock(packageName, request.userId)
        } catch (t: Throwable) {
            XLog.e("$TAG dispatch: blacklist check failed for $packageName", t)
            true
        }
        if (blacklisted) {
            XLog.w("$TAG dispatch: $packageName user=${request.userId} blacklisted or db unavailable")
            return io.relimus.zflow.contracts.OpenObservation.finished(OpenResult.REJECTED)
        }
        val target = backend(context)
        try {
            if (notification != null) target.prepareNotification(request, notification, null)
        } catch (failure: RuntimeException) {
            target.discardNotification(request)
            return io.relimus.zflow.contracts.OpenObservation.finished(OpenResult.REJECTED)
        }
        return target.open(request)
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
        val request = prepare(componentName, pendingIntent, userId, taskId, miniMode, source = "") ?: return false
        return accepted(dispatch(context, request))
    }

    /** 后端「已接受」的结果集合；其余（拒绝/未就绪/已派发后失败/超时/未知）都不算成功。 */
    private fun accepted(result: OpenResult): Boolean =
        result == OpenResult.SUBMITTED || result == OpenResult.HANDLED
}
