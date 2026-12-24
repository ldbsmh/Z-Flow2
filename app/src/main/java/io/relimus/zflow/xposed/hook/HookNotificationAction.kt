package io.relimus.zflow.xposed.hook

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.service.notification.StatusBarNotification
import io.relimus.zflow.broadcast.StartFreeformReceiver
import android.view.View
import android.widget.ImageView
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.finder.MethodFinder
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.github.kyuubiran.ezxhelper.xposed.dsl.HookFactory.`-Static`.createHooks
import io.relimus.zflow.providers.RemoteSettings
import io.relimus.zflow.xposed.hook.utils.XLog

/**
 * SystemUI 通知行注入“打开小窗”按钮（方案 A）。
 *
 * 借鉴 MoreBubbleButton：不取消原通知，只借用系统气泡按钮。
 * - 对【勾选了接管】的应用，强制显示气泡按钮（shouldShowBubbleButton → true）；
 * - 拦截气泡按钮点击（BubblesManager.expandStackAndSelectBubble /
 *   onUserChangedBubble），改为发送广播打开 Z-Flow 小窗，而不是展开气泡。
 *
 * 效果：通知保持原应用身份（发布者未变），折叠/单条都显示原应用，
 * 只有被勾选应用的通知多出一个“小窗”按钮。未勾选应用不受影响。
 */
object HookNotificationAction {

    private const val TAG = "HookNotificationAction"

    fun init(): Unit = synchronized(HookRegistry) {
        if (inited && hookGeneration == HookRegistry.generation) return
        if (hookGeneration != HookRegistry.generation) {
            // 新代次：旧 Hook 已被 HookRegistry.reset() 全部撤销，四处都要重装。
            hookGeneration = HookRegistry.generation
            installedParts.clear()
        }
        inited = false

        // 逐处记录成功：同代次重试只补装失败的那几处，已装的不重复挂，
        // 否则 expandStack 等回调会重复触发（一次点击发两次广播）。
        // 全部成功才标记 inited；任一失败保持 false，允许同代次重试。
        inited = installPart("shouldShowBubbleButton") { hookShouldShowBubbleButton() } and
            installPart("applyBubbleAction") { hookApplyBubbleAction() } and
            installPart("expandStackAndSelectBubble") { hookExpandStackAndSelectBubble() } and
            installPart("onUserChangedBubble") { hookOnUserChangedBubble() }
        if (!inited) {
            XLog.e("$TAG init incomplete, installed=$installedParts; will retry on next dispatch")
        }
    }

    /** 本代次已成功安装的子 Hook 名；失败的不入表，重试时只补装它们。 */
    private val installedParts = mutableSetOf<String>()

    private fun installPart(name: String, install: () -> Boolean): Boolean {
        if (name in installedParts) return true
        val ok = runCatching { install() }
            .onFailure { XLog.e("$TAG $name hook failed", it) }
            .getOrDefault(false)
        if (ok) installedParts.add(name)
        return ok
    }

