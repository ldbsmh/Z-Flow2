package io.relimus.zflow.utils

/**
 * 权限页放行与侧边栏保活判定的纯逻辑。
 *
 * 无障碍与前台服务都只是侧边栏的保活方式：核心 Hook 跑在
 * SystemUI / Launcher / system_server，请求接收器是静态声明可冷启动，
 * Provider 查询可唤醒进程。因此侧边栏关闭时两者都不需要，
 * 默认不索要无障碍；只有用户打开侧边栏且选择无障碍保活时，
 * 无障碍才成为必需项。
 */
object PermissionGate {

    /** 无障碍是否必需：侧边栏已打开且保活模式为无障碍时才必需。 */
    fun accessibilityRequired(
        sidebarEnabled: Boolean,
        accessibilityMode: Boolean,
    ): Boolean = sidebarEnabled && accessibilityMode

    /** 是否应运行无障碍保活（挂侧边栏与保活层）。 */
    fun shouldRunAccessibilityKeepAlive(
        sidebarEnabled: Boolean,
        accessibilityMode: Boolean,
    ): Boolean = sidebarEnabled && accessibilityMode

    /** 是否应运行前台服务保活。 */
    fun shouldRunForegroundKeepAlive(
        sidebarEnabled: Boolean,
        foregroundMode: Boolean,
    ): Boolean = sidebarEnabled && foregroundMode

    fun canProceed(
        xposedActive: Boolean,
        overlayGranted: Boolean,
        accessibilityEnabled: Boolean,
        accessibilityRequired: Boolean,
    ): Boolean =
        xposedActive && overlayGranted && (!accessibilityRequired || accessibilityEnabled)
}
