package io.qaiu.preview.source;

import io.vertx.core.Vertx;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.CompletionException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SsrfGuardTest {

    private final Vertx vertx = Vertx.vertx();

    @AfterEach
    void closeVertx() {
        vertx.close().toCompletionStage().toCompletableFuture().join();
    }

    @Test
    void allowsExactAndWildcardHosts() {
        assertDoesNotThrow(() -> await("https://files.example/a.doc",
                false, Set.of("files.example")));
        assertDoesNotThrow(() -> await("https://a.storage.example/a.doc",
                false, Set.of("*.storage.example")));
    }

    @Test
    void rejectsHostOutsideAllowlist() {
        CompletionException error = assertThrows(CompletionException.class,
                () -> await("https://other.example/a.doc",
                        false, Set.of("files.example")));

        assertInstanceOf(SsrfGuard.RejectedException.class, error.getCause());
    }

    @Test
    void rejectsLoopbackAddress() {
        CompletionException error = assertThrows(CompletionException.class,
                () -> await("http://127.0.0.1/a.doc", true, Set.of()));

        assertInstanceOf(SsrfGuard.RejectedException.class, error.getCause());
    }

    @Test
    void rejectsNonHttpScheme() {
        CompletionException error = assertThrows(CompletionException.class,
                () -> await("file:///etc/passwd", true, Set.of()));

        assertInstanceOf(SsrfGuard.RejectedException.class, error.getCause());
    }

    private void await(String url, boolean blockPrivate, Set<String> allowedHosts) {
        SsrfGuard.check(vertx, url, blockPrivate, allowedHosts)
                .toCompletionStage().toCompletableFuture().join();
    }
}
