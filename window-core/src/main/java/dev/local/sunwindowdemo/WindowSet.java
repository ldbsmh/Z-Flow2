package dev.local.sunwindowdemo;

/**
 * 同时存在的小窗集合的规则：数量上限、淘汰谁、以及「入场输入是否还在等待」的判定。
 *
 * 从 WindowEngine 的 pinned 列表维护代码里抽出来；列表本身（顺序、身份）仍由引擎持有，
 * 这里只回答「该不该淘汰、淘汰哪个、该不该等」。
 */
public final class WindowSet {

    private WindowSet() {}

    /** 同时存在的小窗上限（含前台窗）。固定 2：超出时淘汰最旧的迷你窗。 */
    public static final int MINI_WINDOW_LIMIT = 2;

    public static boolean normalOccupied(boolean activePresent,WindowSessionState active) {
        return activePresent&&!active.restoring()&&"normal".equals(active.frame());
    }

    /** Expanding a pinned mini leaves an existing mini retained, displacing only the normal slot. */
    public static boolean retainDisplaced(boolean present,boolean different,String frame) {
        return present&&different&&"mini".equals(frame);
    }

    /** 当前总占用 = 前台窗（有则 1）+ 挂起的迷你窗数量。 */
    public static int occupied(boolean activePresent, int pinnedCount) {
        return (activePresent ? 1 : 0) + Math.max(0, pinnedCount);
    }

    /** 是否超出上限。 */
    public static boolean overLimit(boolean activePresent, int pinnedCount) {
        return occupied(activePresent, pinnedCount) > MINI_WINDOW_LIMIT;
    }

    /**
     * 从挂起列表里挑一个可淘汰的索引：最旧的（下标最小）且不是 {@code keepIndex}。
     * 没有可淘汰的返回 -1。
     */
    public static int evictCandidate(int pinnedCount, int keepIndex) {
        for (int i = 0; i < pinnedCount; i++) {
            if (i != keepIndex) return i;
        }
        return -1;
    }

    /**
     * 入场输入是否仍在等待（入场动画未结束，或封面还没铺满）。
     *
     * 任一守卫条件成立时不算等待：不可见、恢复中、关闭中、全屏过渡、熄屏挂起、优先级挂起、旋转中。
     */
    public static boolean entryInputPending(boolean visible, boolean restoring, boolean closing,
                                            boolean fullTransition, boolean screenSuspended,
                                            boolean prioritySuspended, boolean rotationActive,
                                            boolean entering, boolean coverPresent,
                                            boolean coverFullscreen) {
        if (!visible || restoring || closing || fullTransition || screenSuspended
                || prioritySuspended || rotationActive) {
            return false;
        }
        return entering || (coverPresent && !coverFullscreen);
    }
}
