package dev.local.sunwindowdemo;

import android.content.Context;
import android.content.SharedPreferences;

import io.relimus.zflow.contracts.EngineKeys;
import org.junit.Test;

import static org.junit.Assert.*;

/** HostSettings 必须与 Config 的 8 个键一一对应（镜像默认值以 Config 为准）。 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE)
public class HostSettingsTest {

    private static final class FakeContext extends android.content.ContextWrapper {
        final SharedPreferences prefs;

        FakeContext() {
            super(org.robolectric.RuntimeEnvironment.getApplication());
            prefs = super.getSharedPreferences("host-settings-test", Context.MODE_PRIVATE);
            prefs.edit().clear().commit();
        }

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
        assertTrue("dockIconShape 默认开", settings.dockIconShape());
        assertEquals("dockStyle 默认 100", 100, settings.dockStyle());
    }

    @Test
    public void configKeysComeFromEngineKeys() {
        FakeContext context = new FakeContext();
        context.prefs.edit().putBoolean(EngineKeys.AUTO_MINIMIZE_ON_OPEN, false).commit();
        assertFalse(new HostSettings(new Config(context)).autoMinimizeOnOpen());
        context.prefs.edit().putBoolean(EngineKeys.DOCK_ICON_SHAPE, false).commit();
        assertFalse(new HostSettings(new Config(context)).dockIconShape());
        context.prefs.edit().putInt(EngineKeys.DOCK_STYLE, 64).commit();
        assertEquals(64, new HostSettings(new Config(context)).dockStyle());
    }

    @Test
    public void mirroredValuesAreReadBack() {
        FakeContext context = new FakeContext();
        context.prefs.edit().putBoolean("autoMinimizeOnOpen", false)
            .putBoolean("endOnClose", true).putBoolean("keepEdgeAwake", true)
            .putBoolean("doubleClose", true).putBoolean("hideRecents", true)
            .putBoolean("landscapeShareWindow", false)
            .putBoolean("dockIconShape", false).putInt("dockStyle", 28).commit();

        HostSettings settings = new HostSettings(new Config(context));
        assertFalse(settings.autoMinimizeOnOpen());
        assertTrue(settings.endOnClose());
        assertTrue(settings.keepEdgeAwake());
        assertTrue(settings.doubleClose());
        assertTrue(settings.hideRecents());
        assertFalse(settings.landscapeShareWindow());
        assertFalse(settings.dockIconShape());
        assertEquals(28, settings.dockStyle());
    }

    @Test
    public void dockStyleIsClamped() {
        FakeContext context = new FakeContext();
        context.prefs.edit().putInt("dockStyle", 999).commit();
        assertEquals("超过上限钳制到 100", 100, new HostSettings(new Config(context)).dockStyle());
        context.prefs.edit().putInt("dockStyle", 1).commit();
        assertEquals("低于下限钳制到 28", 28, new HostSettings(new Config(context)).dockStyle());
    }
}
