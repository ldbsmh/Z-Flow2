package io.relimus.zflow.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.os.Build
import android.os.IBinder
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.ui.floating.FloatingActivity
import io.relimus.zflow.utils.PermissionGate
import io.relimus.zflow.utils.cast

/**
 * 侧边栏的前台服务保活模式。
 *
 * 悬浮按钮 / 应用选择浮层的全部逻辑已移至 [FloatingWindowController]，
 * 本类只负责：前台通知、Service 生命周期、以及启动时校验侧边栏
 * 已打开且保活模式确实是前台服务。侧边栏关闭时不保活、不用前台
 * 服务，核心功能不依赖本服务。
 */
class ForegroundService : Service(),
    SharedPreferences.OnSharedPreferenceChangeListener {

    private lateinit var sp: SharedPreferences
    private var floatingController: FloatingWindowController? = null

    override fun onCreate() {
        super.onCreate()

        sp = getSharedPreferences(ZFlow.APP_SETTINGS_NAME, MODE_PRIVATE)
        sp.registerOnSharedPreferenceChangeListener(this)

        if (!shouldKeepAlive()) {
            // 侧边栏关闭或不是前台服务模式：不保活，关闭自己。
            // onStartCommand 仍会被调用并完成 startForeground 义务后 stopSelf。
            isRunning = false
            stopSelf()
            return
        }

        isRunning = true
        floatingController = FloatingWindowController(this).also { it.attach() }
    }

    override fun onBind(intent: Intent): IBinder? = null

    /** 是否应保活：侧边栏已打开且保活模式为前台服务。 */
    private fun shouldKeepAlive(): Boolean =
        PermissionGate.shouldRunForegroundKeepAlive(
            sidebarEnabled = sp.getBoolean("show_floating", false),
            foregroundMode = sp.getInt("service_type", KeepAliveService.SERVICE_TYPE) ==
                SERVICE_TYPE,
        )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!shouldKeepAlive()) {
            // startForegroundService 已发出时必须履行 startForeground 义务，
            // 否则系统按未及时前台化处理；履行后立即停掉，不留常驻通知。
            startForegroundWithNotification()
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundWithNotification()
        return START_STICKY
    }

    private fun startForegroundWithNotification() {
        val notificationManager = getSystemService(NOTIFICATION_SERVICE).cast<NotificationManager>()
        val notificationIntent = Intent(this, FloatingActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this, 0, notificationIntent, PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(this.applicationContext, CHANNEL_ID)

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.foreground_notification_name),
            NotificationManager.IMPORTANCE_LOW
        )
        notificationManager.createNotificationChannel(channel)

        builder.setContentIntent(pendingIntent)
            .setLargeIcon(BitmapFactory.decodeResource(resources, R.mipmap.ic_launcher))
            .setContentTitle(getString(R.string.foreground_notification_title))
            .setContentText(getString(R.string.foreground_notification_text))
            .setSmallIcon(R.drawable.tile_icon)
            .setWhen(System.currentTimeMillis())
        val notification = builder.build()
        notification.flags = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(3, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(3, notification)
        }
    }

    override fun onDestroy() {
        isRunning = false
        floatingController?.detach()
        floatingController = null
        runCatching { sp.unregisterOnSharedPreferenceChangeListener(this) }
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences, key: String?) {
        // 关闭侧边栏或切换保活模式后立即停止保活，常驻通知随服务销毁移除；
        // 其余悬浮窗 key 由 FloatingWindowController 自行监听。
        if ((key == "show_floating" || key == "service_type") && !shouldKeepAlive()) {
            stopSelf()
        }
    }

    companion object {
        private const val TAG = "ForegroundService"
        private const val CHANNEL_ID = "CHANNEL_ID_SUNSHINE_FREEFORM_FOREGROUND"
        const val SERVICE_TYPE = 1

        @Volatile
        var isRunning = false
            private set
    }
}
