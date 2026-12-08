package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;

record FundTransactionPersistenceRow(
    Long id,
    byte[] transactionNoBytes,
    Integer year,
    Integer month,
    LocalDate transactionDate,
    String businessType,
    byte[] accountCodeBytes,
    String accountName,
    byte[] fromAccountCodeBytes,
    String fromAccountName,
    byte[] toAccountCodeBytes,
    String toAccountName,
    byte[] settlementMethodCodeBytes,
    String settlementMethodName,
    BigDecimal amount,
    String settlementNo,
    String summary,
    String counterparty,
    String remark,
    String voucherInternalNo,
    String status,
    String createdAtText,
    String updatedAtText
) {
    FundTransactionPersistenceRow {
        transactionNoBytes = FundCodeBytes.copy(transactionNoBytes);
        accountCodeBytes = FundCodeBytes.copy(accountCodeBytes);
        fromAccountCodeBytes = FundCodeBytes.copy(fromAccountCodeBytes);
        toAccountCodeBytes = FundCodeBytes.copy(toAccountCodeBytes);
        settlementMethodCodeBytes = FundCodeBytes.copy(settlementMethodCodeBytes);
    }

    @Override public byte[] transactionNoBytes() { return FundCodeBytes.copy(transactionNoBytes); }
    @Override public byte[] accountCodeBytes() { return FundCodeBytes.copy(accountCodeBytes); }
    @Override public byte[] fromAccountCodeBytes() { return FundCodeBytes.copy(fromAccountCodeBytes); }
    @Override public byte[] toAccountCodeBytes() { return FundCodeBytes.copy(toAccountCodeBytes); }
    @Override public byte[] settlementMethodCodeBytes() { return FundCodeBytes.copy(settlementMethodCodeBytes); }

    FundTransactionPersistenceRow checked() {
        if ((id != null && id <= 0) || year == null || month == null || month < 1 || month > 12) throw invalid();
        code(transactionNoBytes);
        code(accountCodeBytes);
        code(fromAccountCodeBytes);
        code(toAccountCodeBytes);
        code(settlementMethodCodeBytes);
        FundCodeBytes.text(businessType, 24);
        FundCodeBytes.text(status, 24);
        FundCodeBytes.text(accountName, 0);
        FundCodeBytes.text(fromAccountName, 0);
        FundCodeBytes.text(toAccountName, 0);
        FundCodeBytes.text(settlementMethodName, 0);
        FundCodeBytes.text(settlementNo, 0);
        FundCodeBytes.text(summary, 0);
        FundCodeBytes.text(counterparty, 0);
        FundCodeBytes.text(remark, 0);
        FundCodeBytes.text(voucherInternalNo, 0);
        FundCodeBytes.text(createdAtText, 40);
        FundCodeBytes.text(updatedAtText, 40);
        FundCodeBytes.parseTime(createdAtText);
        FundCodeBytes.parseTime(updatedAtText);
        FundCodeBytes.decimal(amount);
        return this;
    }

    FundTransaction toTransaction(String tenantCode, String supplierValueCode) {
        checked();
        if (id == null || id <= 0) throw invalid();
        return new FundTransaction(id, tenantCode, decodeTransactionNo(transactionNoBytes), year, month,
            transactionDate, businessType, FundCodeBytes.decode(accountCodeBytes), accountName,
            FundCodeBytes.decode(fromAccountCodeBytes), fromAccountName, FundCodeBytes.decode(toAccountCodeBytes),
            toAccountName, FundCodeBytes.decode(settlementMethodCodeBytes), settlementMethodName,
            FundCodeBytes.decimal(amount), settlementNo, summary, counterparty, supplierValueCode, remark,
            voucherInternalNo, status, FundCodeBytes.parseTime(createdAtText), FundCodeBytes.parseTime(updatedAtText));
    }

    static FundTransactionPersistenceRow fromTransaction(FundTransaction transaction) {
        if (transaction == null) throw invalid();
        return new FundTransactionPersistenceRow(transaction.transactionId() > 0 ? transaction.transactionId() : null,
            encodeTransactionNo(transaction.transactionNo()), transaction.year(), transaction.month(),
            transaction.transactionDate(), transaction.businessType(), FundCodeBytes.encode(transaction.accountCode(), 256),
            transaction.accountName(), FundCodeBytes.encode(transaction.fromAccountCode(), 256), transaction.fromAccountName(),
            FundCodeBytes.encode(transaction.toAccountCode(), 256), transaction.toAccountName(),
            FundCodeBytes.encode(transaction.settlementMethodCode(), 256), transaction.settlementMethodName(),
            FundCodeBytes.decimal(transaction.amount()), transaction.settlementNo(), transaction.summary(),
            transaction.counterparty(), transaction.remark(), transaction.voucherNo(), transaction.status(),
            FundCodeBytes.timeText(transaction.createdAt()), FundCodeBytes.timeText(transaction.updatedAt())).checked();
    }

    FundTransactionPersistenceRow withId(long nextId) {
        return new FundTransactionPersistenceRow(nextId, transactionNoBytes, year, month, transactionDate, businessType,
            accountCodeBytes, accountName, fromAccountCodeBytes, fromAccountName, toAccountCodeBytes, toAccountName,
            settlementMethodCodeBytes, settlementMethodName, amount, settlementNo, summary, counterparty, remark,
            voucherInternalNo, status, createdAtText, updatedAtText).checked();
    }

    FundTransactionPersistenceRow withTransactionNo(String transactionNo) {
        return new FundTransactionPersistenceRow(id, encodeTransactionNo(transactionNo), year, month, transactionDate,
            businessType, accountCodeBytes, accountName, fromAccountCodeBytes, fromAccountName, toAccountCodeBytes,
            toAccountName, settlementMethodCodeBytes, settlementMethodName, amount, settlementNo, summary, counterparty,
            remark, voucherInternalNo, status, createdAtText, updatedAtText).checked();
    }

    static byte[] encodeTransactionNo(String value) { return FundCodeBytes.encode(value, 256); }
    static String decodeTransactionNo(byte[] value) { return FundCodeBytes.decode(value); }

    private static void code(byte[] value) {
        if (value != null && (value.length > 256 || FundCodeBytes.decode(value) == null)) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业资金流水存储事实不符合字节容量或完整性约束");
    }
}
