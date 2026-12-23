package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.LandscapeAppsProvider
import io.relimus.zflow.xposed.hook.utils.XLog
import java.util.concurrent.ConcurrentHashMap

/**
 * 手势热路径上的两份名单查询（黑名单 / 横屏名单）与它们的版本校验缓存。
 *
 * 从 HookSwipeGesture 搬出（原 165 行）：缓存有效期 [CACHE_REVALIDATE_MS] 内直接命中本地值不碰 Binder，
 * 过期后先取 Provider 版本号，版本变了才清空。两条查询都「失败 fail-open」——最终裁决在 App 进程
 * 的 FreeformRequestHandler（Room 查询，fail-closed）。
 */
internal object SwipeListCache {

    /** 名单缓存的版本校验间隔：窗口内直接命中本地值，不发 Binder。 */
    private const val CACHE_REVALIDATE_MS = 3_000L

    /** 缓存条目上限；被 hook 的进程长期存活，超出后整体清空重新填充。 */
    private const val CACHE_MAX_ENTRIES = 512

    private fun ConcurrentHashMap<String, Boolean>.putBounded(key: String, value: Boolean) {
        if (size >= CACHE_MAX_ENTRIES) clear()
        put(key, value)
    }

    private val landscapeAppCache = ConcurrentHashMap<String, Boolean>()

    /** 横屏名单版本号；与 Provider 自增的版本号比对，决定缓存是否有效。 */
    @Volatile
    private var landscapeListVersion: Long? = null

    /** 上次校验横屏名单版本号的时间，语义同 blacklistCheckedAt。 */
    @Volatile
    private var landscapeCheckedAt = 0L

    private val blacklistCache = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var blacklistVersion: Long? = null

    /** 上次向 Provider 校验版本号的时间；窗口内不再发 Binder。 */
    @Volatile
    private var blacklistCheckedAt = 0L

    /** 主动让两份名单缓存立即失效。 */
    fun invalidate() {
        blacklistCheckedAt = 0L
        landscapeCheckedAt = 0L
    }

    internal fun providerVersion(
        context: Context,
        authority: String,
        method: String
    ): Long? = try {
        context.contentResolver.call(
            Uri.parse("content://$authority"),
            method,
            null,
            null
        )?.getLong("version", 0L)
    } catch (_: Throwable) {
        null
    }

    internal fun isBlacklisted(
        context: Context,
        componentName: ComponentName?,
        userId: Int
    ): Boolean {
        val packageName =
            componentName?.packageName
                ?: return false

        val cacheKey = "$packageName|$userId"

        return try {
            /*
             * 手势热路径（每次缩放/滑动回调都会走到这里）：
             * 只要缓存有效且距离上次版本校验还在 [CACHE_REVALIDATE_MS] 内，
             * 就直接返回本地结果，一次 Binder 都不发。
             * 超过窗口后才去取一次版本号，版本变了就整体失效。
             *
             * 代价是名单修改最迟 [CACHE_REVALIDATE_MS] 后才对手势生效，
             * 对“把某应用加入黑名单”这种低频操作可以接受；
             * 设置页写入后还会通过 [invalidateListCaches] 主动置零窗口立即生效。
             */
            val now = SystemClock.elapsedRealtime()
            if (blacklistVersion != null && now - blacklistCheckedAt < CACHE_REVALIDATE_MS) {
                blacklistCache[cacheKey]?.let { return it }
            }

            val version = providerVersion(
                context,
                BlacklistProvider.AUTHORITY,
                BlacklistProvider.METHOD_GET_VERSION
            )
            if (version != null && version == blacklistVersion) {
                blacklistCheckedAt = now
                blacklistCache[cacheKey]?.let { return it }
            } else if (version != null) {
                blacklistVersion = version
                blacklistCheckedAt = now
                blacklistCache.clear()
            }

            context.contentResolver.call(
                Uri.parse(
                    "content://${BlacklistProvider.AUTHORITY}"
                ),
                BlacklistProvider.METHOD_IS_BLACKLISTED,
                null,
                Bundle().apply {
                    putString(
                        BlacklistProvider.EXTRA_PACKAGE_NAME,
                        packageName
                    )

                    putInt(
                        BlacklistProvider.EXTRA_USER_ID,
                        userId
                    )
                }
            )?.getBoolean(
                BlacklistProvider.EXTRA_RESULT,
                false
            )?.also { blacklistCache.putBounded(cacheKey, it) } ?: false
        } catch (_: Throwable) {
            /*
             * 第三轮审查把 isBlacklisted 改成“查询失败 → fail-closed”，
             * 但 provider 查询失败时返回的是带 EXTRA_DENIED 的空 Bundle，
             * getBoolean 取不到值会落到默认 false —— 于是“拒绝”被当成了“放行”。
             *
             * 手势这边必须 fail-open：
             *  - Provider 不可用（Z-Flow 进程被杀、正在升级、LSPosed 作用域刚注入）
             *    是常态，若按“黑名单”处理，用户会周期性遇到“手势完全没反应”，
             *    而且没有任何提示，属于把安全策略的代价转嫁给了主功能。
             *  - 真正的黑名单校验还有一道在 App 进程内
             *    （FreeformRequestHandler 直接查 Room，失败才拒绝），
             *    所以这里放宽不会让黑名单应用被打开。
             *
             * 结论：hook 侧只负责“尽量过滤”，最终裁决留给 App 进程。
             */
            XLog.d("[ZFlowSwipe] blacklist query failed, fallback=${
                blacklistCache[cacheKey] ?: false
            } pkg=$packageName")
            blacklistCache[cacheKey] ?: false
        }
    }

    internal fun isInLandscapeAppList(
        context: Context,
        packageName: String
    ): Boolean {
        return try {
            /*
             * 与黑名单同一套策略：时间窗口内的缓存直接命中，不发 Binder。
             * 窗口外的首次调用才校验一次版本号。
             */
            val now = SystemClock.elapsedRealtime()
            if (landscapeListVersion != null && now - landscapeCheckedAt < CACHE_REVALIDATE_MS) {
                landscapeAppCache[packageName]?.let { return it }
            }

            val version = providerVersion(
                context,
                LandscapeAppsProvider.AUTHORITY,
                LandscapeAppsProvider.METHOD_GET_VERSION
            )
            if (version != null && version == landscapeListVersion) {
                landscapeCheckedAt = now
                landscapeAppCache[packageName]?.let { return it }
            } else if (version != null) {
                landscapeListVersion = version
                landscapeCheckedAt = now
                landscapeAppCache.clear()
            }

            val result = context.contentResolver.call(
                Uri.parse("content://${LandscapeAppsProvider.AUTHORITY}"),
                LandscapeAppsProvider.METHOD_IS_LANDSCAPE,
                null,
                Bundle().apply {
                    putString(LandscapeAppsProvider.EXTRA_PACKAGE_NAME, packageName)
                }
            )?.getBoolean(LandscapeAppsProvider.EXTRA_RESULT, false) ?: false

            landscapeAppCache.putBounded(packageName, result)
            result
        } catch (_: Throwable) {
            // Provider 暂不可用时退回缓存值，缓存也为空则按“非横屏”处理
            landscapeAppCache[packageName] ?: false
        }
    }
}
