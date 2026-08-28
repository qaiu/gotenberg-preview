package io.qaiu.preview;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MainTest {

    @Test
    void normalizesAllSupportedEnvironmentTypes() {
        JsonObject normalized = Main.normalize(new JsonObject()
                .put("PREVIEW_PORT", "9090")
                .put("PREVIEW_MAXSOURCEBYTES", "1048576")
                .put("PREVIEW_BLOCKPRIVATENETWORK", "false")
                .put("PREVIEW_GOTENBERGURL", " https://gotenberg.example ")
                .put("PREVIEW_ALLOWEDHOSTS", "files.example, *.storage.example "));

        assertEquals(9090, normalized.getInteger("port"));
        assertEquals(1_048_576L, normalized.getLong("maxSourceBytes"));
        assertFalse(normalized.getBoolean("blockPrivateNetwork"));
        assertEquals("https://gotenberg.example", normalized.getString("gotenbergUrl"));
        assertEquals(new JsonArray()
                        .add("files.example")
                        .add("*.storage.example"),
                normalized.getJsonArray("allowedHosts"));
    }

    @Test
    void rejectsAmbiguousBooleanValue() {
        JsonObject raw = new JsonObject()
                .put("PREVIEW_BLOCKPRIVATENETWORK", "yes");

        assertThrows(IllegalArgumentException.class, () -> Main.normalize(raw));
    }
}
