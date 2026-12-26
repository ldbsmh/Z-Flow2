package io.relimus.zflow.xposed.hook

import android.app.ActivityOptions
import android.app.AndroidAppHelper
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.ResultReceiver
import android.service.notification.StatusBarNotification
import android.view.Display
import android.widget.Toast
import dev.local.sunwindowdemo.Engine
import io.relimus.zflow.contracts.OpenResult
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
import io.github.libxposed.api.XposedInterface
import io.relimus.zflow.broadcast.StartFreeformReceiver
import io.relimus.zflow.security.BroadcastAuth
import io.relimus.zflow.providers.RemoteSettings
import io.relimus.zflow.xposed.hook.utils.XLog
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * SystemUI 通知点击直接以小窗打开（与上游 NativeComplements NotificationWindow 同步）。
 *
 * 旧方案是在被选应用的通知上借气泡按钮加“打开小窗”；新方案不再动通知行，
 * 只拦截原生通知正文点击里真正发送 content PendingIntent 的那一步：
 * - 主路径：StatusBarNotificationActivityStarter 的两个合成 lambda
 *   （runner.run / sender.startPendingIntent），先在 runner 里判定资格并关掉
 *   原生转场动画，再在 sender 里核对身份后把发送改道到 Z-Flow 小窗广播；
 * - LineageOS 路径：没有合成 lambda 时，拦截 starter 私有的
 *   sendPendingIntent(PendingIntent, Intent, Bundle, NotificationEntry)。
 *
 * 只替换 Activity 发送本身：通知的关闭（auto-cancel）、分组、heads-up 收起、
 * 下拉栏收起都仍走原生点击流程。任何一处对不上（类/字段/签名/资格/显示器）
 * 都不改道，原生点击原样执行。
 *
 * 判定与前台检测与上游逐项对齐（就绪门构成、contentLaunch、
 * backgroundTarget、排除包、sender 二次核对），保留三类差异：
 * (a) 用户要求的通知白名单 + 总开关门（[RemoteSettings]，对应上游
 * config.enabled + notificationWindow 两个开关的位置），白名单按
 * (包名,userId) 区分；
 * (a2) 用户要求的多用户/分身处理（刻意偏离上游只接管当前用户）：
 * 前台判定比 (包名,userId) 二元组，分身在前台不拦主用户通知；
 * notice 与 PendingIntent 创建者同用户即可，下游按 notice 用户打开；
 * (a3) category=alarm 不再排除（刻意偏离上游）：上游排除 alarm 是防
 * 闹钟通知被改道，但普通推送滥用 alarm 类别很常见（2026-12-26 起点
 * 读书真机现场：其余子条件全过、只被 category=alarm 拦下），且白名单
 * 已在就绪门先行判定——能走到 contentLaunch 的点击必然是用户显式
 * opt-in 的应用，alarm 类别不该再拦。category=call 保留排除（来电
 * 接听流程敏感）；
 * (b) 引擎交接：上游在 SystemUI 内直接 Wire.openNotification 到
 * system_server 引擎，Z-Flow 经 StartFreeformReceiver 广播到本应用进程
 * 再由 Engine 派发，中间多一层黑名单裁决与请求队列。fill-in Intent 与
 * ResultReceiver 回执都已透传对齐：下游确认未派发（拒绝/不可用）时
 * 本 Hook 补发原生 PendingIntent，重复请求（superseded）收手防双开，
 * 已派发后失败只提示不重发（上游此时 moveTaskToFront，回执里没有
 * taskId 穿过 OpenResult 契约，这是保留差异）。
 *
 * 资格一端还有一处上游没有的冷启动问题：上游配置常驻 SystemUI 宿主进程，
 * Z-Flow 的开关/名单要跨进程读 Provider 且读路径永不同步 IPC（启动器 ANR
 * 教训），冷缓存只能先走原生、后台刷新。装好 Hook 后必须主动预热
 * （[schedulePrewarm]），判定里也要把开关与名单两份缓存都触发刷新、
 * 不能短路，否则 SystemUI 冷启动后前两次点击都全屏打开，看起来就是不生效。
 *
 * 每次点击的判定结果都记一行日志（tag Z-Flow，关键字
 * `HookNotificationAction click`）：改道还是原生、原生原因是什么。
 * 真机反馈「全屏打开」时先看这行——没有这行说明 Hook 没执行到
 * （没装上/被内联/ROM 点击路径不同），有这行按 reason 查对应一环。
 */
object HookNotificationAction {

    private const val TAG = "HookNotificationAction"

    /** 本模块自身与系统包永不接管，即使被勾进名单。对应上游 Wire.PKG / SystemUI / android 三项排除。 */
    private val EXCLUDED_PACKAGES = setOf("io.relimus.zflow", "com.android.systemui", "android")

    private class Click(val notice: StatusBarNotification, val pending: PendingIntent)

    /** 一次 runner 调用的状态：判定结果 + 被改掉的原生动画开关原值。 */
    private class Frame(val owner: Any?, val selected: Click?, val animated: Boolean)

    /**
     * runner 与 sender 在同一线程的同一次原生点击里先后执行，用 ThreadLocal 栈
     * 串联资格判定（上游用单个 ThreadLocal + 局部变量存上一层；经典 API 的
     * before/after 是两个回调，栈帧同时承载动画开关的恢复值，嵌套点击也不串扰）。
     */
    private val frames = ThreadLocal<ArrayDeque<Frame>>()

    private fun frameStack(): ArrayDeque<Frame> =
        frames.get() ?: ArrayDeque<Frame>().also { frames.set(it) }

    private var inited = false
    private var hookGeneration = -1L

