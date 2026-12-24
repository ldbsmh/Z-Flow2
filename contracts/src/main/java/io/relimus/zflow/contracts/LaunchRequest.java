package io.relimus.zflow.contracts;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 一次开窗请求的值。
 *
 * 只带「开哪个、以什么形态、在哪用户、接管哪张卡片」这些事实；
 * Android 对象（PendingIntent、Intent、Context）不进入契约，由适配层各自持有。
 */
public final class LaunchRequest {

    /** 请求来源，只用于诊断与去重解释，不参与鉴权。 */
    public enum Source {
        POPUP, RECENT_SWIPE, NOTIFICATION, RADIAL, SIDEBAR, TILE, OPEN_API, UNKNOWN;

        public static Source of(String value) {
            if (value == null) return UNKNOWN;
            switch (value) {
                case "popup": return POPUP;
                case "recent_swipe": return RECENT_SWIPE;
                case "notification": return NOTIFICATION;
                case "radial": return RADIAL;
                case "sidebar": return SIDEBAR;
                case "tile": return TILE;
                case "open_api": return OPEN_API;
                default: return UNKNOWN;
            }
        }
    }

    private final String packageName;
    private final int userId;
    private final int taskId;
    private final boolean mini;
    private final boolean notification;
    private final Source source;

    private LaunchRequest(String packageName, int userId, int taskId, boolean mini,
            boolean notification, Source source) {
        this.packageName = packageName;
        this.userId = userId;
        this.taskId = taskId;
        this.mini = mini;
        this.notification = notification;
        this.source = source == null ? Source.UNKNOWN : source;
    }

    /** 以包名打开（taskId=-1 表示当前前台任务）。 */
    public static LaunchRequest app(String packageName, int userId, int taskId, boolean mini, Source source) {
        return new LaunchRequest(packageName, userId, taskId, mini, false, source);
    }

    /** 通过通知的启动凭据打开（保留着陆页），此时不指定任务。 */
    public static LaunchRequest notification(String packageName, int userId, Source source) {
        return new LaunchRequest(packageName, userId, -1, false, true, source);
    }

    public String getPackageName() { return packageName; }
    public int getUserId() { return userId; }
    public int getTaskId() { return taskId; }
    public boolean isMini() { return mini; }
    public boolean isNotification() { return notification; }
    public Source getSource() { return source; }

    /**
     * 合法包名：点分标识符，每段以字母开头、其余为字母/数字/下划线。
     * 单段（如系统包 "android"）也合法，与现有调用兼容；空段、首尾点、
     * 数字开头、连字符/斜杠/空白等注入形状一律拒绝。
     */
    private static final Pattern PACKAGE_NAME =
            Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*");

    /** 值合法性：包名是合法点分标识符且长度 <= 256、用户非负、任务号 >= -1。 */
    public boolean isValid() {
        return packageName != null && packageName.length() <= 256
                && PACKAGE_NAME.matcher(packageName).matches()
                && userId >= 0 && taskId >= -1;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof LaunchRequest)) return false;
        LaunchRequest other = (LaunchRequest) o;
        return userId == other.userId && taskId == other.taskId && mini == other.mini
                && notification == other.notification
                && Objects.equals(packageName, other.packageName) && source == other.source;
    }

    @Override
    public int hashCode() {
        return Objects.hash(packageName, userId, taskId, mini, notification, source);
    }

    @Override
    public String toString() {
        return "LaunchRequest{" + packageName + " user=" + userId + " task=" + taskId
                + (mini ? " mini" : "") + (notification ? " notification" : "")
                + " source=" + source + '}';
    }
}
