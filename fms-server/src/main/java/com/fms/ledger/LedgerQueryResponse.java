package com.fms.ledger;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 账簿页面的查询响应，金额和稳定编号以无损十进制字符串传输。 */
public final class LedgerQueryResponse {
    private LedgerQueryResponse() { }

    public record TrialBalance(String tenantCode, int year, int month, List<BalanceRow> rows, Totals summary) { }
    public record BalanceRow(String subjectCode, String subjectName, String category, String direction,
        String openingDebit, String openingCredit, String periodDebit, String periodCredit,
        String closingDebit, String closingCredit, String yearToDateDebit, String yearToDateCredit) { }
    public record Totals(String openingDebitTotal, String openingCreditTotal, String periodDebitTotal,
        String periodCreditTotal, String closingDebitTotal, String closingCreditTotal, boolean balanced) { }

    public record General(String tenantCode, int year, int month, String subjectCode, String subjectName, String basis,
        List<GeneralRow> rows) { }
    public record GeneralRow(String subjectCode, String subjectName, int year, int month, String openingDirection,
        String openingBalance, String periodDebit, String periodCredit, String yearDebit, String yearCredit,
        String closingDirection, String closingBalance, String periodId) { }

    public record Detail(String tenantCode, int year, int month, String subjectCode, String subjectName,
        List<EntryRow> rows) { }
    public record Journal(String tenantCode, int year, int month, List<EntryRow> rows) { }
    public record EntryRow(String voucherId, String internalNo, String formalNo, LocalDate voucherDate,
        String subjectCode, String subjectName, String summary, String debitAmount, String creditAmount, String balance,
        String entryId, int entrySequence, String periodId, String voucherStatus) { }

    static TrialBalance from(TrialBalanceResponse result) {
        var rows = result.rows().stream().map(row -> new BalanceRow(row.subjectCode(), row.subjectName(), row.category(),
            row.direction(), decimal(row.openingDebit()), decimal(row.openingCredit()), decimal(row.periodDebit()),
            decimal(row.periodCredit()), decimal(row.closingDebit()), decimal(row.closingCredit()),
            decimal(row.yearToDateDebit()), decimal(row.yearToDateCredit()))).toList();
        var total = result.summary();
        var summary = new Totals(decimal(total.openingDebitTotal()), decimal(total.openingCreditTotal()),
            decimal(total.periodDebitTotal()), decimal(total.periodCreditTotal()), decimal(total.closingDebitTotal()),
            decimal(total.closingCreditTotal()), total.balanced());
        return new TrialBalance(result.tenantCode(), result.year(), result.month(), rows, summary);
    }

    static General from(GeneralLedgerResponse result) {
        var rows = result.rows().stream().map(row -> new GeneralRow(row.subjectCode(), row.subjectName(), row.year(),
            row.month(), row.openingDirection(), decimal(row.openingBalance()), decimal(row.periodDebit()),
            decimal(row.periodCredit()), decimal(row.yearDebit()), decimal(row.yearCredit()), row.closingDirection(),
            decimal(row.closingBalance()), row.periodId())).toList();
        return new General(result.tenantCode(), result.year(), result.month(), result.subjectCode(), result.subjectName(),
            result.basis(), rows);
    }

    static Detail from(DetailLedgerResponse result) {
        return new Detail(result.tenantCode(), result.year(), result.month(), result.subjectCode(), result.subjectName(),
            entries(result.rows()));
    }

    static Journal from(JournalLedgerResponse result) {
        return new Journal(result.tenantCode(), result.year(), result.month(), entries(result.rows()));
    }

    private static List<EntryRow> entries(List<LedgerEntryRowResponse> rows) {
        return rows.stream().map(row -> new EntryRow(Long.toString(row.voucherId()), row.internalNo(), row.formalNo(),
            row.voucherDate(), row.subjectCode(), row.subjectName(), row.summary(), decimal(row.debitAmount()),
            decimal(row.creditAmount()), decimal(row.balance()), Long.toString(row.entryId()), row.entrySequence(),
            row.periodId(), row.voucherStatus())).toList();
    }

    private static String decimal(BigDecimal value) {
        return value == null ? null : value.toPlainString();
    }
}
