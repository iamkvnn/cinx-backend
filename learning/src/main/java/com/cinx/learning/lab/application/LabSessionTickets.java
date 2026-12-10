package com.cinx.learning.lab.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Signs the tickets the runner checks (contracts/labs/cinx-lab-session-socket.md): {@code <payload>.<signature>}, the payload
 * the base64url JSON of sid, uid, p, exp and a nonce, the signature the HMAC-SHA256 of the payload string as sent.
 */
@Component
@RequiredArgsConstructor
public class LabSessionTickets {
    public static final String SOCKET = "socket";
    public static final String PREVIEW = "preview";
    public static final String ARCHIVE = "archive";
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final LabSessionProperties properties;
    private final ObjectMapper json;
    private final SecureRandom random = new SecureRandom();

    /** A ticket of {@code kind} for the session and user, valid until {@code expiresAt} (whole seconds) */
    public String sign(String sessionId, String userId, String kind, Instant expiresAt) {
        return sign(sessionId, userId, kind, expiresAt, null);
    }

    /** A preview ticket names its {@code port}: the runner forwards it to that port only */
    public String sign(String sessionId, String userId, String kind, Instant expiresAt, Integer port) {
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("sid", sessionId);
        claims.put("uid", userId);
        claims.put("p", kind);
        claims.put("exp", expiresAt.getEpochSecond());
        claims.put("n", B64.encodeToString(nonce));
        if (port != null) {
            claims.put("port", port);
        }
        try {
            String payload = B64.encodeToString(json.writeValueAsBytes(claims));
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(properties.ticketSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return payload + "." + B64.encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (JsonProcessingException | GeneralSecurityException e) {
            throw new IllegalStateException("Cannot sign a lab session ticket", e);
        }
    }
}
