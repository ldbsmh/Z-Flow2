package io.relimus.zflow.core;

import org.junit.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class CapabilityTokenTest {

    private static final byte[] SECRET = "test-secret".getBytes(StandardCharsets.UTF_8);

    @Test
    public void tokenIsDeterministicHexOfFixedLength() {
        String a = CapabilityToken.token(SECRET, 10123);
        String b = CapabilityToken.token(SECRET, 10123);
        assertEquals(a, b);
        assertEquals(CapabilityToken.TOKEN_LENGTH, a.length());
        assertTrue(CapabilityToken.looksValid(a));
        assertNotEquals("UID 不同令牌不同", a, CapabilityToken.token(SECRET, 10124));
        assertNotEquals("密钥不同令牌不同", a,
                CapabilityToken.token("other-secret".getBytes(StandardCharsets.UTF_8), 10123));
    }

    @Test
    public void matchesIsStrictAboutShape() {
        String token = CapabilityToken.token(SECRET, 10123);
        assertTrue(CapabilityToken.matches(token, token));
        assertFalse("长度不对", CapabilityToken.matches(token, "abcd"));
        assertFalse("非十六进制", CapabilityToken.matches(token, token.substring(0, 63) + "z"));
        assertFalse("null 不匹配", CapabilityToken.matches(token, null));
        assertFalse(CapabilityToken.matches("short", token));
        assertFalse("内容不同", CapabilityToken.matches(token, CapabilityToken.token(SECRET, 1)));
    }

    @Test
    public void windowTokenExpiresAfterTwoWindows() {
        long now = CapabilityToken.WINDOW_MS * 100 + 1000;
        String token = CapabilityToken.token(SECRET, 10123, CapabilityToken.windowOf(now));
        assertTrue(CapabilityToken.matchesWindow(SECRET, 10123, token, now));
        assertTrue("上一窗口的 token 在下一窗口仍有效",
                CapabilityToken.matchesWindow(SECRET, 10123, token, now + CapabilityToken.WINDOW_MS));
        assertFalse("两个窗口后过期",
                CapabilityToken.matchesWindow(SECRET, 10123, token, now + 2 * CapabilityToken.WINDOW_MS));
        assertFalse("UID 不同不匹配",
                CapabilityToken.matchesWindow(SECRET, 10124, token, now));
        assertFalse("旧永久 token 不能冒充窗口 token",
                CapabilityToken.matchesWindow(SECRET, 10123, CapabilityToken.token(SECRET, 10123), now));
    }

}
