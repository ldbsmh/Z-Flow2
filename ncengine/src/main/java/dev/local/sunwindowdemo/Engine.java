package dev.local.sunwindowdemo;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import io.relimus.zflow.contracts.LaunchRequest;
import io.relimus.zflow.contracts.OpenResult;
import io.relimus.zflow.contracts.WindowBackend;

/**
 * 小窗后端的 Android 适配器，对宿主（Z-Flow）实现 {@link WindowBackend}。
 *
 * 宿主只能通过 {@link WindowBackend#submit(LaunchRequest)} 拿到 {@link OpenResult}；
 * PendingIntent、Intent、Context 等 Android 对象留在本类与 {@link Wire} 里，不进入契约。
 *
 * 结果语义停留在「协议层」，不凭空补证据：
 * - 广播发出即已提交，但协议 16 的回执通道不在宿主进程，因此返回 {@link OpenResult#SUBMITTED}，
 *   不声称窗口已经出现或可交互；
 * - 参数非法或发广播前抛异常返回 {@link OpenResult#REJECTED}，调用方可以安全退回原生；
 * - 通知的启动凭据是单次派发，提交过程中抛异常时无法确认是否已用到它，返回
 *   {@link OpenResult#FAILED_AFTER_DISPATCH}，调用方不得重发。
 */
public final class Engine implements WindowBackend {

    /** 宿主持有的单例；{@link Context} 只用于构造广播，不保存。 */
    public static final Engine INSTANCE = new Engine();

    /** 测试可直接构造；生产走 {@link #INSTANCE}。 */
    public Engine() {}

    /** 通知路径的启动凭据与填充 Intent；由调用方（app 的 Provider 适配）持有。 */
    public static final class NotificationLaunch {
        public final PendingIntent launch;
        public final Intent fill;

        public NotificationLaunch(PendingIntent launch, Intent fill) {
            this.launch = launch;
            this.fill = fill;
        }
    }

    /**
     * 记住「当前这次通知点击」的启动凭据，供紧接着的 {@link #submit(LaunchRequest)} 使用。
     *
     * 之所以不用静态字段跨请求保存：请求来自单线程队列，prepare 与 dispatch 紧邻，
     * 这里只是把 Android 对象从契约里隔离出来的一步桥接；用完即清。
     */
    private final ThreadLocal<NotificationLaunch> pendingLaunch = new ThreadLocal<>();

    public void prepareNotification(NotificationLaunch launch) {
        if (launch == null) pendingLaunch.remove();
        else pendingLaunch.set(launch);
    }

    public void clearNotification() {
        pendingLaunch.remove();
    }

    public NotificationLaunch takeNotification() {
        NotificationLaunch launch = pendingLaunch.get();
        pendingLaunch.remove();
        return launch;
    }

    @Override
    public OpenResult submit(LaunchRequest request) {
        return submit(null, request);
    }

    /**
     * 宿主侧入口：提交一次开窗请求。
     *
     * @param context 宿主 Context（仅用于发出广播；null 时按拒绝处理）
     */
    public OpenResult submit(Context context, LaunchRequest request) {
        NotificationLaunch launch = takeNotification();
        if (request == null || !request.isValid()) {
            clearNotification();
            return OpenResult.REJECTED;
        }
        if (request.isNotification()) {
            if (launch == null || launch.launch == null) {
                clearNotification();
                return OpenResult.REJECTED;
            }
            return openNotification(context, request, launch);
        }
        clearNotification();
        return openApp(context, request);
    }

    private OpenResult openApp(Context context, LaunchRequest request) {
        if (context == null) return OpenResult.UNAVAILABLE;
        try {
            Wire.openApp(context, request.getPackageName(), request.getTaskId(), true, request.isMini(),
                request.getUserId());
            return OpenResult.SUBMITTED;
        } catch (RuntimeException error) {
            // 广播尚未发出即失败：确认未派发，调用方允许走原生路径。
            return OpenResult.REJECTED;
        }
    }

    private OpenResult openNotification(Context context, LaunchRequest request, NotificationLaunch launch) {
        if (context == null) return OpenResult.UNAVAILABLE;
        try {
            Wire.openNotification(context, request.getPackageName(), launch.launch, launch.fill, null);
            return OpenResult.SUBMITTED;
        } catch (RuntimeException | LinkageError error) {
            // PendingIntent 的派发是单次动作，抛异常时无法确认是否已经用到它。
            return OpenResult.FAILED_AFTER_DISPATCH;
        }
    }

    /**
     * 宿主改写了引擎原生偏好（本应用 `corner` 偏好）后，通知 SystemUI 宿主重新拉取快照。
     *
     * 接收方是 SystemUI 里注册的运行时接收器（上游 `BackBridge.PACKAGE`），显式广播
     * 必须定向到 com.android.systemui 才投得进去；接收方再按发送方 UID 校验必须是本应用。
     * 带 share identity 是为了让接收方读到发送方身份。
     */
    public static void notifySettingsChanged(Context context) {
        context.sendBroadcast(new Intent(ConfigProvider.CHANGED).setPackage("com.android.systemui"),
            null, android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
}
