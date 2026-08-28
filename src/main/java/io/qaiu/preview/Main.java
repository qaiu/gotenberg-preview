package io.qaiu.preview;

import io.qaiu.preview.cache.PdfCache;
import io.qaiu.preview.convert.ConvertService;
import io.vertx.config.ConfigRetriever;
import io.vertx.config.ConfigRetrieverOptions;
import io.vertx.config.ConfigStoreOptions;
import io.vertx.core.DeploymentOptions;
import io.vertx.core.Vertx;
import io.vertx.core.VertxOptions;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class Main {

    private static final Logger log = LoggerFactory.getLogger(Main.class);

    private static final String[][] SCALARS = {
            {"PREVIEW_PORT", "port", "int"},
            {"PREVIEW_GOTENBERGURL", "gotenbergUrl", "str"},
            {"PREVIEW_GOTENBERGUSER", "gotenbergUser", "str"},
            {"PREVIEW_GOTENBERGPASS", "gotenbergPass", "str"},
            {"PREVIEW_TOKENSECRET", "tokenSecret", "str"},
            {"PREVIEW_CACHEDIR", "cacheDir", "str"},
            {"PREVIEW_FRAMEANCESTORS", "frameAncestors", "str"},
            {"PREVIEW_CONVERTCONCURRENCY", "convertConcurrency", "int"},
    };
    private static final String[][] LISTS = {
            {"PREVIEW_APIKEYS", "apiKeys"},
            {"PREVIEW_ALLOWEDHOSTS", "allowedHosts"},
    };

    public static void main(String[] args) {
        System.setProperty("vertx.logger-delegate-factory-class-name",
                "io.vertx.core.logging.SLF4JLogDelegateFactory");

        Vertx vertx = Vertx.vertx(new VertxOptions()
                .setMaxEventLoopExecuteTime(5_000_000_000L));

        JsonArray envKeys = new JsonArray();
        for (String[] s : SCALARS) envKeys.add(s[0]);
        for (String[] s : LISTS) envKeys.add(s[0]);

        ConfigRetriever retriever = ConfigRetriever.create(vertx, new ConfigRetrieverOptions()
                .addStore(new ConfigStoreOptions()
                        .setType("file").setFormat("json")
                        .setConfig(new JsonObject().put("path", "config.json"))
                        .setOptional(true))
                .addStore(new ConfigStoreOptions()
                        .setType("env")
                        .setConfig(new JsonObject().put("keys", envKeys))));

        retriever.getConfig()
                .map(Main::normalize)
                .compose(json -> {
                    PreviewConfig cfg = PreviewConfig.from(json);
                    cfg.validate();

                    // 进程级共享：缓存索引、single-flight 表、并发闸门必须只有一份
                    PdfCache cache = new PdfCache(vertx, cfg);
                    ConvertService converter = new ConvertService(vertx, cfg, cache);

                    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                        cache.stop();
                        converter.close();
                    }));

                    return cache.start().compose(v -> vertx.deployVerticle(
                            () -> new PreviewVerticle(cfg, cache, converter),
                            new DeploymentOptions().setInstances(
                                    Math.min(4, Runtime.getRuntime().availableProcessors()))));
                })
                .onSuccess(id -> log.info("preview service started"))
                .onFailure(err -> {
                    log.error("startup failed: {}", err.getMessage());
                    vertx.close().onComplete(v -> System.exit(1));
                });
    }

    private static JsonObject normalize(JsonObject raw) {
        JsonObject out = raw.copy();
        for (String[] s : SCALARS) {
            Object v = raw.getValue(s[0]);
            out.remove(s[0]);
            if (v == null || String.valueOf(v).isBlank()) continue;
            String str = String.valueOf(v).trim();
            out.put(s[1], s[2].equals("int") ? Integer.parseInt(str) : str);
        }
        for (String[] s : LISTS) {
            Object v = raw.getValue(s[0]);
            out.remove(s[0]);
            if (v == null) continue;
            JsonArray arr = new JsonArray();
            for (String x : String.valueOf(v).split(",")) if (!x.isBlank()) arr.add(x.trim());
            if (!arr.isEmpty()) out.put(s[1], arr);
        }
        return out;
    }
}
