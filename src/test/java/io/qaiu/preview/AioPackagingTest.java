package io.qaiu.preview;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class AioPackagingTest {

    @Test
    void dockerfileKeepsSlimPreviewAsDefaultTarget() throws IOException {
        String dockerfile = Files.readString(Path.of("Dockerfile"));
        int aio = dockerfile.lastIndexOf("AS aio");
        int preview = dockerfile.lastIndexOf("AS preview");
        assertTrue(aio > 0, "missing aio stage");
        assertTrue(preview > aio, "preview must remain the last/default stage");
        assertTrue(dockerfile.contains("gotenberg/gotenberg:8"));
        assertTrue(dockerfile.contains("/app/aio-entrypoint.sh"));
    }

    @Test
    void aioEntrypointPinsGotenbergToLoopbackAndRequiresSecrets() throws IOException {
        String script = Files.readString(Path.of("docker/aio-entrypoint.sh"));
        assertTrue(script.contains("PREVIEW_TOKENSECRET"));
        assertTrue(script.contains("PREVIEW_APIKEYS"));
        assertTrue(script.contains("http://127.0.0.1:3000"));
        assertTrue(script.contains("--chromium-disable-routes=true"));
        assertTrue(script.contains("--api-enable-basic-auth"));
        assertTrue(script.contains("--api-port=3000"));
    }
}
