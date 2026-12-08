package com.fms.external;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ExternalSecretProtector {
    private static final int NONCE_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final byte FORMAT_VERSION = 1;
    private final byte[] masterKey;
    private final SecureRandom secureRandom;

    @Autowired
    ExternalSecretProtector(
        @Value("${FMS_EXTERNAL_SIGNING_MASTER_KEY:}") String encodedMasterKey
    ) {
        this(decodeMasterKey(encodedMasterKey), new SecureRandom());
    }

    ExternalSecretProtector(byte[] masterKey, SecureRandom secureRandom) {
        if (masterKey == null || masterKey.length != 32) {
            throw new IllegalStateException("External signing master key must contain 32 bytes.");
        }
        this.masterKey = masterKey.clone();
        this.secureRandom = secureRandom;
    }

    byte[] protect(byte[] plain) {
        if (plain == null || plain.length == 0) {
            throw new IllegalArgumentException("External signing key is empty.");
        }
        byte[] nonce = new byte[NONCE_LENGTH];
        secureRandom.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(masterKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce)
            );
            byte[] cipherText = cipher.doFinal(plain);
            byte[] payload = new byte[1 + nonce.length + cipherText.length];
            payload[0] = FORMAT_VERSION;
            System.arraycopy(nonce, 0, payload, 1, nonce.length);
            System.arraycopy(cipherText, 0, payload, 1 + nonce.length, cipherText.length);
            return payload;
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("External signing key encryption failed.", exception);
        } finally {
            Arrays.fill(nonce, (byte) 0);
        }
    }

    byte[] unprotect(byte[] payload) {
        if (payload == null || payload.length <= 1 + NONCE_LENGTH || payload[0] != FORMAT_VERSION) {
            throw new IllegalArgumentException("External signing key ciphertext is invalid.");
        }
        byte[] nonce = Arrays.copyOfRange(payload, 1, 1 + NONCE_LENGTH);
        byte[] cipherText = Arrays.copyOfRange(payload, 1 + NONCE_LENGTH, payload.length);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(
                Cipher.DECRYPT_MODE,
                new SecretKeySpec(masterKey, "AES"),
                new GCMParameterSpec(TAG_BITS, nonce)
            );
            return cipher.doFinal(cipherText);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("External signing key decryption failed.");
        } finally {
            Arrays.fill(nonce, (byte) 0);
            Arrays.fill(cipherText, (byte) 0);
        }
    }

    private static byte[] decodeMasterKey(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("External signing master key is unavailable.");
        }
        try {
            return Base64.getDecoder().decode(value);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("External signing master key is invalid.");
        }
    }
}
