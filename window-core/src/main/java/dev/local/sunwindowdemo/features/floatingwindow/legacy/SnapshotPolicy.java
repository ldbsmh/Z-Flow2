package dev.local.sunwindowdemo;

/** 最近任务快照的纯决策：何时禁止捕获、何时允许后台刷新。不碰原生对象。 */
public final class SnapshotPolicy {
    private SnapshotPolicy() {}

    /**
     * 会话存续期间（含 restoring 的后台关闭）一律禁止原生快照捕获。
     *
     * <p>小窗任务的原生 bounds 是逻辑画布（16:9），呈现靠 SurfaceControl 的
     * scale/position/crop；贴边时 placement 甚至在屏幕外。此时捕获到的快照
     * 是小窗几何，任务恢复全屏后卡片按全高渲染、内容却只有上半部分。
     * 后台关闭时 moveTaskToBack 先于 bounds 恢复执行，原生快照恰好在这
     * 一刻触发，所以 restoring 阶段也必须抑制——注意 {@code owns()} 在
     * restoring 时返回 false，调用方要用会话是否存在来判断。
     * 抑制后卡片保留进入小窗前的全屏快照，几何正确（内容可能略旧），
     * 待任务真正全屏绘制后再由历史轮询刷新。
     */
    public static boolean suppressCapture(boolean sessionPresent) {
        return sessionPresent;
    }

    /** 后台刷新快照所需的事实；宽高均为当前方向下的实际像素，旋转即互换。 */
    public record Refresh(boolean owned, int windowingMode, boolean animating, boolean drawn,
            int taskWidth, int taskHeight, int reportedWidth, int reportedHeight,
            int frameWidth, int frameHeight) {}

    /**
     * 后台（未聚焦）任务只有在客户端已按恢复后的全屏 bounds 重新上报、
     * 且主窗口已绘制时才允许刷新快照。reported 与 task 宽高必须完全相等：
     * 小窗逻辑画布（竖屏 1080x1920、横屏 1920x1080）与全屏 bounds
     * （1080x2400 / 2400x1080）任一方向都对不上，会被挡下，避免把
     * 半高内容重新写进快照。letterbox 等 reported 不等的情形保守跳过，
     * 保留旧快照，等前台全屏路径刷新。
     */
    public static boolean backgroundRefreshReady(Refresh r) {
        return !r.owned && r.windowingMode == 1 && !r.animating && r.drawn
                && r.taskWidth > 0 && r.taskHeight > 0
                && r.reportedWidth == r.taskWidth && r.reportedHeight == r.taskHeight
                && r.frameWidth > 0 && r.frameHeight > 0
                && r.frameWidth <= r.taskWidth && r.frameHeight <= r.taskHeight;
    }
}
