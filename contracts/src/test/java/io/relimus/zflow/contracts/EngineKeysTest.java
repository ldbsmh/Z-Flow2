package io.relimus.zflow.contracts;

import org.junit.Test;

import static org.junit.Assert.*;

/** 键与默认值是单一来源：任何一边改了默认值，这里先红。 */
public class EngineKeysTest {

    @Test
    public void defaultsAreStable() {
        assertTrue(EngineKeys.AUTO_MINIMIZE_ON_OPEN_DEFAULT);
        assertFalse(EngineKeys.END_ON_CLOSE_DEFAULT);
        assertFalse(EngineKeys.KEEP_EDGE_AWAKE_DEFAULT);
        assertFalse(EngineKeys.DOUBLE_CLOSE_DEFAULT);
        assertFalse(EngineKeys.HIDE_RECENTS_DEFAULT);
        assertTrue(EngineKeys.LANDSCAPE_SHARE_WINDOW_DEFAULT);
        assertTrue(EngineKeys.DOCK_ICON_SHAPE_DEFAULT);
        assertEquals(100, EngineKeys.DOCK_STYLE_DEFAULT);
        assertEquals(28, EngineKeys.DOCK_STYLE_MIN);
        assertEquals(100, EngineKeys.DOCK_STYLE_MAX);
    }

    /** 每个键的完整字面量钉死：改名（含大小写）即红，防止已持久化偏好被静默孤立。 */
    @Test
    public void keyLiteralsArePinned() {
        assertEquals("autoMinimizeOnOpen", EngineKeys.AUTO_MINIMIZE_ON_OPEN);
        assertEquals("endOnClose", EngineKeys.END_ON_CLOSE);
        assertEquals("keepEdgeAwake", EngineKeys.KEEP_EDGE_AWAKE);
        assertEquals("doubleClose", EngineKeys.DOUBLE_CLOSE);
        assertEquals("hideRecents", EngineKeys.HIDE_RECENTS);
        assertEquals("landscapeShareWindow", EngineKeys.LANDSCAPE_SHARE_WINDOW);
        assertEquals("dockIconShape", EngineKeys.DOCK_ICON_SHAPE);
        assertEquals("dockIconMask", EngineKeys.DOCK_ICON_MASK);
        assertEquals("dockStyle", EngineKeys.DOCK_STYLE);
    }

    @Test
    public void keysAreUniqueAndCamelCase() {
        String[] keys = {EngineKeys.AUTO_MINIMIZE_ON_OPEN, EngineKeys.END_ON_CLOSE,
                EngineKeys.KEEP_EDGE_AWAKE, EngineKeys.DOUBLE_CLOSE, EngineKeys.HIDE_RECENTS,
                EngineKeys.LANDSCAPE_SHARE_WINDOW, EngineKeys.DOCK_ICON_SHAPE, EngineKeys.DOCK_ICON_MASK,
                EngineKeys.DOCK_STYLE};
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String key : keys) {
            assertTrue("重复键：" + key, seen.add(key));
            assertTrue("键应是 camelCase：" + key, Character.isLowerCase(key.charAt(0)));
        }
    }
}
