package dev.local.sunwindowdemo;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;

@Implements(android.os.Binder.class)
public class ConfigProviderUidShadow extends org.robolectric.shadows.ShadowBinder {
    private static int callingUid;

    public static void callingUid(int uid) {
        callingUid = uid;
    }

    @Implementation
    protected static int getCallingUid() {
        return callingUid;
    }

    @Implementation
    protected static long clearCallingIdentity() {
        return 0;
    }

    @Implementation
    protected static void restoreCallingIdentity(long identity) {}
}
