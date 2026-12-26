package dev.local.sunwindowdemo;

import io.relimus.zflow.contracts.BackendSettings;

/**
 * 把引擎自己的 `corner` 偏好包装成宿主契约 {@link BackendSettings}。
 *
 * 只读当前快照，不认识 SharedPreferences 之外的东西；app 侧通过
 * {@code WindowEngineSettings} 把 8 个键镜像进来。
 */
public final class HostSettings implements BackendSettings {

    private final Config config;

    public HostSettings(Config config) {
        this.config = config;
    }

    @Override public boolean autoMinimizeOnOpen() { return config.autoMinimizeOnOpen(); }
    @Override public boolean endOnClose() { return config.endOnClose(); }
    @Override public boolean keepEdgeAwake() { return config.keepEdgeAwake(); }
    @Override public boolean doubleClose() { return config.doubleClose(); }
    @Override public boolean hideRecents() { return config.hideRecents(); }
    @Override public boolean landscapeShareWindow() { return config.landscapeShareWindow(); }
    @Override public boolean dockIconShape() { return config.dockIconShape(); }
    @Override public int dockStyle() { return config.dockStyle(); }
}
