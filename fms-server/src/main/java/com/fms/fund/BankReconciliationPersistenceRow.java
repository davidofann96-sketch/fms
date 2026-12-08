package com.fms.fund;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

record BankReconciliationPersistenceRow(
    Long id,
    Integer year,
    Integer month,
    byte[] accountCodeBytes,
    Integer completed,
    Integer statementLinesIsNull
) {
    BankReconciliationPersistenceRow {
        accountCodeBytes = FundCodeBytes.copy(accountCodeBytes);
    }

    @Override public byte[] accountCodeBytes() { return FundCodeBytes.copy(accountCodeBytes); }

    BankReconciliationPersistenceRow checked() {
        if ((id != null && id <= 0) || year == null || month == null || month < 1 || month > 12
            || !FundCodeBytes.flag(completed) || !FundCodeBytes.flag(statementLinesIsNull)) throw invalid();
        code(accountCodeBytes);
        return this;
    }

    BankReconciliation toReconciliation(String tenantCode, List<BankStatementLine> lines,
        BankBalanceAdjustment adjustment) {
        checked();
        if (id == null || id <= 0) throw invalid();
        if (lines == null || statementLinesIsNull == 1 && !lines.isEmpty()) throw invalid();
        return new BankReconciliation(id, tenantCode, year, month, FundCodeBytes.decode(accountCodeBytes),
            statementLinesIsNull == 1 ? null : List.copyOf(lines), completed == 1, adjustment);
    }

    static BankReconciliationPersistenceRow fromReconciliation(BankReconciliation reconciliation) {
        if (reconciliation == null || reconciliation.reconciliationId() < 0) throw invalid();
        List<BankStatementLine> lines = reconciliation.statementLines();
        return new BankReconciliationPersistenceRow(reconciliation.reconciliationId() > 0
                ? reconciliation.reconciliationId() : null,
            reconciliation.year(), reconciliation.month(), FundCodeBytes.encode(reconciliation.accountCode(), 256),
            reconciliation.completed() ? 1 : 0, lines == null ? 1 : 0).checked();
    }

    BankReconciliationPersistenceRow withId(long newId) {
        return new BankReconciliationPersistenceRow(newId, year, month, accountCodeBytes, completed,
            statementLinesIsNull).checked();
    }

    private static void code(byte[] value) {
        if (value != null && (value.length > 256 || FundCodeBytes.decode(value) == null)) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业银行对账存储事实不符合范围或完整性约束");
    }
}

record BankStatementRowPersistenceRow(
    Long id,
    Long reconciliationId,
    Integer lineNo,
    LocalDate transactionDate,
    String summary,
    BigDecimal incomeAmount,
    BigDecimal expenseAmount,
    BigDecimal balance,
    String bankSerialNo,
    byte[] matchedTransactionNoBytes
) {
    BankStatementRowPersistenceRow {
        matchedTransactionNoBytes = FundCodeBytes.copy(matchedTransactionNoBytes);
    }

    @Override public byte[] matchedTransactionNoBytes() { return FundCodeBytes.copy(matchedTransactionNoBytes); }

    BankStatementRowPersistenceRow checked() {
        if ((id != null && id <= 0) || reconciliationId == null || reconciliationId <= 0
            || lineNo == null || lineNo <= 0) throw invalid();
        FundCodeBytes.text(summary, 0);
        FundCodeBytes.text(bankSerialNo, 0);
        FundCodeBytes.decimal(incomeAmount);
        FundCodeBytes.decimal(expenseAmount);
        FundCodeBytes.decimal(balance);
        if (matchedTransactionNoBytes != null
            && (matchedTransactionNoBytes.length > 256 || FundCodeBytes.decode(matchedTransactionNoBytes) == null)) {
            throw invalid();
        }
        return this;
    }

    BankStatementLine toLine() {
        checked();
        if (id == null || id <= 0) throw invalid();
        return new BankStatementLine(id, transactionDate, summary, incomeAmount, expenseAmount, balance,
            bankSerialNo, FundCodeBytes.decode(matchedTransactionNoBytes));
    }

    static BankStatementRowPersistenceRow fromLine(long reconciliationId, int lineNo, BankStatementLine line) {
        if (line == null || line.statementLineId() < 0) throw invalid();
        return new BankStatementRowPersistenceRow(line.statementLineId() > 0 ? line.statementLineId() : null,
            reconciliationId, lineNo, line.transactionDate(), line.summary(), line.incomeAmount(), line.expenseAmount(),
            line.balance(), line.bankSerialNo(), FundCodeBytes.encode(line.matchedTransactionNo(), 256)).checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业银行明细存储事实不符合范围或完整性约束");
    }
}

