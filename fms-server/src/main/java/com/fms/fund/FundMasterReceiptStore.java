package com.fms.fund;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 只在已授权的资金主档命令中使用。两个密文各自认证同一组不可变业务事实。 */
@Component
class FundMasterReceiptStore {
    private static final String TABLE = "fund_master_request";
    private static final String KEY_VARIABLE = "FMS_FUND_MASTER_RECEIPT_KEY";
    private static final byte FORMAT = 1;
    private static final byte REQUEST = 1;
    private static final byte RESULT = 2;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final int HEADER_BYTES = 1 + NONCE_BYTES;
    private final SecureRandom random = new SecureRandom();
    private final FundMasterReceiptMapper mapper;

    FundMasterReceiptStore(FundMasterReceiptMapper mapper) {
        this.mapper = mapper;
    }

    record Receipt(byte[] canonicalInput, Long expectedRevision, String resourceType,
                   long resourceId, long resultRevision, byte[] result, long auditEventId) {
        Receipt {
            canonicalInput = canonicalInput.clone();
            result = result.clone();
        }
        @Override public byte[] canonicalInput() { return canonicalInput.clone(); }
        @Override public byte[] result() { return result.clone(); }
    }

    void requireReady() {
        encryptionKey();
    }

    Optional<Receipt> find(FundBusinessScope scope, String action, String requestKey) {
        Identity identity = Identity.from(scope, action, requestKey);
        SecretKeySpec key = encryptionKey();
        BusinessTableAccess access = BusinessTableAccess.select(TABLE);
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        FundMasterReceiptMapper.Row row;
        try {
            row = mapper.find(scope, access, identity.actor(), identity.action(), identity.requestKey());
        } catch (DataAccessException failure) {
            throw unreadable();
        }
        scope.afterSql();
        if (row == null) return Optional.empty();
        byte[] aad = identity.metadata(row.expectedRevision(), row.resourceType(), row.resourceId(),
            row.resultRevision(), row.auditEventId());
        byte[] original = open(key, aad, REQUEST, row.requestCiphertext());
        byte[] result = open(key, aad, RESULT, row.resultCiphertext());
        return Optional.of(new Receipt(original, row.expectedRevision(), FundCodeBytes.decode(row.resourceType()),
            row.resourceId(), row.resultRevision(), result, row.auditEventId()));
    }

    void insert(FundBusinessScope scope, String action, String requestKey, byte[] canonicalInput,
                Long expectedRevision, String resourceType, long resourceId, long resultRevision,
                byte[] result, long auditEventId) {
        Identity identity = Identity.from(scope, action, requestKey);
        byte[] type = requiredBytes(resourceType, 32);
        byte[] aad = identity.metadata(expectedRevision, type, resourceId, resultRevision, auditEventId);
        SecretKeySpec key = encryptionKey();
        var row = new FundMasterReceiptMapper.Row(seal(key, aad, REQUEST, canonicalInput), expectedRevision,
            type, resourceId, resultRevision, seal(key, aad, RESULT, result), auditEventId);
        BusinessTableAccess access = BusinessTableAccess.insert(TABLE);
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        int affected;
        try {
            affected = mapper.insert(scope, access, identity.actor(), identity.action(), identity.requestKey(), row);
        } catch (DataAccessException failure) {
            // 驱动的重复键错误可能含原请求键，禁止将其带出持久层。
            throw writeFailed();
        }
        scope.afterSql();
        if (affected != 1) throw writeFailed();
    }

    private record Identity(long tenant, long actor, byte[] action, byte[] requestKey) {
        static Identity from(FundBusinessScope scope, String action, String requestKey) {
            Long tenant = scope.getTenantId();
            long actor = scope.getActorUserId();
            if (tenant == null || tenant <= 0 || actor <= 0) throw unreadable();
            byte[] requestBytes;
            try {
                requestBytes = requiredBytes(requestKey, 256);
            } catch (IllegalArgumentException invalid) {
                throw new BusinessException(400101, "资金主档原请求键无效", HttpStatus.BAD_REQUEST);
            }
            return new Identity(tenant, actor, requiredBytes(action, 64), requestBytes);
        }

