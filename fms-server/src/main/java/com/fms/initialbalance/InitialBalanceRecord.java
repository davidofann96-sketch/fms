package com.fms.initialbalance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

record InitialBalanceRecord(
    String tenantCode,
    int year,
    String versionCode,
    String periodId,
    String subjectCode,
    BigDecimal debitAmount,
    BigDecimal creditAmount,
    LocalDate initialDate,
    String remark,
    List<InitialBalanceDetailRecord> details,
    String balanceDirection,
    String amountText,
    List<InitialBalanceCombination> combinations
) {
    InitialBalanceRecord {
        combinations = combinations == null ? List.of() : List.copyOf(combinations);
    }

    InitialBalanceRecord(String tenantCode, int year, String versionCode, String periodId, String subjectCode,
        BigDecimal debitAmount, BigDecimal creditAmount, LocalDate initialDate, String remark,
        List<InitialBalanceDetailRecord> details, String balanceDirection, String amountText) {
        this(tenantCode, year, versionCode, periodId, subjectCode, debitAmount, creditAmount, initialDate,
            remark, details, balanceDirection, amountText, List.of());
    }
    InitialBalanceRecord(String tenantCode, int year, String versionCode, String periodId, String subjectCode,
        BigDecimal debitAmount, BigDecimal creditAmount, LocalDate initialDate, String remark,
        List<InitialBalanceDetailRecord> details) {
        this(tenantCode, year, versionCode, periodId, subjectCode, debitAmount, creditAmount, initialDate,
            remark, details, null, null);
    }

    /** 兼容旧 JSON 记录与测试夹具；期初表组的新写入必须提供可信版本码。 */
    InitialBalanceRecord(String tenantCode, int year, String periodId, String subjectCode,
        BigDecimal debitAmount, BigDecimal creditAmount, LocalDate initialDate, String remark,
        List<InitialBalanceDetailRecord> details) {
        this(tenantCode, year, null, periodId, subjectCode, debitAmount, creditAmount, initialDate, remark, details);
    }
}
