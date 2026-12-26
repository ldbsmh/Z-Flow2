package io.relimus.zflow.providers

import io.relimus.zflow.gesture.radial.RadialTriggerArea
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import io.relimus.zflow.foundation.StaleCache

/**
 * 供其它进程（SystemUI / Launcher / 被 hook 应用）读取 Z-Flow 设置的工具。
 *
 * 通过 ContentProvider 跨进程读取，stale-while-revalidate：读路径只碰内存，
 * 过期/未命中时后台刷新，**调用线程（常是启动器/SystemUI 主线程）永不同步 IPC**
 * （2026-12-23 启动器 ANR 教训）。冷启动无缓存返回安全默认值并触发预热，
 * 下一次回调即准确。
 */
object RemoteSettings {

    // 观察者会在设置变更时主动失效，TTL 可以放宽，避免后台刷新过于频繁。
    private const val CACHE_MS = 3_000L
    private const val FLAG_CACHE_MS = 3_000L

    private val cache = StaleCache<Any>(
        ttlMillis = CACHE_MS, clock = { android.os.SystemClock.uptimeMillis() }
    )
    // 开关和触发区域复用较长缓存。
    private val flagCache = StaleCache<Any>(
        ttlMillis = FLAG_CACHE_MS, clock = { android.os.SystemClock.uptimeMillis() }
    )
    private var observerRegistered = false

    /** 设置变更：标记过期保留旧值，下一次读后台刷新，不闪冷启动默认值。 */
    fun clearCache() {
        cache.invalidate()
        flagCache.invalidate()
    }

