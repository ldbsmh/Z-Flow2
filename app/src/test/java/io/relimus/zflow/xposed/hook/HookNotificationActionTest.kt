package io.relimus.zflow.xposed.hook

import android.app.Notification
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知点击改道资格的纯判定用例，与上游 NativeComplements
 * NotificationWindowTest 的 contentLaunch / backgroundTarget 两组对应。
 */
class HookNotificationActionTest {

    private fun contentLaunch(
        flags: Int = 0,
        category: String? = null,
        hasFullScreenIntent: Boolean = false,
        pendingIsActivity: Boolean = true,
        pendingIsContentIntent: Boolean = true,
    ): Boolean = HookNotificationAction.contentLaunch(
        flags = flags,
        category = category,
        hasFullScreenIntent = hasFullScreenIntent,
        pendingIsActivity = pendingIsActivity,
        pendingIsContentIntent = pendingIsContentIntent,
    )

    @Test fun onlyOriginalActivityContentLaunchIsEligible() {
        assertTrue(contentLaunch())
        // 动作按钮的 PendingIntent 不是 contentIntent，不改道
        assertFalse(contentLaunch(pendingIsContentIntent = false))
        // 广播/服务型 contentIntent 不改道
        assertFalse(contentLaunch(pendingIsActivity = false))
    }

    @Test fun summaryCallAlarmAndFullscreenKeepNativeHandling() {
        assertFalse(contentLaunch(flags = Notification.FLAG_GROUP_SUMMARY))
        assertFalse(contentLaunch(category = Notification.CATEGORY_CALL))
        assertFalse(contentLaunch(category = Notification.CATEGORY_ALARM))
        assertFalse(contentLaunch(hasFullScreenIntent = true))
        // 普通分类不受影响
        assertTrue(contentLaunch(category = Notification.CATEGORY_MESSAGE))
    }

    @Test fun foregroundNotificationsKeepNativeNavigation() {
        assertFalse(HookNotificationAction.backgroundTarget("example.chat", "example.chat"))
        assertTrue(HookNotificationAction.backgroundTarget("example.chat", "example.browser"))
        assertFalse(HookNotificationAction.backgroundTarget("example.chat", null))
        assertFalse(HookNotificationAction.backgroundTarget(null, "example.chat"))
    }
}
