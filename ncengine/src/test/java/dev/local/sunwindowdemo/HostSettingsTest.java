package dev.local.sunwindowdemo;

import android.content.Context;
import android.content.SharedPreferences;

import io.relimus.zflow.contracts.EngineKeys;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

/** HostSettings 必须与 Config 的 7 个键一一对应（镜像默认值以 Config 为准）。 */
public class HostSettingsTest {

    private static final class FakePrefs implements SharedPreferences {
        final Map<String, Boolean> bools = new HashMap<>();
        final Map<String, Integer> ints = new HashMap<>();

        @Override public boolean getBoolean(String key, boolean def) {
            return bools.getOrDefault(key, def);
        }

        @Override public int getInt(String key, int def) {
            return ints.getOrDefault(key, def);
        }
    }

    private static final class FakeContext extends Context {
        final FakePrefs prefs = new FakePrefs();

        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return prefs;
        }

        @Override public String getPackageName() {
            return "io.relimus.zflow";
        }

        @Override public void sendBroadcast(android.content.Intent intent, String permission, android.os.Bundle options) {}
    }

    @Test
    public void defaultsMatchConfig() {
        HostSettings settings = new HostSettings(new Config(new FakeContext()));
        assertTrue("autoMinimizeOnOpen 默认开", settings.autoMinimizeOnOpen());
        assertFalse("endOnClose 默认关", settings.endOnClose());
        assertFalse("keepEdgeAwake 默认关", settings.keepEdgeAwake());
        assertFalse("doubleClose 默认关", settings.doubleClose());
        assertFalse("hideRecents 默认关", settings.hideRecents());
        assertTrue("landscapeShareWindow 默认开", settings.landscapeShareWindow());
        assertEquals("dockStyle 默认 100", 100, settings.dockStyle());
    }

    @Test
    public void configKeysComeFromEngineKeys() {
        FakeContext context = new FakeContext();
        context.prefs.bools.put(EngineKeys.AUTO_MINIMIZE_ON_OPEN, false);
        assertFalse(new HostSettings(new Config(context)).autoMinimizeOnOpen());
        context.prefs.ints.put(EngineKeys.DOCK_STYLE, 64);
        assertEquals(64, new HostSettings(new Config(context)).dockStyle());
    }

    @Test
    public void mirroredValuesAreReadBack() {
        FakeContext context = new FakeContext();
        context.prefs.bools.put("autoMinimizeOnOpen", false);
        context.prefs.bools.put("endOnClose", true);
        context.prefs.bools.put("keepEdgeAwake", true);
        context.prefs.bools.put("doubleClose", true);
        context.prefs.bools.put("hideRecents", true);
        context.prefs.bools.put("landscapeShareWindow", false);
        context.prefs.ints.put("dockStyle", 28);

        HostSettings settings = new HostSettings(new Config(context));
        assertFalse(settings.autoMinimizeOnOpen());
        assertTrue(settings.endOnClose());
        assertTrue(settings.keepEdgeAwake());
        assertTrue(settings.doubleClose());
        assertTrue(settings.hideRecents());
        assertFalse(settings.landscapeShareWindow());
        assertEquals(28, settings.dockStyle());
    }

    @Test
    public void dockStyleIsClamped() {
        FakeContext context = new FakeContext();
        context.prefs.ints.put("dockStyle", 999);
        assertEquals("超过上限钳制到 100", 100, new HostSettings(new Config(context)).dockStyle());
        context.prefs.ints.put("dockStyle", 1);
        assertEquals("低于下限钳制到 28", 28, new HostSettings(new Config(context)).dockStyle());
    }
}
