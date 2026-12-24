package io.relimus.zflow.utils

import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/**
 * 应用安装状态三态。
 *
 * 只有 [NOT_INSTALLED] 是「确证未安装」，可以据此删除收藏；
 * [UNKNOWN] 表示查不出来（用户锁定/暂停、PM 瞬时异常、无权限等），
 * 必须保守保留，绝不能当未安装处理——旧实现把所有异常都吞成 false，
 * 工作资料一锁定就会把收藏永久删掉。
 */
enum class InstallState {
    INSTALLED,
    NOT_INSTALLED,
    UNKNOWN,
}

/**
 * @author sunshine
 * @date 2021/3/22
 * 包相关辅助函数
 */
object PackageUtils {

    /** UserHandle.PER_USER_RANGE，uid / 该值即 userId。 */
    private const val PER_USER_RANGE = 100000

    /** 当前进程所属 userId（纯计算，uid 可注入以便单测）。 */
    fun userIdOfUid(uid: Int): Int = uid / PER_USER_RANGE

    fun currentUserId(): Int = userIdOfUid(Process.myUid())

    /**
     * 异常分类（纯逻辑）：只有 NameNotFoundException 是确证未安装，
     * 其余（SecurityException、DeadObjectException 等）一律 UNKNOWN。
     */
    fun stateForError(isNameNotFound: Boolean): InstallState =
        if (isNameNotFound) InstallState.NOT_INSTALLED else InstallState.UNKNOWN

    /** 是否可以据此状态删除收藏：仅确证未安装时。 */
    fun shouldRemoveFavorite(state: InstallState): Boolean =
        state == InstallState.NOT_INSTALLED

    /**
     * 从 userId 解析 [UserHandle]，解析不到返回 null（调用方应按 UNKNOWN 保守处理）。
     *
     * map 里缺失时只在目标就是当前用户时回退 [Process.myUserHandle]：
     * 拿当前用户去查别的用户的应用，查不到不等于那个用户下未安装，
     * 若据此删收藏正是跨用户误删的来源。
     */
    fun resolveUserHandle(userHandleMap: Map<Int, UserHandle>, userId: Int): UserHandle? =
        userHandleMap[userId]
            ?: Process.myUserHandle().takeIf { currentUserId() == userId }

    /** 当前用户下该包的安装状态。注意 PackageManager 只能查当前用户。 */
    fun installState(packageName: String, packageManager: PackageManager): InstallState {
        return try {
            packageManager.getApplicationInfo(packageName, 0)
            InstallState.INSTALLED
        } catch (e: PackageManager.NameNotFoundException) {
            stateForError(isNameNotFound = true)
        } catch (_: Exception) {
            stateForError(isNameNotFound = false)
        }
    }

    /**
     * 指定用户下该包的安装状态。
     *
     * 传入 [userManager] 时先查用户状态：未解锁（凭据加密存储未解密）或
     * 处于 quiet mode（工作资料暂停）的用户，其应用本来就不可见，
     * 此时查不到绝不等于未安装，直接返回 [InstallState.UNKNOWN]。
     */
    fun installStateWithUserId(
        packageName: String,
        launcherApps: LauncherApps,
        userHandle: UserHandle,
        userManager: UserManager? = null,
    ): InstallState {
        if (userManager != null) {
            val unavailable = try {
                !userManager.isUserUnlocked(userHandle) ||
                    userManager.isQuietModeEnabled(userHandle)
            } catch (_: Exception) {
                // 连用户状态都查不了，更不能判定未安装。
                return InstallState.UNKNOWN
            }
            if (unavailable) return InstallState.UNKNOWN
        }
        return try {
            launcherApps.getApplicationInfo(packageName, 0, userHandle)
            InstallState.INSTALLED
        } catch (e: PackageManager.NameNotFoundException) {
            stateForError(isNameNotFound = true)
        } catch (_: Exception) {
            // SecurityException 等：无权访问该用户/用户已锁定，按未知处理。
            stateForError(isNameNotFound = false)
        }
    }

    /**
     * 判断当前用户是否安装了这个应用。
     * 保守语义：只有确证未安装才返回 false，查不出来（UNKNOWN）返回 true，
     * 这样旧调用方 `if (!hasInstall...) 删除收藏` 不会误删。
     */
    fun hasInstallThisPackage(packageName: String, packageManager: PackageManager): Boolean =
        installState(packageName, packageManager) != InstallState.NOT_INSTALLED

    /**
     * 判断某个用户是否安装了这个应用，保守语义同上。
     * 注意：[userHandle] 必须是目标用户本人的 handle；
     * 拿不到时应走 [resolveUserHandle] 并在 null 时按未知保留，
     * 不要拿主用户的 handle 冒充。
     */
    fun hasInstallThisPackageWithUserId(
        packageName: String,
        launcherApps: LauncherApps,
        userHandle: UserHandle,
    ): Boolean =
        installStateWithUserId(packageName, launcherApps, userHandle) != InstallState.NOT_INSTALLED
}
