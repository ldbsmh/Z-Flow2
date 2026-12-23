package io.relimus.zflow.contracts;

/**
 * 一次开窗请求的结果。
 *
 * 刻意不用 boolean：开窗涉及「请求已提交」「后端已处理」「已派发」「未派发」「被替代」「超时」
 * 六种事实，调用方据此决定收手、重试、退回原生还是忽略迟到回执。
 * 没有证据时用 {@link #UNKNOWN} 表达，不凭延时猜测。
 */
public enum OpenResult {
    /** 请求已交给后端（广播已发出 / 已排队），到此为止，不代表窗口已出现。 */
    SUBMITTED,
    /** 后端确认处理完毕（可能复用任务或走原生展示）。首帧可交互需要其他证据。 */
    HANDLED,
    /** 后端尚未就绪或引擎不可用，结束当前请求。 */
    UNAVAILABLE,
    /** 后端确认未派发（本地准备失败或被拒绝），允许退回原生发送。 */
    REJECTED,
    /** 已派发之后才失败。只有任务明确且权限允许时才尝试恢复原任务。 */
    FAILED_AFTER_DISPATCH,
    /** 被更新的请求替代；调用方应忽略迟到回执。 */
    SUPERSEDED,
    /** 超时未收到有效证据，不能再发一次。 */
    TIMED_OUT,
    /** 只取消本次回执观察，不撤销系统动作，也不允许原生重发。 */
    CANCELLED,
    /** 尚无证据（例如仅发出一条系统广播、没有回执通道）。 */
    UNKNOWN;

    /** 是否属于「已派发」的结局——此时不允许再退回原生重发。 */
    public boolean dispatched() {
        return this == HANDLED || this == FAILED_AFTER_DISPATCH;
    }

    /** 调用方是否可以安全地走原生路径（确认未派发）。 */
    public boolean mayFallbackToNative() {
        return this == REJECTED || this == UNAVAILABLE;
    }
}
