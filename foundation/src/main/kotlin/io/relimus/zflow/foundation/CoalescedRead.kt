package io.relimus.zflow.foundation

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 同一来源的读取合并：一次在读，最多再补一次。
 *
 * 对应「设置页连续改了几次设置」的场景：每次变更都调 [request]，
 * 如果已有读取在进行，就只记一个“还需要再读一次”的标记；当前这次读完之后补读一次，
 * 补读期间又有变更则继续合并成一次。结果通过 [publish] 交回调用方，
 * 是否仍然有效由调用方用代次判断（见 [Generation]）。
 *
 * 这里不创建线程：调用方提供 [schedule] 决定在哪个线程执行 [drain]。
 */
class CoalescedRead(
    private val schedule: (Runnable) -> Unit,
) {
    private val draining = AtomicBoolean(false)
    private val pending = AtomicBoolean(false)

    /** 请求一次（或补一次）读取；最终由 [schedule] 触发 [drain]。 */
    fun request() {
        pending.set(true)
        if (draining.compareAndSet(false, true)) {
            schedule { drain() {} }
        }
    }

    /** 在调度线程上执行：有请求就调 [read]，直到没有新请求。 */
    fun drain(read: () -> Unit) {
        try {
            while (pending.getAndSet(false)) {
                read()
            }
        } finally {
            draining.set(false)
        }
    }

    /** 取消尚未开始的补读（宿主关闭时调用）；之后可重新 [request]。 */
    fun cancelPending() {
        pending.set(false)
    }

    val isDraining: Boolean
        get() = draining.get()
}

/**
 * 单调递增的代次。宿主关闭时调用 [invalidate]，
 * 旧代次的读取结果即使到达也不得发布。
 */
class Generation {
    private var value: Long = 0

    @Synchronized
    fun current(): Long = value

    @Synchronized
    fun invalidate() {
        value++
    }

    @Synchronized
    fun isCurrent(token: Long): Boolean = token == value

    @Synchronized
    fun next(): Long {
        value++
        return value
    }
}
