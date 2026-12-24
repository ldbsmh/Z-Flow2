package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class RotationDrawPolicyTest {

    /** 健康基线：几何对齐、已绘制、配置匹配、内容可见、RESUMED、迷你窗。 */
    private static RotationDrawPolicy.Facts healthy(int attempt) {
        return new RotationDrawPolicy.Facts(true, false, false, false, false,
                true, false, false, true, true, true, true,
                true, false, false, 0, 0, attempt, 0);
    }

    private static RotationDrawPolicy.Facts facts(boolean geometryAligned, boolean freshRequired,
            boolean freshDraw, boolean drawn, boolean config, boolean contentVisible,
            boolean resumed, boolean mini, boolean focusHeld, boolean focusOurs,
            int bounces, int hardKicks, int attempt) {
        return new RotationDrawPolicy.Facts(true, false, false, false, false,
                geometryAligned, freshRequired, freshDraw, drawn, config, contentVisible,
                resumed, mini, focusHeld, focusOurs, bounces, hardKicks, attempt, 0);
    }

    @Test
    public void healthyRotationIsReadyImmediatelyWithoutKick() {
        // 正常竖屏/横屏小窗旋转：首轮健康即退出，不软 kick、不抢焦点、不闪烁。
        // 逻辑画布不变时现有 buffer 有效，不强等新帧（freshDraw=false 也就绪）。
        assertEquals(EntryDrawPolicy.Action.READY, RotationDrawPolicy.decide(healthy(0)));
        // 默认窗同样直接就绪
        assertEquals(EntryDrawPolicy.Action.READY, RotationDrawPolicy.decide(
                facts(true, false, false, true, true, true, true, false, false, false, 0, 0, 0)));
    }

    @Test
    public void unhealthySampleRequiresFreshDrawBeforeReady() {
        // Bug3 核心：旋转后 activity 被暂停/未绘制被采样到，此后即使
        // RESUMED+残留 isDrawn+配置匹配，没有旋转后的新帧也不算就绪。
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.READY, RotationDrawPolicy.decide(
                facts(true, true, true, true, true, true, true, true, false, false, 0, 0, 1)));
        // freshRequired 的置位规则：未 RESUMED 或未绘制任一成立即置位且不可逆
        assertFalse(RotationDrawPolicy.freshRequiredAfter(false, true, true));
        assertTrue(RotationDrawPolicy.freshRequiredAfter(false, false, true));
        assertTrue(RotationDrawPolicy.freshRequiredAfter(false, true, false));
        assertTrue(RotationDrawPolicy.freshRequiredAfter(true, true, true));
    }

    @Test
    public void pausedAfterRotationEscalatesToFocusBounce() {
        // 横→竖后迷你窗被原生暂停：先软 kick 给 resumeMini 机会
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT - 1)));
        // 仍未 RESUMED：借焦点走原生 resume（等价点击恢复）
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
        // 竖→横、默认窗同样弹跳（焦点是默认窗的最终形态）
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, false, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
        // 已借到焦点且还在手里：等 resume，不重复借
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, true, true, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + 1)));
        // 焦点被转场抢回且间隔已到：再借一次；次数封顶后只软 kick
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, true, false, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + EntryDrawPolicy.FOCUS_BOUNCE_GAP)));
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, false, false,
                        EntryDrawPolicy.MAX_FOCUS_BOUNCES, 0,
                        EntryDrawPolicy.MAX_KICK_ATTEMPTS - 1)));
    }

    @Test
    public void resumedWithoutFreshDrawEscalatesToHardRelayout() {
        // 已 RESUMED 但旋转后迟迟无新帧：硬 relayout 逼客户端 resize 重绘
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT - 1)));
        assertEquals(EntryDrawPolicy.Action.HARD_RELAYOUT, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT)));
        // 间隔与次数封顶与入场一致
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 1,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT + 1)));
        assertEquals(EntryDrawPolicy.Action.HARD_RELAYOUT, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 1,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT + EntryDrawPolicy.HARD_RELAYOUT_GAP)));
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0,
                        EntryDrawPolicy.MAX_HARD_RELAYOUTS, EntryDrawPolicy.MAX_KICK_ATTEMPTS - 1)));
        // 未 RESUMED 时不做硬 relayout：焦点弹跳优先
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT)));
    }

    @Test
    public void misalignedGeometryOrInvisibleContentIsNotReady() {
        // placement 朝向/display 尺寸未同步：先软 kick refresh 对齐，不能凭
        // 旧几何的 drawn+RESUMED 放行（内容可能画在画布外/被 crop 掉）
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(false, false, false, true, true, true, true, true, false, false, 0, 0, 0)));
        // 配置不匹配 / 内容不可见 / 未绘制：都不就绪
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, false, false, true, false, true, true, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, false, false, true, true, false, true, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, false, false, false, true, true, true, true, false, false, 0, 0, 0)));
    }

    @Test
    public void readyMiniRestoresBorrowedFocusBeforeReady() {
        assertEquals(EntryDrawPolicy.Action.RESTORE_FOCUS, RotationDrawPolicy.decide(
                facts(true, true, true, true, true, true, true, true, true, true, 1, 0, 10)));
        assertEquals(EntryDrawPolicy.Action.READY, RotationDrawPolicy.decide(
                facts(true, true, true, true, true, true, true, true, false, false, 1, 0, 11)));
        // 还焦点后又被暂停：重新弹跳而不是放弃
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, RotationDrawPolicy.decide(
                facts(true, true, true, true, true, true, false, true, false, false, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + EntryDrawPolicy.FOCUS_BOUNCE_GAP)));
    }

    @Test
    public void suspendedWaitsWithoutConsumingAttemptsButIsBounded() {
        RotationDrawPolicy.Facts waiting = new RotationDrawPolicy.Facts(
                true, false, false, false, true,
                true, true, false, false, true, true, false,
                true, false, false, 0, 0, 0, 0);
        assertEquals(EntryDrawPolicy.Action.WAIT, RotationDrawPolicy.decide(waiting));
        // 等待上限耗尽就放弃，不无限轮询（锁屏/优先级挂起期间）
        RotationDrawPolicy.Facts exhausted = new RotationDrawPolicy.Facts(
                true, false, false, false, true,
                true, true, false, false, true, true, false,
                true, false, false, 0, 0, 0, RotationDrawPolicy.MAX_WAIT_ATTEMPTS);
        assertEquals(EntryDrawPolicy.Action.GIVE_UP, RotationDrawPolicy.decide(exhausted));
        // 预算有界：尝试与等待都赶在十几秒内收尾
        assertTrue(EntryDrawPolicy.MAX_KICK_ATTEMPTS * EntryDrawPolicy.KICK_DELAY_MS < 5_000L);
        assertTrue(RotationDrawPolicy.MAX_WAIT_ATTEMPTS * EntryDrawPolicy.KICK_DELAY_MS <= 10_000L);
    }

    @Test
    public void stopAndGiveUpAreBounded() {
        assertEquals(EntryDrawPolicy.Action.STOP, RotationDrawPolicy.decide(
                new RotationDrawPolicy.Facts(false, false, false, false, false,
                        true, false, false, false, false, false, false,
                        true, false, false, 0, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, RotationDrawPolicy.decide(
                new RotationDrawPolicy.Facts(true, true, false, false, false,
                        true, false, false, false, false, false, false,
                        true, false, false, 0, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, RotationDrawPolicy.decide(
                new RotationDrawPolicy.Facts(true, false, true, false, false,
                        true, false, false, false, false, false, false,
                        true, false, false, 0, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, RotationDrawPolicy.decide(
                new RotationDrawPolicy.Facts(true, false, false, true, false,
                        true, false, false, false, false, false, false,
                        true, false, false, 0, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.GIVE_UP, RotationDrawPolicy.decide(
                facts(true, true, false, false, true, true, false, true, false, false, 0, 0,
                        EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
        // 已就绪时即使尝试耗尽也报 READY
        assertEquals(EntryDrawPolicy.Action.READY,
                RotationDrawPolicy.decide(healthy(EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
    }

    @Test
    public void freshRequiredAtArmWhenMiniCanvasOrientationDiffersFromDisplay() {
        // PR#9 假阳性核心：横屏游戏迷你画布转回竖屏 display，武装即要求
        // 新帧，残留 drawn/resumed/配置全真也不能首轮 READY。
        assertTrue(RotationDrawPolicy.freshRequiredAtArm(false, true, true, false));
        assertTrue(RotationDrawPolicy.freshRequiredAtArm(false, true, false, true));
        // 朝向一致不要求新帧：静态页旋转不闪烁、不被逼硬 relayout
        assertFalse(RotationDrawPolicy.freshRequiredAtArm(false, true, true, true));
        assertFalse(RotationDrawPolicy.freshRequiredAtArm(false, true, false, false));
        // 默认窗不因朝向不一致默认要求（仍由不健康采样置位）
        assertFalse(RotationDrawPolicy.freshRequiredAtArm(false, false, true, false));
        // 入场未完成的要求在任何形态/朝向下都保留
        assertTrue(RotationDrawPolicy.freshRequiredAtArm(true, false, false, false));
        assertTrue(RotationDrawPolicy.freshRequiredAtArm(true, true, false, false));
        // 武装要求新帧后：无新帧证据时健康采样也只是 KICK，有证据才 READY
        assertEquals(EntryDrawPolicy.Action.KICK, RotationDrawPolicy.decide(
                facts(true, true, false, true, true, true, true, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.READY, RotationDrawPolicy.decide(
                facts(true, true, true, true, true, true, true, true, false, false, 0, 0, 1)));
    }

    @Test
    public void armAfterRefreshOnlyWhenGateMissedRotation() {
        // 门控钩子漏检、refresh 才发现旋转：武装
        assertTrue(RotationDrawPolicy.armAfterRefresh(true, false, false, false));
        // 没旋转不武装（普通 refresh/tick 不打扰）
        assertFalse(RotationDrawPolicy.armAfterRefresh(false, false, false, false));
        // 旋转门控进行中不武装：淡入/放行点负责，避免遮罩下抢焦点
        assertFalse(RotationDrawPolicy.armAfterRefresh(true, true, false, false));
        // 入场期归入场 kick；关闭中不武装
        assertFalse(RotationDrawPolicy.armAfterRefresh(true, false, true, false));
        assertFalse(RotationDrawPolicy.armAfterRefresh(true, false, false, true));
    }
}
