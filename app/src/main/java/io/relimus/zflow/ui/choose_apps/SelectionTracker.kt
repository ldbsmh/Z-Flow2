package io.relimus.zflow.ui.choose_apps

/**
 * 勾选态的内存权威源（纯逻辑，可单测）。
 *
 * 模型：[confirmed] 是已落库确认的集合；每次勾选/全选先以乐观操作进入
 * [pending] 队列并立即反映到 [snapshot]，写操作串行完成后用 [resolve]
 * 结算——成功则把该操作并入 confirmed，失败则只摘除该操作。
 *
 * 这样快速连点、勾选与全选交错、其中某次写失败时，界面最终状态都等于
 * 「已确认集合 + 仍待确认的操作」按顺序折叠的结果，不会因为回滚某一次
 * 失败而覆盖掉之后的操作。旋转屏幕后 ViewModel 仍持有本对象，界面按
 * [snapshot] 渲染，不会回退到加载时的旧快照（非 Room 类型没有数据库
 * 回流通道，尤其依赖这一点）。
 *
 * 约定：[resolve] 必须按操作入队顺序调用（写操作串行化保证这一点）。
 */
internal class SelectionTracker {

    private sealed interface Op {
        data class Toggle(val key: String, val checked: Boolean) : Op
        data class Replace(val keys: Set<String>) : Op
    }

    private var confirmed: Set<String> = emptySet()
    private val pending = ArrayDeque<Pair<Long, Op>>()
    private var nextSeq = 0L

    /** 加载成功后以落库状态为基准，丢弃一切待确认操作。 */
    fun reset(keys: Collection<String>) {
        confirmed = LinkedHashSet(keys)
        pending.clear()
    }

    /** 乐观应用单条勾选切换，返回操作序号供 [resolve] 结算。 */
    fun applyToggle(key: String, checked: Boolean): Long = enqueue(Op.Toggle(key, checked))

    /** 乐观应用整体替换（全选 / 取消全选），返回操作序号供 [resolve] 结算。 */
    fun applyReplace(keys: Collection<String>): Long = enqueue(Op.Replace(LinkedHashSet(keys)))

    /**
     * 结算一个已完成的写操作：成功并入已确认集合；失败仅摘除该操作，
     * 界面随之回滚到不含它的状态，之后的操作不受影响。
     */
    fun resolve(seq: Long, success: Boolean) {
        val index = pending.indexOfFirst { it.first == seq }
        if (index < 0) return
        val op = pending.removeAt(index).second
        if (success) confirmed = applyOp(confirmed, op)
    }

    /** 当前应展示的勾选集合：已确认集合按顺序折叠全部待确认操作。 */
    fun snapshot(): List<String> =
        pending.fold(confirmed) { acc, (_, op) -> applyOp(acc, op) }.toList()

    private fun enqueue(op: Op): Long {
        val seq = ++nextSeq
        pending.addLast(seq to op)
        return seq
    }

    private fun applyOp(base: Set<String>, op: Op): Set<String> = when (op) {
        is Op.Toggle -> LinkedHashSet(base).apply {
            if (op.checked) add(op.key) else remove(op.key)
        }
        is Op.Replace -> LinkedHashSet(op.keys)
    }
}