    /**
     * 注册通知名单变化监听：设置页修改名单后，SystemUI 进程能立刻清缓存，
     * 不需要等 250ms 的 TTL 自然过期。
     */
    @Synchronized
    fun registerInvalidationObserver(context: Context) {
        if (observerRegistered) return
        runCatching {
            context.contentResolver.registerContentObserver(
                Uri.parse("content://${NotificationSettingsProvider.AUTHORITY}"),
                false,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        clearCache()
                    }
                }
            )
            observerRegistered = true
        }
    }

    /**
     * 读取一个兼容性修复开关；**读不到返回 null**。
     *
     * 与 [isFeatureEnabled] 的区别：那个方法把「读不到」和「用户关掉了」都压成 false，
     * 于是被 hook 的进程无法区分「功能确实关闭」和「模块进程还没起来」——
     * 后者在系统刚更新过模块时非常常见，表现就是「开关明明是开的，手势却没反应」。
     */
    fun isFeatureEnabledOrNull(context: Context, key: String): Boolean? {
        val cacheKey = "flag:$key"
        val now = android.os.SystemClock.uptimeMillis()
        return flagCache.get(cacheKey, now) {
            runCatching {
                val result = call(
                    context,
                    NotificationSettingsProvider.METHOD_GET_FEATURE_FLAG,
                    Bundle().apply { putString(NotificationSettingsProvider.EXTRA_FLAG_KEY, key) }
                )
                if (result == null || result.isDenied() ||
                    !result.containsKey(NotificationSettingsProvider.EXTRA_FLAG_VALUE)) null
                else result.getBoolean(NotificationSettingsProvider.EXTRA_FLAG_VALUE, false)
            }.getOrNull()
        } as? Boolean
    }

    /**
     * 读取一个兼容性修复开关。
     *
     * 供运行在被 hook 应用进程里的补丁使用——那边读不到 Z-Flow 的
     * SharedPreferences，只能跨进程问 Provider。
     *
     * @param key 必须是 [NotificationSettingsProvider] 白名单内的 key
     * @param default 查询失败时的兜底值（保证不因为读不到设置而误改行为）
     */
    fun isFeatureEnabled(context: Context, key: String, default: Boolean): Boolean =
        isFeatureEnabledOrNull(context, key) ?: default

    /**
     * 读取轮盘的触发区域（矩形中心 + 尺寸 + 是否镜像）。
     *
     * 读不到返回 null 而不是默认值：被 hook 的进程需要区分「用户设成了默认区域」
     * 和「Provider 还没起来」，前者可以静默使用，后者要退避重试。
     */
    fun getRadialTrigger(context: Context): RadialTriggerArea.Config? {
        val cacheKey = "radial_trigger"
        val now = android.os.SystemClock.uptimeMillis()
        return flagCache.get(cacheKey, now) {
            runCatching {
                val result = call(context, NotificationSettingsProvider.METHOD_GET_RADIAL_TRIGGER, null)
                if (result == null || result.isDenied()) {
                    null
                } else {
                    RadialTriggerArea.Config(
                        centerXPercent = result.getInt(
                            NotificationSettingsProvider.EXTRA_TRIGGER_X,
                            RadialTriggerSettings.DEFAULT_CENTER_X,
                        ),
                        centerYPercent = result.getInt(
                            NotificationSettingsProvider.EXTRA_TRIGGER_Y,
                            RadialTriggerSettings.DEFAULT_CENTER_Y,
                        ),
                        widthPercent = result.getInt(
                            NotificationSettingsProvider.EXTRA_TRIGGER_W,
                            RadialTriggerSettings.DEFAULT_WIDTH,
                        ),
                        heightPercent = result.getInt(
                            NotificationSettingsProvider.EXTRA_TRIGGER_H,
                            RadialTriggerSettings.DEFAULT_HEIGHT,
                        ),
                        mirror = result.getBoolean(
                            NotificationSettingsProvider.EXTRA_TRIGGER_MIRROR,
                            RadialTriggerSettings.DEFAULT_MIRROR,
                        ),
                    ).sanitized()
                }
            }.getOrNull()
        } as? RadialTriggerArea.Config
    }

    /**
     * 读取“通知小窗”总开关（notify_freeform）。
     * 关掉时点击通知走原生全屏打开，不改道小窗。
     */
    fun isNotificationFreeformEnabled(context: Context): Boolean =
        notificationFreeformState(context) ?: false

    /**
     * 同 [isNotificationFreeformEnabled]，但冷启动未预热 / 刷新失败时返回 null，
     * 与「用户确实关掉了」区分。通知点击判定靠它记诊断日志：
     * 冷缓存走原生是暂时的，开关关走原生是预期的，两者不能混为一谈。
     */
    fun notificationFreeformState(context: Context): Boolean? {
        val now = android.os.SystemClock.uptimeMillis()
        val cacheKey = "notify_freeform"
        return cache.get(cacheKey, now) {
            runCatching {
                val result = call(context, NotificationSettingsProvider.METHOD_IS_FREEFORM_ENABLED, null)
                if (result == null || result.isDenied() ||
                    !result.containsKey(NotificationSettingsProvider.EXTRA_ENABLED)) null
                else result.getBoolean(NotificationSettingsProvider.EXTRA_ENABLED, false)
            }.getOrNull()
        } as? Boolean
    }

    /** 通知白名单键：`packageName|userId`，与数据库主键、勾选页键一致。 */
    internal fun notificationKey(packageName: String, userId: Int): String =
        "$packageName|$userId"

    /** 名单纯判定：键集合为 null 表示冷缓存/查询失败，与不在名单区分。 */
    internal fun notificationListState(
        keys: Set<String>?,
        packageName: String,
        userId: Int,
    ): Boolean? = keys?.contains(notificationKey(packageName, userId))

    /**
     * 读取被勾选“接管通知”的应用键集合（`packageName|userId`）。
     * @return 勾选键 Set；查询失败（Provider 不可用 / 被拒绝）时返回 null。
     */
    fun getNotificationEnabledKeys(context: Context): Set<String>? {
        val key = "notification_enabled_keys"
        val now = android.os.SystemClock.uptimeMillis()
        @Suppress("UNCHECKED_CAST")
        return cache.get(key, now) {
            runCatching {
                val bundle = call(context, NotificationSettingsProvider.METHOD_GET_ENABLED_APPS, null)
                if (bundle == null || bundle.isDenied()) null
                else bundle.getStringArray(NotificationSettingsProvider.EXTRA_RESULT)?.toSet()
            }.getOrNull()
        } as? Set<String>
    }

    /**
     * 同 [notificationListState] 的缓存读取版：名单冷启动未预热 / 刷新失败时
     * 返回 null，与「该应用确实不在名单里」区分（诊断日志用，见
     * [notificationFreeformState]）。按 (包名,userId) 查，分身与主用户互不串。
     */
    fun notificationEnabledState(context: Context, packageName: String, userId: Int): Boolean? {
        if (packageName.isBlank()) return false
        return notificationListState(getNotificationEnabledKeys(context), packageName, userId)
    }

    /** 预热是否已热的纯判定：开关与名单两份缓存都非空才算热（关/空名单也是热）。 */
    internal fun notificationWarm(switchState: Boolean?, keys: Set<String>?): Boolean =
        switchState != null && keys != null

    /**
     * 预热通知判定要读的两份缓存（总开关 + 名单），后台刷新、不阻塞调用方。
     * @return 两份缓存当前是否都已热；false 时调用方应退避重试——只发一次
     * 预热不够：Provider 进程还没起来时后台刷新失败并记退避，之后无人
     * 再触发，重启后第一击仍是 switch-cold（2026-12-26 真机现场）。
     *
     * 通知 Hook 装好后就该调用并重试到热：否则 SystemUI 冷启动后第一次
     * 点击时开关缓存是冷的、走原生全屏——用户只会看到「点击通知以小窗
     * 打开不生效」。上游 NativeComplements 的配置常驻 SystemUI 宿主进程、
     * 无此冷启动问题；Z-Flow 的开关/名单在自己进程的 Provider 后面，
     * 必须主动预热补齐。顺带把名单变更观察者在后台线程注册好（[call] 内完成）。
     */
    fun prewarmNotification(context: Context): Boolean =
        notificationWarm(notificationFreeformState(context), getNotificationEnabledKeys(context))

    /**
     * 同步 Provider 往返。**只允许在 StaleCache 后台刷新线程调用**，
     * 读路径（主线程/输入回调）绝不能直接走到这里。
     */
    private fun call(context: Context, method: String, extras: Bundle?): Bundle? {
        val app = context.applicationContext ?: context
        // 观察者注册本身也是 Binder 调用，同样只在后台线程做。
        registerInvalidationObserver(app)
        return app.contentResolver.call(
            Uri.parse("content://${NotificationSettingsProvider.AUTHORITY}"),
            method,
            null,
            extras
        )
    }

    private fun Bundle?.isDenied(): Boolean = this?.getBoolean(ProviderAccess.EXTRA_DENIED, false) == true
}
