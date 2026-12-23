package dev.local.sunwindowdemo;


import org.junit.Test;

import static org.junit.Assert.*;

public class WindowSetTest {

    @Test
    public void normalSlotIgnoresMissingMiniAndRestoringSessions() {
        WindowSessionState normal=WindowSessionState.initial();
        assertFalse(WindowSet.normalOccupied(false,null));
        assertTrue(WindowSet.normalOccupied(true,normal));
        assertFalse(WindowSet.normalOccupied(true,normal.next(WindowSessionState.Event.MINI)));
        assertFalse(WindowSet.normalOccupied(true,normal.next(WindowSessionState.Event.BEGIN_RESTORE)));
        assertTrue("closing still owns its slot until restoration starts",WindowSet.normalOccupied(true,normal.next(WindowSessionState.Event.CLOSE)));
    }

    @Test
    public void onlyDifferentExistingMiniIsRetainedWhenExpanding() {
        assertTrue(WindowSet.retainDisplaced(true,true,"mini"));
        assertFalse(WindowSet.retainDisplaced(false,true,"mini"));
        assertFalse(WindowSet.retainDisplaced(true,false,"mini"));
        assertFalse(WindowSet.retainDisplaced(true,true,"normal"));
        assertFalse(WindowSet.retainDisplaced(true,true,null));
    }

    @Test
    public void limitCountsActivePlusPinned() {
        assertEquals(1, WindowSet.occupied(true, 0));
        assertEquals(2, WindowSet.occupied(true, 1));
        assertEquals(2, WindowSet.occupied(false, 2));
        assertFalse(WindowSet.overLimit(true, 1));
        assertTrue(WindowSet.overLimit(true, 2));
        assertTrue(WindowSet.overLimit(false, 3));
    }

    @Test
    public void evictionPicksOldestThatIsNotKeep() {
        assertEquals(0, WindowSet.evictCandidate(3, 1));
        assertEquals(1, WindowSet.evictCandidate(2, 0));
        assertEquals(-1, WindowSet.evictCandidate(1, 0));
        assertEquals(-1, WindowSet.evictCandidate(0, -1));
    }

    @Test
    public void entryInputWaitsOnlyWhenVisibleAndNotGuarded() {
        assertTrue(WindowSet.entryInputPending(true, false, false, false, false, false, false, true, false, false));
        assertTrue("封面未铺满也算等待", WindowSet.entryInputPending(true, false, false, false, false, false, false, false, true, false));
        assertFalse("封面已铺满不等待", WindowSet.entryInputPending(true, false, false, false, false, false, false, false, true, true));
        assertFalse("不可见", WindowSet.entryInputPending(false, false, false, false, false, false, false, true, false, false));
        assertFalse("恢复中", WindowSet.entryInputPending(true, true, false, false, false, false, false, true, false, false));
        assertFalse("全屏过渡", WindowSet.entryInputPending(true, false, false, true, false, false, false, true, false, false));
        assertFalse("旋转中", WindowSet.entryInputPending(true, false, false, false, false, false, true, true, false, false));
    }
}
