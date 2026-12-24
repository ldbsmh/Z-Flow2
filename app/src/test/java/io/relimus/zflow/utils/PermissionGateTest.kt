package io.relimus.zflow.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionGateTest {

    @Test
    fun accessibilityRequiredBlocksWhenDisabled() {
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
