package io.relimus.zflow.contracts;

/**
 * 小窗后端端口。
 *
 * 只回答一件事：把这个请求交给引擎，引擎给出了什么结果。
 * Android 侧的广播、令牌、租约、配置镜像由实现方负责；调用方只看到这个接口。
 */
public interface WindowBackend {

    /**
     * 提交一次开窗请求。实现必须保证：
     * - 不抛异常：失败用 {@link OpenResult#REJECTED} / {@link OpenResult#UNAVAILABLE} 表达；
     * - 已派发后返回 {@link OpenResult#FAILED_AFTER_DISPATCH}，调用方不得再发一次；
     * - 没有回执证据时返回 {@link OpenResult#UNKNOWN}，不凭延时猜成成功。
     */
    OpenResult submit(LaunchRequest request);
}
