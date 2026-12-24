package dev.local.sunwindowdemo;

/**
 * 入场绘制就绪的纯决策（Bug3：横屏多任务卡片触发小窗后黑屏、点击才恢复）。
 *
 * <p>上一轮（7795738）的假设已被真机证伪：等 finishDrawing 新帧 + 每 120ms
 * 重复「同步 bounds / resumeMini / reportResized」并不能让横屏接管的游戏
 * 画出来。原因在动作本身而不是等待时长：
 * <ul>
 *   <li>resumeMini 有一串静默门控（top 可见请求、fragment visibility、
 *       shouldSleep、shouldMakeActive、canResumeByCompat），接管自最近任务
 *       的 activity 任一不满足就每次都无声返回，重复 25 次和 1 次没有区别；
 *   <li>reportResized/requestRedrawForSync 是发给客户端的，activity 暂停/
 *       窗口不可见时客户端不会 relayout、不会建 surface，自然也不会有
 *       finishDrawing；即使钩子触发，reported 配置还停在全屏几何时也会被
 *       配置匹配挡下，freshDraw 永远置不上；
 *   <li>3 秒 GIVE_UP 后清掉 needsFresh，遮罩凭残留 isDrawn 放行，露出的
 *       正是黑窗——放弃动作本身把黑窗交到了用户面前。</li>
 * </ul>
 *
 * <p>点击能恢复是因为点击迷你窗走的是 NORMAL 展开：setFocusable(true) +
 * moveFocusableActivityToTop + setFocusedApp + updateFocusedWindowLocked +
 * resumeFocusedTasksTopActivities，即原生焦点任务的完整 resume 路径，
 * 客户端随之 relayout、建 surface、绘制。本策略把这条路径程序化成分级
 * 升级：先软 kick（同步几何/非焦点恢复/请求重绘），仍未 RESUMED 就做
 * 一次焦点弹跳（借焦点走原生 resume，绘制就绪后把焦点还给原来的
 * 桌面/最近任务并恢复迷你窗非焦点形态），已 RESUMED 却仍无新帧就做
 * 硬 relayout（bounds 微扰触发客户端 resize 重绘）。全部有界：尝试上限、
 * 弹跳次数、硬 relayout 次数都有封顶，不无限轮询。
 *
 * <p>同一套保险也用于旋转后（真机细节：横屏触发小窗、转回竖屏后右上角
 * 黑矩形）：旋转武装作废旧的新帧证据并采样 mSyncSeqId 基线，迷你画布
 * 与 display 朝向不一致时默认要求武装后的真实新帧（见
 * RotationDrawPolicy.freshRequiredAtArm），就绪判定见 RotationDrawPolicy。
 * 逻辑画布尺寸不变、客户端配置又被映射回横屏时，旋转本身不会逼客户端
 * relayout，暂停中的 mini 必须靠焦点弹跳恢复，已恢复但 surface 黑着则
 * 靠硬 relayout 逼重绘；旋转进行中调用方以 suspended 传入，只等不动作。
 *
 * <p>新帧证据只认两类（freshEvidence）：finishDrawing 事务真正提交
 * （drawingTransaction 注册的 committed 回调，且提交时配置全量严格
 * 匹配），或主窗口 mSyncSeqId 越过武装/接管基线且已绘制、配置严格
 * 匹配。finishDrawing 调用本身（proceed 返回、事务未提交）不算——旧
 * buffer 的 finishDrawing 同样会触发，上一轮就是这样把旧帧记成新帧的。
 */
public final class EntryDrawPolicy {
    private EntryDrawPolicy() {}

    /** kick 间隔与上限：40 * 100ms ≈ 4s，赶在遮罩 5s 超时之前收尾。 */
    public static final long KICK_DELAY_MS = 100L;
    public static final int MAX_KICK_ATTEMPTS = 40;
    /** 软 kick 无效到第几次尝试开始借焦点（约 500ms，给正常入场留机会）。 */
    public static final int FOCUS_BOUNCE_ATTEMPT = 5;
    /** 两次焦点弹跳的最小间隔（尝试数）：焦点可能被转场抢回，允许再借一次。 */
    public static final int FOCUS_BOUNCE_GAP = 12;
    public static final int MAX_FOCUS_BOUNCES = 2;
    /** 已 RESUMED 却无新帧到第几次尝试做硬 relayout。 */
    public static final int HARD_RELAYOUT_ATTEMPT = 16;
    public static final int HARD_RELAYOUT_GAP = 10;
    public static final int MAX_HARD_RELAYOUTS = 2;

    public enum Action {
        READY, KICK, FOCUS_BOUNCE, HARD_RELAYOUT, RESTORE_FOCUS, WAIT, GIVE_UP, STOP
    }

