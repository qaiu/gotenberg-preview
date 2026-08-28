package io.qaiu.preview.auth;

import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SignedTokenTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef";

    @Test
    void roundTripsValidPayload() {
        JsonObject payload = new JsonObject()
                .put("k", "drive:file:hash")
                .put("e", System.currentTimeMillis() / 1000 + 60);

        JsonObject verified = SignedToken.verify(SignedToken.sign(payload, SECRET), SECRET, null);

        assertEquals("drive:file:hash", verified.getString("k"));
    }

    @Test
    void rejectsTamperedPayload() {
        JsonObject payload = new JsonObject()
                .put("k", "original")
                .put("e", System.currentTimeMillis() / 1000 + 60);
        String token = SignedToken.sign(payload, SECRET);
        String signature = token.substring(token.indexOf('.'));
        String tamperedBody = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.copy().put("k", "tampered").encode()
                        .getBytes(StandardCharsets.UTF_8));

        assertThrows(SignedToken.TokenException.class,
                () -> SignedToken.verify(tamperedBody + signature, SECRET, null));
    }

    @Test
    void rejectsTokenAtExpirationSecond() {
        JsonObject payload = new JsonObject()
                .put("e", System.currentTimeMillis() / 1000);

        assertThrows(SignedToken.TokenException.class,
                () -> SignedToken.verify(SignedToken.sign(payload, SECRET), SECRET, null));
    }

    @Test
    void enforcesClientBinding() {
        JsonObject payload = new JsonObject()
                .put("e", System.currentTimeMillis() / 1000 + 60)
                .put("b", SignedToken.ipFingerprint("203.0.113.8", SECRET));
        String token = SignedToken.sign(payload, SECRET);

        SignedToken.verify(token, SECRET, "203.0.113.8");
        assertThrows(SignedToken.TokenException.class,
                () -> SignedToken.verify(token, SECRET, "203.0.113.9"));
    }
}
