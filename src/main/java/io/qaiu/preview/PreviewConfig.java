package io.qaiu.preview;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.util.Set;
import java.util.stream.Collectors;

/** 全局配置。config.json 可被同名大写环境变量覆盖（见 Main）。 */
public record PreviewConfig(
        int port,
        String gotenbergUrl,
        String gotenbergUser,
        String gotenbergPass,
        long convertTimeoutMs,
        int convertConcurrency,

        // 鉴权
        Set<String> apiKeys,          // 业务系统调用 /sign 的密钥
        String tokenSecret,           // 预览 token 的 HMAC 密钥
        long tokenTtlSec,
        boolean bindClientIp,         // token 绑定签发时的客户端 IP

        // 回源
        long maxSourceBytes,
        long fetchTimeoutMs,
        boolean blockPrivateNetwork,
        Set<String> allowedHosts,     // 空 = 不做域名白名单，仅靠私网拦截

        // 缓存
        String cacheDir,
        long cacheMaxBytes,
        long cacheTtlSec,
        long cacheSweepIntervalMs,
        long browserCacheSec,
        String frameAncestors
) {

    public static PreviewConfig from(JsonObject c) {
        return new PreviewConfig(
                c.getInteger("port", 8080),
                c.getString("gotenbergUrl", "http://127.0.0.1:3000"),
                c.getString("gotenbergUser", ""),
                c.getString("gotenbergPass", ""),
                c.getLong("convertTimeoutMs", 120_000L),
                c.getInteger("convertConcurrency", 4),

                strSet(c.getJsonArray("apiKeys")),
                c.getString("tokenSecret", ""),
                c.getLong("tokenTtlSec", 900L),
                c.getBoolean("bindClientIp", false),

                c.getLong("maxSourceBytes", 64L * 1024 * 1024),
                c.getLong("fetchTimeoutMs", 60_000L),
                c.getBoolean("blockPrivateNetwork", true),
                strSet(c.getJsonArray("allowedHosts")),

                c.getString("cacheDir", "/var/cache/preview"),
                c.getLong("cacheMaxBytes", 20L * 1024 * 1024 * 1024),
                c.getLong("cacheTtlSec", 7L * 86400),
                c.getLong("cacheSweepIntervalMs", 300_000L),
                c.getLong("browserCacheSec", 3600L),
                c.getString("frameAncestors", "'self'")
        );
    }

    private static Set<String> strSet(JsonArray a) {
        if (a == null) return Set.of();
        return a.stream().map(String::valueOf)
                .filter(s -> !s.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    public void validate() {
        if (tokenSecret == null || tokenSecret.length() < 32)
            throw new IllegalStateException("tokenSecret 必须 >= 32 字符，请用 PREVIEW_TOKENSECRET 注入");
        if (apiKeys.isEmpty())
            throw new IllegalStateException("apiKeys 不能为空");
    }
}