    /**
     * @param freshDraw 接管后是否已发生一次最终几何下的真实绘制；
     *                  不需要新绘制的入场由调用方传 true
     * @param suspended 优先级/熄屏挂起中：不 kick，只等（仍计入尝试上限）
     * @param mini 当前形态是否为迷你窗（只有迷你窗借焦点后需要还焦点；
     *             默认窗借焦点就是它的最终形态）
     * @param focusHeld 本轮入场已借走焦点且尚未归还
     * @param focusOurs 当前焦点任务是否就是本会话（焦点被抢回时为 false）
     * @param bounces 本轮已做的焦点弹跳次数
     * @param hardKicks 本轮已做的硬 relayout 次数
     */
    public record Facts(boolean visible, boolean restoring, boolean closing, boolean parked,
            boolean suspended, boolean freshDraw, boolean drawn, boolean configMatches,
            boolean mainVisible, boolean topResumed, boolean mini, boolean focusHeld,
            boolean focusOurs, int bounces, int hardKicks, int attempt) {}

    public static Action decide(Facts f) {
        if (!f.visible || f.restoring || f.closing || f.parked) return Action.STOP;
        boolean ready = f.freshDraw && f.drawn && f.configMatches && f.mainVisible && f.topResumed;
        // 绘制已就绪但还借着焦点：先把焦点还回去，下一轮采样确认仍就绪才 READY，
        // 避免还焦点把 activity 又暂停了却没人发现（遮罩已放行、黑窗复现）。
        if (ready && f.mini && f.focusHeld) return Action.RESTORE_FOCUS;
        if (ready) return Action.READY;
        if (f.attempt >= MAX_KICK_ATTEMPTS) return Action.GIVE_UP;
        if (f.suspended) return Action.WAIT;
        // 未 RESUMED 是软 kick 解决不了的：resumeMini 门控与客户端 redraw
        // 都依赖 activity 先活过来，只有原生焦点路径能保证这一点。
        if (!f.topResumed && f.bounces < MAX_FOCUS_BOUNCES
                && f.attempt >= FOCUS_BOUNCE_ATTEMPT + f.bounces * FOCUS_BOUNCE_GAP
                && !(f.focusHeld && f.focusOurs))
            return Action.FOCUS_BOUNCE;
        // 已 RESUMED 却迟迟无新帧：客户端活着但没按新几何画，硬 relayout
        // （bounds 微扰 + reportResized）逼它 resize 重绘。
        if (f.topResumed && !f.freshDraw && f.hardKicks < MAX_HARD_RELAYOUTS
                && f.attempt >= HARD_RELAYOUT_ATTEMPT + f.hardKicks * HARD_RELAYOUT_GAP)
            return Action.HARD_RELAYOUT;
        return Action.KICK;
    }

    /**
     * 是否必须等接管后的真实绘制。绘制钩子不可用时退回旧的 isDrawn 判定，
     * 否则遮罩永远等不到 finishDrawing、只能超时恢复全屏。
     * 任务接管前已可见、已绘制且 bounds 已是逻辑画布时，现有 buffer 有效，
     * 不必强等新一帧（静态页面可能迟迟不重绘）。
     */
    public static boolean needsFreshDraw(boolean drawHookReady, boolean wasVisibleRequested,
            boolean mainDrawn, boolean boundsAlreadyLogical) {
        return drawHookReady && !(wasVisibleRequested && mainDrawn && boundsAlreadyLogical);
    }

    /** 遮罩放行用的绘制判定：需要新绘制时，残留 isDrawn 不算数。 */
    public static boolean coverReadyDraw(boolean needsFreshDraw, boolean freshDraw,
            boolean drawn, boolean configMatches) {
        return drawn && configMatches && (!needsFreshDraw || freshDraw);
    }

    /**
     * mSyncSeqId 是否越过基线。基线未知（武装时主窗口不存在，-1）时
     * 不算前进：当前 seq 可能是武装前的旧值，只能等事务提交证据。
     * 调用方还须确认是同一主窗口对象，跨窗口的 seq 不可比。
     */
    public static boolean syncSeqAdvanced(int baselineSyncSeq, int currentSyncSeq) {
        return baselineSyncSeq >= 0 && currentSyncSeq > baselineSyncSeq;
    }

    /**
     * 武装/接管后的真实新帧证据：finishDrawing 事务已提交（调用方已在
     * 提交回调里校验配置全量严格匹配），或 mSyncSeqId 已越过基线
     * （调用方另行校验已绘制 + 配置严格匹配 + 同一主窗口）。
     * 残留 isDrawn、未绘制→已绘制跃变、主窗口换对象都不再单独算证据。
     */
    public static boolean freshEvidence(boolean committedAfterArm,
            int baselineSyncSeq, int currentSyncSeq) {
        return committedAfterArm || syncSeqAdvanced(baselineSyncSeq, currentSyncSeq);
    }
}
