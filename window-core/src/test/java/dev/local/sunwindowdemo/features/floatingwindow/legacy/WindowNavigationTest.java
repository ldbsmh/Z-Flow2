package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowNavigationTest {

    @Test
    public void wakeFormOnlyRestoresHiddenMini() {
        assertEquals("restore-mini", WindowNavigation.wakeForm("mini", true, true));
        assertEquals("normal", WindowNavigation.wakeForm("mini", true, false));
        assertEquals("normal", WindowNavigation.wakeForm("mini", false, true));
        assertEquals("normal", WindowNavigation.wakeForm("normal", true, true));
    }

    @Test
    public void launcherRestoreEdgeMiniAndVisibleMini() {
        // 贴边同包同用户点桌面图标：直接恢复 normal（把手还原 mini 后再点展开的终态）
        assertEquals("normal",
            WindowNavigation.launcherRestore(true, "mini", true, true, true, true, false));
        // mini 未贴边点桌面图标：展开 normal
        assertEquals("normal",
            WindowNavigation.launcherRestore(true, "mini", false, true, true, true, false));
    }

    @Test
    public void launcherRestoreStaysNativeOtherwise() {
        // 无会话：桌面启动完全不变
        assertNull(WindowNavigation.launcherRestore(false, "mini", true, true, true, true, false));
        // normal 形态：原生置前即可
        assertNull(WindowNavigation.launcherRestore(true, "normal", false, true, true, true, false));
        // 非 MAIN/LAUNCHER 意图（深链/分享/通知）不劫持
        assertNull(WindowNavigation.launcherRestore(true, "mini", true, false, true, true, false));
        // 分身/多用户同包不同 uid 不串
        assertNull(WindowNavigation.launcherRestore(true, "mini", true, true, false, true, false));
        // 同应用内部启动不劫持
        assertNull(WindowNavigation.launcherRestore(true, "mini", true, true, true, false, false));
        // 会话忙/挂起时放行原生
        assertNull(WindowNavigation.launcherRestore(true, "mini", true, true, true, true, true));
    }

    @Test
    public void launchCurrentRequestAndAcceptance() {
        WindowNavigation.Launch launch = new WindowNavigation.Launch(7, "hint", "com.a", 0, 100, "com.fg");
        assertTrue(launch.currentRequest(7, "hint", 0));
        assertFalse(launch.currentRequest(8, "hint", 0));
        assertFalse(launch.currentRequest(7, "other", 0));
        assertFalse(launch.currentRequest(7, "hint", 10));
        assertTrue(launch.accepts(7, true, false));
        assertTrue(launch.accepts(7, false, true));
        assertFalse(launch.accepts(7, false, false));
        assertFalse(launch.accepts(8, true, true));
    }

    @Test
    public void targetAllowedAndDispatchBinding() {
        WindowNavigation.Launch launch = new WindowNavigation.Launch(1, "hint", "com.a", 0, 0, "com.fg");
        assertTrue(launch.targetAllowed("com.a", 0, true));
        assertFalse("用户不同", launch.targetAllowed("com.a", 10, true));
        assertFalse("包名不在允许列表", launch.targetAllowed("com.a", 0, false));
        assertFalse("不是期望的包", launch.targetAllowed("com.b", 0, true));
        launch.dispatched(1);
        assertTrue(launch.dispatched);
        launch.dispatched(2);
        assertTrue("旧代次的 dispatched 不改变标记", launch.dispatched);
        launch.bind(42, "com.a");
        assertEquals(42, launch.taskId);
        assertEquals("com.a", launch.targetPackage);
        assertFalse(launch.keepNativeForeground());
    }
}
