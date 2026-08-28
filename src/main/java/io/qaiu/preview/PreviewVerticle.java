package io.qaiu.preview;

import io.qaiu.preview.auth.SignedToken;
import io.qaiu.preview.cache.PdfCache;
import io.qaiu.preview.convert.ConcurrencyGate;
import io.qaiu.preview.convert.ConvertOptions;
import io.qaiu.preview.convert.ConvertService;
import io.qaiu.preview.convert.GotenbergClient;
import io.qaiu.preview.source.FormatDetector;
import io.qaiu.preview.source.LimitedWriteStream;
import io.qaiu.preview.source.SourceFetcher;
import io.qaiu.preview.source.SsrfGuard;
import io.vertx.core.AbstractVerticle;
import io.vertx.core.Promise;
import io.vertx.core.http.HttpServerOptions;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;

public class PreviewVerticle extends AbstractVerticle {

    private static final Logger log = LoggerFactory.getLogger(PreviewVerticle.class);

    private final PreviewConfig cfg;
    private final PdfCache cache;
    private final ConvertService converter;

    /** cache / converter 由 Main 创建并在所有实例间共享，
     *  否则 single-flight 和并发闸门会按实例各算各的。 */
    public PreviewVerticle(PreviewConfig cfg, PdfCache cache, ConvertService converter) {
        this.cfg = cfg;
        this.cache = cache;
        this.converter = converter;
    }

    @Override
    public void start(Promise<Void> startPromise) {
        Router router = Router.router(vertx);
        router.route().handler(this::securityHeaders);

        // ---- 内部接口：签发预览凭证，只允许持 API Key 的业务系统调用 ----
        router.post("/api/v1/preview/sign")
              .handler(BodyHandler.create().setBodyLimit(16 * 1024))
              .handler(this::apiKeyAuth)
              .handler(this::sign);

        // ---- 对外接口：凭 token 取 PDF，可直接丢给 pdf.js / iframe ----
        router.get("/p/:token").handler(this::preview);

        router.get("/healthz").handler(ctx -> ctx.json(new JsonObject()
                .put("ok", true).put("converter", converter.stats())));

        vertx.createHttpServer(new HttpServerOptions()
                        .setCompressionSupported(true)
                        .setIdleTimeout(120))
             .requestHandler(router)
             .listen(cfg.port())
             .onSuccess(s -> {
                 log.info("preview instance listening on {}", cfg.port());
                 startPromise.complete();
             })
             .onFailure(startPromise::fail);
    }

    // ================= handlers =================

    private void securityHeaders(RoutingContext ctx) {
        ctx.response()
           .putHeader("X-Content-Type-Options", "nosniff")
           .putHeader("Referrer-Policy", "no-referrer")
           // PDF 里可以带 JS，sandbox 掉；同源嵌入用 frame-ancestors 收紧
           .putHeader("Content-Security-Policy", "sandbox; frame-ancestors " + cfg.frameAncestors());
        ctx.next();
    }

    private void apiKeyAuth(RoutingContext ctx) {
        String key = ctx.request().getHeader("X-Api-Key");
        if (key == null || !constantTimeContains(cfg.apiKeys(), key)) {
            fail(ctx, 401, "invalid api key");
            return;
        }
        ctx.next();
    }

    /**
     * body: {
     *   "cacheKey": "netdisk:lanzou:abc123",   // 必填，业务稳定 ID
     *   "url":      "https://.../x.doc?sign=", // 必填，可带临时签名
     *   "filename": "报表.xls",
     *   "ttlSec":   900,
     *   "bindIp":   "1.2.3.4",
     *   "options":  { "landscape": false, "singlePageSheets": true }
     * }
     */
    private void sign(RoutingContext ctx) {
        JsonObject b = ctx.body().asJsonObject();
        if (b == null) { fail(ctx, 400, "json body required"); return; }

        String cacheKey = b.getString("cacheKey");
        String url = b.getString("url");
        if (cacheKey == null || cacheKey.isBlank()) { fail(ctx, 400, "cacheKey required"); return; }
        if (url == null || url.isBlank()) { fail(ctx, 400, "url required"); return; }

        long ttl = b.getLong("ttlSec", cfg.tokenTtlSec());
        if (ttl <= 0 || ttl > 86400L) {
            fail(ctx, 400, "ttlSec must be between 1 and 86400");
            return;
        }
        ConvertOptions opts = ConvertOptions.from(b.getJsonObject("options"));

        JsonObject payload = new JsonObject()
                .put("k", cacheKey)
                .put("u", url)
                .put("n", b.getString("filename", "file.doc"))
                .put("e", System.currentTimeMillis() / 1000 + ttl)
                .put("o", opts.toJson());

        String bindIp = b.getString("bindIp");
        if (cfg.bindClientIp() && bindIp != null && !bindIp.isBlank())
            payload.put("b", SignedToken.ipFingerprint(bindIp, cfg.tokenSecret()));

        String token = SignedToken.sign(payload, cfg.tokenSecret());

        ctx.json(new JsonObject()
                .put("token", token)
                .put("previewPath", "/p/" + token)
                .put("expiresAt", payload.getLong("e")));
    }

