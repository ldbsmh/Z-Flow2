package dev.local.sunwindowdemo;

import android.content.ContentProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;

import io.relimus.zflow.contracts.EngineKeys;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

/** 系统桌面只能单向提交经过校验的图标蒙版。 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE,shadows=ConfigProviderUidShadow.class)
public class ConfigProviderTest {

    private static class ProviderContext extends android.content.ContextWrapper {
        final SharedPreferences prefs;
        ProviderContext(Context base) {
            super(base);
            prefs = super.getSharedPreferences("corner", Context.MODE_PRIVATE);
            prefs.edit().clear().commit();
        }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
        @Override public String getPackageName() { return "io.relimus.zflow"; }
        @Override public void sendBroadcast(Intent intent, String permission, android.os.Bundle options) {}
    }

    private static ResolveInfo homeInfo(String packageName, int uid, int flags) {
        ResolveInfo info = new ResolveInfo();
        info.activityInfo = new android.content.pm.ActivityInfo();
        info.activityInfo.applicationInfo = new ApplicationInfo();
        info.activityInfo.applicationInfo.packageName = packageName;
        info.activityInfo.applicationInfo.uid = uid;
        info.activityInfo.applicationInfo.flags = flags;
        return info;
    }

    private static ConfigProvider provider(ProviderContext context) {
        ConfigProvider provider = Robolectric.buildContentProvider(ConfigProvider.class).create().get();
        ReflectionHelpers.setField(ContentProvider.class, provider, "mContext", context);
        return provider;
    }

    private static void registerHome(int homeUid, String packageName, int flags) {
        ResolveInfo home = homeInfo(packageName, homeUid, flags);
        home.activityInfo.name = packageName + ".HomeActivity";
        home.activityInfo.packageName = packageName;
        home.activityInfo.applicationInfo.className = packageName + ".HomeApplication";
        Intent filter = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        var shadow = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication().getPackageManager());
        shadow.addActivityIfNotPresent(new android.content.ComponentName(packageName, home.activityInfo.name));
        shadow.setResolveInfosForIntent(filter, java.util.Collections.emptyList());
        shadow.addResolveInfoForIntent(filter, home);
    }

    private static ProviderContext homeContext(int homeUid, String packageName, int flags) {
        registerHome(homeUid, packageName, flags);
        ProviderContext context = new ProviderContext(RuntimeEnvironment.getApplication());
        ConfigProviderUidShadow.callingUid(homeUid);
        return context;
    }

    @Test public void defaultHomeCanWriteOnlyItsValidatedMask() {
        int homeUid = RuntimeEnvironment.getApplication().getApplicationInfo().uid;
        ProviderContext context = homeContext(homeUid, "com.google.android.apps.nexuslauncher",
                ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP);
        ConfigProvider provider = provider(context);

        provider.call(EngineKeys.DOCK_ICON_MASK, EngineKeys.CIRCLE_MASK, null);
        assertEquals(EngineKeys.CIRCLE_MASK, context.prefs.getString(EngineKeys.DOCK_ICON_MASK, null));
        assertThrows(IllegalArgumentException.class,
                () -> provider.call(EngineKeys.DOCK_ICON_MASK, "<bad>", null));
        assertThrows(IllegalArgumentException.class,
                () -> provider.call(EngineKeys.DOCK_ICON_MASK, EngineKeys.CIRCLE_MASK, new android.os.Bundle()));
        assertEquals("read 返回完整快照", "circle",
                provider.call("read", null, null).getString(EngineKeys.DOCK_ICON_MASK));
    }

    @Test public void nonHomeAndUntrustedHomeCannotWriteMask() {
        int homeUid = RuntimeEnvironment.getApplication().getApplicationInfo().uid;
        ProviderContext context = homeContext(homeUid, "com.google.android.apps.nexuslauncher", ApplicationInfo.FLAG_SYSTEM);
        ConfigProvider provider = provider(context);
        ConfigProviderUidShadow.callingUid(homeUid + 1);
        assertTrue("非默认桌面", homeUid != RuntimeEnvironment.getApplication().getApplicationInfo().uid + 1);
        assertThrows(SecurityException.class,
                () -> provider.call(EngineKeys.DOCK_ICON_MASK, EngineKeys.CIRCLE_MASK, null));
        assertNull(context.prefs.getString(EngineKeys.DOCK_ICON_MASK, null));

        ProviderContext trustedPkg = homeContext(homeUid, "com.third.party.launcher", ApplicationInfo.FLAG_SYSTEM);
        assertThrows(SecurityException.class,
                () -> provider(trustedPkg).call(EngineKeys.DOCK_ICON_MASK, EngineKeys.CIRCLE_MASK, null));
        assertNull(trustedPkg.prefs.getString(EngineKeys.DOCK_ICON_MASK, null));
    }
}
