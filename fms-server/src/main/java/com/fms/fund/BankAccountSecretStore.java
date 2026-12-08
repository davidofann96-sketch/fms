package com.fms.fund;

import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableRouteService.BusinessTableAccess;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** 只在真实企业资金路由上写入新账户密文、同企查重值，并核实同事务读回。 */
@Component
class BankAccountSecretStore {
    private static final BusinessTableAccess SELECT = BusinessTableAccess.select("fund_account");
    private static final BusinessTableAccess UPDATE = BusinessTableAccess.update("fund_account");
    private static final BusinessTableAccess READ_VERSION = BusinessTableAccess.select("schema_version");
    private static final String PROTECTION_VERSION = "V1_1_27__fund_bank_account_protection.sql";
    private static final String PROTECTION_SHA256 = "BF42C8444CF4AB064B6B52CDB1FB373D0430690ED49B2E8D10DA03E30B2B044C";
    private final BankAccountProtection protection;
    private final BankAccountProtectionMapper mapper;

    BankAccountSecretStore(BankAccountProtection protection, BankAccountProtectionMapper mapper) {
        this.protection = protection;
        this.mapper = mapper;
    }

    void requireWritable(FundBusinessScope scope) {
        protection.requireReady();
        requireFinalShape(scope);
    }

    boolean usesLegacyBankNumbers(FundBusinessScope scope) {
        return sql(scope, SELECT, access -> mapper.hasLegacyShape(scope.getTable(access)));
    }

    boolean usesProtectedBankNumbers(FundBusinessScope scope) {
        return sql(scope, SELECT, access -> mapper.hasFinalShape(scope.getTable(access)))
            && PROTECTION_SHA256.equals(sql(scope, READ_VERSION,
                access -> mapper.protectionVersionSha(scope, access, PROTECTION_VERSION)));
    }

    String readProtectedNumber(FundBusinessScope scope, long accountId) {
        var row = sql(scope, SELECT, access -> mapper.findById(scope, access, accountId));
        if (row == null || row.id() != accountId) throw unavailable();
        return decodeNumber(scope.getTenantId(), row);
    }

    String readLegacyNumber(FundBusinessScope scope, long accountId) {
        var row = sql(scope, SELECT, access -> mapper.findById(scope, access, accountId));
        if (row == null || row.id() != accountId || row.ciphertext() == null || row.identity() == null
            || row.ciphertext().length > 256 || !MessageDigest.isEqual(row.ciphertext(), row.identity())) throw unavailable();
        try {
            String number = FundCodeBytes.decode(row.ciphertext());
            if (number == null || number.isBlank()) throw unavailable();
            return number;
        } finally {
            Arrays.fill(row.ciphertext(), (byte) 0);
            Arrays.fill(row.identity(), (byte) 0);
        }
    }

    Map<Long, String> readProtectedMasks(FundBusinessScope scope, List<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        long tenantId = scope.getTenantId();
        var rows = sql(scope, SELECT, access -> mapper.findByIds(scope, access, ids));
        var result = new HashMap<Long, String>();
        for (var row : rows) {
            if (row == null || !ids.contains(row.id()) || result.putIfAbsent(row.id(), mask(decodeNumber(tenantId, row))) != null) {
                throw unavailable();
            }
        }
        if (result.size() != ids.size()) throw unavailable();
        return result;
    }

    List<BankAccountProtectionMapper.SearchAccount> searchWindow(FundBusinessScope scope, long afterId,
        String keyword, Boolean enabled, int limit) {
        return sql(scope, SELECT, access -> mapper.searchWindow(scope, access, afterId, keyword, enabled, limit));
    }

    String searchMask(FundBusinessScope scope, BankAccountProtectionMapper.SearchAccount row) {
        return mask(decodeNumber(scope.getTenantId(),
            new BankAccountProtectionMapper.ProtectedAccount(row.id(), row.ciphertext(), row.identity())));
    }

    static String mask(String number) {
        if (number == null || number.isBlank()) return null;
        int length = number.codePointCount(0, number.length());
        return length <= 4 ? "****" : "****" + number.substring(number.offsetByCodePoints(0, length - 4));
    }

    private String decodeNumber(long tenantId, BankAccountProtectionMapper.ProtectedAccount row) {
        byte[] original = verifiedOriginal(tenantId, row);
        try { return FundCodeBytes.decode(original); }
        finally { Arrays.fill(original, (byte) 0); }
    }

    void initialize(FundBusinessScope scope, long accountId, String accountNo) {
        if (accountId <= 0 || accountNo == null || accountNo.isBlank()) throw unavailable();
        long tenantId = scope.getTenantId();
        byte[] original = FundCodeBytes.encode(accountNo, 256);
        try {
            byte[] identity = protection.identity(tenantId, original);
            var candidate = sql(scope, SELECT, access -> mapper.findIdentity(scope, access, identity));
            if (candidate != null) {
                byte[] found = verifiedOriginal(tenantId, candidate);
                try {
                    if (MessageDigest.isEqual(original, found)) {
                        throw new BusinessException(4709, "银行账号已存在", HttpStatus.BAD_REQUEST);
                    }
                    throw unavailable();
                } finally {
                    Arrays.fill(found, (byte) 0);
                }
            }
            // 已有银行行应继续由同一个稳定查重密钥解释。错误换钥或未完成转换不能据索引查空继续创建。
            var existing = sql(scope, SELECT, access -> mapper.findFirstOther(scope, access, accountId));
            if (existing != null) Arrays.fill(verifiedOriginal(tenantId, existing), (byte) 0);

            byte[] ciphertext = protection.encrypt(tenantId, accountId, original);
            if (sql(scope, UPDATE, access -> mapper.initialize(scope, access, accountId, ciphertext, identity)) != 1) {
                throw unavailable();
            }
            var row = sql(scope, SELECT, access -> mapper.findById(scope, access, accountId));
            byte[] stored = verifiedOriginal(tenantId, row);
            try {
                if (row.id() != accountId || !MessageDigest.isEqual(original, stored)) throw unavailable();
            } finally {
                Arrays.fill(stored, (byte) 0);
            }
        } finally {
            Arrays.fill(original, (byte) 0);
        }
    }

    private void requireFinalShape(FundBusinessScope scope) {
        if (!usesProtectedBankNumbers(scope)) throw unavailable();
    }

    private byte[] verifiedOriginal(long tenantId, BankAccountProtectionMapper.ProtectedAccount row) {
        if (row == null || row.id() <= 0 || row.ciphertext() == null || row.identity() == null || row.identity().length != 32) {
            throw unavailable();
        }
        byte[] original = protection.decrypt(tenantId, row.id(), row.ciphertext());
        boolean verified = false;
        try {
            verified = MessageDigest.isEqual(row.identity(), protection.identity(tenantId, original));
            if (!verified) throw unavailable();
            return original;
        } finally {
            if (!verified) Arrays.fill(original, (byte) 0);
        }
    }

    private static <T> T sql(FundBusinessScope scope, BusinessTableAccess access, Function<BusinessTableAccess, T> action) {
        scope.beforeSql();
        FundBusinessScope.requireForSql(scope, access);
        T result;
        try { result = action.apply(access); }
        catch (DataAccessException failure) { throw unavailable(); }
        scope.afterSql();
        return result;
    }

    private static BusinessException unavailable() {
        return new BusinessException(409105, "银行账号的安全存储未就绪", HttpStatus.CONFLICT);
    }
}
