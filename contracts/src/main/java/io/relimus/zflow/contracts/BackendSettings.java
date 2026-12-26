package io.relimus.zflow.contracts;

/** 引擎依赖的宿主设置端口（只读快照值）。 */
public interface BackendSettings {

    boolean autoMinimizeOnOpen();

    boolean endOnClose();

    boolean keepEdgeAwake();

    boolean doubleClose();

    boolean hideRecents();

    boolean landscapeShareWindow();

    /** 贴边把手是否跟随桌面图标形状；关闭恢复白色圆角底衬。 */
    boolean dockIconShape();

    /** 贴边把手露出比例，28..100（百分比）。 */
    int dockStyle();
}
