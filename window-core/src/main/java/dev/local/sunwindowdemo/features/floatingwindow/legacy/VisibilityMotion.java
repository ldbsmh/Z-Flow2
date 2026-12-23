package dev.local.sunwindowdemo;

/**
 * 显示/隐藏动画（WindowEngine.visibility）的纯计算：时长、帧进度、暂停判定。
 *
 * 抽出来是为了让「动画缩放为 0 时一步到位」「暂停期间时间不推进」「进度夹在 0..1」
 * 这些规则能在 JVM 上验证；帧回调本身（Choreographer）留在引擎里。
 */
public final class VisibilityMotion {

    /** 显示/隐藏动画的基准时长（纳秒）：240ms。 */
    public static final long BASE_DURATION_NS = 240_000_000L;

    private VisibilityMotion() {}

    /** 形态切换动画（animate）：全屏或形态改变 320ms，其余 336ms。 */
    public static final long ANIMATE_FULL_NS = 320_000_000L;
    public static final long ANIMATE_MODE_NS = 336_000_000L;

    /** 按系统动画缩放（ANIMATOR_DURATION_SCALE）算出实际时长；缩放为 0 时返回 0（一步到位）。 */
    public static long durationNs(float durationScale) {
        return durationNs(BASE_DURATION_NS, durationScale);
    }

    /** 任意基准时长的版本（给 animate() 的 320/336ms 用）。 */
    public static long durationNs(long baseNs, float durationScale) {
        if (!Float.isFinite(durationScale) || durationScale <= 0f) return 0L;
        return Math.round(baseNs * durationScale);
    }

    /** animate() 的基准时长：全屏或形态变化走 320ms，其余 336ms。 */
    public static long animateBaseNs(boolean full, boolean modeChange) {
        return full || modeChange ? ANIMATE_FULL_NS : ANIMATE_MODE_NS;
    }

    /**
     * 当前帧的线性进度 0..1：显示时从 0 走到 1，隐藏时从 1 走到 0。
     * 时长 0（动画关闭）时直接返回终点。
     */
    public static float linearProgress(boolean show, long now, long began, long durationNs) {
        if (durationNs <= 0L || began < 0) return show ? 1f : 0f;
        float t = Math.min(1f, (float) (now - began) / (float) durationNs);
        return show ? t : 1f - t;
    }

    /**
     * 这一帧是否要继续等（被优先级/熄屏/旋转/系统托管暂停时，时间轴整体后移）。
     *
     * @param began 第一帧的时间戳（-1 表示还没开始）
     * @param lastFrame 上一帧时间戳（-1 表示还没开始）
     * @return 返回新的 began：暂停时 began += now - lastFrame，让恢复后接着走
     */
    public static long pausedBegan(long now, long began, long lastFrame, boolean paused) {
        if (!paused) return began;
        if (began >= 0 && lastFrame >= 0) return began + (now - lastFrame);
        return began;
    }
}
