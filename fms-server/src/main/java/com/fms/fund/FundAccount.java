package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record FundAccount(
    long accountId,
    String tenantCode,
    String accountCode,
    String accountName,
    String accountType,
    String subjectCode,
    String subjectName,
    String bankName,
    String bankAccountNo,
    String branchInfo,
    String currencyCode,
    boolean enabled,
    BigDecimal currentBalance,
    LocalDateTime createdAt,
    LocalDateTime updatedAt,
    long revision
) {
    public FundAccount(long accountId, String tenantCode, String accountCode, String accountName,
        String accountType, String subjectCode, String subjectName, String bankName, String bankAccountNo,
        String branchInfo, String currencyCode, boolean enabled, BigDecimal currentBalance,
        LocalDateTime createdAt, LocalDateTime updatedAt) {
        this(accountId, tenantCode, accountCode, accountName, accountType, subjectCode, subjectName, bankName,
            bankAccountNo, branchInfo, currencyCode, enabled, currentBalance, createdAt, updatedAt, 1);
    }

    FundAccount withRevision(long nextRevision) {
        return new FundAccount(accountId, tenantCode, accountCode, accountName, accountType, subjectCode, subjectName,
            bankName, bankAccountNo, branchInfo, currencyCode, enabled, currentBalance, createdAt, updatedAt, nextRevision);
    }

    public String maskedAccountNo() {
        if (bankAccountNo == null || bankAccountNo.isBlank()) {
            return "";
        }
        if (bankAccountNo.length() <= 4) {
            return "****";
        }
        return "****" + bankAccountNo.substring(bankAccountNo.length() - 4);
    }
}
