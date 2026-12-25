package io.relimus.zflow.broadcast

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.ResultReceiver
import android.util.Log
import io.relimus.zflow.contracts.OpenResult
import io.relimus.zflow.security.BroadcastAuth
import io.relimus.zflow.service.FreeformRequestHandler

/** Request construction/validation only. FreeformRequestReceiver is the sole registered receiver. */
class StartFreeformReceiver private constructor() {
    companion object {
        private const val TAG = "StartFreeformReceiver"
        const val TARGET_PACKAGE = "io.relimus.zflow"
        const val ACTION_START = "io.relimus.zflow.start_freeform"
        /** Compatibility metadata only; public strings are NOT authentication. */
        const val EXTRA_SENDER = "io.relimus.zflow.extra.sender"
        const val EXTRA_TOKEN = BroadcastAuth.TOKEN
        const val EXTRA_PACKAGE_NAME = "packageName"
        const val EXTRA_ACTIVITY_NAME = "activityName"
        const val EXTRA_USER_ID = "userId"
        const val EXTRA_MINI_MODE = "mini_mode"
        const val EXTRA_SOURCE = "source"
        /** 被上滑卡片的 taskId；多任务卡片上滑时引擎直接接管该任务。 */
        const val EXTRA_TASK_ID = "task_id"
        /** 通知的 content PendingIntent，用于保留原始着陆页。 */
        const val EXTRA_PENDING_INTENT = "notification_content_intent"
        /** 原生通知点击的 fill-in Intent，上游 launchFillIn 同款透传。 */
        const val EXTRA_FILL_IN = "notification_fill_in"
        /** 结果回执通道，对齐上游 Wire.openNotification 的 openReply。 */
        const val EXTRA_REPLY = "notification_reply"
        /** 回执 Bundle 里 OpenResult 枚举名；superseded/dispatched 键与上游回执同名。 */
        const val EXTRA_RESULT = "result"
        const val SOURCE_POPUP = "popup"
        const val SOURCE_RECENT_SWIPE = "recent_swipe"
        const val SOURCE_NOTIFICATION = "notification"

        /** 底角轮盘选中应用。 */
        const val SOURCE_RADIAL = "radial"

        /** Context must belong to the actual hook host. Fetch failure throws; never send unauthenticated. */
        fun newIntent(
            context: Context,
            packageName: String? = null,
            activityName: String? = null,
            userId: Int = 0,
            miniMode: Boolean = false,
            taskId: Int = -1,
            source: String = ""
        ): Intent = Intent(ACTION_START).apply {
            component = ComponentName(TARGET_PACKAGE, FreeformRequestReceiver::class.java.name)
            setPackage(TARGET_PACKAGE)
            putExtra(EXTRA_SENDER, TARGET_PACKAGE)
            if (packageName != null) putExtra(EXTRA_PACKAGE_NAME, packageName)
            if (activityName != null) putExtra(EXTRA_ACTIVITY_NAME, activityName)
            putExtra(EXTRA_USER_ID, userId)
            putExtra(EXTRA_MINI_MODE, miniMode)
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_SOURCE, source)
            BroadcastAuth.attach(context, this)
        }

