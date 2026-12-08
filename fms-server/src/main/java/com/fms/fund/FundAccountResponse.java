package com.fms.fund;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.LocalDateTime;

public record FundAccountResponse(
    long accountId,
    String tenantCode,
    String accountCode,
    String accountName,
    String accountType,
    String accountTypeName,
    String subjectCode,
    String subjectName,
    String bankName,
    @JsonInclude(JsonInclude.Include.NON_NULL) String bankAccountNo,
    String branchInfo,
    @JsonInclude(JsonInclude.Include.NON_NULL) String maskedAccountNo,
    String currencyCode,
    String currencyName,
    boolean enabled,
    BigDecimal currentBalance,
    LocalDateTime updatedAt,
    String version
) {
    static FundAccountResponse from(FundAccount account) {
        return from(account, account.maskedAccountNo());
    }

    static FundAccountResponse from(FundAccount account, String maskedAccountNo) {
        return new FundAccountResponse(
            account.accountId(),
            account.tenantCode(),
            account.accountCode(),
            account.accountName(),
            account.accountType(),
            "BANK".equals(account.accountType()) ? "银行账户" : "现金账户",
            account.subjectCode(),
            account.subjectName(),
            account.bankName(),
            null,
            account.branchInfo(),
            maskedAccountNo,
            account.currencyCode(),
            "CNY".equals(account.currencyCode()) ? "人民币" : account.currencyCode(),
            account.enabled(),
            account.currentBalance(),
            account.updatedAt(),
            Long.toString(account.revision())
        );
    }
}
