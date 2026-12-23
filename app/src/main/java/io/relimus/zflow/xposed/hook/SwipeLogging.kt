package io.relimus.zflow.xposed.hook

import android.os.SystemClock
import de.robv.android.xposed.XposedBridge
import io.relimus.zflow.xposed.hook.HookSwipeConstants.DEBUG_TAG
import io.relimus.zflow.xposed.hook.HookSwipeConstants.MINI_TAG
import java.util.concurrent.atomic.AtomicBoolean

/**
 * HookSwipeGesture 的日志工具（从原文件搬出 5 个函数，约 55 行）。
 *
 * - debugLog / lifecycleLog 受 ENABLE_DIAGNOSTIC_LOGS 控制（默认关），写 LSPosed 日志；
 * - miniLog 常开，写 logcat 的 MINI_TAG（`adb logcat -s ZFlowMini`）；
 * - reportUnavailable 进程内只报一次；identity 用于诊断输出对象身份。
 */
internal object SwipeLogging {

    /** 诊断日志总开关，默认关闭，避免刷屏。 */
    private const val ENABLE_DIAGNOSTIC_LOGS = false

    private val unavailableErrorReported = AtomicBoolean(false)

    fun debugLog(message: String) {
        if (!ENABLE_DIAGNOSTIC_LOGS) {
            return
        }
        XposedBridge.log(
            "[$DEBUG_TAG][${SystemClock.uptimeMillis()}] $message"
        )
    }
    fun lifecycleLog(message: String) {
        if (!ENABLE_DIAGNOSTIC_LOGS) {
            return
        }
        XposedBridge.log("[$DEBUG_TAG][LIFECYCLE] $message")
    }
    fun miniLog(message: String) {
        runCatching { android.util.Log.i(MINI_TAG, message) }
    }
    fun reportUnavailable(
        operation: String,
        throwable: Throwable
    ) {
        if (
            !unavailableErrorReported.compareAndSet(
                false,
                true
            )
        ) {
            return
        }

        XposedBridge.log(
            "[ZFlowSwipe] unavailable at $operation: " +
                "${throwable.javaClass.name}: " +
                throwable.message.orEmpty()
        )

        XposedBridge.log(throwable)
    }
    fun identity(value: Any?): String {
        if (value == null) {
            return "null"
        }

        return buildString {
            append(value.javaClass.name)
            append('@')
            append(
                Integer.toHexString(
                    System.identityHashCode(value)
                )
            )
        }
    }
}