    private void preview(RoutingContext ctx) {
        JsonObject p;
        try {
            p = SignedToken.verify(ctx.pathParam("token"), cfg.tokenSecret(), clientIp(ctx));
        } catch (SignedToken.TokenException e) {
            fail(ctx, 403, e.getMessage());
            return;
        }

        ConvertOptions opts = ConvertOptions.from(p.getJsonObject("o"));
        String storageKey = PdfCache.storageKey(p.getString("k"), opts.fingerprint());

        // 产物不可变，ETag 就是 storageKey
        String etag = "\"" + storageKey.substring(0, 32) + "\"";
        if (etag.equals(ctx.request().getHeader("If-None-Match"))) {
            ctx.response().setStatusCode(304).end();
            return;
        }

        converter.obtain(new ConvertService.Request(
                        storageKey, p.getString("u"), p.getString("n"), opts))
                .onSuccess(pdf -> sendPdf(ctx, pdf, etag, p.getString("n")))
                .onFailure(err -> fail(ctx, statusOf(err), err.getMessage()));
    }

    private void sendPdf(RoutingContext ctx, Path pdf, String etag, String origName) {
        String base = origName == null ? "preview" : origName.replaceAll("\\.[^.]+$", "");
        String fn = URLEncoder.encode(base + ".pdf", StandardCharsets.UTF_8).replace("+", "%20");

        ctx.response()
           .putHeader("Content-Type", "application/pdf")
           .putHeader("ETag", etag)
           // token 有时效但产物不可变 —— private 防公共 CDN 串号
           .putHeader("Cache-Control", "private, max-age=" + cfg.browserCacheSec() + ", immutable")
           .putHeader("Content-Disposition", "inline; filename*=UTF-8''" + fn)
           .sendFile(pdf.toString())
           .onFailure(e -> log.warn("send failed", e));
    }

    private int statusOf(Throwable e) {
        if (e instanceof SsrfGuard.RejectedException) return 400;
        if (e instanceof FormatDetector.UnsupportedFormatException) return 415;
        if (e instanceof LimitedWriteStream.TooLargeException) return 413;
        if (e instanceof SourceFetcher.FetchException) return 502;
        if (e instanceof GotenbergClient.PermanentConvertException) return 422;
        if (e instanceof GotenbergClient.TransientConvertException) return 502;
        if (e instanceof ConcurrencyGate.OverloadedException) return 503;
        return 500;
    }

    private void fail(RoutingContext ctx, int code, String msg) {
        if (ctx.response().ended()) return;
        ctx.response().setStatusCode(code)
           .putHeader("Content-Type", "application/json")
           .end(new JsonObject().put("error", msg).encode());
    }

    private String clientIp(RoutingContext ctx) {
        // 生产环境务必确认 XFF 由自己的入口层写入，否则可伪造
        String xff = ctx.request().getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) return xff.split(",")[0].trim();
        return ctx.request().remoteAddress().host();
    }

    private static boolean constantTimeContains(java.util.Set<String> keys, String candidate) {
        byte[] c = candidate.getBytes(StandardCharsets.UTF_8);
        boolean found = false;
        for (String k : keys)
            found |= MessageDigest.isEqual(k.getBytes(StandardCharsets.UTF_8), c);
        return found;
    }
}
