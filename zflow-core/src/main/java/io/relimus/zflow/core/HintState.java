package io.relimus.zflow.core;

/**
 * 上滑提示框（drop target hint）的显示状态。
 *
 * 规则对应 HookSwipeGesture 里散落的五个字段：
 * `hintView` / `dismissingHintView` / `hintDismissed` / `dropTargetShowing` / `gestureDisplayMode`。
 * 这里只保存「有几个提示框、是否已忽略、最近一次提交的形态」，不碰 View；View 的移除与动画
 * 留在 hook 里（结构见 `HintTransition`）。
 */
public final class HintState {

    public enum Phase { IDLE, SHOWING, DISMISSING }

    private Phase phase = Phase.IDLE;
    private boolean dismissed;
    private String displayMode = "NONE";

    public Phase phase() { return phase; }
    public boolean isShowing() { return phase == Phase.SHOWING; }
    public boolean isDismissing() { return phase == Phase.DISMISSING; }
    public boolean dismissed() { return dismissed; }
    public String displayMode() { return displayMode; }

    /** 提示框已 attach 且进入展示阶段；清掉「已忽略」。 */
    public void showing(String mode) {
        phase = Phase.SHOWING;
        dismissed = false;
        if (mode != null) displayMode = mode;
    }

    /** 正在播退场动画：已有提示框被收起，但 View 还挂在树上。 */
    public void dismissing() {
        phase = Phase.DISMISSING;
    }

    /** View 已被移除（动画结束或立即移除）。 */
    public void idle() {
        phase = Phase.IDLE;
    }

    /** 用户已把提示框滑走 / 已提交过：在下一个手势之前不再展示。 */
    public void markDismissed() {
        dismissed = true;
    }

    /** 手势重置 / 进度回到低区：清掉「已忽略」，但不改变展示形态。 */
    public void resetsDismissed() {
        dismissed = false;
    }

    /** 置为「不在展示」：只改展示阶段，不进入退场（退场由 dismissing() 显式表示）。 */
    public void notShowing() {
        if (phase == Phase.SHOWING) phase = Phase.IDLE;
    }

    /** 手势重新开始：清掉「已忽略」与展示形态。 */
    public void arm(String mode) {
        dismissed = false;
        displayMode = mode;
    }

    /** 换了一种展示形态（竖屏 ↔ 横屏）需要重排提示框。 */
    public boolean modeChanged(String mode) {
        return mode != null && !mode.equals(displayMode);
    }

    public void mode(String mode) {
        if (mode != null) displayMode = mode;
    }
}
