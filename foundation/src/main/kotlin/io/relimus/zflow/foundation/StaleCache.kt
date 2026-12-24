package io.relimus.zflow.foundation

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Stale-while-revalidate 缓存：读路径**永不阻塞**。
 *
 * 背景：启动器 ANR（2026-12-23）——手势输入在主线程同步 ContentResolver.call，
 * system_server 高负载时 Binder 往返超过 5 秒，输入分发超时。旧 [ReadCache]
 * 只在 TTL 内免 IPC，过期/未命中的那一次仍在调用线程同步加载。
 *
 * 本缓存的契约：
 * - [get] 只读内存：有值就返回（哪怕已过期），没值返回 null（冷启动安全默认值
 *   由调用方决定）；过期或无值时把刷新丢到后台执行器，单飞 + 失败退避。
 * - 刷新在后台线程跑 [get] 传入的 loader；loader 返回 null 或抛异常视为失败，
 *   保留旧值，[failureBackoffMillis] 内不再重试。
 * - 刷新成功更新条目，后续读拿到新值（「改名单后下一次手势生效」靠这个，
 *   最迟等一次后台往返，而不是等 TTL）。
 *
 * 线程安全：条目表 ConcurrentHashMap，单飞/退避状态在同一把锁内维护；
 * loader 绝不在锁内执行。时间由调用方传入（elapsedRealtime/uptimeMillis 均可，
 * 只要求单调），便于单测。
 */
class StaleCache<T : Any>(
    private val ttlMillis: Long,
    private val failureBackoffMillis: Long = 1_000L,
    private val executor: Executor = sharedExecutor,
    /** 与 [get] 的 now 同一时钟源；刷新完成时取样，避免慢加载生出即过期条目。 */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Entry<T>(val value: T, val at: Long)

    private val entries = ConcurrentHashMap<String, Entry<T>>()
    private val lock = Any()
    private val refreshing = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private var generation = 0L

    init {
        require(ttlMillis >= 0)
        require(failureBackoffMillis >= 0)
    }

    /** 只读内存的当前值（可能已过期）；从不触发刷新、从不阻塞。 */
    fun peek(key: String): T? = entries[key]?.value

    /**
     * 返回缓存值（过期也返回旧值），必要时后台刷新。
     *
     * @param now 单调时钟毫秒
     * @param load 后台加载器，在执行器线程运行；返回 null = 失败，保留旧值
     */
    fun get(key: String, now: Long, load: () -> T?): T? {
        val entry = entries[key]
        if (entry != null && now - entry.at in 0 until ttlMillis) {
            return entry.value
        }
        scheduleRefresh(key, now, load)
        return entry?.value
    }

    /** 主动预热/刷新：无值或过期才真正排队，单飞与退避规则同 [get]。 */
    fun refresh(key: String, now: Long, load: () -> T?) {
        val entry = entries[key]
        if (entry != null && now - entry.at in 0 until ttlMillis) return
        scheduleRefresh(key, now, load)
    }

    private fun scheduleRefresh(key: String, now: Long, load: () -> T?) {
        val token = synchronized(lock) {
            if (key in refreshing) return
            val failed = failedAt[key]
            if (failed != null && now - failed in 0 until failureBackoffMillis) return
            refreshing.add(key)
            generation
        }
        try {
            executor.execute {
                val value = try {
                    load()
                } catch (_: Throwable) {
                    null
                }
                synchronized(lock) {
                    refreshing.remove(key)
                    if (token == generation) {
                        if (value != null) {
                            entries[key] = Entry(value, clock())
                            failedAt.remove(key)
                        } else {
                            failedAt[key] = clock()
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            // 执行器拒绝（进程收尾等）：撤销单飞标记，下次读可重试。
            synchronized(lock) { refreshing.remove(key) }
        }
    }

    /** 直接写入已知值（如后台批量刷新顺带得到的结果）。 */
    fun put(key: String, value: T, now: Long) {
        entries[key] = Entry(value, now)
        synchronized(lock) { failedAt.remove(key) }
    }

    /**
     * 标记全部过期但保留旧值：下一次 [get] 返回旧值并后台刷新。
     * 设置变更通知走这条，避免清掉后冷启动默认值闪烁。
     */
    fun invalidate() {
        synchronized(lock) {
            failedAt.clear()
            // 把条目时间拨到远古即可保留值又强制过期；用 Long.MIN_VALUE/2 防减法溢出。
            for ((key, entry) in entries) {
                entries[key] = Entry(entry.value, Long.MIN_VALUE / 2)
            }
        }
    }

    /** 彻底清空（含在途刷新作废）。 */
    fun clear() {
        synchronized(lock) {
            generation++
            entries.clear()
            refreshing.clear()
            failedAt.clear()
        }
    }

    companion object {
        /**
         * 全进程共享的单线程守护执行器：刷新串行化，避免高负载时
         * 一堆 Binder 往返并发压向 Provider。daemon 线程不拖进程退出。
         */
        val sharedExecutor: Executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "zflow-stale-cache").apply { isDaemon = true }
        }
    }
}
