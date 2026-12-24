package io.relimus.zflow.providers

import android.os.Binder
import android.os.Bundle
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.relimus.zflow.core.UidPolicy

/**
 * 跨进程调用的身份校验工具。
 *
 * 背景：本模块的 Provider 必须被 launcher / SystemUI / 被 hook 的应用进程读取，
 * 这些进程的 UID 各不相同，无法用单一的 `android:permission` 表达，
 * 也不能简单地 exported=false。这里的策略是：
 *  1. 单包查询只允许受信宿主（SystemUI/系统桌面）或查询自身包名的进程，
 *     防止任意应用逐项探测重建名单；完整名单另做 UID 校验；
 *  2. 写方法只允许本应用、system_server、root 发起；
 *  3. 失败时返回带错误标记的 Bundle，调用方可区分“未授权”和“没有配置”。
 */
internal object ProviderAccess {

    private const val TAG = "ProviderAccess"

    fun callingUid(): Int = Binder.getCallingUid()

    /** 写方法（修改配置）的入口校验。被 hook 的第三方进程只能读，不能写。 */
    fun allowWrite(provider: String, method: String): Boolean {
        val uid = callingUid()
        val allowed = UidPolicy.allowWrite(uid, Process.myUid())
        if (!allowed) {
            Log.w(TAG, "$provider: rejected write '$method' from uid=$uid")
        }
        return allowed
    }

    /** Bulk lists are private to settings/system consumers, unlike per-app lookups. */
    fun allowBulkRead(context: android.content.Context, allowSystemUi: Boolean = false): Boolean {
        val uid = callingUid()
        val callerIsSystemUi = runCatching {
            context.packageManager.getPackagesForUid(uid)
                ?.contains("com.android.systemui") == true
        }.getOrDefault(false)
        return UidPolicy.allowBulkRead(uid, Process.myUid(), allowSystemUi, callerIsSystemUi)
    }


    private val LAUNCHER_PACKAGES = setOf(
        "com.android.launcher3",
        "com.google.android.apps.nexuslauncher",
    )
    private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

    /** 包名必须是系统应用才算数：普通应用抢注 launcher3 包名不能冒充桌面。 */
    fun isSystemPackage(context: Context, packageName: String): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(packageName, 0)
        info.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

    private fun callerPackages(context: Context, uid: Int): Set<String> = runCatching {
        context.packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
    }.getOrDefault(emptySet())

    private fun defaultHomePackage(context: Context): String? = runCatching {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        context.packageManager
            .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }.getOrNull()

    /**
     * 受信读取方：本应用 / system / root / SystemUI（系统包）/
     * 受支持 Launcher（系统包）/ 当前默认桌面（系统包）。
     * RemoteSettings 的调用方都在 Launcher/SystemUI 进程，靠这条放行。
     */
    fun allowTrustedReader(context: Context): Boolean {
        val uid = callingUid()
        if (uid < 0) return false
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID || uid == Process.ROOT_UID) return true
        val packages = callerPackages(context, uid)
        if (packages.isEmpty()) return false
        if (SYSTEM_UI_PACKAGE in packages && isSystemPackage(context, SYSTEM_UI_PACKAGE)) return true
        if (packages.any { it in LAUNCHER_PACKAGES && isSystemPackage(context, it) }) return true
        val home = defaultHomePackage(context)
        return home != null && home in packages && isSystemPackage(context, home)
    }

    /**
     * 单包查询：受信宿主可查任意包；普通应用只能查自己（包名属于调用方 UID，
     * 且 userId 与 UID 推导的用户一致），不能枚举别人的名单状态。
     */
    fun allowSingleQuery(context: Context, packageName: String, userId: Int = 0): Boolean {
        if (allowTrustedReader(context)) return true
        val uid = callingUid()
        if (uid < 0 || userId != uid / 100_000) return false
        return packageName in callerPackages(context, uid)
    }

    // ---- 按 UID 固定窗口限流：exported Provider 不能被任意应用打满 ----
    private const val RATE_LIMIT_PER_SECOND = 50
    private val rateLock = Any()
    private val rateWindows = HashMap<Int, LongArray>() // uid -> [windowStartMs, count]

    /** 超限返回 false，调用方回 [denied]。本应用/system/root 不限流。 */
    fun allowRate(): Boolean {
        val uid = callingUid()
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID || uid == Process.ROOT_UID) return true
        val now = SystemClock.uptimeMillis()
        synchronized(rateLock) {
            if (rateWindows.size > 512) {
                rateWindows.entries.removeAll { now - it.value[0] >= 1_000 }
            }
            val window = rateWindows.getOrPut(uid) { longArrayOf(now, 0) }
            if (now - window[0] >= 1_000) {
                window[0] = now
                window[1] = 0
            }
            window[1]++
            return window[1] <= RATE_LIMIT_PER_SECOND
        }
    }

    /** 统一的失败返回：调用方必须检查 [EXTRA_DENIED]，不能把失败当成“无配置”。 */
    fun denied(reason: String): Bundle = Bundle().apply {
        putBoolean(EXTRA_DENIED, true)
        putString(EXTRA_REASON, reason)
    }

    /** 调用方用来判断返回的 Bundle 是“失败”还是“真的没配置”。 */
    fun isDenied(bundle: Bundle?): Boolean =
        bundle != null && bundle.getBoolean(EXTRA_DENIED, false)

    const val EXTRA_DENIED = "denied"
    const val EXTRA_REASON = "reason"
}

/** 包名基本校验，避免把任意字符串当成配置 key 写进 SharedPreferences。 */
internal fun isValidPackageName(packageName: String?): Boolean {
    if (packageName.isNullOrEmpty() || packageName.length > 200) return false
    return packageName.split('.').all { part ->
        part.isNotEmpty() &&
                part.first().isLetter() &&
                part.all { it.isLetterOrDigit() || it == '_' }
    }
}
