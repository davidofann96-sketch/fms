package com.fms.external;

import com.fms.common.exception.BusinessException;
import com.fms.ledger.GeneralLedgerResponse;
import com.fms.ledger.GeneralLedgerRowResponse;
import com.fms.ledger.LedgerBalanceRowResponse;
import com.fms.ledger.LedgerSummaryResponse;
import com.fms.ledger.LedgerService;
import com.fms.ledger.TrialBalanceResponse;
import com.fms.report.FinancialReportResponse;
import com.fms.report.FinancialReportRowResponse;
import com.fms.report.FinancialReportService;
import com.fms.voucher.VoucherFileResponse;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
class ExternalReportService {
    private final LedgerService ledgerService;
    private final FinancialReportService financialReportService;

    ExternalReportService(LedgerService ledgerService, FinancialReportService financialReportService) {
        this.ledgerService = ledgerService;
        this.financialReportService = financialReportService;
    }

    Object trialBalance(ExternalApiPrincipal principal, String periodStart, String periodEnd, String subjectCodes,
                        String dimensionFilter, String format) {
        ExternalReportQuery query = query(principal, periodStart, periodEnd, subjectCodes, dimensionFilter, format);
        TrialBalanceResponse result = ledgerService.trialBalanceForExternal(principal.tenantCode(), query.year(), query.endMonth(),
            query.dimensionCode(), query.dimensionValueCode(), query.startMonth(), query.endMonth());
        result = filterTrialBalance(result, query.subjectCodes());
        return query.format().equals("csv") ? trialBalanceCsv(result, query) : result;
    }

    Object generalLedger(ExternalApiPrincipal principal, String periodStart, String periodEnd, String subjectCodes,
                         String dimensionFilter, String format) {
        ExternalReportQuery query = query(principal, periodStart, periodEnd, subjectCodes, dimensionFilter, format);
        if (query.subjectCodes().isEmpty()) {
            throw new BusinessException(4842, "general-ledger 必须提供 subject_codes", HttpStatus.BAD_REQUEST);
        }
        List<GeneralLedgerResponse> result = query.subjectCodes().stream()
            .map(subjectCode -> ledgerService.generalLedgerForExternal(principal.tenantCode(), query.year(), query.endMonth(), subjectCode, false,
                query.dimensionCode(), query.dimensionValueCode(), query.startMonth(), query.endMonth()))
            .toList();
        return query.format().equals("csv") ? generalLedgerCsv(result, query) : result;
    }

    Object financialReport(ExternalApiPrincipal principal, String reportKind, String periodStart, String periodEnd, String format) {
        ExternalReportQuery query = query(principal, periodStart, periodEnd, null, null, format);
        FinancialReportResponse result = switch (reportKind) {
            case "balance-sheet" -> financialReportService.balanceSheetForExternal(
                principal.tenantCode(), query.year(), query.startMonth(), query.endMonth(), query.periodType());
            case "income-statement" -> financialReportService.profitStatementForExternal(
                principal.tenantCode(), query.year(), query.startMonth(), query.endMonth(), query.periodType());
            case "cash-flow" -> financialReportService.cashFlowStatementForExternal(
                principal.tenantCode(), query.year(), query.startMonth(), query.endMonth(), query.periodType());
            default -> throw new BusinessException(4843, "不支持的外部报表类型", HttpStatus.BAD_REQUEST);
        };
        return query.format().equals("csv") ? financialReportCsv(result, query, reportKind) : result;
    }

    private ExternalReportQuery query(ExternalApiPrincipal principal, String periodStart, String periodEnd, String subjectCodes,
                                      String dimensionFilter, String format) {
        if (!principal.allowQuery()) {
            throw new BusinessException(4840, "接入凭证未开启数据查询权限", HttpStatus.FORBIDDEN);
        }
        return ExternalReportQuery.parse(periodStart, periodEnd, subjectCodes, dimensionFilter, format);
    }

