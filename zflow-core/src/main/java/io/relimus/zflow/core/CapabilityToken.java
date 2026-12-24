package io.relimus.zflow.core;

/** 广播能力令牌：按 UID + 时间窗口计算 HMAC-SHA256（16 进制），比较时恒定时间。 */
public final class CapabilityToken {
    private CapabilityToken() {}

    /** 16 进制令牌的固定长度。 */
    public static final int TOKEN_LENGTH = 64;

    /**
     * @param secret 应用内共享的密钥（由 app 的 BroadcastAuth 从文件读）
     * @param uid    Binder 调用方 UID
     */
    /** Token 有效窗口：5 分钟。校验接受当前与上一窗口，容忍时钟/排队延迟。 */
    public static final long WINDOW_MS = 5 * 60 * 1000L;

    public static long windowOf(long nowMs) {
        return Math.floorDiv(nowMs, WINDOW_MS);
    }

    /** 旧版永久 token，仅保留兼容；新签发请用带窗口的 {@link #token(byte[], int, long)}。 */
    public static String token(byte[] secret, int uid) {
        return hmac(secret, "zflow.broadcast.v1:" + uid);
    }

    /** 带时间窗口的 token：泄露后最多在两个窗口内可重放，不再永久有效。 */
    public static String token(byte[] secret, int uid, long window) {
        return hmac(secret, "zflow.broadcast.v2:" + uid + ":" + window);
    }

    /** 校验窗口 token：当前窗口或上一窗口任一匹配即通过（恒定时间比较）。 */
    public static boolean matchesWindow(byte[] secret, int uid, String supplied, long nowMs) {
        if (!looksValid(supplied)) return false;
        long window = windowOf(nowMs);
        boolean current = matches(token(secret, uid, window), supplied);
        boolean previous = matches(token(secret, uid, window - 1), supplied);
        return current | previous;
    }

    private static String hmac(byte[] secret, String message) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16));
                sb.append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /** 长度与字符集先过一遍；不通过时不需要再比较。 */
    public static boolean looksValid(String supplied) {
        if (supplied == null || supplied.length() != TOKEN_LENGTH) return false;
        for (int i = 0; i < supplied.length(); i++) {
            char c = supplied.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) return false;
        }
        return true;
    }

    /** 恒定时间比较：先过形状检查，再比内容。 */
    public static boolean matches(String expected, String supplied) {
        if (!looksValid(expected) || !looksValid(supplied)) return false;
        return java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                supplied.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
}
