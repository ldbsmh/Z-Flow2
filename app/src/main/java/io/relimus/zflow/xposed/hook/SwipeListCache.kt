package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import io.relimus.zflow.foundation.StaleCache
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.LandscapeAppsProvider
import io.relimus.zflow.providers.ProviderAccess
import io.relimus.zflow.security.BroadcastAuth
import io.relimus.zflow.xposed.hook.utils.XLog

/**
 * 手势热路径上的两份名单查询（黑名单 / 横屏名单）。
 *
 * 2026-12-23 启动器 ANR 后改成 stale-while-revalidate：查询只读内存缓存，
 * 过期/未命中时把 Provider 往返丢到后台线程，**输入/主线程永不同步 IPC**。
 * 代价：冷启动第一次手势名单按未命中（false，fail-open）处理，后台预热完成
 * 后下一次手势即准确；名单修改最迟一次后台往返后生效。最终裁决仍在 App
 * 进程 FreeformRequestHandler（Room，fail-closed），fail-open 不放行黑名单应用。
 *
 * 失败（拒绝/空返回/异常）不写缓存、保留旧值并退避，见 [StaleCache]。
 * 每个被 hook 的进程各有一份缓存（object 天然按进程隔离）。
 */
internal object SwipeListCache {

    /** 名单缓存有效期：窗口内直接命中；过期返回旧值并后台校验版本+重查。 */
    private const val CACHE_TTL_MS = 3_000L

    private val blacklistCache = StaleCache<Boolean>(
        ttlMillis = CACHE_TTL_MS,
        clock = { SystemClock.elapsedRealtime() },
    )
    private val landscapeCache = StaleCache<Boolean>(
        ttlMillis = CACHE_TTL_MS,
        clock = { SystemClock.elapsedRealtime() },
    )

    /** 各名单上次确认的 Provider 版本号；仅后台刷新线程读写。 */
    @Volatile private var blacklistVersion: Long? = null
    @Volatile private var landscapeVersion: Long? = null

    /** 设置页写入后主动失效：保留旧值，下一次查询后台刷新。 */
    fun invalidate() {
        blacklistCache.invalidate()
        landscapeCache.invalidate()
    }

    internal fun isBlacklisted(
        context: Context,
        componentName: ComponentName?,
        userId: Int
    ): Boolean {
        val packageName = componentName?.packageName ?: return false
        val app = context.applicationContext ?: context
        BroadcastAuth.prewarm(app)
        return blacklistCache.get("$packageName|$userId", SystemClock.elapsedRealtime()) {
            loadBlacklisted(app, packageName, userId)
        } ?: false
    }

    internal fun isInLandscapeAppList(
        context: Context,
        packageName: String
    ): Boolean {
        val app = context.applicationContext ?: context
        BroadcastAuth.prewarm(app)
        return landscapeCache.get(packageName, SystemClock.elapsedRealtime()) {
            loadLandscape(app, packageName)
        } ?: false
    }

    // ---- 以下只在后台刷新线程执行，允许同步 Binder ----

    private fun loadBlacklisted(context: Context, packageName: String, userId: Int): Boolean? {
        val version = providerVersion(
            context, BlacklistProvider.AUTHORITY, BlacklistProvider.METHOD_GET_VERSION
        )
        if (version != null && version != blacklistVersion) {
            blacklistVersion = version
            // 版本变了：其余条目全部过期（保留旧值待各自后台重查）。
            blacklistCache.invalidate()
        }
        val bundle = try {
            context.contentResolver.call(
                Uri.parse("content://${BlacklistProvider.AUTHORITY}"),
                BlacklistProvider.METHOD_IS_BLACKLISTED,
                null,
                Bundle().apply {
                    putString(BlacklistProvider.EXTRA_PACKAGE_NAME, packageName)
                    putInt(BlacklistProvider.EXTRA_USER_ID, userId)
                }
            )
        } catch (t: Throwable) {
            XLog.d("[ZFlowSwipe] blacklist query failed pkg=$packageName ${t.javaClass.simpleName}")
            return null
        }
        if (bundle == null || ProviderAccess.isDenied(bundle) ||
            !bundle.containsKey(BlacklistProvider.EXTRA_RESULT)
        ) {
            XLog.d("[ZFlowSwipe] blacklist query denied/empty pkg=$packageName")
            return null
        }
        return bundle.getBoolean(BlacklistProvider.EXTRA_RESULT, false)
    }

    private fun loadLandscape(context: Context, packageName: String): Boolean? {
        val version = providerVersion(
            context, LandscapeAppsProvider.AUTHORITY, LandscapeAppsProvider.METHOD_GET_VERSION
        )
        if (version != null && version != landscapeVersion) {
            landscapeVersion = version
            landscapeCache.invalidate()
        }
        val bundle = try {
            context.contentResolver.call(
                Uri.parse("content://${LandscapeAppsProvider.AUTHORITY}"),
                LandscapeAppsProvider.METHOD_IS_LANDSCAPE,
                null,
                Bundle().apply {
                    putString(LandscapeAppsProvider.EXTRA_PACKAGE_NAME, packageName)
                }
            )
        } catch (_: Throwable) {
            return null
        }
        if (bundle == null || ProviderAccess.isDenied(bundle) ||
            !bundle.containsKey(LandscapeAppsProvider.EXTRA_RESULT)
        ) {
            return null
        }
        return bundle.getBoolean(LandscapeAppsProvider.EXTRA_RESULT, false)
    }

    private fun providerVersion(context: Context, authority: String, method: String): Long? = try {
        val bundle = context.contentResolver.call(
            Uri.parse("content://$authority"), method, null, null
        )
        // 拒绝/畸形返回没有 version 字段：不能用默认值 0 冒充真实版本号。
        if (bundle == null || ProviderAccess.isDenied(bundle) || !bundle.containsKey("version")) {
            null
        } else {
            bundle.getLong("version", 0L)
        }
    } catch (_: Throwable) {
        null
    }
}
