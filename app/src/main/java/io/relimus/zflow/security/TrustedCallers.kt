package io.relimus.zflow.security

import android.content.Context
import io.relimus.zflow.app.ZFlow

/**
 * 受信任外部调用者白名单：允许普通第三方应用（如手势工具、自动化工具）通过
 * [RequestAuthProvider] 领取小窗启动能力 token。
 *
 * - 名单存 (packageName|userId)，存在应用进程私有的 SharedPreferences 里；除 Z-Flow 自身进程外
 *   无人可读，因此不需要跨进程 Provider 同步。
 * - 校验时把 Binder UID 反查回当前包名再比对（[isWhitelisted]），不信任广播或
 *   extras 里的任何可伪造字段。包名被卸载后 UID 即使被系统回收给新应用，新包名
 *   不在名单内，也不会继承信任。
 * - 与 [CapabilityPolicy] 的区别：那份是"内核 UID 即身份"的静态信任判定，
 *   这份是用户在设置页显式授予的动态授权。
 */
object TrustedCallers {

    private const val PREF_KEY = "trusted_external_callers"

    /** UI 用：只看包名集合（忽略 userId 维度）。 */
    fun read(context: Context): Set<String> = readEntries(context)
        .map { it.substringBefore('|') }
        .toSet()

    /** 存储原样条目，格式 packageName|userId。 */
    fun readEntries(context: Context): Set<String> = parse(
        prefs(context).getString(PREF_KEY, null)
    )

    fun isWhitelisted(context: Context, uid: Int): Boolean {
        if (uid < 0) return false
        val whitelist = readEntries(context)
        if (whitelist.isEmpty()) return false
        // userId 由 UID 推导：工作资料/分身里的同名应用不再共享主用户授权。
        val userId = uid / 100_000
        val packages = context.packageManager.getPackagesForUid(uid) ?: return false
        return packages.any { "$it|$userId" in whitelist }
    }

    fun add(context: Context, packageName: String, userId: Int = 0) =
        write(context) { it + entryOf(packageName, userId) }

    fun remove(context: Context, packageName: String, userId: Int = 0) =
        write(context) { it - entryOf(packageName, userId) }

    fun replace(context: Context, packages: Collection<String>) = write(context) {
        parse(serialize(packages))
    }

    fun clear(context: Context) = write(context) { emptySet() }

    internal fun entryOf(packageName: String, userId: Int): String =
        "${packageName.trim()}|$userId"

    /**
     * 解析存储条目。旧格式只有包名（无 |userId），迁移为 userId=0，
     * 与旧行为一致（旧授权本来就只在主用户设置页授予）。
     */
    internal fun parse(serialized: String?): Set<String> = serialized
        ?.split('\n')
        ?.map(String::trim)
        ?.filter(String::isNotBlank)
        ?.map { line ->
            val sep = line.lastIndexOf('|')
            val userId = if (sep > 0) line.substring(sep + 1).toIntOrNull() else null
            if (userId != null && userId >= 0) entryOf(line.substring(0, sep), userId)
            else if (sep > 0) entryOf(line.substring(0, sep), 0)
            else entryOf(line, 0)
        }
        ?.toSet()
        ?: emptySet()

    internal fun serialize(values: Collection<String>): String =
        parse(values.joinToString("\n")).joinToString("\n")

    private val writeLock = Any()

    private fun write(context: Context, mutate: (Set<String>) -> Set<String>) {
        // 读-改-写加锁 + commit 同步落盘：撤销不能被并发写带回，
        // 也不能因为 apply 异步落盘在重启后复活。
        synchronized(writeLock) {
            prefs(context).edit()
                .putString(PREF_KEY, serialize(mutate(readEntries(context))))
                .commit()
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)
}
