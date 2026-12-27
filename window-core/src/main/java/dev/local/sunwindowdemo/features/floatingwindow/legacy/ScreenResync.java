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

    /**
     * 第二轮自愈：周期对账看门狗的纯判定（真机 2026-12-27 PR #23 后
     * 仍偶发）。事件驱动恢复仍有单点失效：SCREEN_ON/USER_PRESENT
     * 广播延迟、乱序或丢失时 resumePoll 从未被调用；迟到的
     * SCREEN_OFF 能把已恢复的 poll 链停掉并作废复查；STATUS 响应帧
     * 可能被 sequence 门（引擎重连后序号重置、乱序帧）、presented/
     * transitioning/systemBlocked 的陈旧采样吞掉；poll 本身抛异常
     * 后 polling 标志仍为 true、resumePoll 变空操作。任一单点失效
     * 都能让控制层永久缺席而窗口还在。
     *
     * 看门狗不依赖任何广播或单帧：宿主周期采样「亮屏解锁、引擎说
     * 有窗口、但控制层没在呈现」是否持续成立，超过阈值就强制
     * 重同步（重启 poll、清 sequence 门、发 STATUS）。息屏/锁屏/
     * 无窗口/正常呈现时不触发；新鲜帧明确说合法抑制（截图、系统
     * 焦点、转场、未 presented）时先宽限，抑制异常持续过久仍触发
     * 一次对账（强制 STATUS 只刷新采样，不会越过合法抑制强行呈现）。
     */
    public static final class Watchdog {
        /** 看门狗采样间隔：亮屏解锁后约 1 秒内兜底触发，又不忙等。 */
        public static final long INTERVAL_MS = 250L;
        /** 缺席持续多久判定为卡死：覆盖正常转场/解锁动画（约半秒），
         *  又远小于真机广播投递滞后的约 8 秒。 */
        public static final long MISSING_THRESHOLD_MS = 800L;
        /** 合法抑制宽限：截图预览/通知栏焦点/转场可合法持续数秒，
         *  宽限内不打扰；过久仍抑制按陈旧采样卡死对账。 */
        public static final long SUPPRESSION_GRACE_MS = 10000L;
        /** 两次强制重同步最小间隔，避免恢复通道真断时刷 STATUS。 */
        public static final long TRIGGER_COOLDOWN_MS = 2000L;

        private long missingSince = -1L;
        private long suppressedSince = -1L;
        private long lastTriggerAt = -1L;

        /**
         * 一次采样。expected=引擎最近一帧说有 active 窗口或 pinned
         * 迷你窗；presenting=全部预期控制层都在呈现输入面；
         * suppressed=新鲜帧/宿主状态明确说当前合法抑制呈现。
         * 返回 true 表示现在应强制重同步。
         */
        public boolean sample(long now, boolean cleaned, boolean interactive,
                              boolean keyguardLocked, boolean expected,
                              boolean presenting, boolean suppressed) {
            if (cleaned || !interactive || keyguardLocked || !expected || presenting) {
                missingSince = -1L;
                suppressedSince = -1L;
                return false;
            }
            if (suppressed) {
                if (suppressedSince < 0L) suppressedSince = now;
                if (now - suppressedSince < SUPPRESSION_GRACE_MS) {
                    missingSince = -1L;
                    return false;
                }
            } else {
                suppressedSince = -1L;
            }
            if (missingSince < 0L) missingSince = now;
            if (now - missingSince < MISSING_THRESHOLD_MS) return false;
            if (lastTriggerAt >= 0L && now - lastTriggerAt < TRIGGER_COOLDOWN_MS) return false;
            lastTriggerAt = now;
            return true;
        }

        /** 当前缺席已持续毫秒（未在缺席计时为 0），只进诊断日志。 */
        public long missingDuration(long now) {
            return missingSince < 0L ? 0L : Math.max(0L, now - missingSince);
        }
    }
}
