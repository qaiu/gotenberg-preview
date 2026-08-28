package io.qaiu.preview.convert;

import io.qaiu.preview.PreviewConfig;
import io.qaiu.preview.source.FormatDetector;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import io.vertx.core.file.OpenOptions;
import io.vertx.ext.web.client.HttpRequest;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import io.vertx.ext.web.codec.BodyCodec;
import io.vertx.ext.web.multipart.MultipartForm;

import java.nio.file.Path;

/** POST /forms/libreoffice/convert */
public class GotenbergClient {

    private final Vertx vertx;
    private final PreviewConfig cfg;
    private final WebClient client;

    public GotenbergClient(Vertx vertx, PreviewConfig cfg) {
        this.vertx = vertx;
        this.cfg = cfg;
        this.client = WebClient.create(vertx, new WebClientOptions()
                .setConnectTimeout(10_000)
                .setIdleTimeout((int) (cfg.convertTimeoutMs() / 1000) + 30));
    }

    public Future<Void> convert(Path src, FormatDetector.Result fmt,
                                ConvertOptions opts, Path out, String requestId) {

        MultipartForm form = MultipartForm.create()
                .binaryFileUpload("files", "input." + fmt.ext(), src.toString(),
                        "application/octet-stream");

        // 通用页面属性
        if (opts.landscape()) form.attribute("landscape", "true");
        if (opts.nativePageRanges() != null) form.attribute("nativePageRanges", opts.nativePageRanges());
        if (opts.password() != null) form.attribute("password", opts.password());
        // 预览场景关掉交互式表单域，避免渲染差异
        form.attribute("exportFormFields", "false");

        // 表格：整表打一页，否则宽表会被 LibreOffice 的默认打印范围切碎
        if (fmt.kind() == FormatDetector.Kind.XLS && opts.singlePageSheets())
            form.attribute("singlePageSheets", "true");

        return vertx.fileSystem()
                .open(out.toString(), new OpenOptions().setCreate(true).setTruncateExisting(true).setWrite(true))
                .compose(file -> {
                    HttpRequest<Void> req = client
                            .postAbs(cfg.gotenbergUrl() + "/forms/libreoffice/convert")
                            .putHeader("Gotenberg-Trace", requestId)
                            .putHeader("Gotenberg-Output-Filename", "preview")
                            .timeout(cfg.convertTimeoutMs())
                            .as(BodyCodec.pipe(file, true));

                    if (!cfg.gotenbergUser().isBlank())
                        req.basicAuthentication(cfg.gotenbergUser(), cfg.gotenbergPass());

                    return req.sendMultipartForm(form).compose(resp -> switch (resp.statusCode() / 100) {
                        case 2 -> Future.succeededFuture((Void) null);
                        // 400 = 文档本身的问题（损坏、密码错、LibreOffice 读不了），重试没意义
                        case 4 -> Future.failedFuture(new PermanentConvertException(
                                "gotenberg rejected document: " + resp.statusCode()));
                        default -> Future.failedFuture(new TransientConvertException(
                                "gotenberg failed: " + resp.statusCode()));
                    });
                })
                .onFailure(err -> vertx.fileSystem().delete(out.toString()));
    }

    public void close() { client.close(); }

    /** 文档问题，别重试，直接把失败缓存起来。 */
    public static class PermanentConvertException extends RuntimeException {
        public PermanentConvertException(String m) { super(m); }
    }

    /** 服务端问题（多为内存压力），可重试一次。 */
    public static class TransientConvertException extends RuntimeException {
        public TransientConvertException(String m) { super(m); }
    }
}
