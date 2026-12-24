package io.relimus.zflow.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModuleStatusTest {

    @Test
    fun engineReplyIsStrongestSignal() {
        assertEquals(
            ModuleStatus.State.ENGINE_CONNECTED,
            ModuleStatus.resolve(false, ModuleStatus.ProbeOutcome.Replied(preflightReady = true)),
        )
        assertEquals(
            ModuleStatus.State.ENGINE_CONNECTED,
            ModuleStatus.resolve(true, ModuleStatus.ProbeOutcome.Replied(preflightReady = true)),
        )
        assertEquals(
            ModuleStatus.State.ENGINE_NOT_READY,
            ModuleStatus.resolve(true, ModuleStatus.ProbeOutcome.Replied(preflightReady = false)),
        )
    }

    @Test
    fun selfSignalAloneDoesNotClaimEngineConnected() {
        assertEquals(
            ModuleStatus.State.XPOSED_ACTIVE,
            ModuleStatus.resolve(true, ModuleStatus.ProbeOutcome.Pending),
        )
        assertEquals(
            ModuleStatus.State.XPOSED_ACTIVE,
            ModuleStatus.resolve(true, ModuleStatus.ProbeOutcome.TimedOut),
        )
    }

    @Test
    fun noSignalIsCheckingThenInactive() {
        assertEquals(
            ModuleStatus.State.CHECKING,
            ModuleStatus.resolve(false, ModuleStatus.ProbeOutcome.Pending),
        )
        assertEquals(
            ModuleStatus.State.INACTIVE,
            ModuleStatus.resolve(false, ModuleStatus.ProbeOutcome.TimedOut),
        )
    }

    @Test
    fun onlyRealSignalsCountAsActive() {
        assertTrue(ModuleStatus.isModuleActive(ModuleStatus.State.ENGINE_CONNECTED))
        assertTrue(ModuleStatus.isModuleActive(ModuleStatus.State.ENGINE_NOT_READY))
        assertTrue(ModuleStatus.isModuleActive(ModuleStatus.State.XPOSED_ACTIVE))
        assertFalse(ModuleStatus.isModuleActive(ModuleStatus.State.CHECKING))
        assertFalse(ModuleStatus.isModuleActive(ModuleStatus.State.INACTIVE))
    }
}
