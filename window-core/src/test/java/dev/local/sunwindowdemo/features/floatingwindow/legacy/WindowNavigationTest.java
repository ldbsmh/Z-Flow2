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