    private TrialBalanceResponse filterTrialBalance(TrialBalanceResponse result, Set<String> subjectCodes) {
        if (subjectCodes.isEmpty()) return result;
        List<LedgerBalanceRowResponse> rows = result.rows().stream().filter(row -> subjectCodes.contains(row.subjectCode())).toList();
        return new TrialBalanceResponse(result.tenantCode(), result.year(), result.month(), rows, summary(rows));
    }

    private LedgerSummaryResponse summary(List<LedgerBalanceRowResponse> rows) {
        BigDecimal openingDebit = rows.stream().map(LedgerBalanceRowResponse::openingDebit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal openingCredit = rows.stream().map(LedgerBalanceRowResponse::openingCredit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal periodDebit = rows.stream().map(LedgerBalanceRowResponse::periodDebit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal periodCredit = rows.stream().map(LedgerBalanceRowResponse::periodCredit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal closingDebit = rows.stream().map(LedgerBalanceRowResponse::closingDebit).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal closingCredit = rows.stream().map(LedgerBalanceRowResponse::closingCredit).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new LedgerSummaryResponse(openingDebit, openingCredit, periodDebit, periodCredit, closingDebit, closingCredit,
            periodDebit.compareTo(periodCredit) == 0);
    }

    private VoucherFileResponse trialBalanceCsv(TrialBalanceResponse result, ExternalReportQuery query) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("科目编码", "科目名称", "类别", "方向", "期初借方", "期初贷方", "本期借方", "本期贷方", "期末借方", "期末贷方"));
        result.rows().forEach(row -> rows.add(List.of(row.subjectCode(), row.subjectName(), row.category(), row.direction(),
            money(row.openingDebit()), money(row.openingCredit()), money(row.periodDebit()), money(row.periodCredit()),
            money(row.closingDebit()), money(row.closingCredit()))));
        return csv("external-trial-balance-" + period(query) + ".csv", rows);
    }

    private VoucherFileResponse generalLedgerCsv(List<GeneralLedgerResponse> results, ExternalReportQuery query) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("科目编码", "科目名称", "年度", "月份", "期初方向", "期初余额", "本期借方", "本期贷方", "本年借方", "本年贷方", "期末方向", "期末余额"));
        results.stream().flatMap(result -> result.rows().stream()).forEach(row -> rows.add(List.of(row.subjectCode(), row.subjectName(), Integer.toString(row.year()),
            Integer.toString(row.month()), row.openingDirection(), money(row.openingBalance()), money(row.periodDebit()), money(row.periodCredit()),
            money(row.yearDebit()), money(row.yearCredit()), row.closingDirection(), money(row.closingBalance()))));
        return csv("external-general-ledger-" + period(query) + ".csv", rows);
    }

    private VoucherFileResponse financialReportCsv(FinancialReportResponse report, ExternalReportQuery query, String reportKind) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("项目编码", "项目名称", "期初金额", "本期金额", "期末金额", "公式"));
        report.rows().stream().filter(row -> !Boolean.FALSE.equals(row.visible())).forEach(row -> rows.add(List.of(row.itemKey(), row.itemName(), money(row.openingAmount()),
            money(row.periodAmount()), money(row.closingAmount()), row.formula() == null ? "" : row.formula())));
        return csv("external-" + reportKind + "-" + period(query) + ".csv", rows);
    }

    private VoucherFileResponse csv(String fileName, List<List<String>> rows) {
        String content = rows.stream().map(row -> row.stream().map(this::escape).reduce((first, second) -> first + "," + second).orElse("")
        ).reduce((first, second) -> first + "\n" + second).orElse("");
        return new VoucherFileResponse(fileName, "text/csv;charset=utf-8", content + "\n");
    }

    private String period(ExternalReportQuery query) {
        return String.format("%04d%02d-%04d%02d", query.year(), query.startMonth(), query.year(), query.endMonth());
    }

    private String money(BigDecimal value) { return value == null ? "" : value.toPlainString(); }

    private String escape(String value) {
        String safe = value == null ? "" : value;
        return safe.contains(",") || safe.contains("\"") || safe.contains("\n") ? "\"" + safe.replace("\"", "\"\"") + "\"" : safe;
    }
}
