package dev.local.sunwindowdemo;

/**
 * 入场绘制就绪的纯决策（Bug3：横屏多任务卡片触发小窗后黑屏、点击才恢复）。
 *
 * <p>从最近任务接管的任务在接管前处于暂停/快照状态：主窗口的
 * {@code isDrawn} 仍可能是进入小窗前那一帧的残留值，resize 到逻辑画布后
 * 旧 buffer 失效、activity 又未恢复绘制时，遮罩凭残留 {@code isDrawn}
 * 放行，用户看到的就是一块黑矩形，直到点击带来的 focus/resume 触发
 * relayout 才恢复。因此这类入场必须等到接管之后的一次真实绘制
 * （finishDrawing 且配置已是最终几何），不能只看 {@code isDrawn}；
 * 同时入场后要有界地主动 kick（同步 bounds、恢复 activity、请求重绘），
 * 不能靠用户点击。
 */
public final class EntryDrawPolicy {
    private EntryDrawPolicy() {}

    /** kick 间隔与上限：25 * 120ms ≈ 3s，覆盖慢启动又不无限 repost。 */
    public static final long KICK_DELAY_MS = 120L;
    public static final int MAX_KICK_ATTEMPTS = 25;

    public enum Action { READY, KICK, WAIT, GIVE_UP, STOP }

    /**
     * @param freshDraw 接管后是否已发生一次最终几何下的真实绘制；
     *                  不需要新绘制的入场由调用方传 true
     * @param suspended 优先级/熄屏挂起中：不 kick，只等（仍计入尝试上限）
     */
    public record Facts(boolean visible, boolean restoring, boolean closing, boolean parked,
            boolean suspended, boolean freshDraw, boolean drawn, boolean configMatches,
            boolean mainVisible, boolean topResumed, int attempt) {}

    public static Action decide(Facts f) {
        if (!f.visible || f.restoring || f.closing || f.parked) return Action.STOP;
        if (f.freshDraw && f.drawn && f.configMatches && f.mainVisible && f.topResumed)
            return Action.READY;
        if (f.attempt >= MAX_KICK_ATTEMPTS) return Action.GIVE_UP;
        return f.suspended ? Action.WAIT : Action.KICK;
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
}
