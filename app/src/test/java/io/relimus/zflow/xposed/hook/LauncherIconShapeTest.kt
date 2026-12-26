package io.relimus.zflow.xposed.hook

import io.relimus.zflow.contracts.EngineKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherIconShapeTest {
    private class GenericPathShape(val pathString: String)
    private class State(val iconMask: String, val iconShape: Any?, val isCircle: Boolean = false)
    private class ShapeDelegate { class Circle }

    @Test fun customPathWinsAndBuiltInShapesUseIconMask() {
        val custom = "M 0 0 L 100 0 L 50 100 Z"
        val mask = "M0 0H100V100H0Z"
        assertEquals(custom, LauncherIconShape.snapshot(State(mask, GenericPathShape(custom))))
        assertEquals(mask, LauncherIconShape.snapshot(State(mask, GenericPathShape("  "))))
        assertEquals(mask, LauncherIconShape.snapshot(State(mask, Any())))
    }

    @Test fun switchingBackToCirclePublishesAnExplicitReset() {
        assertEquals(EngineKeys.CIRCLE_MASK, LauncherIconShape.snapshot(State("", ShapeDelegate.Circle())))
        assertEquals(EngineKeys.CIRCLE_MASK, LauncherIconShape.snapshot(State("", null, true)))
    }

    @Test fun unsupportedLayoutsDoNotReplaceTheLastGoodPath() {
        assertNull(LauncherIconShape.snapshot(Any()))
        assertNull(LauncherIconShape.snapshot(State(" ", null)))
    }
}
