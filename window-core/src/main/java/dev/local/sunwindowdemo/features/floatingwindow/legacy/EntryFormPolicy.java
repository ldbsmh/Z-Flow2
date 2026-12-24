package dev.local.sunwindowdemo;

/**
 * 打开请求（mini 标记）的入场形态决策：新会话一律按 normal 完整入场，
 * mini 只是入场完成后的落点，绝不「出生即迷你」。
 *
 * <p>真机证据：多任务卡片拖到右上角（mini=true、指定 taskId）出生即迷你时，
 * activity 在 settleAsMini 摘焦点后易被原生暂停，横屏转回竖屏后不重绘、
 * 黑屏，三轮绘制恢复兜底都救不回来；桌面长按（mini=false）走 normal
 * 入场（cover、setWindowingMode、moveToFront、ensureActivitiesVisible、
 * resumeFocusedTasksTopActivities，入场收尾 focusExpanded 原生焦点 resume）
 * 则无黑屏。所以卡片触发改走长按那条入场序列：几何/cover/焦点/resume
 * 与 mini=false 完全一致，入场完成（completeEntryInput/focusExpanded 之后）
 * 再经 entryControl 挂起的 MINI 指令 transition 到迷你最终形态
 * （与用户手动收成迷你窗、与上游 NativeComplements 的 landing=mini 一致）。
 *
 * <p>已有会话（retained）没有入场问题：presentExisting 呈现后直接
 * queueMini，不需要先 normal 入场一遍。
 */
public final class EntryFormPolicy {

    private EntryFormPolicy() {}

    public enum Plan {
        /** mini=false：normal 入场并停在 normal（长按路径，不变）。 */
        NORMAL,
        /** mini=true 的新会话：normal 完整入场，入场完成后落 mini。 */
        NORMAL_THEN_MINI,
        /** mini=true 的已有会话：呈现后直接 queueMini。 */
        RETAINED_MINI
    }

    public static Plan plan(boolean miniRequested, boolean retainedSession) {
        if (!miniRequested) return Plan.NORMAL;
        return retainedSession ? Plan.RETAINED_MINI : Plan.NORMAL_THEN_MINI;
    }

    /** 新会话入场期间的形态：永远 normal，mini 请求也不例外。 */
    public static String entryFrame(Plan plan) {
        return "normal";
    }

    /** 入场/呈现完成后是否还要落到迷你形态。 */
    public static boolean landsMini(Plan plan) {
        return plan != Plan.NORMAL;
    }

    /** 是否把 MINI 指令挂到 entryControl，等 completeEntryInput 后执行。 */
    public static boolean deferMiniToEntryControl(Plan plan) {
        return plan == Plan.NORMAL_THEN_MINI;
    }

    /** 是否呈现后立刻 queueMini（已有会话，无入场序列要等）。 */
    public static boolean queueMiniImmediately(Plan plan) {
        return plan == Plan.RETAINED_MINI;
    }
}
