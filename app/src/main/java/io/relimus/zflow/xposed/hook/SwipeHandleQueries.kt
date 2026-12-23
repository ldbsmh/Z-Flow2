package io.relimus.zflow.xposed.hook

import android.os.Build
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.utils.cast

/**
 * 从被 hook 的 Launcher 对象上读值的反射助手：上滑进度、运行中任务、任务号。
 *
 * 从 HookSwipeGesture 搬出（原 113 行）。只做「读」，不做决定；
 * 读不到时的兜底（0f / null / -1）与原实现一致。
 */
internal object SwipeHandleQueries {

    fun readProgress(
        handler: Any
    ): Float {
        val currentShift =
            ObjectUtil.getObjectUntilSuperclass(
                handler,
                "mCurrentShift"
            ) ?: return 0f

        return ObjectUtil.getObject(
            currentShift,
            "value"
        ).cast()
    }

    fun getRunningTask(
        handler: Any
    ): Any? {
        val recentsView =
            ObjectUtil.getObjectUntilSuperclass(
                handler,
                "mRecentsView"
            ) ?: return null

        val taskView =
            XposedHelpers.callMethod(
                recentsView,
                "getRunningTaskView"
            ) ?: return null

        return if (
            Build.VERSION.SDK_INT >
            Build.VERSION_CODES.TIRAMISU
        ) {
            val containers =
                XposedHelpers.callMethod(
                    taskView,
                    "getTaskContainers"
                ) ?: return null

            val container =
                XposedHelpers.callMethod(
                    containers,
                    "get",
                    0
                ) ?: return null

            XposedHelpers.callMethod(
                container,
                "getTask"
            )
        } else {
            XposedHelpers.callMethod(
                taskView,
                "getTask"
            )
        }
    }

    fun resolveTaskId(
        task: Any,
        key: Any
    ): Int {
        val fromTask =
            try {
                XposedHelpers.getIntField(
                    task,
                    "taskId"
                )
            } catch (_: Throwable) {
                -1
            }

        if (fromTask > 0) {
            return fromTask
        }

        val fromKeyId =
            try {
                XposedHelpers.getIntField(
                    key,
                    "id"
                )
            } catch (_: Throwable) {
                -1
            }

        if (fromKeyId > 0) {
            return fromKeyId
        }

        return try {
            XposedHelpers.getIntField(
                key,
                "taskId"
            )
        } catch (_: Throwable) {
            -1
        }
    }
}
