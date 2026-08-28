package io.qaiu.preview.source;

import io.qaiu.preview.PreviewConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.file.OpenOptions;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import io.vertx.ext.web.codec.BodyCodec;

import java.nio.file.Path;

public class SourceFetcher {

    private final Vertx vertx;
    private final PreviewConfig cfg;
    private final WebClient client;

    public SourceFetcher(Vertx vertx, PreviewConfig cfg) {
        this.vertx = vertx;
        this.cfg = cfg;
        this.client = WebClient.create(vertx, new WebClientOptions()
                .setFollowRedirects(true)
                .setMaxRedirects(5)
                .setConnectTimeout(10_000)
                .setIdleTimeout(60)
                .setUserAgent("qaiu-preview/1.0")
                .setTryUseCompression(false));
    }

    /** 下载到 dest，返回实际字节数。 */
    public Future<Long> fetch(String url, Path dest) {
        return SsrfGuard.check(vertx, url, cfg.blockPrivateNetwork(), cfg.allowedHosts())
                .compose(v -> vertx.fileSystem().open(dest.toString(),
                        new OpenOptions().setCreate(true).setTruncateExisting(true).setWrite(true)))
                .compose(file -> {
                    LimitedWriteStream limited = new LimitedWriteStream(file, cfg.maxSourceBytes());
                    return client.getAbs(url)
                            .timeout(cfg.fetchTimeoutMs())
                            .as(BodyCodec.pipe(limited, true))
                            .send()
                            .compose(resp -> {
                                if (resp.statusCode() / 100 != 2)
                                    return Future.failedFuture(
                                            new FetchException("upstream status " + resp.statusCode()));
                                if (limited.written() == 0)
                                    return Future.failedFuture(new FetchException("empty body"));
                                return Future.succeededFuture(limited.written());
                            })
                            .onFailure(err -> vertx.fileSystem().delete(dest.toString()));
                });
    }

    public void close() { client.close(); }

    public static class FetchException extends RuntimeException {
        public FetchException(String m) { super(m); }
    }
}
