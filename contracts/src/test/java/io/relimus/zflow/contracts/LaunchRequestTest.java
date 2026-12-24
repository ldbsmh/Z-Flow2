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
    public void validityAcceptsRealPackageShapes() {
        assertTrue(LaunchRequest.app("android", 0, -1, false, null).isValid());
        assertTrue(LaunchRequest.app("com.example.my_app2", 0, -1, false, null).isValid());
        assertTrue(LaunchRequest.app("a.b", 0, -1, false, null).isValid());
        // 恰好 256 字符合法，257 不合法。
        assertTrue(LaunchRequest.app("a".repeat(256), 0, -1, false, null).isValid());
        assertFalse(LaunchRequest.app("a".repeat(257), 0, -1, false, null).isValid());
    }

    @Test
    public void validityRejectsMalformedPackageNames() {
        String[] bad = {
                "1com.example",      // 段以数字开头
                "com.1example",
                "_com.example",      // 段以下划线开头
                ".com.example",      // 首点 / 空段
                "com.example.",      // 尾点 / 空段
                "com..example",      // 双点空段
                "com-example.app",   // 连字符
                "com/example.app",   // 斜杠注入
                "com.example;rm",    // 分号注入
                "com.example app",   // 空白
                " com.example",      // 首空白不修剪、直接拒绝
                "com.example\n",
                "com.例子",           // 非 ASCII
                ".", "..", " ",
        };
        for (String pkg : bad) {
            assertFalse("应拒绝包名: " + pkg,
                    LaunchRequest.app(pkg, 0, -1, false, null).isValid());
        }
    }

    @Test
    public void sourceMappingAndDefaults() {
        assertEquals(LaunchRequest.Source.POPUP, LaunchRequest.Source.of("popup"));
        assertEquals(LaunchRequest.Source.RECENT_SWIPE, LaunchRequest.Source.of("recent_swipe"));
        assertEquals(LaunchRequest.Source.NOTIFICATION, LaunchRequest.Source.of("notification"));
        assertEquals(LaunchRequest.Source.RADIAL, LaunchRequest.Source.of("radial"));
        assertEquals(LaunchRequest.Source.SIDEBAR, LaunchRequest.Source.of("sidebar"));
        assertEquals(LaunchRequest.Source.TILE, LaunchRequest.Source.of("tile"));
        assertEquals(LaunchRequest.Source.OPEN_API, LaunchRequest.Source.of("open_api"));
        assertEquals(LaunchRequest.Source.UNKNOWN, LaunchRequest.Source.of(""));
        assertEquals(LaunchRequest.Source.UNKNOWN, LaunchRequest.Source.of("SIDEBAR"));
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
