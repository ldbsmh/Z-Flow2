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
import android.service.notification.StatusBarNotification
import android.view.Display
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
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
        }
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
     * Z-Flow 侧的“就绪”门：总开关 + 名单（保留 Z-Flow 语义），再加与上游相同的
     * 亮屏/未锁屏门——锁屏通知点击必须走原生认证流程。
     * 顺序与上游一致：先开关/名单，息屏时不问 Keyguard。
     */
    private fun ready(context: Context, packageName: String): Boolean {
        BroadcastAuth.prewarm(context)
        if (!RemoteSettings.isNotificationFreeformEnabled(context)) return false
        if (!RemoteSettings.isNotificationEnabled(context, packageName)) return false
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        if (!power.isInteractive) return false
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return false
        return !keyguard.isKeyguardLocked
    }

    private fun eligible(
        context: Context,
        notice: StatusBarNotification?,
        pending: PendingIntent?,
    ): Click? {
        if (notice == null || pending == null) return null
        val packageName = notice.packageName
        if (packageName in EXCLUDED_PACKAGES) return null
        val notification = notice.notification ?: return null
        if (!contentLaunch(
                flags = notification.flags,
                category = notification.category,
                hasFullScreenIntent = notification.fullScreenIntent != null,
                pendingIsActivity = pending.isActivity,
                pendingIsContentIntent = pending == notification.contentIntent,
            )
        ) return null
        // PendingIntent 必须由通知所属用户创建。上游只接管当前用户
        // （notice.user == myUserHandle）；Z-Flow 下游按 userId 打开，
        // 保留工作资料/多用户支持，故这里只要求创建者与通知用户一致。
        if (pending.creatorUserHandle != notice.user) return null
        if (!ready(context, packageName)) return null
        if (!backgroundTarget(packageName, foregroundPackage(context))) return null
        return Click(notice, pending)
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

    private fun hostContext(): Context? = AndroidAppHelper.currentApplication()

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

    /**
     * R8 合成 lambda 编号不是源码契约：按已验证的字段布局 + 方法逐个探测，
     * 与上游 SystemUiWindowTargets.notificationClick 完全一致。
     */
    private fun clickAdapter(
        loader: ClassLoader,
        base: String,
        entry: Class<*>,
        runner: Boolean,
    ): Class<*> {
        val remoteAnimationAdapter = Class.forName("android.view.RemoteAnimationAdapter", false, loader)
        for (number in 0..64) {
            try {
                val type = Class.forName("$base\$\$ExternalSyntheticLambda$number", false, loader)
                field(type, if (runner) "f\$1" else "f\$5", entry)
                field(type, "f\$3", PendingIntent::class.java)
                if (runner) {
                    field(type, "f\$5", Boolean::class.javaPrimitiveType!!)
                    type.getDeclaredMethod("run")
                } else {
                    field(type, "f\$4", Intent::class.java)
                    field(type, "f\$2", Int::class.javaPrimitiveType!!)
                    type.getDeclaredMethod("startPendingIntent", remoteAnimationAdapter)
                }
                return type
            } catch (_: ClassNotFoundException) {
            } catch (_: NoSuchFieldException) {
            } catch (_: NoSuchMethodException) {
            } catch (_: IllegalStateException) {
            }
        }
        throw NoSuchMethodException("notification click adapter")
    }

    private fun clickTarget(): ClickTarget {
        val base = "com.android.systemui.statusbar.phone.StatusBarNotificationActivityStarter"
        val entry = loadClass("com.android.systemui.statusbar.notification.collection.NotificationEntry")
        val loader = entry.classLoader ?: throw NoSuchMethodException("notification entry loader")
        val runner = clickAdapter(loader, base, entry, runner = true)
        val sender = clickAdapter(loader, base, entry, runner = false)
        val remoteAnimationAdapter = Class.forName("android.view.RemoteAnimationAdapter", false, loader)
        val run = runner.getDeclaredMethod("run")
        val start = sender.getDeclaredMethod("startPendingIntent", remoteAnimationAdapter)
        check(
            run.returnType == Void.TYPE && start.returnType == Int::class.javaPrimitiveType &&
                !Modifier.isStatic(run.modifiers) && !Modifier.isStatic(start.modifiers)
        ) { "notification click signatures" }
        run.isAccessible = true
        start.isAccessible = true
        return ClickTarget(
            run = run,
            start = start,
            runEntry = field(runner, "f\$1", entry),
            runPending = field(runner, "f\$3", PendingIntent::class.java),
            runAnimate = field(runner, "f\$5", Boolean::class.javaPrimitiveType!!),
            startEntry = field(sender, "f\$5", entry),
            startPending = field(sender, "f\$3", PendingIntent::class.java),
            startFill = field(sender, "f\$4", Intent::class.java),
            startDisplay = field(sender, "f\$2", Int::class.javaPrimitiveType!!),
            sbn = field(entry, "mSbn", StatusBarNotification::class.java),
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
                        if (context != null && entry != null) {
                            selected = eligible(
                                context,
                                target.sbn.get(entry) as? StatusBarNotification,
                                target.runPending.get(owner) as? PendingIntent,
                            )
                        }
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
                    try {
                        context = hostContext()
                        // 与上游一致的二次核对：仍就绪、默认显示器、前台未变、
                        // 且发送的正是 runner 里判定过的那条通知与 PendingIntent。
                        // fill-in Intent（startFill）Z-Flow 广播通道无对应字段，
                        // 与旧按钮方案一样不透传（下游 prepareNotification 的 fill 恒为 null）。
                        if (context != null &&
                            ready(context, selected.notice.packageName) &&
                            target.startDisplay.getInt(owner) == Display.DEFAULT_DISPLAY &&
                            backgroundTarget(
                                selected.notice.packageName,
                                foregroundPackage(context),
                            ) &&
                            selected.pending == target.startPending.get(owner) &&
                            selected.notice == target.sbn.get(target.startEntry.get(owner))
                        ) {
                            handoff = true
                        }
                    } catch (error: Exception) {
                        XLog.e("$TAG notification click handoff check failed", error)
                    }
                    if (!handoff || context == null) return
                    // 广播同步发送失败（鉴权/组件不可用）说明尚未派发，退回原生发送；
                    // 发送成功后下游无同步回执，不再补发，避免双开。
                    if (launchFreeform(context, selected)) {
                        param.result = 0
                    }
                }
            })
            // 与上游一致：deoptimize runner，避免调用方内联使 Hook 失效。
            // 经典 API 82 无此方法，LSPosed 运行时提供，反射调用、缺失不阻断安装。
            runCatching {
                XposedBridge::class.java
                    .getMethod("deoptimizeMethod", java.lang.reflect.Member::class.java)
                    .invoke(null, target.run)
            }.onFailure { XLog.w("$TAG deoptimizeMethod unavailable: ${it.javaClass.simpleName}") }
            installation = scope
            XLog.i("$TAG notification click hooks installed (primary)")
            return true
        } catch (error: Throwable) {
            scope.close()
            XLog.w("$TAG primary notification click target unavailable: ${error.javaClass.simpleName}")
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
            val send = starter.getDeclaredMethod(
                "sendPendingIntent",
                PendingIntent::class.java,
                Intent::class.java,
                Bundle::class.java,
                entry,
            )
            val sbn = entry.getDeclaredMethod("getSbn")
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
                            if (context != null) {
                                selected = eligible(
                                    context,
                                    sbn.invoke(param.args.getOrNull(3)) as? StatusBarNotification,
                                    param.args.getOrNull(0) as? PendingIntent,
                                )
                            }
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
            XLog.e("$TAG notification click unavailable: ${error.javaClass.simpleName}")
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
