package io.relimus.zflow.core;

/** 广播能力令牌：按 UID 计算 HMAC-SHA256（16 进制），比较时恒定时间。 */
public final class CapabilityToken {
    private CapabilityToken() {}

    /** 16 进制令牌的固定长度。 */
    public static final int TOKEN_LENGTH = 64;

    /**
     * @param secret 应用内共享的密钥（由 app 的 BroadcastAuth 从文件读）
     * @param uid    Binder 调用方 UID
     */
    public static String token(byte[] secret, int uid) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = mac.doFinal(("zflow.broadcast.v1:" + uid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