record BankBalanceAdjustmentPersistenceRow(
    Long reconciliationId,
    BigDecimal companyBookBalance,
    BigDecimal bankStatementBalance,
    BigDecimal bankReceivedCompanyUnreceived,
    BigDecimal bankPaidCompanyUnpaid,
    BigDecimal companyReceivedBankUnreceived,
    BigDecimal companyPaidBankUnpaid,
    BigDecimal adjustedCompanyBalance,
    BigDecimal adjustedBankBalance,
    BigDecimal difference
) {
    BankBalanceAdjustmentPersistenceRow checked() {
        if (reconciliationId == null || reconciliationId <= 0) throw invalid();
        FundCodeBytes.decimal(companyBookBalance);
        FundCodeBytes.decimal(bankStatementBalance);
        FundCodeBytes.decimal(bankReceivedCompanyUnreceived);
        FundCodeBytes.decimal(bankPaidCompanyUnpaid);
        FundCodeBytes.decimal(companyReceivedBankUnreceived);
        FundCodeBytes.decimal(companyPaidBankUnpaid);
        FundCodeBytes.decimal(adjustedCompanyBalance);
        FundCodeBytes.decimal(adjustedBankBalance);
        FundCodeBytes.decimal(difference);
        return this;
    }

    BankBalanceAdjustment toAdjustment() {
        checked();
        return new BankBalanceAdjustment(reconciliationId, companyBookBalance, bankStatementBalance,
            bankReceivedCompanyUnreceived, bankPaidCompanyUnpaid, companyReceivedBankUnreceived,
            companyPaidBankUnpaid, adjustedCompanyBalance, adjustedBankBalance, difference);
    }

    static BankBalanceAdjustmentPersistenceRow fromAdjustment(BankBalanceAdjustment adjustment) {
        if (adjustment == null) throw invalid();
        return new BankBalanceAdjustmentPersistenceRow(adjustment.reconciliationId(), adjustment.companyBookBalance(),
            adjustment.bankStatementBalance(), adjustment.bankReceivedCompanyUnreceived(),
            adjustment.bankPaidCompanyUnpaid(), adjustment.companyReceivedBankUnreceived(),
            adjustment.companyPaidBankUnpaid(), adjustment.adjustedCompanyBalance(), adjustment.adjustedBankBalance(),
            adjustment.difference()).checked();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("企业银行余额调节存储事实不符合完整性约束");
    }
}

record MatchedTransactionNoPersistenceRow(byte[] transactionNoBytes) {
    MatchedTransactionNoPersistenceRow {
        transactionNoBytes = FundCodeBytes.copy(transactionNoBytes);
    }

    @Override public byte[] transactionNoBytes() { return FundCodeBytes.copy(transactionNoBytes); }

    MatchedTransactionNoPersistenceRow checked() {
        if (transactionNoBytes == null || transactionNoBytes.length > 256
            || FundCodeBytes.decode(transactionNoBytes) == null) {
            throw new IllegalArgumentException("企业银行对账匹配编号不符合UTF8完整性约束");
        }
        return this;
    }

    String transactionNo() { return FundCodeBytes.decode(checked().transactionNoBytes); }
}