        byte[] metadata(Long expectedRevision, byte[] type, long resourceId, long revision, long auditId) {
            if ((expectedRevision != null && expectedRevision <= 0) || resourceId <= 0 || revision <= 0
                    || auditId <= 0 || type == null || type.length == 0 || type.length > 32) throw unreadable();
            // 变长字段按长度分隔。合法修订从1起，0仅表示新建时未声明前序。
            ByteBuffer data = ByteBuffer.allocate(1 + Long.BYTES * 6 + Integer.BYTES * 3
                + action.length + requestKey.length + type.length);
            data.put(FORMAT).putLong(tenant).putLong(actor);
            data.putInt(action.length).put(action).putInt(requestKey.length).put(requestKey);
            data.putLong(expectedRevision == null ? 0L : expectedRevision);
            data.putInt(type.length).put(type).putLong(resourceId).putLong(revision).putLong(auditId);
            return data.array();
        }
    }

    private static byte[] requiredBytes(String value, int capacity) {
        if (value == null || value.isBlank() || value.length() > capacity) throw FundCodeBytes.invalid();
        return FundCodeBytes.encode(value, capacity);
    }

    private static SecretKeySpec encryptionKey() {
        String encoded = System.getenv(KEY_VARIABLE);
        if (encoded == null || encoded.length() < 43 || encoded.length() > 44) throw keyUnavailable();
        byte[] raw;
        try {
            raw = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException invalid) {
            throw keyUnavailable();
        }
        try {
            if (raw.length != 32) throw keyUnavailable();
            return new SecretKeySpec(raw, "AES");
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    private byte[] seal(SecretKeySpec key, byte[] aad, byte purpose, byte[] plain) {
        if (plain == null || plain.length > Integer.MAX_VALUE - HEADER_BYTES - TAG_BYTES) throw writeFailed();
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, key, nonce, aad, purpose);
            byte[] envelope = new byte[HEADER_BYTES + TAG_BYTES + plain.length];
            envelope[0] = FORMAT;
            System.arraycopy(nonce, 0, envelope, 1, nonce.length);
            int written = cipher.doFinal(plain, 0, plain.length, envelope, HEADER_BYTES);
            if (written != plain.length + TAG_BYTES) throw writeFailed();
            return envelope;
        } catch (GeneralSecurityException failure) {
            throw writeFailed();
        }
    }

    private static byte[] open(SecretKeySpec key, byte[] aad, byte purpose, byte[] envelope) {
        if (envelope == null || envelope.length < HEADER_BYTES + TAG_BYTES || envelope[0] != FORMAT)
            throw unreadable();
        byte[] nonce = Arrays.copyOfRange(envelope, 1, HEADER_BYTES);
        try {
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, key, nonce, aad, purpose);
            return cipher.doFinal(envelope, HEADER_BYTES, envelope.length - HEADER_BYTES);
        } catch (GeneralSecurityException failure) {
            throw unreadable();
        }
    }

    private static Cipher cipher(int mode, SecretKeySpec key, byte[] nonce, byte[] aad, byte purpose)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * Byte.SIZE, nonce));
        cipher.updateAAD(aad);
        cipher.updateAAD(new byte[]{purpose});
        return cipher;
    }

    private static BusinessException keyUnavailable() {
        return new BusinessException(409105, "资金主档收据保护配置未就绪", HttpStatus.CONFLICT);
    }

    private static BusinessException unreadable() {
        return new BusinessException(503101, "资金主档原请求结果无法核实", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private static BusinessException writeFailed() {
        return new BusinessException(500101, "资金主档原请求收据未能保存", HttpStatus.INTERNAL_SERVER_ERROR);
    }
}
