package io.relimus.zflow.xposed.hook

import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.AndroidAppHelper
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.os.PowerManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.notification.StatusBarNotification
import android.view.Display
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
 * 与上游的差异只在“资格”与“派发”两端：上游是单开关、无名单，派发走引擎
 * ResultReceiver 且失败时由 SystemUI 宿主补发原 PendingIntent；Z-Flow 保留
 * 自己的总开关 + 应用名单（[RemoteSettings]），派发走既有 StartFreeformReceiver
 * 广播（带原 content PendingIntent 保留着陆页），广播通道没有同步回执，
 * 下游拒绝时无法在本 Hook 内补发原生点击（见汇报）。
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
     * 装好 Hook 后预热开关/名单缓存（见类注释的冷启动问题）。
     * onPackageLoaded 时 SystemUI 的 Application 还没创建、拿不到 Context，
     * 在主线程上有限次延迟重试，拿到就预热一次；判定路径本身也会触发
     * 后台刷新，这里只是把第一次点击前的冷窗口关掉。
     */
    private fun schedulePrewarm(attempt: Int = 0) {
        val delays = longArrayOf(0L, 1_000L, 3_000L, 10_000L)
        if (attempt >= delays.size) {
            XLog.w("$TAG prewarm skipped: no host context after ${delays.size} attempts")
            return
        }
        Handler(Looper.getMainLooper()).postDelayed({
            val context = hostContext()
            if (context == null) {
                schedulePrewarm(attempt + 1)
            } else {
                BroadcastAuth.prewarm(context)
                RemoteSettings.prewarmNotification(context)
                XLog.i("$TAG notification settings prewarm issued")
            }
        }, delays[attempt])
    }

    // ==================== 资格判定（移植上游 NotificationWindow / SystemUiHost） ====================

    /**
     * 只有通知正文的原 Activity contentIntent 才改道：动作按钮、广播/服务型
     * PendingIntent、分组摘要、来电/闹钟、全屏通知都保持原生。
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
            Notification.CATEGORY_CALL != category && Notification.CATEGORY_ALARM != category

    /** 通知应用已是前台全屏应用时不改道（原生深链）；前台未知同样不改道。 */
    internal fun backgroundTarget(notificationPackage: String?, foregroundPackage: String?): Boolean =
        notificationPackage != null && foregroundPackage != null &&
            notificationPackage != foregroundPackage

    /**
     * “就绪”门的纯判定：null 表示就绪，否则是走原生的原因（进诊断日志）。
     * 开关/名单为 null 表示冷缓存未预热（暂时走原生），与确实关掉/不在
     * 名单里分开报。顺序与上游一致：先开关/名单，息屏时不问 Keyguard，
     * 故 locked 只在 interactive 时才有意义。
     */
    internal fun readyReason(
        switchState: Boolean?,
        listState: Boolean?,
        interactive: Boolean?,
        keyguardLocked: Boolean?,
    ): String? = when {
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

    /**
     * Z-Flow 侧的“就绪”门：总开关 + 名单（保留 Z-Flow 语义），再加与上游相同的
     * 亮屏/未锁屏门——锁屏通知点击必须走原生认证流程。
     * 开关与名单两份缓存**都**读一遍再判定：任一冷缓存都会触发后台刷新，
     * 不能像以前那样开关冷就短路返回、名单永远等到下一次点击才开始预热。
     * @return null 表示就绪，否则走原生的原因。
     */
    private fun readyReason(context: Context, packageName: String): String? {
        BroadcastAuth.prewarm(context)
        val switchState = RemoteSettings.notificationFreeformState(context)
        val listState = RemoteSettings.notificationEnabledState(context, packageName)
        val interactive = context.getSystemService(PowerManager::class.java)?.isInteractive
        // 与上游一致的短路：息屏时不问 Keyguard。
        val keyguardLocked = if (interactive == true) {
            context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked
        } else {
            null
        }
        return readyReason(switchState, listState, interactive, keyguardLocked)
    }

    /** 判定结果：[click] 非空表示改道小窗；否则 [reason] 说明为什么走原生。 */
    private class Decision(val click: Click?, val reason: String)

    private fun eligible(
        context: Context,
        notice: StatusBarNotification?,
        pending: PendingIntent?,
    ): Decision {
        if (notice == null || pending == null) return Decision(null, "missing-notice-or-pending")
        val packageName = notice.packageName
        if (packageName in EXCLUDED_PACKAGES) return Decision(null, "excluded-package")
        val notification = notice.notification ?: return Decision(null, "missing-notification")
        if (!contentLaunch(
                flags = notification.flags,
                category = notification.category,
                hasFullScreenIntent = notification.fullScreenIntent != null,
                pendingIsActivity = pending.isActivity,
                pendingIsContentIntent = pending == notification.contentIntent,
            )
        ) return Decision(null, "not-content-launch")
        // PendingIntent 必须由通知所属用户创建。上游只接管当前用户
        // （notice.user == myUserHandle）；Z-Flow 下游按 userId 打开，
        // 保留工作资料/多用户支持，故这里只要求创建者与通知用户一致。
        if (pending.creatorUserHandle != notice.user) {
            return Decision(null, "creator-user-mismatch")
        }
        readyReason(context, packageName)?.let { return Decision(null, it) }
        if (!backgroundTarget(packageName, foregroundPackage(context))) {
            return Decision(null, "foreground-or-unknown")
        }
        return Decision(Click(notice, pending), "eligible")
    }

    /** 每次点击一行判定日志：改道/原生 + 原因。真机排查先看这行（见类注释）。 */
    private fun logDecision(packageName: String?, decision: Decision) {
        XLog.i(
            "$TAG click pkg=$packageName decision=" +
                if (decision.click != null) "freeform" else "native reason=${decision.reason}"
        )
    }

    /**
     * 当前全屏前台应用包名。SystemUI 身份下 getRunningTasks 返回真实任务栈；
     * 跳过小窗/画中画任务（上游按自家 active/pinned taskId 跳过，Z-Flow Hook
     * 拿不到引擎的任务 id，改按 windowingMode 跳过 freeform/pinned，
     * 效果同为“只看小窗后面的全屏应用”）。读不到返回 null → 不改道。
     */
    @Suppress("DEPRECATION")
    private fun foregroundPackage(context: Context): String? = runCatching {
        val activityManager = context.getSystemService(ActivityManager::class.java)
            ?: return null
        for (task in activityManager.getRunningTasks(3)) {
            val top = task.topActivity ?: continue
            if (isFloatingTask(task)) continue
            return top.packageName
        }
        null
    }.getOrNull()

    private fun isFloatingTask(task: ActivityManager.RunningTaskInfo): Boolean = runCatching {
        // RunningTaskInfo.configuration 是隐藏字段，SDK stub 里没有，反射读取
        val configuration = task.javaClass.getField("configuration").get(task) ?: return false
        val windowConfiguration = configuration.javaClass
            .getField("windowConfiguration").get(configuration) ?: return false
        val mode = windowConfiguration.javaClass
            .getMethod("getWindowingMode").invoke(windowConfiguration) as? Int ?: return false
        // WindowConfiguration.WINDOWING_MODE_PINNED=2 / WINDOWING_MODE_FREEFORM=5（隐藏常量）
        mode == 2 || mode == 5
    }.getOrDefault(false)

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
                AdapterFields(type, entryField, pendingField, animate, null, null)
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
                AdapterFields(type, entryField, pendingField, null, fill, display)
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
                        logDecision(notice?.packageName, decision)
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
                    var handoffReason = "unknown"
                    try {
                        context = hostContext()
                        // 与上游一致的二次核对：仍就绪、默认显示器、前台未变、
                        // 且发送的正是 runner 里判定过的那条通知与 PendingIntent。
                        // fill-in Intent（startFill）Z-Flow 广播通道无对应字段，
                        // 与旧按钮方案一样不透传（下游 prepareNotification 的 fill 恒为 null）。
                        handoffReason = when {
                            context == null -> "no-host-context"
                            target.startDisplay.getInt(owner) != Display.DEFAULT_DISPLAY ->
                                "non-default-display"
                            selected.pending != target.startPending.get(owner) ->
                                "pending-mismatch"
                            selected.notice != target.sbn.get(target.startEntry.get(owner)) ->
                                "notice-mismatch"
                            else -> readyReason(context, selected.notice.packageName)
                                ?: if (backgroundTarget(
                                        selected.notice.packageName,
                                        foregroundPackage(context),
                                    )
                                ) {
                                    handoff = true
                                    "eligible"
                                } else {
                                    "foreground-or-unknown"
                                }
                        }
                    } catch (error: Exception) {
                        handoffReason = "exception"
                        XLog.e("$TAG notification click handoff check failed", error)
                    }
                    if (!handoff || context == null) {
                        XLog.i(
                            "$TAG click pkg=${selected.notice.packageName} " +
                                "decision=native reason=handoff-$handoffReason"
                        )
                        return
                    }
                    // 广播同步发送失败（鉴权/组件不可用）说明尚未派发，退回原生发送；
                    // 发送成功后下游无同步回执，不再补发，避免双开。
                    if (launchFreeform(context, selected)) {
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
            XLog.i("$TAG notification click hooks installed (primary)")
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
                            logDecision(notice?.packageName, decision)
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
                    if (launchFreeform(context, selected)) {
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

    // ==================== 派发 ====================

    /**
     * 经既有广播通道打开小窗，带原 content PendingIntent 保留通知着陆页。
     * @return 广播是否已同步发出；false 时调用方不吞原生发送，退回全屏打开。
     */
    private fun launchFreeform(context: Context, click: Click): Boolean {
        val packageName = click.notice.packageName
        return runCatching {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: return false
            val component = launchIntent.component ?: return false
            if (component.packageName != packageName) return false

            // 走广播：本 Hook 运行在 SystemUI 进程，不能直接 startService
            // 本应用的内部组件（exported=false）。统一用 StartFreeformReceiver.newIntent
            // 构造并带内部来源标记，否则接收端会按伪造请求丢弃。
            val intent = StartFreeformReceiver.newIntent(
                context = context,
                packageName = component.packageName,
                activityName = component.className,
                // 必须带上通知所属用户：工作资料 / 多用户下否则会按 userId=0 处理，
                // 既可能拉起错误用户的应用，也会用错黑名单键。
                userId = click.notice.userId,
                miniMode = false,
                source = StartFreeformReceiver.SOURCE_NOTIFICATION,
            ).apply {
                putExtra(Intent.EXTRA_COMPONENT_NAME, component)
                putExtra(Intent.EXTRA_INTENT, launchIntent)
                putExtra(StartFreeformReceiver.EXTRA_PENDING_INTENT, click.pending)
            }
            context.sendBroadcast(intent)
            XLog.i("$TAG notification click -> freeform pkg=$packageName user=${click.notice.userId}")
            true
        }.onFailure {
            XLog.e("$TAG launchFreeform failed: pkg=$packageName", it)
        }.getOrDefault(false)
    }

}
