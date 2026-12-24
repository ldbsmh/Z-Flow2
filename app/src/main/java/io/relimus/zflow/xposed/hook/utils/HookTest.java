package io.relimus.zflow.xposed.hook.utils;

/**
 * 模块自注入状态标记（主页状态判定的辅信号，见 utils/ModuleStatus）。
 *
 * 两条命中路径，任一成立即说明模块代码确实在本应用进程里跑过：
 * 1. HookMyself 通过反射把 {@link #moduleLoaded} 置 true——不依赖
 *    de.robv hook 是否可用；
 * 2. HookMyself hook {@link #checkXposed()} 使其返回 true（经典路径）。
 *
 * 注意：libxposed 新入口下框架不保证把模块注入模块自身进程，
 * 所以这里没命中不能断言模块未激活；主页判定以引擎探活为主信号。
 *
 * moduleLoaded 必须是 volatile 非 final 字段：R8 可能把恒 false 的
 * 方法调用内联到 UI 调用点，字段读取则无法被常量折叠。
 * 类名与成员由 proguard-rules.pro 的 -keep 保留，HookMyself 按名字反射。
 */
public class HookTest {

    /** 模块代码已在本进程执行过（HookMyself 反射写入）。 */
    public static volatile boolean moduleLoaded;

    private HookTest() {}

    public static boolean checkXposed() {
        return moduleLoaded;
    }
}
