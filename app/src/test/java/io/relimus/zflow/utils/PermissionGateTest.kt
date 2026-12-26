package io.relimus.zflow.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionGateTest {

    @Test
    fun sidebarOffDoesNotRequireAccessibility() {
        // 首次安装默认状态：侧边栏关、无障碍保活模式、未授权无障碍，
        // 仍可进主界面（默认不索要无障碍）。
        assertFalse(
            PermissionGate.accessibilityRequired(
                sidebarEnabled = false,
                accessibilityMode = true,
            )
        )
        assertTrue(
            PermissionGate.canProceed(
                xposedActive = true,
                overlayGranted = true,
                accessibilityEnabled = false,
                accessibilityRequired = PermissionGate.accessibilityRequired(
                    sidebarEnabled = false,
                    accessibilityMode = true,
                ),
            )
        )
    }

    @Test
    fun sidebarOnAccessibilityModeBlocksWhenDisabled() {
        assertTrue(
            PermissionGate.accessibilityRequired(
                sidebarEnabled = true,
                accessibilityMode = true,
            )
        )
        assertFalse(
            PermissionGate.canProceed(
                xposedActive = true,
                overlayGranted = true,
                accessibilityEnabled = false,
                accessibilityRequired = true,
            )
        )
        assertTrue(
            PermissionGate.canProceed(
                xposedActive = true,
                overlayGranted = true,
                accessibilityEnabled = true,
                accessibilityRequired = true,
            )
        )
    }

    @Test
    fun foregroundServiceModeDoesNotRequireAccessibility() {
        assertFalse(
            PermissionGate.accessibilityRequired(
                sidebarEnabled = true,
                accessibilityMode = false,
            )
        )
        assertTrue(
            PermissionGate.canProceed(
                xposedActive = true,
                overlayGranted = true,
                accessibilityEnabled = false,
                accessibilityRequired = false,
            )
        )
    }

    @Test
    fun keepAliveOnlyRunsWhenSidebarOn() {
        assertFalse(
            PermissionGate.shouldRunAccessibilityKeepAlive(
                sidebarEnabled = false,
                accessibilityMode = true,
            )
        )
        assertTrue(
            PermissionGate.shouldRunAccessibilityKeepAlive(
                sidebarEnabled = true,
                accessibilityMode = true,
            )
        )
        assertFalse(
            PermissionGate.shouldRunAccessibilityKeepAlive(
                sidebarEnabled = true,
                accessibilityMode = false,
            )
        )
        assertFalse(
            PermissionGate.shouldRunForegroundKeepAlive(
                sidebarEnabled = false,
                foregroundMode = true,
            )
        )
        assertTrue(
            PermissionGate.shouldRunForegroundKeepAlive(
                sidebarEnabled = true,
                foregroundMode = true,
            )
        )
        assertFalse(
            PermissionGate.shouldRunForegroundKeepAlive(
                sidebarEnabled = true,
                foregroundMode = false,
            )
        )
    }

    @Test
    fun xposedAndOverlayStillRequired() {
        assertFalse(
            PermissionGate.canProceed(
                xposedActive = false,
                overlayGranted = true,
                accessibilityEnabled = true,
                accessibilityRequired = true,
            )
        )
        assertFalse(
            PermissionGate.canProceed(
                xposedActive = true,
                overlayGranted = false,
                accessibilityEnabled = true,
                accessibilityRequired = false,
            )
        )
    }
}
