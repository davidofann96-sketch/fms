package com.fms.external;

import com.fms.common.exception.BusinessException;
import com.fms.external.ExternalSigningKeyStore.ExternalSigningClient;
import com.fms.external.ExternalSigningKeyStore.StoredSigningKey;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class ExternalSignatureVerifier {
    private static final Duration TIMESTAMP_TOLERANCE = Duration.ofMinutes(5);
    private final ExternalSigningKeyStore keyStore;
    private final ExternalSecretProtector secretProtector;
    private final ExternalSignatureCanonicalizer canonicalizer;
    private final ExternalReplayGuard replayGuard;

    ExternalSignatureVerifier(
        ExternalSigningKeyStore keyStore,
        ExternalSecretProtector secretProtector,
        ExternalSignatureCanonicalizer canonicalizer,
        ExternalReplayGuard replayGuard
    ) {
        this.keyStore = keyStore;
        this.secretProtector = secretProtector;
        this.canonicalizer = canonicalizer;
        this.replayGuard = replayGuard;
    }

    ExternalSigningClient verify(
        String clientId,
        String timestampValue,
        String nonce,
        String signature,
        String method,
        String normalizedPath,
        byte[] rawBody,
        Instant now
    ) {
        if (clientId == null || clientId.isBlank() ||
            timestampValue == null || timestampValue.isBlank() ||
            nonce == null || nonce.length() < 8 || nonce.length() > 128 ||
            signature == null || !signature.matches("^[0-9a-f]{64}$")) {
            throw unauthorized();
        }

        Instant timestamp;
        try {
            timestamp = Instant.ofEpochSecond(Long.parseLong(timestampValue));
        } catch (RuntimeException exception) {
            throw unauthorized();
        }
        if (Duration.between(timestamp, now).abs().compareTo(TIMESTAMP_TOLERANCE) > 0) {
            throw unauthorized();
        }

        ExternalSigningClient client = keyStore.findClient(clientId)
            .filter(item -> item.status().equals("ENABLED"))
            .orElseThrow(this::unauthorized);
        String canonical;
        try {
            canonical = canonicalizer.canonical(
                method,
                normalizedPath,
                timestampValue,
                nonce,
                rawBody
            );
        } catch (IllegalArgumentException exception) {
            throw unauthorized();
        }
        byte[] supplied = HexFormat.of().parseHex(signature);
        boolean verified = false;
        LocalDateTime localNow = LocalDateTime.ofInstant(now, ZoneId.systemDefault());
        for (StoredSigningKey stored : keyStore.findUsableKeys(clientId, localNow)) {
            byte[] plain = secretProtector.unprotect(stored.encryptedSigningKey());
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(plain, "HmacSHA256"));
                byte[] expected = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
                try {
                    verified |= MessageDigest.isEqual(expected, supplied);
                } finally {
                    Arrays.fill(expected, (byte) 0);
                }
            } catch (Exception exception) {
                throw new IllegalStateException("External signature verification failed.", exception);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
        Arrays.fill(supplied, (byte) 0);
        if (!verified || !replayGuard.consume(clientId, nonce, timestamp)) {
            throw unauthorized();
        }
        return client;
    }

    private BusinessException unauthorized() {
        return new BusinessException(4801, "外部接口鉴权失败", HttpStatus.UNAUTHORIZED);
    }
}
