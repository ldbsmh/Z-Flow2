package dev.local.sunwindowdemo;

/** 「小窗任务不进最近任务」的纯决策：会话存活驱动，不碰原生对象。 */
public final class RecentsPolicy {
    private RecentsPolicy() {}

    /**
     * hideRecent 判定所需的事实，全部由调用方从不可变快照/volatile 字段采样。
     *
     * @param enabled        「小窗任务不进最近任务」开关
     * @param sessionPresent 任务是否存在存活小窗会话
     * @param presented      会话是否占着可见槽位（前台窗或挂起的迷你窗）
     * @param edgeHidden     迷你窗是否贴边隐藏（只剩边缘条，窗口本体不可见）
     * @param restoring      会话是否在恢复全屏/后台关闭中（窗口已消失）
     * @param closing        会话是否在关闭中（含滑到屏幕底部消失）
     * @param parked         会话是否被停放（透明度 0，不在屏幕上）
     */
    public record Facts(boolean enabled, boolean sessionPresent, boolean presented,
            boolean edgeHidden, boolean restoring, boolean closing, boolean parked) {}

    /**
     * 开关打开、任务有存活会话且占着可见槽位时隐藏多任务卡片——
     * 窗口可见和贴边隐藏都隐藏（贴边后应用仍以小窗形态存活，
     * 不应在多任务里出现）。
     *
     * <p>关闭（滑底消失）、恢复中、停放或会话结束时窗口真正消失，
     * 卡片必须立刻回到多任务里——不再像旧实现那样靠历史条目一直隐藏到
     * 任务下一次前台全屏。开关关则永不隐藏。
     */
    public static boolean hide(Facts f) {
        return f.enabled && f.sessionPresent && f.presented
                && !f.restoring && !f.closing && !f.parked;
    }
}
