package dev.local.sunwindowdemo;

/** 最近任务快照的纯决策：何时禁止捕获、何时允许后台刷新。不碰原生对象。 */
public final class SnapshotPolicy {
    private SnapshotPolicy() {}

    /**
     * 会话存续期间（含 restoring 的后台关闭）一律禁止原生快照捕获；会话结束
     * 后、历史条目释放前（任务尚未在前台全屏稳定绘制）同样禁止。
     *
     * <p>小窗任务的原生 bounds 是逻辑画布（16:9），呈现靠 SurfaceControl 的
     * scale/position/crop；贴边时 placement 甚至在屏幕外。此时捕获到的快照
     * 是小窗几何，任务恢复全屏后卡片按全高渲染、内容却只有上半部分。
     * 后台关闭时 moveTaskToBack 先于 bounds 恢复执行，原生快照恰好在这
     * 一刻触发，所以 restoring 阶段也必须抑制——注意 {@code owns()} 在
     * restoring 时返回 false，调用方要用会话是否存在来判断。
     *
     * <p>贴边拖到底部关闭后会话随即结束，但任务在后台恢复全屏 bounds 时
     * 客户端未必重绘：buffer 可能已被 resize 清空，drawn 标志却是旧的。
     * 此时原生捕获（进多任务时 Launcher 请求）或后台刷新都会把空白帧写进
     * 快照，卡片整张白色。历史条目存续即代表尚未通过前台全屏就绪检查，
     * 这段时间一律抑制捕获、保留旧快照，待任务真正前台全屏绘制后由
     * 历史轮询的 deliberate 捕获刷新并释放条目。
     */
    public static boolean suppressCapture(boolean sessionPresent, boolean historyPresent) {
        return sessionPresent || historyPresent;
    }

    /** 后台刷新快照所需的事实；宽高均为当前方向下的实际像素，旋转即互换。 */
    public record Refresh(boolean owned, int windowingMode, boolean animating, boolean drawn,
            boolean taskVisible, boolean windowVisible,
            int taskWidth, int taskHeight, int reportedWidth, int reportedHeight,
            int frameWidth, int frameHeight) {}

    /**
     * 后台（未聚焦）任务只有在客户端已按恢复后的全屏 bounds 重新上报、
     * 主窗口已绘制、且任务与窗口当前确实可见时才允许刷新快照。reported
     * 与 task 宽高必须完全相等：小窗逻辑画布（竖屏 1080x1920、横屏
     * 1920x1080）与全屏 bounds（1080x2400 / 2400x1080）任一方向都对不上，
     * 会被挡下，避免把半高内容重新写进快照。letterbox 等 reported 不等的
     * 情形保守跳过，保留旧快照，等前台全屏路径刷新。
     *
     * <p>可见性是硬门：后台关闭恢复 bounds 后任务不可见、活动已停止，
     * drawn 只是 resize 前的旧标志，buffer 可能已清空。只凭 drawn +
     * reported 捕获会把空白帧写成白色卡片（贴边拖底后多任务整张白）。
     * 不可见就不刷新，旧快照至少保留内容。
     */
    public static boolean backgroundRefreshReady(Refresh r) {
        return !r.owned && r.windowingMode == 1 && !r.animating && r.drawn
                && r.taskVisible && r.windowVisible
                && r.taskWidth > 0 && r.taskHeight > 0
                && r.reportedWidth == r.taskWidth && r.reportedHeight == r.taskHeight
                && r.frameWidth > 0 && r.frameHeight > 0
                && r.frameWidth <= r.taskWidth && r.frameHeight <= r.taskHeight;
    }
}
