package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowAdmissionTest {

    @Test
    public void identityChecks() {
        assertNull(WindowAdmission.identity("com.a", "com.a"));
        assertEquals(WindowAdmission.Rejection.IDENTITY, WindowAdmission.identity("com.a", "com.b"));
        assertEquals(WindowAdmission.Rejection.IDENTITY, WindowAdmission.identity(null, "com.a"));
    }

    @Test
    public void diagnosticTokenOnlyForDiagnosticTasks() {
        assertNull(WindowAdmission.diagnostic(false, "a", "b"));
        assertNull(WindowAdmission.diagnostic(true, "a", "a"));
        assertEquals(WindowAdmission.Rejection.DIAGNOSTIC_ID, WindowAdmission.diagnostic(true, "a", "b"));
    }

    @Test
    public void capabilityAndHierarchy() {
        assertNull(WindowAdmission.capability(true, true));
        assertEquals(WindowAdmission.Rejection.CAPABILITY, WindowAdmission.capability(true, false));
        assertEquals(WindowAdmission.Rejection.CAPABILITY, WindowAdmission.capability(false, true));
        assertNull(WindowAdmission.hierarchy(new WindowAdmission.Hierarchy(true, true, true, true)));
        assertEquals(WindowAdmission.Rejection.HIERARCHY,
                WindowAdmission.hierarchy(new WindowAdmission.Hierarchy(false, true, true, true)));
    }

    @Test
    public void displayUserAndActivityType() {
        assertNull(WindowAdmission.displayUser(true, 0, 0));
        assertEquals(WindowAdmission.Rejection.DISPLAY_USER, WindowAdmission.displayUser(false, 0, 0));
        assertEquals(WindowAdmission.Rejection.DISPLAY_USER, WindowAdmission.displayUser(true, 1, 0));
        assertEquals("默认仍按主用户", WindowAdmission.Rejection.DISPLAY_USER, WindowAdmission.displayUser(true, 0, 10));
        assertNull("目标用户=工作资料时接受该用户的任务", WindowAdmission.displayUser(true, 0, 10, 10));
        assertEquals("用户不一致拒绝", WindowAdmission.Rejection.DISPLAY_USER, WindowAdmission.displayUser(true, 0, 0, 10));
        assertEquals("请求目标为工作资料而任务在主用户：拒绝", WindowAdmission.Rejection.DISPLAY_USER, WindowAdmission.displayUser(true, 0, 0, 10));
        assertNull(WindowAdmission.activityType(1));
        assertEquals(WindowAdmission.Rejection.ACTIVITY_TYPE, WindowAdmission.activityType(2));
    }

    @Test
    public void ownershipAndOverride() {
        assertNull(WindowAdmission.ownership(false, 1, false, true));
        assertNull(WindowAdmission.ownership(true, 5, false, false));
        assertNull("继承标记为真时直接放行（inherit 来自继承判定本身）",
                WindowAdmission.ownership(true, 1, false, true));
        assertEquals(WindowAdmission.Rejection.OWNERSHIP, WindowAdmission.ownership(false, 1, true, true));
        assertEquals("继承且模式正确直接放行", null, WindowAdmission.ownership(true, 5, false, true));
        assertEquals("继承即放行，忽略置顶/焦点", null, WindowAdmission.ownership(true, 5, true, false));
        assertEquals("模式 5 不等于拥有关系", WindowAdmission.Rejection.OWNERSHIP,
                WindowAdmission.ownership(false, 5, false, true));
        assertNull("非继承但模式 1 且可聚焦即拥有", WindowAdmission.ownership(false, 1, false, true));
        assertEquals("非继承、模式 1 但不可聚焦拒绝", WindowAdmission.Rejection.OWNERSHIP,
                WindowAdmission.ownership(false, 1, false, false));
        assertNull("继承时直接放行", WindowAdmission.ownership(true, 5, false, true));
        assertTrue(WindowAdmission.inherited(true, 5, false));
        assertFalse(WindowAdmission.inherited(false, 5, false));

        assertNull(WindowAdmission.override(1, true, 0));
        assertNull(WindowAdmission.override(0, true, 2));
        assertEquals(WindowAdmission.Rejection.OVERRIDE, WindowAdmission.override(1, false, 0));
        assertEquals(WindowAdmission.Rejection.OVERRIDE, WindowAdmission.override(1, true, 1));
        assertEquals(WindowAdmission.Rejection.WAIT, WindowAdmission.busy(true));
        assertNull(WindowAdmission.busy(false));
        assertEquals("拒绝原因带用户可读文案", WindowAdmission.Rejection.WAIT.message(), "等待当前任务转场结束后再试");
        assertNull(WindowAdmission.crop(1, 1));
        assertEquals(WindowAdmission.Rejection.CROP, WindowAdmission.crop(-1, 0));
    }
}
