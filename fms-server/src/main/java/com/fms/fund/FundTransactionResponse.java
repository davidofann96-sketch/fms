package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;

public record FundTransactionResponse(
    String tenantCode,
    String transactionNo,
    int year,
    int month,
    LocalDate transactionDate,
    String businessType,
    String direction,
    String accountCode,
    String accountName,
    String fromAccountCode,
    String fromAccountName,
    String toAccountCode,
    String toAccountName,
    String settlementMethodCode,
    String settlementMethodName,
    BigDecimal incomeAmount,
    BigDecimal expenseAmount,
    BigDecimal amount,
    String settlementNo,
    String summary,
    String counterparty,
    String supplierValueCode,
    String remark,
    boolean voucherGenerated,
    String voucherNo,
    String status
) {
    static FundTransactionResponse from(FundTransaction transaction) {
        return from(transaction, "");
    }

    static FundTransactionResponse from(FundTransaction transaction, String viewAccountCode) {
        BigDecimal income = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        String direction = "";
        if ("收款".equals(transaction.businessType())) {
            income = transaction.amount();
            direction = "收入";
        } else if ("付款".equals(transaction.businessType())) {
            expense = transaction.amount();
            direction = "支出";
        } else if ("内部转账".equals(transaction.businessType())) {
            if (Objects.equals(transaction.toAccountCode(), viewAccountCode)) {
                income = transaction.amount();
                direction = "收入";
            } else if (Objects.equals(transaction.fromAccountCode(), viewAccountCode)) {
                expense = transaction.amount();
                direction = "支出";
            } else {
                direction = "内部转账";
            }
        }
        return new FundTransactionResponse(
            transaction.tenantCode(), transaction.transactionNo(), transaction.year(), transaction.month(), transaction.transactionDate(),
            transaction.businessType(), direction, transaction.accountCode(), transaction.accountName(),
            transaction.fromAccountCode(), transaction.fromAccountName(), transaction.toAccountCode(), transaction.toAccountName(),
            transaction.settlementMethodCode(), transaction.settlementMethodName(), income, expense, transaction.amount(),
            transaction.settlementNo(), transaction.summary(), transaction.counterparty(), transaction.supplierValueCode(), transaction.remark(),
            transaction.voucherNo() != null && !transaction.voucherNo().isBlank(), transaction.voucherNo(), transaction.status()
        );
    }
}
