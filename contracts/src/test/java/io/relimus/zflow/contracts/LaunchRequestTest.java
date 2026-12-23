package io.relimus.zflow.contracts;

import org.junit.Test;

import static org.junit.Assert.*;

public class LaunchRequestTest {

    @Test
    public void appRequestCarriesTaskAndMini() {
        var r = LaunchRequest.app("com.tencent.mm", 0, 42, true, LaunchRequest.Source.RECENT_SWIPE);
        assertTrue(r.isValid());
        assertEquals("com.tencent.mm", r.getPackageName());
        assertEquals(0, r.getUserId());
        assertEquals(42, r.getTaskId());
        assertTrue(r.isMini());
        assertFalse(r.isNotification());
    }

    @Test
    public void notificationRequestHasNoTask() {
        var r = LaunchRequest.notification("com.a", 10, LaunchRequest.Source.NOTIFICATION);
        assertTrue(r.isValid());
        assertEquals(-1, r.getTaskId());
        assertTrue(r.isNotification());
        assertFalse(r.isMini());
    }

    @Test
    public void validityRejectsBadValues() {
        assertFalse(LaunchRequest.app("", 0, -1, false, null).isValid());
        assertFalse(LaunchRequest.app(null, 0, -1, false, null).isValid());
        assertFalse(LaunchRequest.app("com a", 0, -1, false, null).isValid());
        assertFalse("负用户非法", LaunchRequest.app("com.a", -1, -1, false, null).isValid());
        assertFalse("任务号小于 -1 非法", LaunchRequest.app("com.a", 0, -2, false, null).isValid());
        assertTrue(LaunchRequest.app("com.a", 0, -1, false, null).isValid());
    }

    @Test
    public void sourceMappingAndDefaults() {
        assertEquals(LaunchRequest.Source.POPUP, LaunchRequest.Source.of("popup"));
        assertEquals(LaunchRequest.Source.RECENT_SWIPE, LaunchRequest.Source.of("recent_swipe"));
        assertEquals(LaunchRequest.Source.UNKNOWN, LaunchRequest.Source.of("whatever"));
        assertEquals(LaunchRequest.Source.UNKNOWN, LaunchRequest.Source.of(null));
        assertEquals(LaunchRequest.Source.UNKNOWN,
                LaunchRequest.app("com.a", 0, -1, false, null).getSource());
    }

    @Test
    public void equalityOfValues() {
        var a = LaunchRequest.app("com.a", 0, 7, true, LaunchRequest.Source.RADIAL);
        var b = LaunchRequest.app("com.a", 0, 7, true, LaunchRequest.Source.RADIAL);
        var c = LaunchRequest.app("com.a", 0, 8, true, LaunchRequest.Source.RADIAL);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertNotEquals(a, c);
    }
}
