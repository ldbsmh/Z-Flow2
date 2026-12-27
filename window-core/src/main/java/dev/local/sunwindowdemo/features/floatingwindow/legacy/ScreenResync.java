package dev.local.sunwindowdemo;

/**
 * 息屏→亮屏→解锁后控制层自愈重同步的纯判定。
 *
 * 背景（真机 2026-12-27）：小窗打开时电源键息屏、再亮屏，有一定概率
 * 贴边/上滑/展开手势全部丢失而窗口还在。手势全由 SystemUI 宿主的
 * WindowControls 覆盖层承载，全部一起丢指向覆盖层整体没恢复。
 *
 * 旧时序的脆弱点：SCREEN_ON 只 resumePoll，poll 首跑若采样到
 * isInteractive=false（亮屏过渡期、指纹快速解锁时广播与交互态翻转
 * 的先后不保证）就 polling=false 永久终止；USER_PRESENT 处理又先
 * hideControls 再发一次 STATUS，若该帧响应到达时 keyguardLocked
 * 仍采样为 true 就再次隐藏，之后再没有任何帧来恢复——控制层永久
 * 缺席，直到下一次息屏/亮屏或窗口重开。
 *
 * 不变量：亮屏后同步通道必须自愈，不依赖某个广播恰好在正确时机
 * 到达。poll 采样到非交互只重试、不终止（SCREEN_OFF 处理负责停
 * poll）；亮屏/解锁后延迟复查数轮 STATUS，覆盖 keyguard 采样滞后。
 */
public final class ScreenResync {
    private ScreenResync() {}

    public enum Poll { STOP, RETRY, SEND }

    /** poll 一次运行的动作：cleaned 才停，非交互重试，交互发 STATUS。 */
    public static Poll poll(boolean cleaned, boolean interactive) {
        if (cleaned) return Poll.STOP;
        return interactive ? Poll.SEND : Poll.RETRY;
    }

    /** 非交互重试间隔：亮屏过渡通常百毫秒级，250ms 足够密又不忙等。 */
    public static final long POLL_RETRY_MS = 250L;

    /** 交互态 STATUS 轮询间隔（与旧值一致）。 */
    public static final long POLL_INTERVAL_MS = 750L;

    /**
     * SCREEN_ON / USER_PRESENT 后延迟复查 STATUS 的时刻（相对事件）。
     * 第一轮覆盖 keyguardLocked 采样滞后，第二轮覆盖引擎
     * SCREEN_RESUME 帧在解锁前到达被隐藏、以及解锁动画期间
     * systemOverlay 焦点未落定的情况。之后靠 poll 持续兜底。
     */
    public static final long[] RESYNC_DELAYS_MS = {350L, 1200L};

    /** 帧到达时是否允许呈现控制层：交互且未锁屏才呈现，否则隐藏。 */
    public static boolean presentingAllowed(boolean interactive, boolean keyguardLocked) {
        return interactive && !keyguardLocked;
    }
}
