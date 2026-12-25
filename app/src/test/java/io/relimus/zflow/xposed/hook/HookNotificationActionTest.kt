package io.relimus.zflow.xposed.hook

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.StatusBarNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    /**
     * 冷缓存与确实关闭必须分开报：SystemUI 冷启动后开关/名单未预热时
     * 点击走原生是暂时的（预热后恢复），日志里要能一眼区分。
     */
    @Test fun coldCacheIsReportedSeparatelyFromDisabled() {
        fun ready(
            switchState: Boolean?,
            listState: Boolean?,
            interactive: Boolean?,
            keyguardLocked: Boolean?,
        ): String? = HookNotificationAction.readyReason(
            switchState, listState, interactive, keyguardLocked,
        )
        assertNull(ready(true, true, true, false))
        assertEquals("switch-cold", ready(null, true, true, false))
        assertEquals("switch-off", ready(false, true, true, false))
        assertEquals("list-cold", ready(true, null, true, false))
        assertEquals("not-in-list", ready(true, false, true, false))
        assertEquals("screen-off", ready(true, true, false, null))
        assertEquals("keyguard-locked", ready(true, true, true, true))
        // 开关冷时名单状态照样已读（判定不短路、两份缓存都预热），
        // 原因只报排在前面的开关冷。
        assertEquals("switch-cold", ready(null, null, true, false))
    }

    // ---- 兜底扫描的假合成 lambda：字段名故意与上游布局不同 ----

    class FakeEntry {
        @JvmField var mSbn: StatusBarNotification? = null
    }

    class FakeEntryRenamed {
        @JvmField var notice: StatusBarNotification? = null
    }

    class FakeEntryAmbiguous {
        @JvmField var first: StatusBarNotification? = null
        @JvmField var second: StatusBarNotification? = null
    }

    class FakeAdapter

    class FakeRunner {
        @JvmField var animate: Boolean = false
        @JvmField var pending: PendingIntent? = null
        @JvmField var entry: FakeEntry? = null
        fun run() {}
    }

    class FakeRunnerTwin {
        @JvmField var entry: FakeEntry? = null
        @JvmField var pending: PendingIntent? = null
        @JvmField var animate: Boolean = false
        fun run() {}
    }

    class FakeRunnerNoAnimate {
        @JvmField var entry: FakeEntry? = null
        @JvmField var pending: PendingIntent? = null
        fun run() {}
    }

    class FakeSender {
        @JvmField var display: Int = 0
        @JvmField var fill: Intent? = null
        @JvmField var pending: PendingIntent? = null
        @JvmField var entry: FakeEntry? = null
        fun startPendingIntent(adapter: FakeAdapter): Int = 0
    }

    @Test fun fallbackScanSelectsUniqueTypeCombination() {
        val runner = HookNotificationAction.selectClickAdapter(
            listOf(FakeSender::class.java, FakeRunnerNoAnimate::class.java, FakeRunner::class.java),
            FakeEntry::class.java,
            runner = true,
            remoteAnimationAdapter = FakeAdapter::class.java,
        )
        assertEquals(FakeRunner::class.java, runner?.type)
        assertEquals("entry", runner?.entry?.name)
        assertEquals("pending", runner?.pending?.name)
        assertEquals("animate", runner?.animate?.name)

        val sender = HookNotificationAction.selectClickAdapter(
            listOf(FakeRunner::class.java, FakeSender::class.java),
            FakeEntry::class.java,
            runner = false,
            remoteAnimationAdapter = FakeAdapter::class.java,
        )
        assertEquals(FakeSender::class.java, sender?.type)
        assertEquals("fill", sender?.fill?.name)
        assertEquals("display", sender?.display?.name)
    }

    @Test fun fallbackScanRefusesAmbiguousOrMissing() {
        // 两个都吻合时宁可不装，也不猜错目标。
        assertNull(
            HookNotificationAction.selectClickAdapter(
                listOf(FakeRunner::class.java, FakeRunnerTwin::class.java),
                FakeEntry::class.java,
                runner = true,
                remoteAnimationAdapter = FakeAdapter::class.java,
            )
        )
        assertNull(
            HookNotificationAction.selectClickAdapter(
                listOf(FakeRunnerNoAnimate::class.java),
                FakeEntry::class.java,
                runner = true,
                remoteAnimationAdapter = FakeAdapter::class.java,
            )
        )
        assertNull(
            HookNotificationAction.selectClickAdapter(
                emptyList(),
                FakeEntry::class.java,
                runner = true,
                remoteAnimationAdapter = FakeAdapter::class.java,
            )
        )
    }

    @Test fun sbnFieldSelectionPrefersKnownNameThenUniqueType() {
        assertEquals("mSbn", HookNotificationAction.selectSbnField(FakeEntry::class.java)?.name)
        assertEquals(
            "notice",
            HookNotificationAction.selectSbnField(FakeEntryRenamed::class.java)?.name,
        )
        assertNull(HookNotificationAction.selectSbnField(FakeEntryAmbiguous::class.java))
    }
}