    /**
     * libxposed 入口（[ZFlowModule]）注入的框架接口，deoptimize 走它。
     * 上游直接 `module.deoptimize(run)`；经典 API 82 的 XposedBridge 没有
     * 这个方法，之前反射调用大概率落空——runner 被 ART 内联进调用方时
     * Hook 就永远不执行，点击全走原生且无任何日志。经典入口（老 LSPosed）
     * 下此值为 null，退回反射尝试。
     */
    @Volatile
    var module: XposedInterface? = null

    /** 本代次的成组安装；reset 时由 HookRegistry 统一撤销，这里只持有引用。 */
    private var installation: HookRegistry.Installation? = null

    fun init(): Unit = synchronized(HookRegistry) {
        if (inited && hookGeneration == HookRegistry.generation) return
        hookGeneration = HookRegistry.generation
        inited = false
        installation = null

        // 成组安装、失败整组回滚（与上游一致）：主路径装不上再试 Lineage 路径，
        // 两条都装不上保持 inited=false，下次分发重试，期间通知点击全走原生。
        inited = installPrimary() || installLineage()
        if (!inited) {
            XLog.e("$TAG init failed: no notification click target; will retry on next dispatch")
        } else {
            schedulePrewarm()
        }
    }

    /**
     * 预热重试间隔：第 [attempt] 次尝试前的延迟，null 表示放弃。
     * 前段密（SystemUI/Application/Provider 刚起来的窗口），后段 30 秒
     * 一次兜底到约 10 分钟；每次尝试只是读内存缓存 + 触发后台刷新，
     * 不阻塞主线程。纯函数便于单测钉死节奏。
     */
    internal fun prewarmDelayMillis(attempt: Int): Long? {
        val early = longArrayOf(0L, 500L, 1_000L, 2_000L, 3_000L, 5_000L, 8_000L, 13_000L)
        return when {
            attempt < 0 -> null
            attempt < early.size -> early[attempt]
            attempt < early.size + 20 -> 30_000L
            else -> null
        }
    }

