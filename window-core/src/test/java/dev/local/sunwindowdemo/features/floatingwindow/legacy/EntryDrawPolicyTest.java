package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class EntryDrawPolicyTest {

    private static EntryDrawPolicy.Facts facts(boolean fresh, boolean drawn, boolean config,
            boolean mainVisible, boolean resumed, int attempt) {
        return new EntryDrawPolicy.Facts(true, false, false, false, false,
                fresh, drawn, config, mainVisible, resumed, true, false, false, 0, 0, attempt);
    }

    private static EntryDrawPolicy.Facts facts(boolean fresh, boolean resumed, boolean mini,
            boolean focusHeld, boolean focusOurs, int bounces, int hardKicks, int attempt) {
        return new EntryDrawPolicy.Facts(true, false, false, false, false,
                fresh, true, true, true, resumed, mini, focusHeld, focusOurs,
                bounces, hardKicks, attempt);
    }

    @Test
    public void readyOnlyWhenFreshDrawnAndResumed() {
        assertEquals(EntryDrawPolicy.Action.READY,
                EntryDrawPolicy.decide(facts(true, true, true, true, true, 0)));
        // Bug3 核心：残留 isDrawn + 配置已匹配，但接管后还没真实绘制、activity 未恢复
        assertEquals(EntryDrawPolicy.Action.KICK,
                EntryDrawPolicy.decide(facts(false, true, true, true, false, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK,
                EntryDrawPolicy.decide(facts(true, false, true, true, true, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK,
                EntryDrawPolicy.decide(facts(true, true, false, true, true, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK,
                EntryDrawPolicy.decide(facts(true, true, true, false, true, 0)));
        assertEquals(EntryDrawPolicy.Action.KICK,
                EntryDrawPolicy.decide(facts(true, true, true, true, false, 0)));
    }

    @Test
    public void stopAndGiveUpAreBounded() {
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(false, false, false, false, false,
                        false, false, false, false, false, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, true, false, false, false,
                        false, false, false, false, false, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, true, false, false,
                        false, false, false, false, false, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, false, true, false,
                        false, false, false, false, false, true, false, false, 0, 0, 0)));
        assertEquals(EntryDrawPolicy.Action.GIVE_UP, EntryDrawPolicy.decide(
                facts(false, true, true, true, false, EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
        // 已就绪时即使尝试耗尽也报 READY，不误报 give up
        assertEquals(EntryDrawPolicy.Action.READY, EntryDrawPolicy.decide(
                facts(true, true, true, true, true, EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
        // 预算必须赶在遮罩 5s 超时之前耗尽
        assertTrue(EntryDrawPolicy.MAX_KICK_ATTEMPTS * EntryDrawPolicy.KICK_DELAY_MS < 5_000L);
    }

    @Test
    public void suspendedWaitsWithoutKick() {
        assertEquals(EntryDrawPolicy.Action.WAIT, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, false, false, true,
                        false, false, false, false, false, true, false, false, 0, 0, 0)));
    }

    @Test
    public void softKickEscalatesToFocusBounceWhenNotResumed() {
        // 软 kick 阶段：给正常入场留机会，不抢焦点
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT - 1)));
        // 仍未 RESUMED：重复软 kick 无效，借焦点走原生 resume（等价点击展开）
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(false, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
        // 默认窗同样弹跳（焦点是它的最终形态，调用方不借还）
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(false, false, false, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
        // 已借到焦点且焦点还在我们手里：等它 resume，不重复借
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, false, true, true, true, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + 1)));
        // 焦点被转场抢回且间隔已到：允许再借一次
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(false, false, true, true, false, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + EntryDrawPolicy.FOCUS_BOUNCE_GAP)));
        // 焦点被抢回但间隔未到：先软 kick 等待
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, false, true, true, false, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + 1)));
        // 弹跳次数封顶后只软 kick 到放弃，不无限抢焦点
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, false, true, false, false, EntryDrawPolicy.MAX_FOCUS_BOUNCES, 0,
                        EntryDrawPolicy.MAX_KICK_ATTEMPTS - 1)));
    }

    @Test
    public void readyMiniRestoresBorrowedFocusBeforeReady() {
        // 绘制就绪但还借着焦点：先还焦点，下一轮确认仍就绪才 READY
        assertEquals(EntryDrawPolicy.Action.RESTORE_FOCUS, EntryDrawPolicy.decide(
                facts(true, true, true, true, true, 1, 0, 10)));
        assertEquals(EntryDrawPolicy.Action.READY, EntryDrawPolicy.decide(
                facts(true, true, true, false, false, 1, 0, 11)));
        // 默认窗不借还：就绪即 READY
        assertEquals(EntryDrawPolicy.Action.READY, EntryDrawPolicy.decide(
                facts(true, true, false, true, true, 1, 0, 10)));
        // 还焦点后 activity 又被暂停：重新走弹跳升级而不是直接放弃
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(true, false, true, false, false, 1, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT + EntryDrawPolicy.FOCUS_BOUNCE_GAP)));
    }

    @Test
    public void resumedWithoutFreshDrawEscalatesToHardRelayout() {
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT - 1)));
        assertEquals(EntryDrawPolicy.Action.HARD_RELAYOUT, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT)));
        // 硬 relayout 有间隔与次数封顶
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, 1,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT + 1)));
        assertEquals(EntryDrawPolicy.Action.HARD_RELAYOUT, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, 1,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT + EntryDrawPolicy.HARD_RELAYOUT_GAP)));
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, EntryDrawPolicy.MAX_HARD_RELAYOUTS,
                        EntryDrawPolicy.MAX_KICK_ATTEMPTS - 1)));
        // 未 RESUMED 时不做硬 relayout：先解决 resume（焦点弹跳优先）
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(false, false, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT)));
    }

    @Test
    public void rotationAftermathReusesEscalation() {
        // 旋转作废新帧证据后：isDrawn/config/可见都是残留值，未 RESUMED
        // 的 mini 不能凭它们 READY，软 kick 无效就焦点弹跳（等价点击恢复）
        assertEquals(EntryDrawPolicy.Action.KICK, EntryDrawPolicy.decide(
                facts(false, true, true, true, false, 0)));
        assertEquals(EntryDrawPolicy.Action.FOCUS_BOUNCE, EntryDrawPolicy.decide(
                facts(false, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
        // 已 RESUMED 但旋转后没画过新帧（黑 surface）：硬 relayout 逼重绘，
        // 不能因为残留 drawn+config 就 READY
        assertEquals(EntryDrawPolicy.Action.HARD_RELAYOUT, EntryDrawPolicy.decide(
                facts(false, true, true, false, false, 0, 0,
                        EntryDrawPolicy.HARD_RELAYOUT_ATTEMPT)));
        // 旋转后真画了新帧且已恢复：正常 READY，不抢焦点
        assertEquals(EntryDrawPolicy.Action.READY, EntryDrawPolicy.decide(
                facts(true, true, true, true, true, 3)));
        // 旋转进行中（suspended）只等，不与旋转遮罩/淡入打架
        assertEquals(EntryDrawPolicy.Action.WAIT, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, false, false, true,
                        false, true, true, true, false, true, false, false, 0, 0,
                        EntryDrawPolicy.FOCUS_BOUNCE_ATTEMPT)));
    }

    @Test
    public void needsFreshDrawDecision() {
        // 最近任务接管：不可见/未绘制/bounds 非逻辑画布，任一成立都要等新绘制
        assertTrue(EntryDrawPolicy.needsFreshDraw(true, false, true, true));
        assertTrue(EntryDrawPolicy.needsFreshDraw(true, true, false, true));
        assertTrue(EntryDrawPolicy.needsFreshDraw(true, true, true, false));
        // 已在最终几何呈现：现有 buffer 有效，不强等
        assertFalse(EntryDrawPolicy.needsFreshDraw(true, true, true, true));
        // 绘制钩子不可用：退回 isDrawn，不能让遮罩永远等不到
        assertFalse(EntryDrawPolicy.needsFreshDraw(false, false, false, false));
    }

    @Test
    public void coverReadyDrawRejectsStaleDrawn() {
        assertFalse(EntryDrawPolicy.coverReadyDraw(true, false, true, true));
        assertTrue(EntryDrawPolicy.coverReadyDraw(true, true, true, true));
        assertFalse(EntryDrawPolicy.coverReadyDraw(true, true, false, true));
        assertFalse(EntryDrawPolicy.coverReadyDraw(true, true, true, false));
        assertTrue(EntryDrawPolicy.coverReadyDraw(false, false, true, true));
    }

    @Test
    public void freshEvidenceNeedsCommitOrSyncSeqAdvancePastBaseline() {
        // finishDrawing 事务提交（提交时配置严格匹配由调用方校验）算新帧
        assertTrue(EntryDrawPolicy.freshEvidence(true, 7, 7));
        assertTrue(EntryDrawPolicy.freshEvidence(true, -1, -1));
        // mSyncSeqId 越过武装/接管基线算新帧；等于基线是旧帧，不算
        assertTrue(EntryDrawPolicy.freshEvidence(false, 7, 8));
        assertFalse(EntryDrawPolicy.freshEvidence(false, 7, 7));
        assertFalse(EntryDrawPolicy.freshEvidence(false, 7, 6));
        // 基线未知（武装时无主窗口）时当前 seq 可能是旧值，不算前进
        assertFalse(EntryDrawPolicy.syncSeqAdvanced(-1, 0));
        assertFalse(EntryDrawPolicy.freshEvidence(false, -1, 100));
        assertTrue(EntryDrawPolicy.syncSeqAdvanced(0, 1));
        assertFalse(EntryDrawPolicy.syncSeqAdvanced(0, 0));
    }
}
