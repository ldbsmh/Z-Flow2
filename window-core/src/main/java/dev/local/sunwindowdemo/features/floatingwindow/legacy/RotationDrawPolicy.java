package dev.local.sunwindowdemo;

/**
 * 旋转后绘制保证的纯决策（Bug3 补强：横屏小窗转回竖屏后挂右上角黑屏、
 * 点击才恢复）。
 *
 * <p>旋转门控（RotationGate/probeRotation）只等几何稳定：native 转场结束、
 * display bounds/safe 稳定 64ms 就 refresh 同步 placement/scale/crop 并淡入，
 * 从不检查顶层 activity 是否还 RESUMED、主窗口是否还画着。逻辑画布不随
 * display 旋转改变（横屏应用仍是横屏画布），refresh 时 task bounds 与逻辑
 * 画布相等、不会 setBounds；ServerViewport 又把客户端 configuration 的
 * orientation/rotation 钉在应用方向，display 旋转对客户端配置无变化、
 * 不会自发 relayout/redraw；旋转转场中被原生
 * 暂停的迷你窗（非焦点）或 surface 被销毁后未重绘的窗口，就这样被淡入
 * 成一块黑矩形。tick 的 resumeMini 有一串静默门控，任一不满足就永远
 * 无声返回；入场 kick 在旋转之前早已结束，没人再升级。点击能恢复仍是
 * NORMAL 展开的原生焦点 resume 路径。
 *
 * <p>本策略在旋转完成点（淡入开始/超时放行/refresh 检出旋转）武装一次
 * 有界复查，动作阶梯复用 EntryDrawPolicy（软 kick → 焦点弹跳 → 硬
 * relayout，阈值与封顶相同），只改就绪判定：
 * <ul>
 *   <li>首轮采样健康（几何对齐 + 已绘制 + 配置匹配 + 内容可见 +
 *       RESUMED）立即 READY，不发任何 kick——正常竖屏小窗旋转不闪烁、
 *       不抢焦点。逻辑画布不变时现有 buffer 本来就有效，强等新帧只会
 *       逼静态页面硬 relayout；
 *   <li>一旦采样到不健康（未 RESUMED 或未绘制），此后必须等到旋转后
 *       的真实新帧才算就绪：焦点弹跳把 activity 拉回 RESUMED 后，
 *       残留 isDrawn 不能证明它按新方向画过，提前还焦点会再次暂停黑屏；
 *   <li>挂起（优先级/熄屏/旋转门控未结束）时 WAIT 且不消耗尝试次数，
 *       只受等待上限约束，避免旋转+锁屏把升级预算耗在不可见期间。
 * </ul>
 */
public final class RotationDrawPolicy {
    private RotationDrawPolicy() {}

    /** WAIT 上限：100 * 100ms = 10s，覆盖旋转门控 3s 超时与短暂锁屏。 */
    public static final int MAX_WAIT_ATTEMPTS = 100;

    /**
     * @param geometryAligned placement 朝向、task bounds、display 尺寸、
     *                        geometryDirty 全部与当前 display 对齐
     * @param freshRequired 本轮已采样到不健康（或入场尚未完成），就绪
     *                      必须有旋转后的真实新帧
     * @param freshDraw 旋转后是否已发生真实绘制（finishDrawing/绘制跃变）
     * @param configMatches 主窗口 reported 配置的 mode/bounds 与逻辑画布
     *                      匹配（旋转项由调用方放宽：画布不变时 reported
     *                      rotation 滞后不等于黑屏）
     * @param contentVisible 主窗口可见且 surface 未隐藏、opacity 非零、
     *                       未被旋转遮罩盖住
     * @param waits 已 WAIT 的次数（不计入 attempt）
     */
    public record Facts(boolean visible, boolean restoring, boolean closing, boolean parked,
            boolean suspended, boolean geometryAligned, boolean freshRequired, boolean freshDraw,
            boolean drawn, boolean configMatches, boolean contentVisible, boolean topResumed,
            boolean mini, boolean focusHeld, boolean focusOurs, int bounces, int hardKicks,
            int attempt, int waits) {}

    public static EntryDrawPolicy.Action decide(Facts f) {
        if (!f.visible || f.restoring || f.closing || f.parked) return EntryDrawPolicy.Action.STOP;
        boolean ready = f.geometryAligned && f.drawn && f.configMatches && f.contentVisible
                && f.topResumed && (!f.freshRequired || f.freshDraw);
        // 与入场相同：借着焦点就绪的迷你窗先还焦点，下一轮确认仍就绪才 READY。
        if (ready && f.mini && f.focusHeld) return EntryDrawPolicy.Action.RESTORE_FOCUS;
        if (ready) return EntryDrawPolicy.Action.READY;
        if (f.attempt >= EntryDrawPolicy.MAX_KICK_ATTEMPTS) return EntryDrawPolicy.Action.GIVE_UP;
        if (f.suspended)
            return f.waits >= MAX_WAIT_ATTEMPTS
                    ? EntryDrawPolicy.Action.GIVE_UP : EntryDrawPolicy.Action.WAIT;
        // 未 RESUMED：软 kick 的 resumeMini 门控与客户端 redraw 都救不了，
        // 借焦点走原生 resume（等价点击展开），阈值与入场一致。
        if (!f.topResumed && f.bounces < EntryDrawPolicy.MAX_FOCUS_BOUNCES
                && f.attempt >= EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT
                        + f.bounces * EntryDrawPolicy.FOCUS_BOUNCE_GAP
                && !(f.focusHeld && f.focusOurs))
            return EntryDrawPolicy.Action.FOCUS_BOUNCE;
        // 已 RESUMED 却没有旋转后的新帧（或仍未绘制）：硬 relayout 逼
        // 客户端 resize 重绘。健康首轮不会走到这里，不打扰静态页面。
        if (f.topResumed && !f.freshDraw && (f.freshRequired || !f.drawn)
                && f.hardKicks < EntryDrawPolicy.MAX_HARD_RELAYOUTS
                && f.attempt >= EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT
                        + f.hardKicks * EntryDrawPolicy.HARD_RELAYOUT_GAP)
            return EntryDrawPolicy.Action.HARD_RELAYOUT;
        return EntryDrawPolicy.Action.KICK;
    }

    /**
     * 是否从此要求旋转后的真实新帧。采样到未 RESUMED/未绘制即置位且
     * 不可逆：之后即使 RESUMED+isDrawn，也可能是残留绘制状态，必须等
     * 新帧证明客户端真的按旋转后的几何画过。
     */
    public static boolean freshRequiredAfter(boolean previous, boolean topResumed, boolean drawn) {
        return previous || !topResumed || !drawn;
    }

    /**
     * refresh 检出 display rotation 变化时是否顺带武装复查。旋转门控
     * 进行中不武装（淡入/放行点会武装，避免在遮罩下抢焦点）；入场期
     * 不武装（入场 kick 负责，旋转完成点武装时会保留其新帧要求）。
     * 门控钩子漏检、靠 tick/configurationChanged 的 refresh 才发现旋转
     * 时，这里是唯一的武装点。
     */
    public static boolean armAfterRefresh(boolean rotated, boolean rotationGateActive,
            boolean entering, boolean closing) {
        return rotated && !rotationGateActive && !entering && !closing;
    }
}
