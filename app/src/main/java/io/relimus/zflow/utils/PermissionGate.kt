package io.relimus.zflow.utils

/**
 * 权限页放行判定的纯逻辑。
 *
 * 旧实现只看 Xposed + 悬浮窗，完全忽略无障碍状态：默认的无障碍保活模式下
 * 没开无障碍也能放行进主界面，悬浮球随后静默不工作。
 * 但前台服务模式本就不需要无障碍，不能一刀切拦截，故由调用方传入
 * [accessibilityRequired]（当前服务类型是否依赖无障碍）。
 */
object PermissionGate {

    fun canProceed(
        xposedActive: Boolean,
        overlayGranted: Boolean,
        accessibilityEnabled: Boolean,
        accessibilityRequired: Boolean,
    ): Boolean =
        xposedActive && overlayGranted && (!accessibilityRequired || accessibilityEnabled)
}
