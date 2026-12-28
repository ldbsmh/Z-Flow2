package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class WindowPolicyTest {

    @Test
    public void nativeForegroundRequiresSameTaskPackageUserDisplay() {
        assertTrue(WindowPolicy.nativeForeground(true, "com.a", "com.a", 0, 0, true, 1, false));
        assertFalse("不是同一个任务", WindowPolicy.nativeForeground(false, "com.a", "com.a", 0, 0, true, 1, false));
        assertFalse("包名不同", WindowPolicy.nativeForeground(true, "com.a", "com.b", 0, 0, true, 1, false));
        assertFalse("用户不同", WindowPolicy.nativeForeground(true, "com.a", "com.a", 0, 10, true, 1, false));
        assertFalse("显示器不同", WindowPolicy.nativeForeground(true, "com.a", "com.a", 0, 0, false, 1, false));
        assertFalse("不是全屏", WindowPolicy.nativeForeground(true, "com.a", "com.a", 0, 0, true, 5, false));
        assertFalse("已被本模块托管", WindowPolicy.nativeForeground(true, "com.a", "com.a", 0, 0, true, 1, true));
        assertFalse("包名为 null", WindowPolicy.nativeForeground(true, null, "com.a", 0, 0, true, 1, false));
    }

    @Test
    public void coveredFullscreenNeedsSameDisplay() {
        assertTrue(WindowPolicy.coveredFullscreen(true, true));
        assertFalse(WindowPolicy.coveredFullscreen(true, false));
        assertFalse(WindowPolicy.coveredFullscreen(false, true));
    }

    @Test
    public void startsTouchGuardOnlyWhenOwnerChanged() {
        assertTrue(WindowPolicy.startsTouchGuard(true, true, false));
        assertTrue(WindowPolicy.startsTouchGuard(false, true, true));
        assertFalse(WindowPolicy.startsTouchGuard(true, true, true));
        assertFalse("从未报告过就没有守卫", WindowPolicy.startsTouchGuard(true, false, false));
    }

    @Test
    public void backgroundTouchGuardDuringEntryCappedByMax() {
        assertFalse("不显示就不守卫", WindowPolicy.backgroundTouchGuard(false, true, false, 0, 0, 100, 300));
        assertTrue("入场中从 now 起算", WindowPolicy.backgroundTouchGuard(true, true, false, 0, 0, 100, 300));
        assertTrue("从未报告过时 since 不参与运算（now-since 再大也不超限）",
                WindowPolicy.backgroundTouchGuard(true, true, false, 0, 0, 999999, 300));
        assertFalse("此时从 now 起算恒为 0 < max", WindowPolicy.backgroundTouchGuard(true, true, false, 0, 0, 0, 0));
        assertTrue("入场中按已报告时间", WindowPolicy.backgroundTouchGuard(true, true, true, 100, 0, 200, 300));
        assertFalse("已报告且超时", WindowPolicy.backgroundTouchGuard(true, true, true, 100, 0, 450, 300));
        assertTrue("入场结束后的宽限期", WindowPolicy.backgroundTouchGuard(true, false, false, 0, 500, 400, 300));
        assertFalse("宽限期结束", WindowPolicy.backgroundTouchGuard(true, false, false, 0, 500, 600, 300));
    }

    @Test
    public void autoMiniOnlyForNormalPrevious() {
        assertTrue(WindowPolicy.autoMini(true, true, false, "normal", false));
        assertFalse("开关关着", WindowPolicy.autoMini(false, true, false, "normal", false));
        assertFalse("不是不同任务", WindowPolicy.autoMini(true, false, false, "normal", false));
        assertFalse("同 token", WindowPolicy.autoMini(true, true, true, "normal", false));
        assertFalse("前一个已经是迷你", WindowPolicy.autoMini(true, true, false, "mini", false));
        assertFalse("已有有效迷你", WindowPolicy.autoMini(true, true, false, "normal", true));
    }

    @Test
    public void landscapeOrientationMapping() {
        assertTrue(WindowPolicy.landscape(0, false));
        assertTrue(WindowPolicy.landscape(6, false));
        assertTrue(WindowPolicy.landscape(8, false));
        assertTrue(WindowPolicy.landscape(11, false));
        assertFalse(WindowPolicy.landscape(1, true));
        assertFalse(WindowPolicy.landscape(7, true));
        assertFalse(WindowPolicy.landscape(9, true));
        assertFalse(WindowPolicy.landscape(12, true));
        assertTrue("未指定时沿用上次", WindowPolicy.landscape(2, true));
        assertFalse("未指定时沿用上次", WindowPolicy.landscape(2, false));
    }

    @Test
    public void initialAndCurrentLandscape() {
        assertTrue(WindowPolicy.initialLandscape(6, 0));
        assertFalse(WindowPolicy.initialLandscape(6, 1));
        assertTrue("记住的横屏生效", WindowPolicy.initialLandscape(1, 1, 6, true));
        assertFalse("请求里没指定时看记住的竖屏", WindowPolicy.initialLandscape(1, 1, 1, false));
        assertTrue(WindowPolicy.currentLandscape(2, 1, false));
        assertTrue(WindowPolicy.currentLandscape(0, 0, true));
        assertFalse(WindowPolicy.currentLandscape(1, 1, true));
    }

    @Test
    public void ownedLaunch() {
        assertTrue(WindowPolicy.ownedLaunch(10123, 10123, 0, 0, true, true));
        assertTrue("分身同用户", WindowPolicy.ownedLaunch(99910123, 99910123, 999, 999, true, true));
        assertFalse("UID 不同", WindowPolicy.ownedLaunch(10124, 10123, 0, 0, true, true));
        assertFalse("同包不同用户", WindowPolicy.ownedLaunch(10123, 10123, 999, 0, true, true));
        assertFalse("目标无 display", WindowPolicy.ownedLaunch(10123, 10123, 0, 0, false, true));
        assertFalse("display 不兼容", WindowPolicy.ownedLaunch(10123, 10123, 0, 0, true, false));
        assertFalse("系统 UID 不算 owner", WindowPolicy.ownedLaunch(1000, 1000, 0, 0, true, true));
    }

    @Test
    public void sameWindowCaller() {
        assertTrue(WindowPolicy.sameWindowCaller(10123, 10123, 10123, "com.a", "com.a"));
        assertTrue("realCallingUid 未知时放行", WindowPolicy.sameWindowCaller(10123, -1, 10123, "com.a", "com.a"));
        assertFalse("realCallingUid 不同", WindowPolicy.sameWindowCaller(10123, 1000, 10123, "com.a", "com.a"));
        assertFalse("包名不同", WindowPolicy.sameWindowCaller(10123, 10123, 10123, "com.b", "com.a"));
        assertFalse("owner 包名空", WindowPolicy.sameWindowCaller(10123, 10123, 10123, "com.a", ""));
    }

    @Test
    public void focusAndTransitionGates() {
        assertTrue(WindowPolicy.mayRestoreNormalFocus(2, false, 1));
        assertFalse("系统窗口权限不够", WindowPolicy.mayRestoreNormalFocus(100, false, 1));
        assertFalse("变暗时不恢复", WindowPolicy.mayRestoreNormalFocus(2, true, 1));
        assertFalse("不是全屏", WindowPolicy.mayRestoreNormalFocus(2, false, 5));
        assertTrue(WindowPolicy.steadyMiniTransition(true, false, 6, true, true, false, false));
        assertFalse("正在忙碌", WindowPolicy.steadyMiniTransition(true, true, 6, true, true, false, false));
        assertFalse("几何不同", WindowPolicy.steadyMiniTransition(true, false, 6, false, true, false, false));
        assertTrue(WindowPolicy.morphEntry(false, true, true, 1));
        assertFalse("委托给原生时不接管", WindowPolicy.morphEntry(true, true, true, 1));
    }

    @Test
    public void launchChainArmsForDispatchedNormalOpens() {
        assertTrue("通知 shortcut 入口建链", WindowPolicy.launchChain(true, true, false, false));
        assertTrue("桌面长按 popup 派发启动建链", WindowPolicy.launchChain(false, true, false, false));
        assertFalse("未派发启动不建链", WindowPolicy.launchChain(false, false, false, false));
        assertFalse("morph 原地转换不建链", WindowPolicy.launchChain(false, true, true, false));
        assertFalse("mini 入场不建链", WindowPolicy.launchChain(false, true, false, true));
        assertFalse("shortcut morph 不建链", WindowPolicy.launchChain(true, true, true, false));
        assertTrue("shortcut 即使 dispatched 标记丢失仍建链", WindowPolicy.launchChain(true, false, false, false));
        assertFalse("mini 排除对 shortcut 同样生效", WindowPolicy.launchChain(true, true, false, true));
    }

    @Test
    public void chainHopRequiresExactTaskUidAndPackage() {
        assertTrue("同任务同 uid 同包、链运行中", WindowPolicy.chainHop(true, true, true, true, true, false));
        assertFalse("跨应用跳转落入别的任务", WindowPolicy.chainHop(false, true, true, true, true, false));
        assertFalse("分身同包不同 uid 不串", WindowPolicy.chainHop(true, false, true, true, true, false));
        assertFalse("同任务内跨包不算链跳转", WindowPolicy.chainHop(true, true, false, true, true, false));
        assertFalse("链已结束是普通导航", WindowPolicy.chainHop(true, true, true, false, true, false));
        assertFalse("mini 形态不走 normal 链恢复", WindowPolicy.chainHop(true, true, true, true, false, false));
        assertFalse("parked/优先级挂起时不抢呈现", WindowPolicy.chainHop(true, true, true, true, true, true));
    }

    @Test
    public void failureMessageMapping() {
        assertEquals("系统转场尚未结束，请稍后重试",
                WindowPolicy.failureMessage("等待当前任务转场超时\nphase=wait"));
        assertEquals("请先关闭当前默认小窗", WindowPolicy.failureMessage("默认窗已被占用"));
        assertEquals("请先解锁屏幕", WindowPolicy.failureMessage("先解锁屏幕"));
        assertEquals("小窗操作未完成，请稍后重试", WindowPolicy.failureMessage("other"));
        assertEquals("小窗操作未完成，请稍后重试", WindowPolicy.failureMessage(null));
    }
}
