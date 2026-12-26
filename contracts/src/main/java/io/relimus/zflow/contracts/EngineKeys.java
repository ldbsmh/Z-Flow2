package io.relimus.zflow.contracts;

/**
 * 引擎设置键与默认值的唯一来源。
 *
 * app 的 `WindowEngineSettings`（把 app_settings 镜像到 `corner` 偏好）与
 * ncengine 的 `Config`（读取 `corner` 偏好）都必须用这里的常量，避免两边默认值各写一份。
 */
public final class EngineKeys {
    private EngineKeys() {}

    /** 开新窗时把上一个默认窗收成迷你窗；关掉则直接关闭。 */
    public static final String AUTO_MINIMIZE_ON_OPEN = "autoMinimizeOnOpen";
    public static final boolean AUTO_MINIMIZE_ON_OPEN_DEFAULT = true;

    /** 关掉应用的最后一个窗口时 force-stop 该应用。 */
    public static final String END_ON_CLOSE = "endOnClose";
    public static final boolean END_ON_CLOSE_DEFAULT = false;

    /** 贴边迷你窗保活应用进程。 */
    public static final String KEEP_EDGE_AWAKE = "keepEdgeAwake";
    public static final boolean KEEP_EDGE_AWAKE_DEFAULT = false;

    /** 双击空白处才关闭（默认单击）。 */
    public static final String DOUBLE_CLOSE = "doubleClose";
    public static final boolean DOUBLE_CLOSE_DEFAULT = false;

    /** 小窗任务不进最近任务。 */
    public static final String HIDE_RECENTS = "hideRecents";
    public static final boolean HIDE_RECENTS_DEFAULT = false;

    /** 横屏下分享目标以窗口打开。 */
    public static final String LANDSCAPE_SHARE_WINDOW = "landscapeShareWindow";
    public static final boolean LANDSCAPE_SHARE_WINDOW_DEFAULT = true;

    /** 贴边把手是否跟随桌面图标形状；关闭时恢复白色圆角底衬。 */
    public static final String DOCK_ICON_SHAPE = "dockIconShape";
    public static final boolean DOCK_ICON_SHAPE_DEFAULT = true;

    /** 桌面提供的图标蒙版（100×100 SVG 路径），不属于用户可编辑的窗口参数。 */
    public static final String DOCK_ICON_MASK = "dockIconMask";
    public static final String CIRCLE_MASK = "circle";

    /** 贴边把手露出比例（百分比，28..100）。 */
    public static final String DOCK_STYLE = "dockStyle";
    public static final int DOCK_STYLE_DEFAULT = 100;
    public static final int DOCK_STYLE_MIN = 28;
    public static final int DOCK_STYLE_MAX = 100;
}
