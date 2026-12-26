package com.tomato.tomato_live_backend.payment;

import com.tomato.tomato_live_backend.common.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;

@Component
public class HmacVerifier {

    private static final long MAX_SKEW_SECONDS = 300;
    private final String webhookSecret;

    public HmacVerifier(@Value("${tomato.webhook-secret}") String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    public void verify(String signatureHeader, String rawBody) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "MISSING_SIGNATURE", "Missing X-Signature header");
        }

        String timestampStr = null;
        String providedSig = null;
        for (String part : signatureHeader.split(",")) {
            String trimmed = part.trim();
            if (trimmed.startsWith("t=")) {
                timestampStr = trimmed.substring(2).trim();
            } else if (trimmed.startsWith("v1=")) {
                providedSig = trimmed.substring(3).trim().toLowerCase();
            }
        }

        if (timestampStr == null || providedSig == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Malformed X-Signature header");
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampStr);
        } catch (NumberFormatException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Invalid signature timestamp");
        }

        long now = Instant.now().getEpochSecond();
        if (Math.abs(now - timestamp) > MAX_SKEW_SECONDS) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "REPLAY_REJECTED", "Webhook timestamp outside allowed window");
        }

        String signedPayload = timestampStr + "." + (rawBody == null ? "" : rawBody);
        String expectedSig = computeHmacSha256Hex(webhookSecret, signedPayload);

        boolean matches = MessageDigest.isEqual(
                expectedSig.getBytes(StandardCharsets.UTF_8),
                providedSig.getBytes(StandardCharsets.UTF_8)
        );
        if (!matches) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE", "Webhook signature verification failed");
        }
    }

    private String computeHmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] hash = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (Exception e) {
            throw new RuntimeException("HMAC calculation failed", e);
        }
    }
}