        /**
         * 提交结果语义见 FreeformRequestHandler.enqueueFromBroadcast：
         * SUBMITTED 时最终结果经 intent 里的回执通道恰好送达一次；
         * 其余结果未派发，由接收器按返回值立即回执，通知点击据此补发原生。
         * 鉴权/格式拒绝同样回 REJECTED——上游 Wire 抛错时回 reply(0) 走原生，
         * 这里不能把点击吞掉。回执只是结果码，不泄露任何状态细节。
         */
        fun dispatch(context: Context, intent: Intent, onComplete: (() -> Unit)? = null): OpenResult {
            try {
                if (intent.action != ACTION_START || intent.component !=
                    ComponentName(TARGET_PACKAGE, FreeformRequestReceiver::class.java.name)) {
                    return OpenResult.REJECTED
                }
                val appContext = context.applicationContext ?: context
                if (!BroadcastAuth.verify(appContext, intent)) return OpenResult.REJECTED
                validateTypes(intent)
                val packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME)
                val activityName = intent.getStringExtra(EXTRA_ACTIVITY_NAME)
                require(packageName == null || (packageName.isNotBlank() && packageName.length <= 256))
                require(activityName == null || (activityName.isNotBlank() && activityName.length <= 1024))
                var target = Intent()
                if (packageName != null && activityName != null) {
                    target.component = ComponentName(packageName, activityName)
                }
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { inner ->
                    require(inner.component != null)
                    target = Intent().setComponent(inner.component)
                }
                require(target.component != null || packageName != null)
                require(packageName == null || target.component == null || target.component!!.packageName == packageName)
                val userId = intent.getIntExtra(EXTRA_USER_ID, 0)
                val taskId = intent.getIntExtra(EXTRA_TASK_ID, -1)
                val source = intent.getStringExtra(EXTRA_SOURCE).orEmpty()
                require(userId >= 0 && taskId >= -1)
                require(source.length <= 64)
                Log.i(
                    "ZFlowMini",
                    "received pkg=$packageName taskId=$taskId userId=$userId " +
                        "mini=${intent.getBooleanExtra(EXTRA_MINI_MODE, false)} source=$source"
                )
                return FreeformRequestHandler.enqueueFromBroadcast(
                    context = appContext, target = target, packageName = packageName,
                    userId = userId, taskId = taskId,
                    miniMode = intent.getBooleanExtra(EXTRA_MINI_MODE, false),
                    pendingIntent = intent.getParcelableExtra(EXTRA_PENDING_INTENT, PendingIntent::class.java),
                    source = source,
                    onComplete = onComplete,
                    fillIn = intent.getParcelableExtra(EXTRA_FILL_IN, Intent::class.java),
                    onResult = { result -> sendReply(replyOf(intent), result) },
                )
            } catch (_: RuntimeException) {
                // Includes malformed parcels, type mismatches and failed auth/PM/key access.
                // Do not log attacker-controlled extras or capability contents.
                Log.w(TAG, "Rejected malformed or unavailable-auth freeform request")
                Log.w("ZFlowMini", "rejected: malformed or auth/PM failure")
                return OpenResult.REJECTED
            }
        }

        /** 从请求里安全取出回执通道；类型不对/损坏一律当没有，不抛异常。 */
        fun replyOf(intent: Intent): ResultReceiver? = runCatching {
            intent.getParcelableExtra(EXTRA_REPLY, ResultReceiver::class.java)
        }.getOrNull()

        /** 送达一次结果回执；code=1 表示已处理，与上游 onReceiveResult 约定一致。 */
        fun sendReply(reply: ResultReceiver?, result: OpenResult) {
            if (reply == null) return
            runCatching {
                reply.send(
                    if (result == OpenResult.HANDLED) 1 else 0,
                    Bundle().apply {
                        putString(EXTRA_RESULT, result.name)
                        putBoolean("superseded", result == OpenResult.SUPERSEDED)
                        putBoolean("dispatched", result.dispatched())
                    },
                )
            }
        }

        @Suppress("DEPRECATION")
        private fun validateTypes(intent: Intent) {
            val extras = intent.extras ?: throw IllegalArgumentException("Missing extras")
            val strings = setOf(EXTRA_PACKAGE_NAME, EXTRA_ACTIVITY_NAME, EXTRA_SOURCE, EXTRA_SENDER, EXTRA_TOKEN)
            val ints = setOf(EXTRA_USER_ID, EXTRA_TASK_ID, BroadcastAuth.UID)
            for (key in extras.keySet()) {
                val value = extras.get(key)
                when (key) {
                    in strings -> require(value is String)
                    in ints -> require(value is Int)
                    EXTRA_MINI_MODE -> require(value is Boolean)
                    Intent.EXTRA_INTENT -> require(value is Intent)
                    Intent.EXTRA_COMPONENT_NAME -> require(value is ComponentName)
                    EXTRA_PENDING_INTENT -> require(value is PendingIntent)
                    EXTRA_FILL_IN -> require(value is Intent)
                    EXTRA_REPLY -> require(value is ResultReceiver)
                }
            }
        }
    }
}
