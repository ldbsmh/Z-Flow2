package io.relimus.zflow.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import dev.local.sunwindowdemo.Engine
import io.relimus.zflow.contracts.*
import io.relimus.zflow.xposed.hook.utils.XLog

/** The host binds its Context once; callers submit through the usable WindowBackend contract. */
class NcWindowBackend private constructor(context: Context) : WindowBackend {
    private val engine = Engine(context)

    fun prepareNotification(request: LaunchRequest, launch: PendingIntent, fill: Intent?) {
        engine.prepareNotification(request, Engine.NotificationLaunch(launch, fill))
    }

    fun discardNotification(request: LaunchRequest) = engine.discardNotification(request)

    override fun open(request: LaunchRequest): OpenHandle {
        val handle = engine.open(request)
        XLog.i("NcWindowBackend: ${request.source} pkg=${request.packageName} task=${request.taskId} mini=${request.isMini} -> ${handle.submissionResult}")
        android.util.Log.i("ZFlowMini", "open pkg=${request.packageName} task=${request.taskId} mini=${request.isMini} result=${handle.submissionResult}")
        handle.whenComplete { result ->
            XLog.i("NcWindowBackend: reply pkg=${request.packageName} result=$result")
        }
        return handle
    }

    override fun close() = engine.close()

    companion object {
        fun bind(context: Context): NcWindowBackend = NcWindowBackend(context)
        fun settings(context: Context): BackendSettings =
            io.relimus.zflow.providers.WindowEngineSettings.snapshot(context)
    }
}
