package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class OpenWaitStateTest {

    @Test
    public void updateShowsOncePerToken() {
        OpenWaitState state = new OpenWaitState();
        assertEquals(OpenWaitState.Change.KEEP, state.update(false, true, true, true, "t1", "com.a"));
        assertEquals(OpenWaitState.Change.SHOW, state.update(true, true, true, true, "t1", "com.a"));
        assertEquals("同一 token 不重复显示", OpenWaitState.Change.KEEP, state.update(true, true, true, true, "t1", "com.a"));
        assertEquals("com.a", state.packageName());
        assertEquals(OpenWaitState.Change.SHOW, state.update(true, true, true, true, "t2", "com.b"));
        assertEquals("com.b", state.packageName());
    }

    @Test
    public void invalidOrNotWaitingHides() {
        OpenWaitState state = new OpenWaitState();
        state.update(true, true, true, true, "t1", "com.a");
        assertEquals(OpenWaitState.Change.HIDE, state.update(true, false, true, true, "t1", "com.a"));
        assertNull(state.packageName());
        state.update(true, true, true, true, "t2", "com.b");
        assertEquals(OpenWaitState.Change.HIDE, state.update(true, true, false, true, "t2", "com.b"));
        assertNull(state.packageName());
    }

    @Test
    public void unpermittedKeepsCurrent() {
        OpenWaitState state = new OpenWaitState();
        state.update(true, true, true, true, "t1", "com.a");
        assertEquals(OpenWaitState.Change.KEEP, state.update(true, true, true, false, "t2", "com.b"));
        assertEquals("com.a", state.packageName());
    }

    @Test
    public void cancelMakesTokenRejected() {
        OpenWaitState state = new OpenWaitState();
        state.update(true, true, true, true, "t1", "com.a");
        assertEquals("t1", state.cancel().token());
        assertNull(state.packageName());
        assertEquals("已取消的 token 不能再显示", OpenWaitState.Change.KEEP,
                state.update(true, true, true, true, "t1", "com.a"));
        assertEquals(OpenWaitState.Change.SHOW, state.update(true, true, true, true, "t2", "com.a"));
        assertTrue(state.timeoutMatches("t2"));
        assertFalse(state.timeoutMatches("t1"));
    }
}
