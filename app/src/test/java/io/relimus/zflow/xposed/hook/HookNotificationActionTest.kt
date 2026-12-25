package io.relimus.zflow.xposed.hook

import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.StatusBarNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import io.relimus.zflow.contracts.OpenResult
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
        // 同包同用户在前台：原生深链
        assertFalse(HookNotificationAction.backgroundTarget("example.chat", 0, "example.chat", 0))
        // 同包分身（另一 userId）在前台：通知应用在后台，允许改道
        assertTrue(HookNotificationAction.backgroundTarget("example.chat", 0, "example.chat", 999))
        assertTrue(HookNotificationAction.backgroundTarget("example.chat", 999, "example.chat", 0))
        assertTrue(HookNotificationAction.backgroundTarget("example.chat", 0, "example.browser", 0))
        // 前台未知 / 同包但前台 userId 读不到：不改道
        assertFalse(HookNotificationAction.backgroundTarget("example.chat", 0, null, -1))
        assertFalse(HookNotificationAction.backgroundTarget("example.chat", 0, "example.chat", -1))
        assertFalse(HookNotificationAction.backgroundTarget(null, 0, "example.chat", 0))
    }

    /**
     * 就绪门构成对齐上游 notificationWindowReady：宿主/后端未就绪、
     * 冷缓存与确实关闭/不在名单、息屏与锁屏必须分开报，日志里一眼定位。
     */
    @Test fun readyGateReportsEachNativeReasonSeparately() {
        fun ready(
            hostReady: Boolean = true,
            backendReady: Boolean = true,
            switchState: Boolean? = true,
            listState: Boolean? = true,
            interactive: Boolean? = true,
            keyguardLocked: Boolean? = false,
        ): String? = HookNotificationAction.readyReason(
            hostReady, backendReady, switchState, listState, interactive, keyguardLocked,
        )
        assertNull(ready())
        assertEquals("host-not-ready", ready(hostReady = false))
        assertEquals("backend-not-ready", ready(backendReady = false))
        assertEquals("switch-cold", ready(switchState = null))
        assertEquals("switch-off", ready(switchState = false))
        assertEquals("list-cold", ready(listState = null))
        assertEquals("not-in-list", ready(listState = false))
        assertEquals("screen-off", ready(interactive = false, keyguardLocked = null))
        assertEquals("keyguard-locked", ready(keyguardLocked = true))
        // 开关冷时名单状态照样已读（判定不短路、两份缓存都预热），
        // 原因只报排在前面的开关冷。
        assertEquals("switch-cold", ready(switchState = null, listState = null))
    }

    /** 前台相同/分身前台/前台未知是三种现场，日志 reason 必须分开。 */
    @Test fun foregroundSameAndUnknownAreReportedSeparately() {
        assertNull(
            HookNotificationAction.foregroundReason("example.chat", 0, "example.browser", 0),
        )
        // 分身 QQ 在前台、主 QQ 通知：可改道（真机 2026-12-25 现场）
        assertNull(
            HookNotificationAction.foregroundReason("example.chat", 0, "example.chat", 999),
        )
        assertEquals(
            "foreground-same",
            HookNotificationAction.foregroundReason("example.chat", 0, "example.chat", 0),
        )
        assertEquals(
            "foreground-same",
            HookNotificationAction.foregroundReason("example.chat", 999, "example.chat", 999),
        )
        assertEquals(
            "foreground-user-unknown",
            HookNotificationAction.foregroundReason("example.chat", 0, "example.chat", -1),
        )
        assertEquals(
            "foreground-unknown",
            HookNotificationAction.foregroundReason("example.chat", 0, null, -1),
        )
    }

    /** 多用户：notice 与 creator 同用户即可（含分身），不一致走原生。 */
    @Test fun noticeAndCreatorMustShareUser() {
        assertNull(HookNotificationAction.userReason(0, 0))
        assertNull(HookNotificationAction.userReason(999, 999))
        assertEquals("creator-user-mismatch", HookNotificationAction.userReason(0, 999))
        assertEquals("creator-user-mismatch", HookNotificationAction.userReason(999, 0))
    }

    /**
     * 回执处置对齐上游：已处理/被替代收手，确认未派发补发原生，
     * 已派发后失败只提示，超时/未知不重发防双开。
     */
    @Test fun replyFallbackMatchesUpstreamDisposition() {
        assertEquals("none", HookNotificationAction.fallbackAction(OpenResult.HANDLED))
        assertEquals("none", HookNotificationAction.fallbackAction(OpenResult.SUPERSEDED))
        assertEquals("native", HookNotificationAction.fallbackAction(OpenResult.REJECTED))
        assertEquals("native", HookNotificationAction.fallbackAction(OpenResult.UNAVAILABLE))
        assertEquals("toast", HookNotificationAction.fallbackAction(OpenResult.FAILED_AFTER_DISPATCH))
        assertEquals("log", HookNotificationAction.fallbackAction(OpenResult.TIMED_OUT))
        assertEquals("log", HookNotificationAction.fallbackAction(OpenResult.UNKNOWN))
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
