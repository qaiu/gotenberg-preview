package io.qaiu.preview.auth;

import io.vertx.core.json.JsonObject;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * 无状态预览凭证：base64url(payload) + "." + base64url(HMAC-SHA256(payload))
 *
 * payload 字段：
 *   k  cacheKey  —— 业务侧稳定 ID（不要用带签名参数的直链，否则缓存永不命中）
 *   u  srcUrl    —— 回源地址，可临时可变
 *   n  filename  —— 决定送给 LibreOffice 的扩展名
 *   e  exp       —— 秒级过期
 *   o  options   —— 转换参数（landscape / singlePageSheets / password ...）
 *   b  bind      —— 可选，客户端 IP 指纹
 */
public final class SignedToken {

    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64D = Base64.getUrlDecoder();

    private SignedToken() {}

    public static String sign(JsonObject payload, String secret) {
        byte[] body = payload.encode().getBytes(StandardCharsets.UTF_8);
        return B64.encodeToString(body) + "." + B64.encodeToString(hmac(body, secret));
    }

    /** 校验失败一律抛 TokenException，调用方统一映射为 403。 */
    public static JsonObject verify(String token, String secret, String clientIp) {
        if (token == null || token.isBlank()) throw new TokenException("missing token");
        int dot = token.indexOf('.');
        if (dot <= 0 || dot == token.length() - 1) throw new TokenException("malformed token");

        byte[] body, sig;
        try {
            body = B64D.decode(token.substring(0, dot));
            sig = B64D.decode(token.substring(dot + 1));
        } catch (IllegalArgumentException e) {
            throw new TokenException("malformed token");
        }

        // 定长比较，避免时序侧信道
        if (!MessageDigest.isEqual(sig, hmac(body, secret)))
            throw new TokenException("bad signature");

        JsonObject p;
        try {
            p = new JsonObject(new String(body, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new TokenException("malformed payload");
        }

        Long exp = p.getLong("e");
        if (exp == null || exp <= System.currentTimeMillis() / 1000)
            throw new TokenException("token expired");

        String bind = p.getString("b");
        if (bind != null && !bind.isBlank()) {
            if (clientIp == null || !bind.equals(ipFingerprint(clientIp, secret)))
                throw new TokenException("client mismatch");
        }
        return p;
    }

    public static String ipFingerprint(String ip, String secret) {
        return B64.encodeToString(hmac(ip.getBytes(StandardCharsets.UTF_8), secret)).substring(0, 16);
    }

    private static byte[] hmac(byte[] data, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static class TokenException extends RuntimeException {
        public TokenException(String m) { super(m); }
    }
}
