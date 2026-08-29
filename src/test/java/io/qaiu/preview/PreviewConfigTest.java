package io.qaiu.preview;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PreviewConfigTest {

    private static JsonObject validConfig() {
        return new JsonObject()
                .put("apiKeys", new JsonArray().add("backend-key"))
                .put("tokenSecret", "0123456789abcdef0123456789abcdef");
    }

    @Test
    void acceptsValidMinimalConfig() {
        assertDoesNotThrow(() -> PreviewConfig.from(validConfig()).validate());
    }

    @Test
    void defaultsGotenbergUrlToLoopback() {
        PreviewConfig config = PreviewConfig.from(validConfig());
        assertEquals("http://127.0.0.1:3000", config.gotenbergUrl());
    }

    @Test
    void requiresGotenbergCredentialsAsPair() {
        PreviewConfig config = PreviewConfig.from(validConfig()
                .put("gotenbergUser", "gtb"));

        assertThrows(IllegalStateException.class, config::validate);
    }

    @Test
    void rejectsInvalidCapacityAndTimeoutLimits() {
        PreviewConfig config = PreviewConfig.from(validConfig()
                .put("maxSourceBytes", 0L));

        assertThrows(IllegalStateException.class, config::validate);
    }
}
