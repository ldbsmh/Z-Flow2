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
        assertEquals(100, EngineKeys.DOCK_STYLE_DEFAULT);
        assertEquals(28, EngineKeys.DOCK_STYLE_MIN);
        assertEquals(100, EngineKeys.DOCK_STYLE_MAX);
    }

    @Test
    public void keysAreUniqueAndCamelCase() {
        String[] keys = {EngineKeys.AUTO_MINIMIZE_ON_OPEN, EngineKeys.END_ON_CLOSE,
                EngineKeys.KEEP_EDGE_AWAKE, EngineKeys.DOUBLE_CLOSE, EngineKeys.HIDE_RECENTS,
                EngineKeys.LANDSCAPE_SHARE_WINDOW, EngineKeys.DOCK_STYLE};
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String key : keys) {
            assertTrue("重复键：" + key, seen.add(key));
            assertTrue("键应是 camelCase：" + key, Character.isLowerCase(key.charAt(0)));
        }
    }
}
