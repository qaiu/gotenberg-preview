package io.qaiu.preview.cache;

import io.qaiu.preview.PreviewConfig;
import io.vertx.core.Future;
import io.vertx.core.Vertx;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * 产物缓存。核心前提：同一个 cacheKey 的 PDF 是不可变的，转一次可以用很久。
 *
 * 布局：{root}/{k[0:2]}/{k}.pdf        成功产物
 *       {root}/{k[0:2]}/{k}.fail      负缓存（文档本身坏了，别反复打 gotenberg）
 *
 * 淘汰：定时扫描，先按 TTL 删过期，再按 mtime 升序删到容量线以下。
 * 读命中时 touch mtime，等价于 LRU。
 */
public class PdfCache {

    private static final Logger log = LoggerFactory.getLogger(PdfCache.class);

    private final Vertx vertx;
    private final PreviewConfig cfg;
    private final Path root;
    private long sweepTimer = -1;

    public PdfCache(Vertx vertx, PreviewConfig cfg) {
        this.vertx = vertx;
        this.cfg = cfg;
        this.root = Path.of(cfg.cacheDir());
    }

    public Future<Void> start() {
        return vertx.executeBlocking(() -> {
            Files.createDirectories(root);
            return null;
        }, false).<Void>mapEmpty().onSuccess(v -> {
            sweepTimer = vertx.setPeriodic(cfg.cacheSweepIntervalMs(), id -> sweep());
            sweep();
        });
    }

    public void stop() {
        if (sweepTimer >= 0) vertx.cancelTimer(sweepTimer);
    }

    /** 业务 cacheKey + 转换参数 → 存储 key。 */
    public static String storageKey(String bizKey, String optsFingerprint) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(bizKey.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
            md.update(optsFingerprint.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public Path pdfPath(String key) { return shard(key).resolve(key + ".pdf"); }
    public Path failPath(String key) { return shard(key).resolve(key + ".fail"); }

    private Path shard(String key) { return root.resolve(key.substring(0, 2)); }

    /** 命中返回文件大小并 touch，未命中返回 -1。 */
    public Future<Long> hit(String key) {
        return vertx.executeBlocking(() -> {
            Path p = pdfPath(key);
            if (!Files.isRegularFile(p)) return -1L;
            long size = Files.size(p);
            if (size <= 0) { Files.deleteIfExists(p); return -1L; }
            try {
                Files.setLastModifiedTime(p, FileTime.fromMillis(System.currentTimeMillis()));
            } catch (IOException ignored) { }
            return size;
        }, false);
    }

    /** 负缓存命中返回错误信息，未命中返回 null。 */
    public Future<String> failure(String key) {
        return vertx.executeBlocking(() -> {
            Path p = failPath(key);
            if (!Files.isRegularFile(p)) return null;
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(p).toMillis();
            if (age > 3_600_000L) { Files.deleteIfExists(p); return null; }
            return Files.readString(p, StandardCharsets.UTF_8);
        }, false);
    }

    public Future<Void> markFailure(String key, String reason) {
        return vertx.executeBlocking(() -> {
            Files.createDirectories(shard(key));
            Files.writeString(failPath(key), reason, StandardCharsets.UTF_8);
            return null;
        }, false).mapEmpty();
    }

    /** 转换产物先写临时文件，成功后原子 move 进缓存，避免读到半截 PDF。 */
    public Future<Path> tempFile(String key) {
        return vertx.executeBlocking(() -> {
            Path dir = shard(key);
            Files.createDirectories(dir);
            return dir.resolve(key + "." + System.nanoTime() + ".tmp");
        }, false);
    }

    public Future<Void> commit(Path tmp, String key) {
        return vertx.executeBlocking(() -> {
            Files.move(tmp, pdfPath(key), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
            Files.deleteIfExists(failPath(key));
            return null;
        }, false).mapEmpty();
    }

    public void discard(Path p) {
        if (p != null) vertx.fileSystem().delete(p.toString()).onFailure(e -> {});
    }

    // ---- 淘汰 ----

    private void sweep() {
        vertx.executeBlocking(() -> {
            List<Entry> entries = new ArrayList<>();
            long total = 0;
            long ttlCutoff = System.currentTimeMillis() - cfg.cacheTtlSec() * 1000;

            try (DirectoryStream<Path> shards = Files.newDirectoryStream(root)) {
                for (Path shard : shards) {
                    if (!Files.isDirectory(shard)) continue;
                    try (DirectoryStream<Path> files = Files.newDirectoryStream(shard)) {
                        for (Path f : files) {
                            BasicFileAttributes attr;
                            try {
                                attr = Files.readAttributes(f, BasicFileAttributes.class);
                            } catch (IOException e) { continue; }
                            if (!attr.isRegularFile()) continue;

                            String name = f.getFileName().toString();
                            // 孤儿临时文件：超过 1 小时直接清
                            if (name.endsWith(".tmp")) {
                                if (attr.lastModifiedTime().toMillis() < System.currentTimeMillis() - 3_600_000L)
                                    Files.deleteIfExists(f);
                                continue;
                            }
                            long mtime = attr.lastModifiedTime().toMillis();
                            if (mtime < ttlCutoff) { Files.deleteIfExists(f); continue; }
                            entries.add(new Entry(f, mtime, attr.size()));
                            total += attr.size();
                        }
                    }
                }
            }

            if (total > cfg.cacheMaxBytes()) {
                entries.sort(Comparator.comparingLong(Entry::mtime));
                long target = (long) (cfg.cacheMaxBytes() * 0.85);
                for (Entry e : entries) {
                    if (total <= target) break;
                    if (Files.deleteIfExists(e.path())) total -= e.size();
                }
                log.info("cache swept, now {} MB", total / 1024 / 1024);
            }
            return null;
        }, false).onFailure(e -> log.warn("cache sweep failed", e));
    }

    private record Entry(Path path, long mtime, long size) {}
}
