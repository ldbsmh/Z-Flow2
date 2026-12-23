package dev.local.sunwindowdemo;

/**
 * 「小窗根返回」（LinkedBack）的准入判定：当前这段时间里，返回键是否该由小窗拦截。
 *
 * 事实由 Android 侧（WindowEngine.linkedBackRoot）在同一把 WM 锁里采样：活动会话的存在与形态、
 * 锁屏/亮屏、活动顶层与焦点窗口、输入法是否可见。这里只做纯判定，方便 JVM 验证。
 */
public final class BackRootPolicy {

    /**
     * 采样到的事实。
     *
     * @param activeSession   是否存在活动会话
     * @param sameSession     采样时活动会话没有变化（锁内复核）
     * @param recovering      正在恢复中
     * @param restoring       会话正在恢复
     * @param closing         正在关闭
     * @param transitioning   正在过渡
     * @param fullTransition  全屏过渡中
     * @param parked          已停泊
     * @param prioritySuspended 优先级挂起
     * @param screenSuspended 息屏挂起
     * @param pendingStart    有未完成的启动
     * @param frame           当前形态（normal / mini / …）
     * @param leaseAlive      控制进程租约仍存活
     * @param keyguardLocked  锁屏
     * @param interactive     亮屏交互
     * @param returnTargetMissing 需要返回时目标已不存在
     */
    public record Facts(boolean activeSession, boolean sameSession, boolean recovering, boolean restoring,
            boolean closing, boolean transitioning, boolean fullTransition, boolean parked,
            boolean prioritySuspended, boolean screenSuspended, boolean pendingStart, String frame,
            boolean leaseAlive, boolean keyguardLocked, boolean interactive, boolean returnTargetMissing) {}

    private BackRootPolicy() {}

    /** 返回键是否该由小窗拦截（前置闸）。 */
    public static boolean eligible(Facts f) {
        if (!f.activeSession() || !f.sameSession()) return false;
        if (f.recovering() || f.restoring() || f.closing() || f.transitioning() || f.fullTransition()) return false;
        if (f.parked() || f.prioritySuspended() || f.screenSuspended() || f.pendingStart()) return false;
        if (!"normal".equals(f.frame())) return false;
        if (!f.leaseAlive() || f.keyguardLocked() || !f.interactive()) return false;
        if (f.returnTargetMissing()) return false;
        return true;
    }

    /** 顶层 Activity 必须是任务根且未 finishing；焦点窗口必须挂在这个任务与这个 Activity 上。 */
    public static boolean sameTop(boolean topPresent, boolean topIsRoot, boolean topFinishing) {
        return topPresent && topIsRoot && !topFinishing;
    }

    /** 焦点窗口必须是该 Activity 的 main window。 */
    public static boolean focusOnWindow(boolean focusPresent, boolean sameTask, boolean sameActivity,
            boolean sameMainWindow) {
        return focusPresent && sameTask && sameActivity && sameMainWindow;
    }
}
