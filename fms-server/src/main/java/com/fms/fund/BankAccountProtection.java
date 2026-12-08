package com.fms.fund;

import com.fms.common.exception.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.ProviderException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 仅供已核权限的资金主档和具名升级使用，调用方提供可信企业及账户稳定 ID。 */
@Component
class BankAccountProtection {
    private static final byte FORMAT = 1;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int HEADER_BYTES = 1 + Integer.BYTES + NONCE_BYTES;
    private static final int MAX_ACCOUNT_BYTES = 256;
    private static final String HMAC = "HmacSHA256";
    private static final byte[] ACCOUNT_PURPOSE = "fund_account.bank_account_no".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] IDENTITY_PURPOSE = "fund_account.bank_account_identity".getBytes(StandardCharsets.US_ASCII);
    private final SecureRandom random = new SecureRandom();
    private Keys configuredKeys;

    void requireReady() {
        keys();
    }

    byte[] encrypt(long tenantId, long accountId, byte[] original) {
        if (!validAccount(original)) throw invalidAccount();
        Keys keys = keys();
        byte[] nonce = new byte[NONCE_BYTES];
        try {
            random.nextBytes(nonce);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, keys.activeVersion(), keys.encryption().get(keys.activeVersion()),
                nonce, tenantId, accountId);
            byte[] envelope = new byte[HEADER_BYTES + original.length + TAG_BYTES];
            ByteBuffer.wrap(envelope).put(FORMAT).putInt(keys.activeVersion()).put(nonce);
            int written = cipher.doFinal(original, 0, original.length, envelope, HEADER_BYTES);
            if (written != original.length + TAG_BYTES) throw writeFailed();
            return envelope;
        } catch (GeneralSecurityException | ProviderException failure) {
            throw writeFailed();
        }
    }

    byte[] decrypt(long tenantId, long accountId, byte[] ciphertext) {
        if (ciphertext == null || ciphertext.length <= HEADER_BYTES + TAG_BYTES
                || ciphertext.length > HEADER_BYTES + MAX_ACCOUNT_BYTES + TAG_BYTES || ciphertext[0] != FORMAT) {
            throw unreadable();
        }
        int version = ByteBuffer.wrap(ciphertext, 1, Integer.BYTES).getInt();
        if (version <= 0) throw unreadable();
        SecretKeySpec key = keys().encryption().get(version);
        if (key == null) throw unavailable();
        byte[] nonce = Arrays.copyOfRange(ciphertext, 1 + Integer.BYTES, HEADER_BYTES);
        try {
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, version, key, nonce, tenantId, accountId);
            byte[] original = cipher.doFinal(ciphertext, HEADER_BYTES, ciphertext.length - HEADER_BYTES);
            if (validAccount(original)) return original;
            Arrays.fill(original, (byte) 0);
            throw unreadable();
        } catch (GeneralSecurityException | ProviderException failure) {
            throw unreadable();
        }
    }

    byte[] identity(long tenantId, byte[] original) {
        if (tenantId <= 0) throw unreadable();
        if (!validAccount(original)) throw invalidAccount();
        try {
            // 查重域只含稳定企业 ID 和完整原始字节，不随账户 ID 或加密密钥轮换改变。
            Mac mac = Mac.getInstance(HMAC);
            mac.init(keys().identity());
            mac.update(IDENTITY_PURPOSE);
            mac.update(ByteBuffer.allocate(Long.BYTES).putLong(tenantId).array());
            return mac.doFinal(original);
        } catch (GeneralSecurityException | ProviderException failure) {
            throw writeFailed();
        }
    }

    private static Cipher cipher(int mode, int version, SecretKeySpec key, byte[] nonce, long tenantId, long accountId)
            throws GeneralSecurityException {
        if (tenantId <= 0 || accountId <= 0) throw unreadable();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
        cipher.updateAAD(ACCOUNT_PURPOSE);
        cipher.updateAAD(ByteBuffer.allocate(1 + Integer.BYTES + 2 * Long.BYTES)
            .put(FORMAT).putInt(version).putLong(tenantId).putLong(accountId).array());
        return cipher;
    }

    private static boolean validAccount(byte[] original) {
        if (original == null || original.length == 0 || original.length > MAX_ACCOUNT_BYTES) return false;
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(original));
            try {
                return text.codePoints().anyMatch(codePoint -> !Character.isWhitespace(codePoint));
            } finally {
                while (text.hasRemaining()) text.put('\0');
            }
        } catch (CharacterCodingException invalid) {
            return false;
        }
    }

    // 密钥由进程启动时注入。仅在实际使用银行账号时加载，现金业务无需此配置。
    private synchronized Keys keys() {
        if (configuredKeys != null) return configuredKeys;
        try {
            int active = version(System.getenv("FMS_FUND_BANK_ACCOUNT_ACTIVE_KEY_VERSION"));
            String versions = System.getenv("FMS_FUND_BANK_ACCOUNT_KEYS");
            if (versions == null || versions.isEmpty()) throw unavailable();
            Map<Integer, SecretKeySpec> encryption = new HashMap<>();
            byte[] hmac = decodedKey(System.getenv("FMS_FUND_BANK_ACCOUNT_HMAC_KEY"));
            try {
                for (String entry : versions.split(";", -1)) {
                    int separator = entry.indexOf(':');
                    if (separator < 1) throw unavailable();
                    int id = version(entry.substring(0, separator));
                    byte[] aes = decodedKey(entry.substring(separator + 1));
                    try {
                        if (encryption.containsKey(id) || MessageDigest.isEqual(aes, hmac)) throw unavailable();
                        encryption.put(id, new SecretKeySpec(aes, "AES"));
                    } finally {
                        Arrays.fill(aes, (byte) 0);
                    }
                }
                if (!encryption.containsKey(active)) throw unavailable();
                configuredKeys = new Keys(active, Map.copyOf(encryption), new SecretKeySpec(hmac, HMAC));
                return configuredKeys;
            } finally {
                Arrays.fill(hmac, (byte) 0);
            }
        } catch (IllegalArgumentException | SecurityException invalid) {
            // 配置解析异常可能携带输入，禁止向外传递原异常。
            throw unavailable();
        }
    }

    private record Keys(int activeVersion, Map<Integer, SecretKeySpec> encryption, SecretKeySpec identity) {}

    private static int version(String text) {
        if (text == null || !text.matches("[1-9][0-9]{0,9}")) throw unavailable();
        return Integer.parseInt(text);
    }

    private static byte[] decodedKey(String text) {
        if (text == null || text.length() < 43 || text.length() > 44) throw unavailable();
        byte[] key = Base64.getDecoder().decode(text);
        if (key.length == 32) return key;
        Arrays.fill(key, (byte) 0);
        throw unavailable();
    }

    private static BusinessException invalidAccount() {
        return new BusinessException(400101, "银行账号无效", HttpStatus.BAD_REQUEST);
    }

    private static BusinessException unavailable() {
        return new BusinessException(409105, "银行账号的安全存储未就绪", HttpStatus.CONFLICT);
    }

    private static BusinessException unreadable() {
        return new BusinessException(503101, "银行账号存储事实无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static BusinessException writeFailed() {
        return new BusinessException(500101, "银行账号保护操作失败", HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
