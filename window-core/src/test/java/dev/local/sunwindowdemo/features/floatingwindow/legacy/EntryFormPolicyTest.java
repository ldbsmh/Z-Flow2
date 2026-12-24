package dev.local.sunwindowdemo;

import org.junit.Test;
import static org.junit.Assert.*;
import static dev.local.sunwindowdemo.WindowSessionState.Event.*;

/**
 * 卡片触发（mini=true）改走长按入场序列的决策回归：
 * 新会话先 normal 完整入场、入场完成后再落 mini，绝不出生即迷你
 * （出生即迷你摘焦点后 activity 易被原生暂停，旋转后黑屏）；
 * retained 会话直接 queueMini；mini=false 完全不变。
 */
public class EntryFormPolicyTest {
    @Test public void miniNewSessionEntersNormalThenLandsMini() {
        EntryFormPolicy.Plan plan=EntryFormPolicy.plan(true,false);
        assertEquals(EntryFormPolicy.Plan.NORMAL_THEN_MINI,plan);
        assertEquals("normal",EntryFormPolicy.entryFrame(plan));
        assertTrue(EntryFormPolicy.landsMini(plan));
        assertTrue("MINI 挂 entryControl，completeEntryInput/focusExpanded 后才执行",
            EntryFormPolicy.deferMiniToEntryControl(plan));
        assertFalse(EntryFormPolicy.queueMiniImmediately(plan));
    }

    @Test public void miniRetainedSessionQueuesMiniImmediately() {
        EntryFormPolicy.Plan plan=EntryFormPolicy.plan(true,true);
        assertEquals(EntryFormPolicy.Plan.RETAINED_MINI,plan);
        assertTrue(EntryFormPolicy.landsMini(plan));
        assertTrue(EntryFormPolicy.queueMiniImmediately(plan));
        assertFalse(EntryFormPolicy.deferMiniToEntryControl(plan));
    }

    @Test public void nonMiniRequestUnchangedForNewAndRetained() {
        for(boolean retained:new boolean[]{false,true}){
            EntryFormPolicy.Plan plan=EntryFormPolicy.plan(false,retained);
            assertEquals(EntryFormPolicy.Plan.NORMAL,plan);
            assertEquals("normal",EntryFormPolicy.entryFrame(plan));
            assertFalse(EntryFormPolicy.landsMini(plan));
            assertFalse(EntryFormPolicy.deferMiniToEntryControl(plan));
            assertFalse(EntryFormPolicy.queueMiniImmediately(plan));
        }
    }

    /** 状态机序列：入场全程 normal，COVER_READY/APPEARED 后 MINI 才切 mini。 */
    @Test public void newSessionStateStaysNormalThroughEntryThenMini() {
        WindowSessionState entering=WindowSessionState.initial().next(BEGIN_ENTRY);
        assertEquals("normal",entering.frame());
        assertTrue(entering.entering());
        WindowSessionState entered=entering.next(COVER_READY);
        assertEquals("normal",entered.frame());
        assertFalse(entered.entering());
        WindowSessionState mini=entered.next(MINI);
        assertEquals("mini",mini.frame());
        assertFalse(mini.entering());
    }
}
