package dev.local.sunwindowdemo;

/**
 * 形态切换（state(target)）的前置判定：这一条指令该不该执行、要不要先让位、要不要建 dim 层。
 *
 * 执行侧（WindowEngine.state）在同一把 WM 锁里读事实、应用决定、再动系统对象。
 * 把「读什么、判什么」放在这里，是为了让规则能在 JVM 上验证。
 */
public final class StateTransition {

    /**
     * 形态切换的请求。
     *
     * @param target       目标形态：normal / mini / full / closed
     * @param entering     是否仍在入场动画中（入场期间的形态切换直接忽略）
     * @param hasDecoration 是否已经建过遮罩（只有默认窗需要 dim）
     * @param hasPlacement 是否已经算过几何（没有就先 refresh 再回来）
     * @param frame        当前形态
     * @param edgeHidden   当前是否贴边隐藏
     */
    public record Request(String target, boolean entering, boolean hasDecoration, boolean hasPlacement,
            String frame, boolean edgeHidden) {}

    /**
     * @param dispose 是否要忽略（入场中）
     * @param enableDim 是否要把遮罩打开（切回默认窗且已有遮罩）
     * @param displaced 是否需要让位（占用了别的会话的槽位）
     * @param startBar 动画起始的 barAlpha：当前是迷你窗就是 0，否则沿用当前值
     * @param toMini 目标是迷你窗
     * @param toNormal 目标是默认窗
     * @param hasPlacement 是否已有几何可算终点（没有就先刷新再回来）
     */
    public record Decision(boolean dispose, boolean enableDim, boolean displaced, float startBar,
            boolean toMini, boolean toNormal, boolean hasPlacement) {}

    public static Decision decide(Request r, float currentBarAlpha) {
        if (r.entering()) {
            return new Decision(true, false, false, currentBarAlpha, false, false, r.hasPlacement());
        }
        boolean toNormal = "normal".equals(r.target());
        boolean toMini = "mini".equals(r.target());
        boolean enableDim = toNormal && r.hasDecoration();
        float startBar = "mini".equals(r.frame()) ? 0f : currentBarAlpha;
        return new Decision(false, enableDim, true, startBar, toMini, toNormal, r.hasPlacement());
    }

    /**
     * 切回迷你窗前，当前摆放位置是否要记成迷你窗的常规位置。
     *
     * 贴边隐藏中的迷你窗不记（那是在屏幕外），入场中的会话走 dispose 分支也不记。
     */
    public static boolean rememberMiniPlacement(Request r) {
        return "mini".equals(r.frame()) && !r.edgeHidden() && !r.entering();
    }

    /** 切形态即不再贴边：由目标态续算负责清掉 edgeHidden。 */
    public static boolean clearsEdgeHidden(Decision d) {
        return !d.dispose();
    }
}
