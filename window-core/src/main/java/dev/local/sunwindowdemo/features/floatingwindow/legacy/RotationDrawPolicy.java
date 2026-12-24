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
 *   <li>画布朝向与 display 朝向一致且首轮采样健康（几何对齐 + 已绘制 +
 *       配置严格匹配 + 内容可见 + RESUMED）立即 READY，不发任何 kick——
 *       正常同朝向旋转不闪烁、不抢焦点，静态页面不被逼硬 relayout；
 *   <li>迷你画布朝向与 display 朝向不一致时（横屏游戏小窗转回竖屏正是
 *       此例），武装即要求旋转后的真实新帧：残留 drawn/resumed/配置
 *       全真也可能只是旋转前的旧 buffer，首轮 READY 是假阳性，软 kick/
 *       焦点弹跳/硬 relayout 一次都不会执行，黑窗就挂在右上角；
 *   <li>一旦采样到不健康（未 RESUMED 或未绘制），此后同样必须等到旋转
 *       后的真实新帧才算就绪：焦点弹跳把 activity 拉回 RESUMED 后，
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
     * @param freshRequired 武装时朝向不一致/入场未完成，或本轮已采样到
     *                      不健康，就绪必须有旋转后的真实新帧
     * @param freshDraw 武装后是否已有真实新帧证据（finishDrawing 事务
     *                  提交，或 mSyncSeqId 越过武装基线，见 EntryDrawPolicy）
     * @param configMatches 主窗口配置全量严格匹配（上游
     *                      coverConfigurationMatches：reported/live 的
     *                      rotation、density、orientation、screenDp、
     *                      appBounds、resolved bounds 包含关系全查，
     *                      不放宽 rotation）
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
     * 武装时是否默认要求旋转后的真实新帧。入场尚未完成保留其要求；
     * 迷你画布朝向与 display 朝向不一致时无条件要求——这正是横屏触发
     * 小窗、转回竖屏黑屏的形态，残留 drawn/resumed 不能证明新方向画过。
     * 朝向一致时不要求，静态页面旋转不闪烁、不被逼硬 relayout。
     * 调用方每轮采样都可再 OR 一次（形态中途变迷你同样置位）。
     */
    public static boolean freshRequiredAtArm(boolean entryNeedsFreshDraw, boolean mini,
            boolean canvasLandscape, boolean displayLandscape) {
        return entryNeedsFreshDraw || mini && canvasLandscape != displayLandscape;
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
