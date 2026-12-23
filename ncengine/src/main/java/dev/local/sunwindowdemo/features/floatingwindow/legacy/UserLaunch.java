package dev.local.sunwindowdemo;

import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherApps;
import android.os.UserHandle;

/**
 * 按用户解析启动入口并启动。
 *
 * system_server 里的 {@code context} 只能解析主用户；工作资料 / 分身（userId=10、999 等）的
 * Activity 必须走 {@link LauncherApps#getActivityList(String, UserHandle)} 解析，
 * 再用 {@link LauncherApps#startMainActivity} 按用户启动，否则会落到主用户那一份。
 */
final class UserLaunch {

    private UserLaunch() {}

    /** 解析某用户下该包的启动 Activity 组件名。 */
    static android.content.ComponentName resolveComponent(Context context, String pkg, int userId) {
        if (userId == 0) {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
            return launch == null ? null : launch.getComponent();
        }
        try {
            LauncherApps launcher = context.getSystemService(LauncherApps.class);
            if (launcher == null) return null;
            UserHandle user = userHandle(userId);
            for (android.content.pm.LauncherActivityInfo info : launcher.getActivityList(pkg, user)) {
                if (info.getComponentName() != null
                        && info.getComponentName().getPackageName().equals(pkg)) {
                    return info.getComponentName();
                }
            }
        } catch (Exception ignored) {
            // fall through：交给调用方按「没有启动入口」处理
        }
        return null;
    }

    /**
     * 构造 UserHandle：SDK 公开类里没有 `UserHandle.of(int)`（android.jar 里也不暴露），
     * 但系统里的 UserHandle 有 `public UserHandle(int)` 构造器——用反射拿，失败再退到
     * 「从 uid 反查」的方法（`UserHandle.getUserHandleForUid` 只对同用户有效，不适用）。
     */
    private static UserHandle userHandle(int userId) {
        try {
            java.lang.reflect.Constructor<UserHandle> ctor = UserHandle.class.getConstructor(int.class);
            return ctor.newInstance(userId);
        } catch (Throwable ignored) {
            throw new IllegalStateException("无法构造 UserHandle(" + userId + ")");
        }
    }

    /**
     * 以目标用户身份启动该包的启动 Activity；失败抛 IllegalStateException 由上层记 BLOCKED。
     *
     * 两条路：
     * - 主用户（userId=0）：沿用 `context.startActivity` + 可选 `setLaunchTaskId` 的旧路径；
     * - 工作资料 / 分身：`LauncherApps.startMainActivity(component, user, null, options)`，
     *   这是 SDK 公开 API，不需要 `createContextAsUser`（那个在 android.jar 里不暴露）。
     */
    static void start(Context context, String pkg, int userId, ActivityOptions options) {
        if (userId == 0) {
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(pkg);
            if (launch == null) throw new IllegalStateException("没有启动入口");
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle());
            return;
        }
        android.content.ComponentName component = resolveComponent(context, pkg, userId);
        if (component == null) throw new IllegalStateException("没有启动入口");
        LauncherApps launcher = context.getSystemService(LauncherApps.class);
        if (launcher == null) throw new IllegalStateException("LauncherApps 不可用");
        launcher.startMainActivity(component, userHandle(userId), null, options.toBundle());
    }
}