    /**
     * 装好 Hook 后预热开关/名单缓存（见类注释的冷启动问题），**重试到
     * 热为止**。旧版只在拿不到 Context 时重试、拿到就发一次预热便收工：
     * Provider 进程还没起来时后台刷新失败（StaleCache 记失败退避），
     * 之后无人再触发刷新，重启后第一击仍是 switch-cold（2026-12-26
     * 起点读书真机现场，第二击才热）。现在每次尝试都读一遍两份缓存
     * （触发后台刷新），两份都非空才停；判定路径本身也会触发刷新，
     * 这里是把第一次点击前的冷窗口尽量关掉。
     */
    private fun schedulePrewarm(attempt: Int = 0, generation: Long = hookGeneration) {
        val delay = prewarmDelayMillis(attempt)
        if (delay == null) {
            XLog.w("$TAG prewarm gave up after $attempt attempts (cache still cold)")
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            // Hook 已 reset/重装时旧代次的重试链作废，新代次会重新排。
            if (generation != hookGeneration || !inited) return@postDelayed
            val context = hostContext()
            if (context == null) {
                schedulePrewarm(attempt + 1, generation)
            } else {
                BroadcastAuth.prewarm(context)
                if (RemoteSettings.prewarmNotification(context)) {
                    XLog.i(
                        "$TAG notification settings prewarm warm attempt=${attempt + 1}"
                    )
                } else {
                    if (attempt == 0) {
                        XLog.i("$TAG notification settings prewarm issued, retrying until warm")
                    }
                    schedulePrewarm(attempt + 1, generation)
                }
            }
        }, delay)
    }

    // ==================== 资格判定（移植上游 NotificationWindow / SystemUiHost） ====================

    /**
     * 只有通知正文的原 Activity contentIntent 才改道：动作按钮、广播/服务型
     * PendingIntent、分组摘要、来电、全屏通知都保持原生。
     * category=alarm 放行（刻意偏离上游，见类注释 a3）：白名单已在就绪门
     * 先行判定，走到这里的必然是用户显式 opt-in 的应用，普通推送滥用
     * alarm 类别（起点读书）不该被拦；category=call 保留排除。
     * 拆成纯值参数便于单测（上游 NotificationWindowTest 的同组用例）。
     */
    internal fun contentLaunch(
        flags: Int,
        category: String?,
        hasFullScreenIntent: Boolean,
        pendingIsActivity: Boolean,
        pendingIsContentIntent: Boolean,
    ): Boolean =
        pendingIsActivity && pendingIsContentIntent &&
            flags and Notification.FLAG_GROUP_SUMMARY == 0 && !hasFullScreenIntent &&
            Notification.CATEGORY_CALL != category

    /**
     * contentLaunch 五个子条件的实际值，进判定日志。真机只报
     * not-content-launch 分不清是哪条挂的（2026-12-26 起点读书现场：
     * 开关/名单/宿主/后端全过、桌面在前台，仍被这一门拦下），
     * detail 一行即可定位：广播型 contentIntent 是
     * isActivity=false,isContent=true,contentIsActivity=false；
     * 点击 pending 被 ROM 包装/蹦床替换是 isActivity=true,isContent=false；
     * 分组摘要看 flags 的 0x200 位。
     */
    internal fun contentLaunchDetail(
        flags: Int,
        category: String?,
        hasFullScreenIntent: Boolean,
        pendingIsActivity: Boolean,
        pendingIsContentIntent: Boolean,
        contentIntentIsActivity: Boolean?,
    ): String =
        "isActivity=$pendingIsActivity,isContent=$pendingIsContentIntent," +
            "contentIsActivity=$contentIntentIsActivity," +
            "flags=0x${flags.toString(16)},category=$category,fullScreen=$hasFullScreenIntent"

    /**
     * sender 阶段二次核对的纯判定，与上游 sender intercept 一致：
     * 只核显示器、pending/notice 身份、就绪门与前台，**不重跑
     * contentLaunch**——sender 的 pending 可能已被 starter 包装，
     * 在这里重跑完整 eligible 会把 runner 已通过的点击误杀。
     * @return null 表示可交接改道，否则是 handoff- 后的原因。
     */
    internal fun senderHandoffReason(
        displayIsDefault: Boolean,
        pendingMatches: Boolean,
        noticeMatches: Boolean,
        readyReason: String?,
        foregroundReason: String?,
    ): String? = when {
        !displayIsDefault -> "non-default-display"
        !pendingMatches -> "pending-mismatch"
        !noticeMatches -> "notice-mismatch"
        readyReason != null -> readyReason
        foregroundReason != null -> foregroundReason
        else -> null
    }

    /**
     * 通知应用已是前台全屏应用时不改道（原生深链）；前台未知同样不改道。
     * 按 (包名,userId) 二元比较：分身 QQ 在前台时主 QQ 在后台，允许改道；
     * 同包但前台 userId 读不到（-1）时分不清是分身还是本人，不改道。
     */
    internal fun backgroundTarget(
        notificationPackage: String?,
        notificationUserId: Int,
        foregroundPackage: String?,
        foregroundUserId: Int,
    ): Boolean =
        notificationPackage != null && foregroundPackage != null &&
            (notificationPackage != foregroundPackage || foregroundUserId >= 0 &&
                foregroundUserId != notificationUserId)

    /**
     * “就绪”门的纯判定：null 表示就绪，否则是走原生的原因（进诊断日志）。
     * 构成与顺序对齐上游 notificationWindowReady：宿主就绪 + 配置开关 +
     * 后端就绪，再亮屏/未锁屏（息屏短路不问 Keyguard）。配置开关一格
     * Z-Flow 是总开关 + 白名单两份缓存：null 表示冷缓存未预热（暂时走
     * 原生），与确实关掉/不在名单里分开报。
     */
    internal fun readyReason(
        hostReady: Boolean,
        backendReady: Boolean,
        switchState: Boolean?,
        listState: Boolean?,
        interactive: Boolean?,
        keyguardLocked: Boolean?,
    ): String? = when {
        !hostReady -> "host-not-ready"
        !backendReady -> "backend-not-ready"
        switchState == null -> "switch-cold"
        !switchState -> "switch-off"
        listState == null -> "list-cold"
        !listState -> "not-in-list"
        interactive == null -> "power-unavailable"
        !interactive -> "screen-off"
        keyguardLocked == null -> "keyguard-unavailable"
        keyguardLocked -> "keyguard-locked"
        else -> null
    }

    /** 前台判定原因：null 表示通知应用在后台可改道；同包分身前台不算 foreground-same。 */
    internal fun foregroundReason(
        notificationPackage: String?,
        notificationUserId: Int,
        foregroundPackage: String?,
        foregroundUserId: Int,
    ): String? = when {
        foregroundPackage == null -> "foreground-unknown"
        foregroundPackage != notificationPackage -> null
        foregroundUserId < 0 -> "foreground-user-unknown"
        foregroundUserId == notificationUserId -> "foreground-same"
        else -> null
    }

    /**
     * 用户判定原因：多用户/分身处理（用户要求，刻意偏离上游只接管当前用户）。
     * 通知所属用户与 PendingIntent 创建者一致即可，下游按 notice 用户打开；
     * 不一致说明通知与落点不是同一个人的应用，走原生。
     */
    internal fun userReason(noticeUserId: Int, creatorUserId: Int): String? =
        if (noticeUserId == creatorUserId) null else "creator-user-mismatch"

    /**
     * 回执处置：对齐上游 openNotification 的 ResultReceiver。
     * HANDLED/SUPERSEDED 收手；确认未派发（REJECTED/UNAVAILABLE）补发原生；
     * 已派发后失败只提示（上游此时 moveTaskToFront(taskId)，Z-Flow 回执
     * 不带 taskId，只能提示）；超时/未知不重发，防双开。
     */
    internal fun fallbackAction(result: OpenResult): String = when (result) {
        OpenResult.HANDLED, OpenResult.SUPERSEDED -> "none"
        OpenResult.REJECTED, OpenResult.UNAVAILABLE -> "native"
        OpenResult.FAILED_AFTER_DISPATCH -> "toast"
        OpenResult.SUBMITTED, OpenResult.TIMED_OUT,
        OpenResult.CANCELLED, OpenResult.UNKNOWN -> "log"
    }

    /** 一次就绪门采样的全部事实，判定与日志共用，避免日志与判定各读一遍对不上。 */
    private class ReadyState(
        val reason: String?,
        val switchState: Boolean?,
        val listState: Boolean?,
        val hostReady: Boolean,
        val backendState: String,
    )

    /**
     * 就绪门采样：宿主/后端状态经 Engine 门面读 SystemUiHost.live
     * （上游 NotificationWindow 直接读 host），开关/名单读缓存。
     * 开关与名单两份缓存**都**读一遍再判定：任一冷缓存都会触发后台刷新，
     * 不能像以前那样开关冷就短路返回、名单永远等到下一次点击才开始预热。
     */
    private fun readyState(context: Context, packageName: String, userId: Int): ReadyState {
        BroadcastAuth.prewarm(context)
        val hostReady = Engine.notificationHostReady()
        val backendReady = Engine.notificationBackendReady()
        val switchState = RemoteSettings.notificationFreeformState(context)
        val listState = RemoteSettings.notificationEnabledState(context, packageName, userId)
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive
        // 与上游一致的短路：息屏时不问 Keyguard。
        val keyguardLocked = if (interactive == true) {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked
        } else {
            null
        }
        return ReadyState(
            reason = readyReason(
                hostReady, backendReady, switchState, listState, interactive, keyguardLocked,
            ),
            switchState = switchState,
            listState = listState,
            hostReady = hostReady,
            backendState = Engine.notificationBackendState(),
        )
    }

    /** 判定结果：[click] 非空表示改道小窗；否则 [reason] 说明为什么走原生。 */
    private class Decision(
        val click: Click?,
        val reason: String,
        val foreground: String? = null,
        val foregroundUserId: Int? = null,
        val ready: ReadyState? = null,
        val detail: String? = null,
        val creatorUserId: Int? = null,
    )

    /**
     * 资格判定，顺序与上游 eligible 一致：先就绪门，再 contentLaunch、
     * 前台在后台、创建者与通知同用户、排除包。白名单/总开关在就绪门内
     * （上游配置开关的位置）；多用户判定是用户要求刻意偏离上游单用户语义。
     */
    private fun eligible(
        context: Context,
        notice: StatusBarNotification?,
        pending: PendingIntent?,
    ): Decision {
        if (notice == null || pending == null) return Decision(null, "missing-notice-or-pending")
        val packageName = notice.packageName
        // 前台在判定一开始就采样一次并贯穿全部 Decision：判定顺序不变，
        // 但被前面几道门拦下的点击日志也带本次真实前台与任务栈快照。
        // 旧版只在走到前台门时才采样，switch-cold / not-content-launch 的
        // 日志里 fgTasks 是上一次采样的残值（重启后首次点击是初始空串），
        // 看起来像 getRunningTasks 返回空，误导排查（2026-12-26 现场）。
        // 前台检测走上游方法（SystemUiHost.notificationForeground，只跳过自家
        // active/pinned 小窗任务），比较 (包名,userId) 二元组：分身在前台
        // 不拦主用户通知，反之亦然。
        val foreground = Engine.notificationForeground()
        // UserHandle.hashCode() == userId（隐藏 API getIdentifier 的等价取法，
        // 与 FreeformRequestHandler 的 profile 匹配同一约定）。提前取好进
        // 全部 Decision 日志：用户门排在 contentLaunch 之后，被前面门拦下
        // 时也要能从同一行看出 creator 与 notice 是否同用户。
        val creatorUserId = pending.creatorUserHandle.hashCode()
        val ready = readyState(context, packageName, notice.userId)
        ready.reason?.let {
            return Decision(
                null, it,
                foreground = foreground?.packageName,
                foregroundUserId = foreground?.userId,
                ready = ready, creatorUserId = creatorUserId,
            )
        }
        val notification = notice.notification
            ?: return Decision(
                null, "missing-notification",
                foreground = foreground?.packageName,
                foregroundUserId = foreground?.userId,
                ready = ready, creatorUserId = creatorUserId,
            )
        // pending.equals(contentIntent)（Kotlin == 即 equals，PendingIntent
        // 按目标记录判等）；category=alarm 放行见 contentLaunch 注释。
        val detail = contentLaunchDetail(
            flags = notification.flags,
            category = notification.category,
            hasFullScreenIntent = notification.fullScreenIntent != null,
            pendingIsActivity = pending.isActivity,
            pendingIsContentIntent = pending == notification.contentIntent,
            contentIntentIsActivity = notification.contentIntent?.isActivity,
        )
        if (!contentLaunch(
                flags = notification.flags,
                category = notification.category,
                hasFullScreenIntent = notification.fullScreenIntent != null,
                pendingIsActivity = pending.isActivity,
                pendingIsContentIntent = pending == notification.contentIntent,
            )
        ) return Decision(
            null, "not-content-launch",
            foreground = foreground?.packageName,
            foregroundUserId = foreground?.userId,
            ready = ready, detail = detail, creatorUserId = creatorUserId,
        )
        foregroundReason(
            packageName, notice.userId, foreground?.packageName, foreground?.userId ?: -1,
        )?.let {
            return Decision(
                null, it,
                foreground = foreground?.packageName,
                foregroundUserId = foreground?.userId,
                ready = ready, creatorUserId = creatorUserId,
                detail = detail,
            )
        }
        userReason(notice.userId, creatorUserId)?.let {
            return Decision(
                null, it,
                foreground = foreground?.packageName,
                foregroundUserId = foreground?.userId,
                ready = ready, creatorUserId = creatorUserId,
                detail = detail,
            )
        }
        if (packageName in EXCLUDED_PACKAGES) {
            return Decision(
                null, "excluded-package",
                foreground = foreground?.packageName,
                foregroundUserId = foreground?.userId,
                ready = ready, creatorUserId = creatorUserId,
                detail = detail,
            )
        }
        return Decision(
            Click(notice, pending), "eligible",
            foreground = foreground?.packageName,
            foregroundUserId = foreground?.userId,
            ready = ready, creatorUserId = creatorUserId,
            detail = detail,
        )
    }

    /** 每次点击一行判定日志：阶段 + 改道/原生 + 原因 + 子条件 detail + 双 userId 与任务栈快照。 */
    private fun logDecision(notice: StatusBarNotification?, decision: Decision, stage: String) {
        val ready = decision.ready
        XLog.i(
            "$TAG click stage=$stage pkg=${notice?.packageName} user=${notice?.userId} decision=" +
                (if (decision.click != null) "freeform" else "native reason=${decision.reason}") +
                " detail=${decision.detail} creator=${decision.creatorUserId}" +
                " foreground=${decision.foreground} foregroundUser=${decision.foregroundUserId}" +
                " switch=${ready?.switchState} list=${ready?.listState}" +
                " host=${ready?.hostReady} backend=${ready?.backendState}" +
                " ${Engine.notificationForegroundDiagnostics()}"
        )
    }

    /**
     * SystemUI 进程的 Application。先走经典 API 的 AndroidAppHelper，
     * 拿不到再退回 ActivityThread 反射（与手势路径 SwipeContextResolver
     * 同一条）：libxposed 入口下经典 API 的初始化状态不保证，
     * 这里返回 null 会让每次点击都静默走原生，必须有兜底。
     */
    private fun hostContext(): Context? =
        AndroidAppHelper.currentApplication() ?: SwipeContextResolver.appContext()

    // ==================== 主路径：合成 lambda 对（上游 NotificationClick） ====================

    private class ClickTarget(
        val run: Method,
        val start: Method,
        val runEntry: Field,
        val runPending: Field,
        val runAnimate: Field,
        val startEntry: Field,
        val startPending: Field,
        val startFill: Field,
        val startDisplay: Field,
        val sbn: Field,
        val runnerViaFallback: Boolean,
        val senderViaFallback: Boolean,
    )

    private fun field(owner: Class<*>, name: String, type: Class<*>): Field {
        val field = owner.getDeclaredField(name)
        check(field.type == type && !Modifier.isStatic(field.modifiers)) { name }
        field.isAccessible = true
        return field
    }

    /** 一个合成 lambda 的已核对字段：runner 用 [animate]，sender 用 [fill]/[display]。 */
    internal class AdapterFields(
        val type: Class<*>,
        val entry: Field,
        val pending: Field,
        val animate: Field?,
        val fill: Field?,
        val display: Field?,
        /** true 表示上游精确布局探测失败、走类型组合兜底扫描选中的。 */
        val viaFallback: Boolean = false,
    )

    /**
     * 兜底扫描的纯选择逻辑：在候选合成 lambda 里找字段类型组合与
     * runner/sender 完全吻合的**唯一**一个——恰好一个 NotificationEntry、
     * 一个 PendingIntent，外加 runner 的一个 boolean + run()，
     * 或 sender 的一个 Intent、一个 int + startPendingIntent(adapter)。
     * 零个或多个都返回 null（宁可不装也不猜错目标）。
     * 厂商 ROM 改了捕获顺序时字段名 f$N 会整体漂移，上游的精确布局
     * 探测会失败；类型组合不变，这条兜底才有意义。
     */
    internal fun selectClickAdapter(
        candidates: List<Class<*>>,
        entry: Class<*>,
        runner: Boolean,
        remoteAnimationAdapter: Class<*>,
    ): AdapterFields? {
        val matches = candidates.mapNotNull { type ->
            val fields = type.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
            fun unique(fieldType: Class<*>): Field? =
                fields.filter { it.type == fieldType }.singleOrNull()
            val entryField = unique(entry) ?: return@mapNotNull null
            val pendingField = unique(PendingIntent::class.java) ?: return@mapNotNull null
            if (runner) {
                val animate = unique(Boolean::class.javaPrimitiveType!!)
                    ?: return@mapNotNull null
                val run = runCatching { type.getDeclaredMethod("run") }.getOrNull()
                    ?: return@mapNotNull null
                if (run.returnType != Void.TYPE || Modifier.isStatic(run.modifiers)) {
                    return@mapNotNull null
                }
                AdapterFields(type, entryField, pendingField, animate, null, null, viaFallback = true)
            } else {
                val fill = unique(Intent::class.java) ?: return@mapNotNull null
                val display = unique(Int::class.javaPrimitiveType!!)
                    ?: return@mapNotNull null
                val start = runCatching {
                    type.getDeclaredMethod("startPendingIntent", remoteAnimationAdapter)
                }.getOrNull() ?: return@mapNotNull null
                if (start.returnType != Int::class.javaPrimitiveType ||
                    Modifier.isStatic(start.modifiers)
                ) {
                    return@mapNotNull null
                }
                AdapterFields(type, entryField, pendingField, null, fill, display, viaFallback = true)
            }
        }
        return matches.singleOrNull()?.also { adapter ->
            listOfNotNull(
                adapter.entry, adapter.pending, adapter.animate, adapter.fill, adapter.display,
            ).forEach { it.isAccessible = true }
        }
    }

    /**
     * NotificationEntry 里存 StatusBarNotification 的字段：先认上游的 mSbn，
     * 没有再按类型找唯一的 StatusBarNotification 字段（沿父类链）。
     */
    internal fun selectSbnField(entry: Class<*>): Field? {
        runCatching { field(entry, "mSbn", StatusBarNotification::class.java) }
            .getOrNull()?.let { return it }
        val matches = generateSequence(entry) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .filter {
                it.type == StatusBarNotification::class.java &&
                    !Modifier.isStatic(it.modifiers)
            }
            .toList()
        return matches.singleOrNull()?.also { it.isAccessible = true }
    }

    /**
     * R8 合成 lambda 编号不是源码契约：先按已验证的字段布局 + 方法逐个探测，
     * 与上游 SystemUiWindowTargets.notificationClick 完全一致；精确布局
     * 找不到时再走 [selectClickAdapter] 的类型组合兜底扫描。
     */
    private fun clickAdapter(
        loader: ClassLoader,
        base: String,
        entry: Class<*>,
        runner: Boolean,
    ): AdapterFields {
        val remoteAnimationAdapter = Class.forName("android.view.RemoteAnimationAdapter", false, loader)
        val candidates = mutableListOf<Class<*>>()
        for (number in 0..64) {
            val type = try {
                Class.forName("$base\$\$ExternalSyntheticLambda$number", false, loader)
            } catch (_: ClassNotFoundException) {
                continue
            }
            candidates += type
            try {
                val entryField = field(type, if (runner) "f\$1" else "f\$5", entry)
                val pendingField = field(type, "f\$3", PendingIntent::class.java)
                return if (runner) {
                    val animate = field(type, "f\$5", Boolean::class.javaPrimitiveType!!)
                    type.getDeclaredMethod("run")
                    AdapterFields(type, entryField, pendingField, animate, null, null)
                } else {
                    val fill = field(type, "f\$4", Intent::class.java)
                    val display = field(type, "f\$2", Int::class.javaPrimitiveType!!)
                    type.getDeclaredMethod("startPendingIntent", remoteAnimationAdapter)
                    AdapterFields(type, entryField, pendingField, null, fill, display)
                }
            } catch (_: NoSuchFieldException) {
            } catch (_: NoSuchMethodException) {
            } catch (_: IllegalStateException) {
            }
        }
        val fallback = selectClickAdapter(candidates, entry, runner, remoteAnimationAdapter)
        if (fallback != null) {
            XLog.w(
                "$TAG notification click adapter via fallback scan " +
                    "runner=$runner type=${fallback.type.name}"
            )
            return fallback
        }
        throw NoSuchMethodException("notification click adapter runner=$runner")
    }

    private fun clickTarget(): ClickTarget {
        val base = "com.android.systemui.statusbar.phone.StatusBarNotificationActivityStarter"
        val entry = loadClass("com.android.systemui.statusbar.notification.collection.NotificationEntry")
        val loader = entry.classLoader ?: throw NoSuchMethodException("notification entry loader")
        val runner = clickAdapter(loader, base, entry, runner = true)
        val sender = clickAdapter(loader, base, entry, runner = false)
        val remoteAnimationAdapter = Class.forName("android.view.RemoteAnimationAdapter", false, loader)
        val run = runner.type.getDeclaredMethod("run")
        val start = sender.type.getDeclaredMethod("startPendingIntent", remoteAnimationAdapter)
        check(
            run.returnType == Void.TYPE && start.returnType == Int::class.javaPrimitiveType &&
                !Modifier.isStatic(run.modifiers) && !Modifier.isStatic(start.modifiers)
        ) { "notification click signatures" }
        run.isAccessible = true
        start.isAccessible = true
        return ClickTarget(
            run = run,
            start = start,
            runEntry = runner.entry,
            runPending = runner.pending,
            runAnimate = runner.animate!!,
            startEntry = sender.entry,
            startPending = sender.pending,
            startFill = sender.fill!!,
            startDisplay = sender.display!!,
            sbn = selectSbnField(entry)
                ?: throw NoSuchFieldException("notification entry sbn field"),
            runnerViaFallback = runner.viaFallback,
            senderViaFallback = sender.viaFallback,
        )
    }

    private fun installPrimary(): Boolean {
        val scope = HookRegistry.beginInstallation()
        try {
            val target = clickTarget()
            scope.hookMethod(target.run, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val owner = param.thisObject
                    var selected: Click? = null
                    var animated = true
                    try {
                        val context = hostContext()
                        val entry = if (owner == null) null else target.runEntry.get(owner)
                        val notice = entry?.let {
                            target.sbn.get(it) as? StatusBarNotification
                        }
                        val decision = when {
                            context == null -> Decision(null, "no-host-context")
                            entry == null -> Decision(null, "missing-entry")
                            else -> eligible(
                                context,
                                notice,
                                target.runPending.get(owner) as? PendingIntent,
                            )
                        }
                        selected = decision.click
                        logDecision(notice, decision, stage = "runner")
                        if (selected != null && owner != null) {
                            // 关掉原生转场动画：改道后没有全屏 Activity 承接动画。
                            animated = target.runAnimate.getBoolean(owner)
                            target.runAnimate.setBoolean(owner, false)
                        }
                    } catch (error: Exception) {
                        selected = null
                        XLog.e("$TAG notification click pre-check failed", error)
                    } finally {
                        // 无论判定结果如何都压一帧，after 才能与本次调用一一对应地弹出。
                        frameStack().addLast(Frame(owner, selected, animated))
                    }
                }

                override fun afterHookedMethod(param: MethodHookParam) {
                    val frame = frameStack().removeLastOrNull() ?: return
                    val selected = frame.selected ?: return
                    try {
                        if (frame.owner != null) {
                            target.runAnimate.setBoolean(frame.owner, frame.animated)
                        }
                    } catch (error: Exception) {
                        XLog.e("$TAG notification click restore failed", error)
                    }
                    XLog.d("$TAG notification click handled pkg=${selected.notice.packageName}")
                }
            })
            scope.hookMethod(target.start, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val selected = frames.get()?.lastOrNull()?.selected ?: return
                    val owner = param.thisObject ?: return
                    var handoff = false
                    var context: Context? = null
                    var fill: Intent? = null
                    var handoffReason = "unknown"
                    var foreground: String? = null
                    var foregroundUserId: Int? = null
                    try {
                        context = hostContext()
                        // 前台先采样一次供判定与日志共用：被身份/就绪门拦下时
                        // 日志里的 fgTasks 也是本次快照，不是上一次的残值。
                        val fg = Engine.notificationForeground()
                        foreground = fg?.packageName
                        foregroundUserId = fg?.userId
                        // 与上游一致的二次核对：仍就绪、默认显示器、前台未变、
                        // 且发送的正是 runner 里判定过的那条通知与 PendingIntent。
                        // fill-in Intent 一并捕获透传（上游 startFill → launchFillIn）。
                        // sender 不重跑 contentLaunch（见 senderHandoffReason）：
                        // 身份核对通过后只复查就绪门与前台，与上游一致。
                        handoffReason = if (context == null) {
                            "no-host-context"
                        } else {
                            val displayIsDefault =
                                target.startDisplay.getInt(owner) == Display.DEFAULT_DISPLAY
                            val pendingMatches =
                                selected.pending == target.startPending.get(owner)
                            val noticeMatches =
                                selected.notice == target.sbn.get(target.startEntry.get(owner))
                            val identityReason = senderHandoffReason(
                                displayIsDefault, pendingMatches, noticeMatches,
                                readyReason = null, foregroundReason = null,
                            )
                            identityReason ?: run {
                                val ready = readyState(
                                    context, selected.notice.packageName, selected.notice.userId,
                                ).reason
                                val fgReason = if (ready == null) {
                                    foregroundReason(
                                        selected.notice.packageName, selected.notice.userId,
                                        foreground, foregroundUserId ?: -1,
                                    )
                                } else {
                                    null
                                }
                                senderHandoffReason(
                                    displayIsDefault = true,
                                    pendingMatches = true,
                                    noticeMatches = true,
                                    readyReason = ready,
                                    foregroundReason = fgReason,
                                ) ?: run {
                                    fill = target.startFill.get(owner) as? Intent
                                    handoff = true
                                    "eligible"
                                }
                            }
                        }
                    } catch (error: Exception) {
                        handoffReason = "exception"
                        XLog.e("$TAG notification click handoff check failed", error)
                    }
                    if (!handoff || context == null) {
                        XLog.i(
                            "$TAG click stage=sender pkg=${selected.notice.packageName} " +
                                "user=${selected.notice.userId} decision=native " +
                                "reason=handoff-$handoffReason foreground=$foreground " +
                                "foregroundUser=$foregroundUserId " +
                                Engine.notificationForegroundDiagnostics()
                        )
                        return
                    }
                    // 广播同步发送失败说明尚未派发，退回原生发送；发送成功后
                    // 等回执：确认未派发时补发原生（见 launchFreeform），
                    // 与上游 openNotification 的 ResultReceiver 处置一致。
                    if (launchFreeform(context, selected, fill)) {
                        param.result = 0
                    }
                }
            })
            // 与上游一致：deoptimize，避免调用方内联使 Hook 失效（runner 被
            // 内联则判定永不执行、sender 被内联进 runner 则改道永不发生，
            // 两者都表现为点击全屏打开且无日志，故两个都 deoptimize）。
            // 走 libxposed 接口（上游同款）；经典入口无 module 时退回反射
            // 经典 API，缺失不阻断安装但必须留日志。
            val framework = module
            if (framework != null) {
                val runOk = runCatching { framework.deoptimize(target.run) }
                    .getOrDefault(false)
                val startOk = runCatching { framework.deoptimize(target.start) }
                    .getOrDefault(false)
                XLog.i("$TAG deoptimize run=$runOk start=$startOk")
            } else {
                runCatching {
                    val deoptimize = XposedBridge::class.java
                        .getMethod("deoptimizeMethod", java.lang.reflect.Member::class.java)
                    deoptimize.invoke(null, target.run)
                    deoptimize.invoke(null, target.start)
                }.onFailure {
                    XLog.w("$TAG deoptimize unavailable: ${it.javaClass.simpleName}")
                }
            }
            installation = scope
            XLog.i(
                "$TAG notification click hooks installed (primary) " +
                    "runner=${if (target.runnerViaFallback) "fallback" else "exact"} " +
                    "sender=${if (target.senderViaFallback) "fallback" else "exact"}"
            )
            return true
        } catch (error: Throwable) {
            scope.close()
            XLog.w(
                "$TAG primary notification click target unavailable: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            return false
        }
    }

    // ==================== LineageOS 路径：sendPendingIntent（上游 installLineage） ====================

    private fun installLineage(): Boolean {
        val scope = HookRegistry.beginInstallation()
        try {
            val starter = loadClass(
                "com.android.systemui.statusbar.phone.StatusBarNotificationActivityStarter"
            )
            val entry = loadClass(
                "com.android.systemui.statusbar.notification.collection.NotificationEntry"
            )
            // 先认上游的方法名；厂商改名时按签名找唯一候选，找不到/不唯一就放弃。
            val send = runCatching {
                starter.getDeclaredMethod(
                    "sendPendingIntent",
                    PendingIntent::class.java,
                    Intent::class.java,
                    Bundle::class.java,
                    entry,
                )
            }.getOrNull() ?: starter.declaredMethods.filter { method ->
                method.returnType == Int::class.javaPrimitiveType &&
                    !Modifier.isStatic(method.modifiers) &&
                    method.parameterTypes.contentEquals(
                        arrayOf(
                            PendingIntent::class.java,
                            Intent::class.java,
                            Bundle::class.java,
                            entry,
                        )
                    )
            }.singleOrNull()
                ?: throw NoSuchMethodException("notification send method")
            val sbn = runCatching { entry.getDeclaredMethod("getSbn") }.getOrNull()
                ?: entry.declaredMethods.filter { method ->
                    method.returnType == StatusBarNotification::class.java &&
                        method.parameterCount == 0 &&
                        !Modifier.isStatic(method.modifiers)
                }.singleOrNull()
                ?: throw NoSuchMethodException("notification entry sbn getter")
            check(
                send.returnType == Int::class.javaPrimitiveType &&
                    !Modifier.isStatic(send.modifiers) &&
                    sbn.returnType == StatusBarNotification::class.java &&
                    !Modifier.isStatic(sbn.modifiers)
            ) { "notification send signatures" }
            val optionsFromBundle = ActivityOptions::class.java
                .getDeclaredMethod("fromBundle", Bundle::class.java)
            send.isAccessible = true
            sbn.isAccessible = true
            optionsFromBundle.isAccessible = true

            scope.hookMethod(send, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    var selected: Click? = null
                    var context: Context? = null
                    try {
                        val options = param.args.getOrNull(2) as? Bundle
                        // 原生点击选定的显示器不是默认显示器时不改道（options 为空同理，与上游一致）。
                        val display = if (options == null) -1 else {
                            (optionsFromBundle.invoke(null, options) as ActivityOptions)
                                .launchDisplayId
                        }
                        if (display == Display.DEFAULT_DISPLAY) {
                            context = hostContext()
                            val notice = sbn.invoke(param.args.getOrNull(3))
                                as? StatusBarNotification
                            val decision = if (context == null) {
                                Decision(null, "no-host-context")
                            } else {
                                eligible(
                                    context,
                                    notice,
                                    param.args.getOrNull(0) as? PendingIntent,
                                )
                            }
                            selected = decision.click
                            logDecision(notice, decision, stage = "lineage")
                        } else {
                            XLog.i(
                                "$TAG click pkg=null decision=native " +
                                    "reason=non-default-display"
                            )
                        }
                    } catch (error: Exception) {
                        selected = null
                        XLog.e("$TAG notification send pre-check failed", error)
                    }
                    if (selected == null || context == null) return
                    if (launchFreeform(context, selected, param.args.getOrNull(1) as? Intent)) {
                        param.result = 0
                    }
                }
            })
            installation = scope
            XLog.i("$TAG notification click hooks installed (lineage)")
            return true
        } catch (error: Throwable) {
            scope.close()
            XLog.e(
                "$TAG notification click unavailable: " +
                    "${error.javaClass.simpleName}: ${error.message}"
            )
            return false
        }
    }

    // ==================== 派发（上游 openNotification + Wire.openNotification） ====================

    /**
     * 经广播通道打开小窗，带原 content PendingIntent 与 fill-in 保留着陆页，
     * 并带回执通道等下游结果——与上游 openNotification 同构：上游直接
     * Wire.openNotification 到 system_server 引擎，Z-Flow 多一跳本应用进程
     * （黑名单裁决/请求队列），回执语义一致。
     * 不再像旧版先查 getLaunchIntentForPackage：上游只校验包名与
     * PendingIntent 是 Activity，落点解析交给下游，解析失败回 REJECTED
     * 再补发原生，不在 Hook 里多一道会误杀的 PM 查询。
     * @return 广播是否已同步发出；false 时调用方不吞原生发送，退回全屏打开。
     */
    private fun launchFreeform(context: Context, click: Click, fill: Intent?): Boolean {
        val packageName = click.notice.packageName
        return runCatching {
            // 上游 openNotification 先收起等待态/面板；Z-Flow 宿主只有等待态。
            Engine.notificationOpenStarted()
            val intent = StartFreeformReceiver.newIntent(
                context = context,
                packageName = packageName,
                userId = click.notice.userId,
                miniMode = false,
                source = StartFreeformReceiver.SOURCE_NOTIFICATION,
            ).apply {
                putExtra(StartFreeformReceiver.EXTRA_PENDING_INTENT, click.pending)
                if (fill != null) putExtra(StartFreeformReceiver.EXTRA_FILL_IN, Intent(fill))
                putExtra(StartFreeformReceiver.EXTRA_REPLY, replyReceiver(context, click, fill))
            }
            context.sendBroadcast(intent)
            XLog.i("$TAG notification click -> freeform pkg=$packageName user=${click.notice.userId}")
            true
        }.onFailure {
            XLog.e("$TAG launchFreeform failed: pkg=$packageName", it)
        }.getOrDefault(false)
    }

    /**
     * 下游回执处置，逐项对齐上游 openNotification 的 ResultReceiver：
     * 已处理/被替代收手；确认未派发补发原生 PendingIntent（带 fill 与
     * 后台启动许可）；已派发后失败提示用户（上游此时 moveTaskToFront，
     * Z-Flow 回执不带 taskId，见类注释保留差异）；超时/未知不重发防双开。
     * 只处置一次，迟到/重复回执忽略。
     */
    private fun replyReceiver(context: Context, click: Click, fill: Intent?): ResultReceiver =
        object : ResultReceiver(Handler(Looper.getMainLooper())) {
            private var completed = false

            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                if (completed) return
                completed = true
                val result = runCatching {
                    OpenResult.valueOf(
                        resultData?.getString(StartFreeformReceiver.EXTRA_RESULT).orEmpty()
                    )
                }.getOrDefault(OpenResult.UNKNOWN)
                XLog.i(
                    "$TAG click pkg=${click.notice.packageName} reply=$result " +
                        "action=${fallbackAction(result)}"
                )
                when (fallbackAction(result)) {
                    "native" -> try {
                        val options = ActivityOptions.makeBasic()
                        options.setPendingIntentBackgroundActivityStartMode(
                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                        )
                        click.pending.send(context, 0, fill, null, null, null, options.toBundle())
                    } catch (error: Exception) {
                        XLog.e("$TAG notification native fallback failed", error)
                        Toast.makeText(context, "通知页面打开失败，请从应用内查看", Toast.LENGTH_LONG)
                            .show()
                    }
                    "toast" -> Toast.makeText(
                        context, "通知页面打开失败，请从应用内查看", Toast.LENGTH_LONG,
                    ).show()
                    else -> Unit
                }
            }
        }

}
