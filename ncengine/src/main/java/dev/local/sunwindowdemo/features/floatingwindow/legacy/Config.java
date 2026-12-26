package dev.local.sunwindowdemo;

import android.content.Context;
import io.relimus.zflow.contracts.EngineKeys;
import android.content.SharedPreferences;

public final class Config {
    static final int DEFAULT_WINDOW_DIM=20;
    public static final String HOST_PREFERENCES="nativecomplements_corner";
    final SharedPreferences prefs;
    static volatile SharedPreferences hostPreferences;
    public Config(Context c) {
        prefs = hostPreferences!=null?hostPreferences:c.getSharedPreferences("corner", Context.MODE_PRIVATE);
    }
    int number(String key, int def, int min, int max) { return Rules.clamp(prefs.getInt(key, def), min, max); }
    boolean hideRecents() { return prefs.getBoolean(EngineKeys.HIDE_RECENTS, EngineKeys.HIDE_RECENTS_DEFAULT); }
    // Keep the 0.9.7 automatic-mini behavior for existing installations without this key.
    boolean autoMinimizeOnOpen() { return prefs.getBoolean(EngineKeys.AUTO_MINIMIZE_ON_OPEN, EngineKeys.AUTO_MINIMIZE_ON_OPEN_DEFAULT); }
    boolean endOnClose() { return prefs.getBoolean(EngineKeys.END_ON_CLOSE, EngineKeys.END_ON_CLOSE_DEFAULT); }
    boolean keepEdgeAwake() { return prefs.getBoolean(EngineKeys.KEEP_EDGE_AWAKE, EngineKeys.KEEP_EDGE_AWAKE_DEFAULT); }
    boolean doubleClose() { return prefs.getBoolean(EngineKeys.DOUBLE_CLOSE, EngineKeys.DOUBLE_CLOSE_DEFAULT); }
    boolean landscapeShareWindow() { return prefs.getBoolean(EngineKeys.LANDSCAPE_SHARE_WINDOW, EngineKeys.LANDSCAPE_SHARE_WINDOW_DEFAULT); }
    int windowDim() { return number("windowDim",DEFAULT_WINDOW_DIM,0,100); }
    boolean dockIconShape() { return prefs.getBoolean(EngineKeys.DOCK_ICON_SHAPE,EngineKeys.DOCK_ICON_SHAPE_DEFAULT); }
    String dockIconMask() { return prefs.getString(EngineKeys.DOCK_ICON_MASK,null); }
    /** 贴边把手露出比例（百分比）。28% 只露一条边，100% 完整露出图标。 */
    int dockStyle() { return number(EngineKeys.DOCK_STYLE,EngineKeys.DOCK_STYLE_DEFAULT,EngineKeys.DOCK_STYLE_MIN,EngineKeys.DOCK_STYLE_MAX); }
}
