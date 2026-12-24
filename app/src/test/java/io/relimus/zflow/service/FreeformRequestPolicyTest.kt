package io.relimus.zflow.service

import io.relimus.zflow.service.FreeformRequestPolicy.ActivityVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeformRequestPolicyTest {

    // ---- Activity 落点裁决 ----

    @Test fun launcherActivityAccepted() {
        assertEquals(
            ActivityVerdict.ACCEPT,
            FreeformRequestPolicy.activityVerdict(
                requestedActivity = "com.example.MainActivity",
                launcherActivity = "com.example.MainActivity",
                taskId = -1,
                isNotification = false,
            )
        )
    }

    @Test fun nonLauncherActivityWithoutTaskRejected() {
        // 后端只能按包名打开启动 Activity；指定其它 Activity 必须明确拒绝，
        // 不能静默落到启动页还报成功。
        assertEquals(
            ActivityVerdict.REJECT,
            FreeformRequestPolicy.activityVerdict(
                requestedActivity = "com.example.DetailActivity",
                launcherActivity = "com.example.MainActivity",
                taskId = -1,
                isNotification = false,
            )
        )
    }

    @Test fun nonLauncherActivityWithTaskAccepted() {
        // 指定 task 时后端接管既有任务，Activity 只是任务顶部描述。
        assertEquals(
            ActivityVerdict.ACCEPT,
            FreeformRequestPolicy.activityVerdict(
                requestedActivity = "com.example.DetailActivity",
                launcherActivity = "com.example.MainActivity",
                taskId = 42,
                isNotification = false,
            )
        )
    }

    @Test fun notificationActivityAcceptedRegardless() {
        // 通知落点由 PendingIntent 决定。
        assertEquals(
            ActivityVerdict.ACCEPT,
            FreeformRequestPolicy.activityVerdict(
                requestedActivity = "com.example.DetailActivity",
                launcherActivity = "com.example.MainActivity",
                taskId = -1,
                isNotification = true,
            )
        )
    }

    @Test fun unspecifiedActivityAccepted() {
        assertEquals(
            ActivityVerdict.ACCEPT,
            FreeformRequestPolicy.activityVerdict(null, "com.example.MainActivity", -1, false)
        )
        assertEquals(
            ActivityVerdict.ACCEPT,
            FreeformRequestPolicy.activityVerdict("", "com.example.MainActivity", -1, false)
        )
    }

    @Test fun unresolvedLauncherIsUnverifiedNotRejected() {
        // 工作资料等场景解析不到启动 Activity 时不能误杀，但要与已核实区分以便记日志。
        assertEquals(
            ActivityVerdict.ACCEPT_UNVERIFIED,
            FreeformRequestPolicy.activityVerdict("com.example.MainActivity", null, -1, false)
        )
        assertEquals(
            ActivityVerdict.ACCEPT_UNVERIFIED,
            FreeformRequestPolicy.activityVerdict("com.example.MainActivity", "", -1, false)
        )
    }

    // ---- 通知请求与 taskId/miniMode 冲突 ----

    @Test fun notificationWithTaskOrMiniConflicts() {
        assertTrue(FreeformRequestPolicy.notificationConflict(true, taskId = 7, miniMode = false))
        assertTrue(FreeformRequestPolicy.notificationConflict(true, taskId = -1, miniMode = true))
        assertTrue(FreeformRequestPolicy.notificationConflict(true, taskId = 7, miniMode = true))
    }

    @Test fun plainNotificationAndAppRequestsDoNotConflict() {
        assertFalse(FreeformRequestPolicy.notificationConflict(true, taskId = -1, miniMode = false))
        assertFalse(FreeformRequestPolicy.notificationConflict(false, taskId = 7, miniMode = true))
        assertFalse(FreeformRequestPolicy.notificationConflict(false, taskId = -1, miniMode = false))
    }
}
