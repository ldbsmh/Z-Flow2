package io.relimus.zflow.contracts;

/** 开窗入口。实现先绑定宿主环境；每次 open 的句柄只拥有本次请求的观察。 */
public interface WindowLauncher extends AutoCloseable {
    OpenHandle open(LaunchRequest request);

    /** 关闭等待表，只取消观察，不撤销已经提交的系统动作。 */
    @Override
    void close();
}