    /** 被我们接管过点击的按钮。通知行复用时必须清理，否则旧监听会打开旧应用。 */
    private val touchedButtons =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap<View, Boolean>())

    private var inited = false
    private var hookGeneration = -1L

    /**
     * 强制被勾选应用的通知显示气泡（实际用作“打开小窗”）按钮。
     */
    private fun hookShouldShowBubbleButton(): Boolean = synchronized(HookRegistry) {
        val clazz = loadClass(
            "com.android.systemui.statusbar.notification.row.NotificationContentView"
        )
        val hooks = MethodFinder.fromClass(clazz)
            .filterByName("shouldShowBubbleButton")
            .filterEmptyParam()
            .toList()
            .takeIf { it.isNotEmpty() }
            ?.createHooks {
                before { param ->
                    val thisObj = param.thisObject
                    val context = (thisObj as? android.view.View)?.context ?: return@before
                    // 总开关：notify_freeform 为关时不显示按钮
                    if (!RemoteSettings.isNotificationFreeformEnabled(context)) {
                        return@before
                    }
                    val packageName = resolveNotificationPackage(context, thisObj) ?: return@before
                    if (RemoteSettings.isNotificationEnabled(context, packageName)) {
                        param.result = true
                    }
                }
            }
        hooks?.forEach(HookRegistry::register)
        !hooks.isNullOrEmpty()
    }

    /**
     * 拦截气泡展开点击 → 打开小窗。
     */
    private fun hookExpandStackAndSelectBubble(): Boolean = synchronized(HookRegistry) {
        val clazz = loadClass("com.android.systemui.wmshell.BubblesManager")
        val hooks = MethodFinder.fromClass(clazz)
            .filterByName("expandStackAndSelectBubble")
            .filterByParamCount(1)
            .toList()
            .takeIf { it.isNotEmpty() }
            ?.createHooks {
                before { param ->
                    val entry = param.args.getOrNull(0) ?: return@before
                    val context = resolveContext(param.thisObject) ?: return@before
                    val sbn = resolveEntrySbn(entry) ?: return@before
                    val packageName = sbn.packageName

                    if (RemoteSettings.isNotificationFreeformEnabled(context) &&
                        RemoteSettings.isNotificationEnabled(context, packageName)) {
                        launchFreeform(context, sbn)
                        param.result = null
                    }
                }
            }
        hooks?.forEach(HookRegistry::register)
        !hooks.isNullOrEmpty()
    }

    /**
     * 用户在通知上切换气泡时，若为勾选应用则改为打开小窗。
     */
    private fun hookOnUserChangedBubble(): Boolean = synchronized(HookRegistry) {
        val clazz = loadClass("com.android.systemui.wmshell.BubblesManager")
        val hooks = MethodFinder.fromClass(clazz)
            .filterByName("onUserChangedBubble")
            .filterByParamCount(2)
            .toList()
            .takeIf { it.isNotEmpty() }
            ?.createHooks {
                before { param ->
                    val enabled = param.args.getOrNull(1) as? Boolean ?: return@before
                    if (!enabled) return@before
                    val entry = param.args.getOrNull(0) ?: return@before
                    val context = resolveContext(param.thisObject) ?: return@before
                    val sbn = resolveEntrySbn(entry) ?: return@before
                    val packageName = sbn.packageName

                    if (RemoteSettings.isNotificationFreeformEnabled(context) &&
                        RemoteSettings.isNotificationEnabled(context, packageName)) {
                        launchFreeform(context, sbn)
                        param.result = null
                    }
                }
            }
        hooks?.forEach(HookRegistry::register)
        !hooks.isNullOrEmpty()
    }

    // ==================== 图标替换（反编译确认真实 Hook 点） ====================

    /**
     * 反编译确认：SystemUI 在 NotificationContentView.applyBubbleAction(View) 里
     * 给气泡按钮 ImageView（findViewById(0x1020280)）setImageDrawable 系统图标
     * （bubble_ic_create_bubble / bubble_ic_stop_bubble）。
     * 这里在 after 里把图标换成 Z-Flow 的“小窗”图标（ic_popup_freeform），
     * 与桌面长按图标以小窗打开一致。
     */
    private fun hookApplyBubbleAction(): Boolean = synchronized(HookRegistry) {
        val clazz = loadClass(
            "com.android.systemui.statusbar.notification.row.NotificationContentView"
        )
        val hooks = MethodFinder.fromClass(clazz)
            .filterByName("applyBubbleAction")
            .toList()
            .takeIf { it.isNotEmpty() }
            ?.createHooks {
                after { param ->
                    val rootView = param.args.getOrNull(0) as? View ?: return@after
                    val context = rootView.context ?: return@after

                    // 找到气泡按钮 ImageView（id 与 applyBubbleAction smali 一致）。
                    val imageView = rootView.findViewById(0x1020280) as? ImageView ?: return@after

                    // 每次通知视图绑定时都取得当前 SBN，避免复用旧通知的数据。
                    val sbn = resolveNotificationSbn(param.thisObject)
                    val enabled = sbn != null &&
                        RemoteSettings.isNotificationFreeformEnabled(context) &&
                        RemoteSettings.isNotificationEnabled(context, sbn.packageName)
                    if (!enabled || sbn == null) {
                        // 行被复用给未勾选应用/总开关关闭时，清掉上次绑定的
                        // 点击监听（图标已由系统 applyBubbleAction 重置），
                        // 否则点击会打开上一条通知的应用。
                        if (touchedButtons.remove(imageView)) {
                            imageView.setOnClickListener(null)
                        }
                        return@after
                    }

                    val icon = loadFreeformIcon(context) ?: return@after
                    runCatching {
                        imageView.setImageDrawable(icon)
                        // 直接接管实际按钮，避免 BubblesManager 在第一次点击后改变
                        // bubble 状态，导致后续点击走不同内部方法。
                        imageView.setOnClickListener {
                            launchFreeform(context, sbn)
                        }
                        touchedButtons.add(imageView)
                    }.onFailure { XLog.e("$TAG bind freeform action failed", it) }
                }
            }
        hooks?.forEach(HookRegistry::register)
        !hooks.isNullOrEmpty()
    }

    /**
     * 从 Z-Flow 的 APK 加载“小窗”图标（ic_popup_freeform）。
     * 跨进程：SystemUI 不能直接引用 Z-Flow 的资源 id，
     * 需通过 createPackageContext 获取资源再加载。
     */
    private fun loadFreeformIcon(context: Context): Drawable? {
        return runCatching {
            val pkgContext = context.createPackageContext(
                "io.relimus.zflow",
                Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
            )
            val resId = pkgContext.resources.getIdentifier(
                "ic_popup_freeform", "drawable", "io.relimus.zflow"
            )
            if (resId == 0) null else pkgContext.getDrawable(resId)
        }.getOrNull()
    }

    // ==================== 工具 ====================

    private fun resolveNotificationSbn(contentView: Any): StatusBarNotification? {
        return runCatching {
            val row = ObjectUtil.getObjectUntilSuperclass(contentView, "mContainingNotification")
                ?: return null
            val adapter = ObjectUtil.getObjectUntilSuperclass(row, "mEntryAdapter")
                ?: return null
            XposedHelpers.callMethod(adapter, "getSbn") as? StatusBarNotification
        }.getOrNull()
    }

    private fun resolveNotificationPackage(context: Context, contentView: Any): String? {
        return resolveNotificationSbn(contentView)?.packageName
    }

    private fun resolveEntrySbn(entry: Any): StatusBarNotification? {
        return runCatching {
            ObjectUtil.getObjectUntilSuperclass(entry, "mSbn") as? StatusBarNotification
        }.getOrNull()
    }

    private fun resolveContext(target: Any?): Context? {
        if (target == null) return null
        if (target is Context) return target
        runCatching { return XposedHelpers.getObjectField(target, "mContext") as? Context }
        runCatching {
            for (f in target.javaClass.declaredFields) {
                if (Context::class.java.isAssignableFrom(f.type)) {
                    f.isAccessible = true
                    val v = f.get(target)
                    if (v is Context) return v
                }
            }
        }
        return null
    }

    private fun launchFreeform(context: Context, sbn: StatusBarNotification) {
        val packageName = sbn.packageName
        runCatching {
            val contentIntent: PendingIntent? = sbn.notification.contentIntent
            val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
                ?: run {
                    return
                }
            val component = launchIntent.component ?: run {
                return
            }

            // 走广播：本 hook 运行在被 hook 的第三方进程里，
            // 不能直接 startService 本应用的内部组件（exported=false）。
            // 统一用 StartFreeformReceiver.newIntent 构造，带上内部来源标记，
            // 否则接收端会按伪造请求丢弃。
            val intent = StartFreeformReceiver.newIntent(
                context = context,
                packageName = component.packageName,
                activityName = component.className,
                // 必须带上通知所属用户：工作资料 / 多用户下否则会按 userId=0 处理，
                // 既可能拉起错误用户的应用，也会用错黑名单键。
                userId = sbn.userId,
                miniMode = false,
                source = StartFreeformReceiver.SOURCE_NOTIFICATION
            ).apply {
                putExtra(Intent.EXTRA_COMPONENT_NAME, component)
                putExtra(Intent.EXTRA_INTENT, launchIntent)
                if (contentIntent != null) {
                    putExtra(StartFreeformReceiver.EXTRA_PENDING_INTENT, contentIntent)
                }
            }
            context.sendBroadcast(intent)
        }.onFailure {
            XLog.e("$TAG launchFreeform failed: pkg=$packageName", it)
        }
    }
}
