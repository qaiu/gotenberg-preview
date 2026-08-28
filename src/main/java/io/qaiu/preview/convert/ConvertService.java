package io.qaiu.preview.convert;

import io.qaiu.preview.PreviewConfig;
import io.qaiu.preview.cache.PdfCache;
import io.qaiu.preview.source.FormatDetector;
import io.qaiu.preview.source.SourceFetcher;
import io.vertx.core.Future;
import io.vertx.core.Promise;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.OpenOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 一个 key 同时来 100 个请求，只应该转一次。
 * inflight 表把并发请求折叠到同一个 Future 上（single-flight）。
 */
public class ConvertService {

    private static final Logger log = LoggerFactory.getLogger(ConvertService.class);

    private final Vertx vertx;
    private final PreviewConfig cfg;
    private final PdfCache cache;
    private final SourceFetcher fetcher;
    private final GotenbergClient gotenberg;
    private final ConcurrencyGate gate;
    private final Map<String, Future<Path>> inflight = new ConcurrentHashMap<>();

    public ConvertService(Vertx vertx, PreviewConfig cfg, PdfCache cache) {
        this.vertx = vertx;
        this.cfg = cfg;
        this.cache = cache;
        this.fetcher = new SourceFetcher(vertx, cfg);
        this.gotenberg = new GotenbergClient(vertx, cfg);
        this.gate = new ConcurrencyGate(cfg.convertConcurrency(), cfg.convertConcurrency() * 8);
    }

    public record Request(String storageKey, String srcUrl, String filename, ConvertOptions options) {}

    /** 返回可直接下发的 PDF 路径。 */
    public Future<Path> obtain(Request req) {
        String key = req.storageKey();

        return cache.hit(key).compose(size -> {
            if (size > 0) return Future.succeededFuture(cache.pdfPath(key));

            return cache.failure(key).compose(reason -> {
                if (reason != null)
                    return Future.failedFuture(new GotenbergClient.PermanentConvertException(reason));

                // single-flight：同 key 的并发请求折叠到同一个 Future。
                // 注意不能用 computeIfAbsent + onComplete(remove)：转换同步失败时
                // remove 会在 computeIfAbsent 内部重入，ConcurrentHashMap 直接抛。
                Promise<Path> promise = Promise.promise();
                Future<Path> existing = inflight.putIfAbsent(key, promise.future());
                if (existing != null) return existing;

                gate.submit(() -> doConvert(req)).onComplete(ar -> {
                    inflight.remove(key);
                    promise.handle(ar);
                });
                return promise.future();
            });
        });
    }

    private Future<Path> doConvert(Request req) {
        String key = req.storageKey();
        String traceId = UUID.randomUUID().toString();
        Path srcTmp = Path.of(System.getProperty("java.io.tmpdir"),
                "src-" + key.substring(0, 12) + "-" + traceId + ".bin");

        long t0 = System.currentTimeMillis();

        return fetcher.fetch(req.srcUrl(), srcTmp)
                .compose(bytes -> readHead(srcTmp)
                        .map(head -> FormatDetector.detect(head, req.filename())))
                .compose(fmt -> {
                    if (fmt.kind() == FormatDetector.Kind.PDF_PASSTHROUGH) {
                        // 已经是 PDF，直接进缓存，不用绕 gotenberg
                        return cache.tempFile(key)
                                .compose(tmp -> vertx.fileSystem().move(srcTmp.toString(), tmp.toString())
                                        .map(v -> tmp));
                    }
                    return cache.tempFile(key).compose(tmp ->
                            gotenberg.convert(srcTmp, fmt, req.options(), tmp, traceId)
                                     .map(v -> tmp));
                })
                .compose(tmp -> cache.commit(tmp, key).map(v -> cache.pdfPath(key)))
                .onSuccess(p -> log.info("converted key={} in {}ms", key.substring(0, 12),
                        System.currentTimeMillis() - t0))
                .onFailure(err -> {
                    // 只有确定是文档本身的问题才写负缓存，网络/过载不写
                    if (err instanceof GotenbergClient.PermanentConvertException
                            || err instanceof FormatDetector.UnsupportedFormatException) {
                        cache.markFailure(key, err.getMessage());
                    }
                    log.warn("convert failed key={} : {}", key.substring(0, 12), err.toString());
                })
                .eventually(() -> vertx.fileSystem().delete(srcTmp.toString()).otherwiseEmpty());
    }

    private Future<Buffer> readHead(Path p) {
        return vertx.fileSystem().open(p.toString(), new OpenOptions().setRead(true))
                .compose(f -> f.read(Buffer.buffer(new byte[512]), 0, 0, 512)
                               .eventually(() -> f.close()));
    }

    public String stats() {
        return "inflight=" + inflight.size() + " running=" + gate.inFlight()
                + " queued=" + gate.queueDepth();
    }

    public void close() {
        fetcher.close();
        gotenberg.close();
    }
}
