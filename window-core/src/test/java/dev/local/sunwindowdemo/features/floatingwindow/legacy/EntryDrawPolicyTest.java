package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class EntryDrawPolicyTest {

    private static EntryDrawPolicy.Facts facts(boolean fresh, boolean drawn, boolean config,
            boolean mainVisible, boolean resumed, int attempt) {
        return new EntryDrawPolicy.Facts(true, false, false, false, false,
                fresh, drawn, config, mainVisible, resumed, attempt);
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
                        false, false, false, false, false, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, true, false, false, false,
                        false, false, false, false, false, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, true, false, false,
                        false, false, false, false, false, 0)));
        assertEquals(EntryDrawPolicy.Action.STOP, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, false, true, false,
                        false, false, false, false, false, 0)));
        assertEquals(EntryDrawPolicy.Action.GIVE_UP, EntryDrawPolicy.decide(
                facts(false, true, true, true, false, EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
        // 已就绪时即使尝试耗尽也报 READY，不误报 give up
        assertEquals(EntryDrawPolicy.Action.READY, EntryDrawPolicy.decide(
                facts(true, true, true, true, true, EntryDrawPolicy.MAX_KICK_ATTEMPTS)));
    }

    @Test
    public void suspendedWaitsWithoutKick() {
        assertEquals(EntryDrawPolicy.Action.WAIT, EntryDrawPolicy.decide(
                new EntryDrawPolicy.Facts(true, false, false, false, true,
                        false, false, false, false, false, 0)));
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
}
