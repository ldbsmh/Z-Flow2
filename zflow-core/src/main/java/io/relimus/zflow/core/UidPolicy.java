package io.relimus.zflow.core;

/** 内核 UID 信任判定：包名、extras 里的字符串都不是 Binder 身份的证据。 */
public final class UidPolicy {
    private UidPolicy() {}

    /**
     * 哪些 UID 属于内核调用方：root、system、本应用、SystemUI、默认桌面。
     * 任何一项为 0 之外的未知值都不能信。
     */
    public static boolean isTrustedUid(int uid, int appUid, Integer systemUiUid, Integer homeUid) {
        if (uid < 0) return false;
        if (uid == 0 || uid == 1000 || (appUid >= 0 && uid == appUid)) return true;
        if (systemUiUid != null && uid == systemUiUid) return true;
        if (homeUid != null && uid == homeUid) return true;
        return false;
    }

    /** 写入类调用只允许 system / root / 本应用。 */
    public static boolean allowWrite(int uid, int appUid) {
        if (uid < 0 || appUid < 0) return false;
        return uid == 0 || uid == 1000 || uid == appUid;
    }

    /**
     * 批量读取：本应用、system、root，或（allowSystemUi 时）SystemUI。
     */
    public static boolean allowBulkRead(int uid, int appUid, boolean allowSystemUi, boolean callerIsSystemUi) {
        if (uid < 0 || appUid < 0) return false;
        if (uid == appUid || uid == 0 || uid == 1000) return true;
        return allowSystemUi && callerIsSystemUi;
    }
}
