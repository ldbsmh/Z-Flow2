package io.relimus.zflow.foundation

import java.util.concurrent.atomic.AtomicReference

/**
 * 只认当前请求。
 *
 * 典型用法是开窗、建议、闹钟这类「后发起的会替代先发起的」操作：
 * 新请求开始时先把旧请求作废，再释放旧句柄；旧请求的迟到结果拿不到当前代次，
 * 因此不会推进新状态。回调允许早于句柄返回（[start] 返回前就可能已触发 [cancel]）。
 *
 * 线程安全：所有状态都用原子引用保护，可从任意线程调用。
 */
class LatestOperation<T : Any>(
    private val onSuperseded: (T) -> Unit = {},
) {
    private class Entry<T>(val token: T, val operation: Operation)

    private val current = AtomicReference<Entry<T>?>(null)

    /** 开始一次新操作，返回它的 [Operation]；之前的操作会被取消并交给 [onSuperseded]。 */
    fun start(token: T): Operation {
        // 操作被外部取消时把自己摘掉。用 holder 而不是直接捕获 entry：
        // 如果为前一个操作设置的 onCancel 里顺手调用了 start()，entry 此刻还是 null，
        // 直接读它会在 lambda 里抛 NPE。
        val holder = arrayOfNulls<Entry<T>>(1)
        val entry = Entry(token, Operation.create { current.compareAndSet(holder[0], null) })
        holder[0] = entry
        val previous = current.getAndSet(entry)
        if (previous != null) {
            previous.operation.cancel()
            onSuperseded(previous.token)
        }
        return entry.operation
    }

    /** 如果 [token] 仍是当前操作，结束它并清空当前；返回是否生效。 */
    fun complete(token: T): Boolean {
        val entry = current.get() ?: return false
        if (entry.token !== token) return false
        if (!current.compareAndSet(entry, null)) return false
        entry.operation.cancel()
        return true
    }

    /** 取消当前操作（如果有）；返回被取消的 token。 */
    fun cancelCurrent(): T? {
        val entry = current.getAndSet(null) ?: return null
        entry.operation.cancel()
        return entry.token
    }

    /** 当前操作是否仍是 [token]。 */
    fun isCurrent(token: T): Boolean = current.get()?.token === token

    /** 当前操作的 [Operation]，没有则为 null。 */
    fun active(): Operation? = current.get()?.operation

    val hasActive: Boolean
        get() = current.get() != null
}
