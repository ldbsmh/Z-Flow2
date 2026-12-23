package io.relimus.zflow.contracts;

/** 已绑定宿主环境的小窗后端；Android 对象只由实现持有。 */
public interface WindowBackend extends WindowLauncher {
    /** 兼容只关心提交结果的调用方；最终结果由 {@link #open} 返回的句柄观察。 */
    default OpenResult submit(LaunchRequest request) {
        return open(request).getSubmissionResult();
    }
}
