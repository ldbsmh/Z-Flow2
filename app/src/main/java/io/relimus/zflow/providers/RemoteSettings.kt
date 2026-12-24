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
    fun isNotificationFreeformEnabled(context: Context): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        val cacheKey = "notify_freeform"
        return cache.get(cacheKey, now) {
            runCatching {
                val result = call(context, NotificationSettingsProvider.METHOD_IS_FREEFORM_ENABLED, null)
                if (result == null || result.isDenied() ||
                    !result.containsKey(NotificationSettingsProvider.EXTRA_ENABLED)) null
                else result.getBoolean(NotificationSettingsProvider.EXTRA_ENABLED, false)
            }.getOrNull()
        } as? Boolean ?: false
    }

    /**
     * 读取被勾选“接管通知”的应用包名集合。
     * @return 勾选应用包名 Set；查询失败（Provider 不可用 / 被拒绝）时返回 null。
     */
    fun getNotificationEnabledApps(context: Context): Set<String>? {
        val key = "notification_enabled_apps"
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
     * 高频路径使用的单包名判断：
     * 同一包名在缓存窗口内只做一次 Set 查询，避免每次手势都复制整个集合。
     * 查询失败时返回 false（不接管），保证兜底安全。
     */
    fun isNotificationEnabled(context: Context, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        // 冷启动名单未预热时返回 false（通知走原生打开），后台刷新后下一次准确。
        return getNotificationEnabledApps(context)?.contains(packageName) ?: false
    }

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
