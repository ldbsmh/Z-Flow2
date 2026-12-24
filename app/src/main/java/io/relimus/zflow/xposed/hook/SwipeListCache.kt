package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.LandscapeAppsProvider
import io.relimus.zflow.providers.ProviderAccess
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

    /**
     * Provider 失败（拒绝 / 空返回 / 异常）后的退避窗口。
     *
     * 失败的 false **不写进名单缓存**（那会把「读不到」伪装成「确认不在名单」，
     * 且要等版本变化才纠正）；但热路径也不能每条回调都重试 Binder，
     * 所以失败后 1 秒内直接退回旧缓存值/false，不再发请求。
     */
    private const val FAILURE_BACKOFF_MS = 1_000L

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
    private var landscapeCheckedAt = -CACHE_REVALIDATE_MS

    /** 横屏名单上次 Provider 失败时间，退避窗口内不再发 Binder。 */
    @Volatile
    private var landscapeFailureAt = -FAILURE_BACKOFF_MS

    private val blacklistCache = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var blacklistVersion: Long? = null

    /** 上次向 Provider 校验版本号的时间；窗口内不再发 Binder。 */
    @Volatile
    private var blacklistCheckedAt = -CACHE_REVALIDATE_MS

    /** 黑名单上次 Provider 失败时间，退避窗口内不再发 Binder。 */
    @Volatile
    private var blacklistFailureAt = -FAILURE_BACKOFF_MS

    /** 主动让两份名单缓存立即失效（下一次查询重新校验版本，也允许立刻重试失败）。 */
    fun invalidate() {
        blacklistCheckedAt = -CACHE_REVALIDATE_MS
        landscapeCheckedAt = -CACHE_REVALIDATE_MS
        blacklistFailureAt = -FAILURE_BACKOFF_MS
        landscapeFailureAt = -FAILURE_BACKOFF_MS
    }

    internal fun providerVersion(
        context: Context,
        authority: String,
        method: String
    ): Long? = try {
        val bundle = context.contentResolver.call(
            Uri.parse("content://$authority"),
            method,
            null,
            null
        )
        // 拒绝/畸形返回没有 version 字段：不能用默认值 0 冒充真实版本号，
        // 那会把缓存误判成「版本变了」整体清空，或把校验窗口误续上。
        // 两个 Provider 的版本字段名都是 "version"。
        if (bundle == null || ProviderAccess.isDenied(bundle) ||
            !bundle.containsKey("version")
        ) {
            null
        } else {
            bundle.getLong("version", 0L)
        }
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
            // 窗口内直接命中本地值（真 false 也缓存，空名单不重复查 Binder）。
            // checkedAt 只在版本校验/真实查询成功时更新，失败不会误续窗口。
            if (now - blacklistCheckedAt < CACHE_REVALIDATE_MS) {
                blacklistCache[cacheKey]?.let { return it }
            }
            // Provider 刚失败过：退避窗口内不重试，退回旧缓存值/false（fail-open）。
            if (now - blacklistFailureAt < FAILURE_BACKOFF_MS) {
                return blacklistCache[cacheKey] ?: false
            }

            val version = providerVersion(
                context,
                BlacklistProvider.AUTHORITY,
                BlacklistProvider.METHOD_GET_VERSION
            )
            if (version != null) {
                blacklistFailureAt = -FAILURE_BACKOFF_MS
                if (version == blacklistVersion) {
                    blacklistCheckedAt = now
                    blacklistCache[cacheKey]?.let { return it }
                } else {
                    blacklistVersion = version
                    blacklistCheckedAt = now
                    blacklistCache.clear()
                }
            }

            val bundle = context.contentResolver.call(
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
            )
            /*
             * 拒绝/空返回/缺字段 = 查询失败，不是「确认不在黑名单」：
             * 绝不能把默认 false 写进缓存（以前就是这样，拒绝被缓存成放行，
             * 要等名单版本变化才纠正）。只记失败时间退避，返回旧缓存/false。
             */
            if (bundle == null || ProviderAccess.isDenied(bundle) ||
                !bundle.containsKey(BlacklistProvider.EXTRA_RESULT)
            ) {
                blacklistFailureAt = now
                XLog.d(
                    "[ZFlowSwipe] blacklist query denied/empty, fallback=" +
                        "${blacklistCache[cacheKey] ?: false} pkg=$packageName"
                )
                return blacklistCache[cacheKey] ?: false
            }
            val result = bundle.getBoolean(BlacklistProvider.EXTRA_RESULT, false)
            blacklistCache.putBounded(cacheKey, result)
            // 真实查询成功也续校验窗口：版本号接口被拒但单查可用时，
            // 不至于每条热路径回调都先撞一次版本 Binder。
            blacklistCheckedAt = now
            result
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
            blacklistFailureAt = SystemClock.elapsedRealtime()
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
            if (now - landscapeCheckedAt < CACHE_REVALIDATE_MS) {
                landscapeAppCache[packageName]?.let { return it }
            }
            if (now - landscapeFailureAt < FAILURE_BACKOFF_MS) {
                return landscapeAppCache[packageName] ?: false
            }

            val version = providerVersion(
                context,
                LandscapeAppsProvider.AUTHORITY,
                LandscapeAppsProvider.METHOD_GET_VERSION
            )
            if (version != null) {
                landscapeFailureAt = -FAILURE_BACKOFF_MS
                if (version == landscapeListVersion) {
                    landscapeCheckedAt = now
                    landscapeAppCache[packageName]?.let { return it }
                } else {
                    landscapeListVersion = version
                    landscapeCheckedAt = now
                    landscapeAppCache.clear()
                }
            }

            val bundle = context.contentResolver.call(
                Uri.parse("content://${LandscapeAppsProvider.AUTHORITY}"),
                LandscapeAppsProvider.METHOD_IS_LANDSCAPE,
                null,
                Bundle().apply {
                    putString(LandscapeAppsProvider.EXTRA_PACKAGE_NAME, packageName)
                }
            )
            // 同黑名单：拒绝/空返回/缺字段的 false 不写缓存，只退避后退回旧值。
            if (bundle == null || ProviderAccess.isDenied(bundle) ||
                !bundle.containsKey(LandscapeAppsProvider.EXTRA_RESULT)
            ) {
                landscapeFailureAt = now
                return landscapeAppCache[packageName] ?: false
            }
            val result = bundle.getBoolean(LandscapeAppsProvider.EXTRA_RESULT, false)
            landscapeAppCache.putBounded(packageName, result)
            landscapeCheckedAt = now
            result
        } catch (_: Throwable) {
            // Provider 暂不可用时退回缓存值，缓存也为空则按“非横屏”处理
            landscapeFailureAt = SystemClock.elapsedRealtime()
            landscapeAppCache[packageName] ?: false
        }
    }
}
