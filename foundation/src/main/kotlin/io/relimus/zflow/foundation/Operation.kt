package io.relimus.zflow.foundation

import java.util.concurrent.atomic.AtomicBoolean

/**
 * 一次可取消的操作。
 *
 * 语义只有三条：
 * - [cancel] 幂等，重复取消无副作用；
 * - 取消后 [isActive] 为 false，晚到的回调可以用它判断「这次操作还算不算数」；
 * - 取消只是「不再观察」，不会撤销已经提交给外部的事务。
 */
class Operation private constructor(
    private val onCancel: () -> Unit,
) {
    private val done = AtomicBoolean(false)

    val isActive: Boolean
        get() = !done.get()

    /** 幂等取消；返回是否是本次取消真正生效（即之前仍处于活动状态）。 */
    fun cancel(): Boolean {
        if (!done.compareAndSet(false, true)) return false
        onCancel()
        return true
    }

    companion object {
        /** 创建一次操作；[onCancel] 在首次取消时执行一次。 */
        fun create(onCancel: () -> Unit = {}): Operation = Operation(onCancel)

        /** 永不取消的操作，供没有生命周期的调用方使用。 */
        fun forever(): Operation = Operation {}
    }
}
