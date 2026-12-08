package com.fms.fund;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public record BankAccountReadResponse(
    String accountId,
    String tenantCode,
    String accountCode,
    String accountName,
    String accountType,
    String accountTypeName,
    String subjectCode,
    String subjectName,
    String bankName,
    String branchInfo,
    @JsonInclude(JsonInclude.Include.NON_NULL) String maskedAccountNo,
    @JsonInclude(JsonInclude.Include.NON_NULL) String bankAccountNo,
    String currencyCode,
    String currencyName,
    boolean enabled,
    String updatedAt,
    String version
) {
    @Override public String toString() { return "BankAccountReadResponse[accountId=" + accountId + "]"; }

    BankAccountReadResponse withAccountNumber(String masked, String full) {
        return new BankAccountReadResponse(accountId, tenantCode, accountCode, accountName, accountType, accountTypeName,
            subjectCode, subjectName, bankName, branchInfo, masked, full, currencyCode, currencyName, enabled, updatedAt, version);
    }

    public record Page(int page, int pageSize, long total, List<BankAccountReadResponse> records) { }
}
