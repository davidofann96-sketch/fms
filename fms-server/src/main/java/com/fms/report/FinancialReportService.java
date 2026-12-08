package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.ledger.LedgerBalanceRowResponse;
import com.fms.ledger.LedgerService;
import com.fms.ledger.LedgerXlsxSupport;
import com.fms.ledger.TrialBalanceResponse;
import com.fms.period.AccountingPeriodRepository;
import com.fms.period.AccountingPeriodMapper;
import com.fms.period.AccountingPeriodRow;
import com.fms.security.JwtUserPrincipal;
import com.fms.voucher.VoucherService;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.ReportReadAction;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteAction;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantService;
import com.fms.common.exception.BusinessException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.fms.voucher.VoucherXlsxSupport;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FinancialReportService {
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final String TRIAL_STATUS = "\u8bd5\u7b97";
    private static final String BALANCE_SHEET = "\u8d44\u4ea7\u8d1f\u503a\u8868";
    private static final String PROFIT_STATEMENT = "\u5229\u6da6\u8868";
    private static final String CASH_FLOW_STATEMENT = "\u73b0\u91d1\u6d41\u91cf\u8868";
    private static final String CASH_FLOW_MANUAL_REMINDER =
        "\u73b0\u91d1\u6d41\u91cf\u8868\u672a\u6309\u79d1\u76ee\u4f59\u989d\u6c47\u603b\uff1b\u672a\u5173\u8054\u73b0\u91d1\u6d41\u91cf\u9879\u76ee\u7684\u91d1\u989d\u9700\u624b\u5de5\u586b\u5217";
    private static final String GENERATED_STATUS = "\u5df2\u751f\u6210";
    private static final String REVIEWED_STATUS = "\u5df2\u590d\u6838";
    private static final String LOCKED_STATUS = "\u5df2\u9501\u5b9a";
    private static final String VOIDED_STATUS = "已作废";
    private static final String FORMAL_EVENT_SOURCE = "report.formal-event.v1";
    private static final String CASH_FLOW_CHANGE_SOURCE = "report.cash-flow-manual-change.v1";

    private final LedgerService ledgerService;
    private final FinancialReportSnapshotRepository snapshotRepository;
    private final ReportTemplateRepository templateRepository;
    private final ReportTemplateService reportTemplateService;
    private final AccountingPeriodRepository periodRepository;
    private final AuditService auditService;
    private final VoucherService voucherService;
    private final CashFlowManualItemRepository cashFlowManualItemRepository;
    private final TenantService tenantService;
    private final CashFlowItemCatalog cashFlowItemCatalog;
    private final ApplicationEventPublisher eventPublisher;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService tableRouteService;
    private final FinancialReportSnapshotMapper snapshotMapper;
    private final CashFlowManualItemMapper cashFlowManualItemMapper;
    private final FinancialReportEventMapper financialReportEventMapper;
    private final AccountingPeriodMapper accountingPeriodMapper;
    private final ObjectMapper objectMapper;
    private TenantBusinessAuditWriter reportAuditWriter;
    private TransactionTemplate reportEventTransaction;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    @Autowired
    void bindReportAuditWriter(TenantBusinessAuditWriter writer) {
        this.reportAuditWriter = Objects.requireNonNull(writer);
    }

    @Autowired
    void bindReportEventArchive(PlatformTransactionManager manager, PlatformCreationArchivePrefetcher prefetcher) {
        reportEventTransaction = new TransactionTemplate(manager);
        reportEventTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        archivePrefetcher = Objects.requireNonNull(prefetcher);
    }

    /** 兼容历史直接构造的单元测试；Spring 使用下方主构造器。 */
    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog
    ) {
        this(
            ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            null, null
        );
    }

    /** 兼容已有事件发布构造调用；不作为 Spring 主路径。 */
    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher
    ) {
        this(
            ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            eventPublisher, null
        );
    }

    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(
            ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            eventPublisher, lifecycleWriteGuard, null, null, null
        );
    }

    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        FinancialReportSnapshotMapper snapshotMapper,
        ObjectMapper objectMapper
    ) {
        this(ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            eventPublisher, lifecycleWriteGuard, tableRouteService, snapshotMapper, objectMapper, null);
    }

    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        FinancialReportSnapshotMapper snapshotMapper,
        ObjectMapper objectMapper,
        CashFlowManualItemMapper cashFlowManualItemMapper
    ) {
        this(ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            eventPublisher, lifecycleWriteGuard, tableRouteService, snapshotMapper, objectMapper,
            cashFlowManualItemMapper, null);
    }

    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        FinancialReportSnapshotMapper snapshotMapper,
        ObjectMapper objectMapper,
        CashFlowManualItemMapper cashFlowManualItemMapper,
        FinancialReportEventMapper financialReportEventMapper
    ) {
        this(ledgerService, snapshotRepository, templateRepository, reportTemplateService, periodRepository,
            auditService, voucherService, cashFlowManualItemRepository, tenantService, cashFlowItemCatalog,
            eventPublisher, lifecycleWriteGuard, tableRouteService, snapshotMapper, objectMapper,
            cashFlowManualItemMapper, financialReportEventMapper, null);
    }

    @Autowired
    public FinancialReportService(
        LedgerService ledgerService,
        FinancialReportSnapshotRepository snapshotRepository,
        ReportTemplateRepository templateRepository,
        ReportTemplateService reportTemplateService,
        AccountingPeriodRepository periodRepository,
        AuditService auditService,
        VoucherService voucherService,
        CashFlowManualItemRepository cashFlowManualItemRepository,
        TenantService tenantService,
        CashFlowItemCatalog cashFlowItemCatalog,
        ApplicationEventPublisher eventPublisher,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService tableRouteService,
        FinancialReportSnapshotMapper snapshotMapper,
        ObjectMapper objectMapper,
        CashFlowManualItemMapper cashFlowManualItemMapper,
        FinancialReportEventMapper financialReportEventMapper,
        AccountingPeriodMapper accountingPeriodMapper
    ) {
        this.ledgerService = ledgerService;
        this.snapshotRepository = snapshotRepository;
        this.templateRepository = templateRepository;
        this.reportTemplateService = reportTemplateService;
        this.periodRepository = periodRepository;
        this.auditService = auditService;
        this.voucherService = voucherService;
        this.cashFlowManualItemRepository = cashFlowManualItemRepository;
        this.tenantService = tenantService;
        this.cashFlowItemCatalog = cashFlowItemCatalog;
        this.eventPublisher = eventPublisher;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.tableRouteService = tableRouteService;
        this.snapshotMapper = snapshotMapper;
        this.cashFlowManualItemMapper = cashFlowManualItemMapper;
        this.financialReportEventMapper = financialReportEventMapper;
        this.accountingPeriodMapper = accountingPeriodMapper;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse balanceSheet(String tenantCode, int year, int month) {
        if (tableRouteService != null) return balanceSheet(tenantCode, year, month, "MONTH", null);
        return trialBalanceSheet(tenantCode, year, month).withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse balanceSheet(String tenantCode, int year, int month, String periodType) {
        return balanceSheet(tenantCode, year, month, periodType, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse balanceSheet(String tenantCode, int year, int month, String periodType, String templateCode) {
        ReportPeriod period = reportPeriod(periodType, month);
        if (tableRouteService != null) {
            try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.TRIAL_VIEW)) {
                return routedTrial(scope, tenantCode, year, period, BALANCE_SHEET, templateCode)
                    .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
            }
        }
        return trialBalanceSheet(tenantCode, year, period, selectedTemplate(tenantCode, BALANCE_SHEET, period.type(), templateCode))
            .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse profitStatement(String tenantCode, int year, int month) {
        if (tableRouteService != null) return profitStatement(tenantCode, year, month, "MONTH", null);
        return trialProfitStatement(tenantCode, year, month).withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse profitStatement(String tenantCode, int year, int month, String periodType) {
        return profitStatement(tenantCode, year, month, periodType, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse profitStatement(String tenantCode, int year, int month, String periodType, String templateCode) {
        ReportPeriod period = reportPeriod(periodType, month);
        if (tableRouteService != null) {
            try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.TRIAL_VIEW)) {
                return routedTrial(scope, tenantCode, year, period, PROFIT_STATEMENT, templateCode)
                    .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
            }
        }
        return trialProfitStatement(tenantCode, year, period, selectedTemplate(tenantCode, PROFIT_STATEMENT, period.type(), templateCode))
            .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse cashFlowStatement(String tenantCode, int year, int month) {
        return cashFlowStatement(tenantCode, year, month, "MONTH", null);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse cashFlowStatement(String tenantCode, int year, int month, String periodType) {
        return cashFlowStatement(tenantCode, year, month, periodType, null);
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public FinancialReportResponse cashFlowStatement(String tenantCode, int year, int month, String periodType, String templateCode) {
        ReportPeriod period = reportPeriod(periodType, month);
        if (tableRouteService == null) {
            return trialCashFlowStatement(tenantCode, year, period,
                selectedTemplate(tenantCode, CASH_FLOW_STATEMENT, period.type(), templateCode))
                .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
        }
        try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.TRIAL_VIEW)) {
            return routedTrial(scope, tenantCode, year, period, CASH_FLOW_STATEMENT, templateCode)
                .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
        }
    }

    /**
     * Read-only report projection for an authenticated external API principal.
     * It intentionally bypasses internal-user permission resolution and templates;
     * the external API has already checked tenant, credential and allowQuery.
     */
    public FinancialReportResponse balanceSheetForExternal(String tenantCode, int year, int startMonth, int endMonth, String periodType) {
        TrialBalanceResponse trial = trialBalanceForExternal(tenantCode, year, startMonth, endMonth);
        BigDecimal assets = closingBySubjectPrefix(trial, "1");
        BigDecimal liabilities = closingBySubjectPrefix(trial, "2");
        BigDecimal equity = closingBySubjectPrefix(trial, "4");
        BigDecimal currentProfit = closingBySubjectPrefix(trial, "6").subtract(closingBySubjectPrefix(trial, "5"));
        BigDecimal rightSide = liabilities.add(equity).add(currentProfit).setScale(2, RoundingMode.HALF_UP);
        boolean balanced = assets.compareTo(rightSide) == 0;
        return externalReport(tenantCode, year, endMonth, "资产负债表", "BALANCE_SHEET", periodType, List.of(
            new FinancialReportRowResponse("asset_total", "资产合计", ZERO, ZERO, assets, List.of("1"), ""),
            new FinancialReportRowResponse("liability_total", "负债合计", ZERO, ZERO, liabilities, List.of("2"), ""),
            new FinancialReportRowResponse("equity_total", "所有者权益合计", ZERO, ZERO, equity, List.of("4"), ""),
            new FinancialReportRowResponse("current_profit", "本期净利润", ZERO, currentProfit, currentProfit, List.of("5", "6"), "")
        ), balanced);
    }

    public FinancialReportResponse profitStatementForExternal(String tenantCode, int year, int startMonth, int endMonth, String periodType) {
        TrialBalanceResponse trial = trialBalanceForExternal(tenantCode, year, startMonth, endMonth);
        BigDecimal revenue = closingBySubjectPrefix(trial, "6");
        BigDecimal cost = closingBySubjectPrefix(trial, "5");
        BigDecimal profit = revenue.subtract(cost).setScale(2, RoundingMode.HALF_UP);
        return externalReport(tenantCode, year, endMonth, "利润表", "PROFIT_STATEMENT", periodType, List.of(
            new FinancialReportRowResponse("operating_revenue", "营业收入", ZERO, revenue, ZERO, List.of("6"), ""),
            new FinancialReportRowResponse("operating_cost", "营业成本及费用", ZERO, cost, ZERO, List.of("5"), ""),
            new FinancialReportRowResponse("net_profit", "净利润", ZERO, profit, ZERO, List.of("5", "6"), "")
        ), true);
    }

    public FinancialReportResponse cashFlowStatementForExternal(String tenantCode, int year, int startMonth, int endMonth, String periodType) {
        TrialBalanceResponse trial = trialBalanceForExternal(tenantCode, year, startMonth, endMonth);
        BigDecimal openingCash = amountBySubjects(trial, List.of("1001", "1002", "1012"), AmountKind.OPENING);
        BigDecimal closingCash = amountBySubjects(trial, List.of("1001", "1002", "1012"), AmountKind.CLOSING);
        return externalReport(tenantCode, year, endMonth, "现金流量表", "CASH_FLOW_STATEMENT", periodType, List.of(
            new FinancialReportRowResponse("cash_beginning", "期初现金及现金等价物余额", ZERO, openingCash, ZERO, List.of("1001", "1002", "1012"), ""),
            new FinancialReportRowResponse("cash_ending", "期末现金及现金等价物余额", ZERO, closingCash, closingCash, List.of("1001", "1002", "1012"), "")
        ), true);
    }

    private FinancialReportResponse externalReport(
        String tenantCode, int year, int endMonth, String reportName, String reportType, String periodType,
        List<FinancialReportRowResponse> rows, boolean balanced
    ) {
        return new FinancialReportResponse(
            null, tenantCode, year, endMonth, reportType, TRIAL_STATUS, rows,
            new FinancialReportValidationResponse(balanced, balanced ? List.of() : List.of(reportName + "勾稽不平衡"), List.of())
        ).withPeriod(periodType, periodType + "外部查询").withGenerationMethod("TRIAL").withSignatures("external-api", "");
    }

    private TrialBalanceResponse trialBalanceForExternal(String tenantCode, int year, int startMonth, int endMonth) {
        if (startMonth == endMonth) {
            return ledgerService.trialBalanceForExternal(tenantCode, year, endMonth, null, null, startMonth, endMonth);
        }
        Map<String, ReportBalanceAccumulator> rows = new LinkedHashMap<>();
        for (int month = startMonth; month <= endMonth; month++) {
            TrialBalanceResponse monthly = ledgerService.trialBalanceForExternal(tenantCode, year, month, null, null, null, null);
            for (LedgerBalanceRowResponse row : monthly.rows()) {
                ReportBalanceAccumulator accumulator = rows.computeIfAbsent(row.subjectCode(), ignored ->
                    new ReportBalanceAccumulator(row.subjectCode(), row.subjectName(), row.category(), row.direction()));
                if (month == startMonth) {
                    accumulator.openingDebit = money(row.openingDebit());
                    accumulator.openingCredit = money(row.openingCredit());
                }
                accumulator.periodDebit = accumulator.periodDebit.add(money(row.periodDebit())).setScale(2, RoundingMode.HALF_UP);
                accumulator.periodCredit = accumulator.periodCredit.add(money(row.periodCredit())).setScale(2, RoundingMode.HALF_UP);
            }
        }
        List<LedgerBalanceRowResponse> responseRows = rows.values().stream().filter(ReportBalanceAccumulator::hasAmount)
            .map(ReportBalanceAccumulator::toResponse).toList();
        return new TrialBalanceResponse(tenantCode, year, endMonth, responseRows,
            new com.fms.ledger.LedgerSummaryResponse(
                sum(responseRows, LedgerBalanceRowResponse::openingDebit), sum(responseRows, LedgerBalanceRowResponse::openingCredit),
                sum(responseRows, LedgerBalanceRowResponse::periodDebit), sum(responseRows, LedgerBalanceRowResponse::periodCredit),
                sum(responseRows, LedgerBalanceRowResponse::closingDebit), sum(responseRows, LedgerBalanceRowResponse::closingCredit), true));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinancialReportFileResponse export(String tenantCode, int year, int month, String reportKind, String format) {
        return export(tenantCode, year, month, reportKind, "MONTH", format);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinancialReportFileResponse export(String tenantCode, int year, int month, String reportKind, String periodType, String format) {
        return export(tenantCode, year, month, reportKind, periodType, format, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinancialReportFileResponse export(
        String tenantCode, int year, int month, String reportKind, String periodType, String format, String templateCode
    ) {
        FinancialReportResponse report = trialReportForExport(tenantCode, year, month, reportKind, periodType, templateCode);
        return exportReport(report, tenantCode, reportKind, format, ReportReadAction.TRIAL_EXPORT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinancialReportFileResponse exportSnapshot(String snapshotId, String format) {
        String tenantCode = hasRoutedSnapshotReader() ? currentPrincipalTenantCode() : null;
        FinancialReportResponse report = snapshotForFormalRead(
            tenantCode, ReportReadAction.FORMAL_EXPORT, snapshotId, 2601, "报表快照不存在"
        );
        String reportKind = switch (report.reportType()) {
            case BALANCE_SHEET -> "balance-sheet";
            case PROFIT_STATEMENT -> "profit-statement";
            case CASH_FLOW_STATEMENT -> "cash-flow-statement";
            default -> throw new BusinessException(2602, "报表类型不支持", HttpStatus.BAD_REQUEST);
        };
        return exportReport(report, report.tenantCode(), reportKind, format, ReportReadAction.FORMAL_EXPORT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FinancialReportFileResponse batchExport(FinancialReportBatchExportRequest request) {
        if (request == null || request.tenantCode() == null || request.tenantCode().isBlank()
            || request.reportKind() == null || request.reportKind().isBlank()
            || request.items() == null || request.items().isEmpty()) {
            throw new BusinessException(2613, "请先选择报表", HttpStatus.BAD_REQUEST);
        }
        List<FinancialReportXlsxSupport.Sheet> sheets = new ArrayList<>();
        List<FinancialReportResponse> reports = new ArrayList<>();
        for (FinancialReportBatchExportItemRequest item : request.items()) {
            FinancialReportResponse report;
            if (item.snapshotId() != null && !item.snapshotId().isBlank()) {
                report = snapshotForFormalRead(
                    request.tenantCode(), ReportReadAction.FORMAL_EXPORT, item.snapshotId(), 2601, "报表快照不存在"
                );
                if (!request.tenantCode().equals(report.tenantCode())) {
                    throw new BusinessException(4031, "不能导出其他企业的正式报表", HttpStatus.FORBIDDEN);
                }
            } else {
                report = trialReportForExport(
                    request.tenantCode(), item.year(), item.month(), request.reportKind(),
                    item.periodType() == null ? "MONTH" : item.periodType(), item.templateCode()
                );
            }
            sheets.add(new FinancialReportXlsxSupport.Sheet(
                report.periodLabel() + report.reportType(), reportRows(report)
            ));
            reports.add(report);
        }
        var file = new FinancialReportFileResponse(
            "report-" + normalizedReportKind(request.reportKind()) + "-" + request.tenantCode() + "-batch-" + sheets.size() + ".xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            FinancialReportXlsxSupport.toBase64Workbook(sheets)
        );
        if (tableRouteService == null) {
            for (var report : reports) {
                auditService.record(request.tenantCode(), "报表批量导出", "财务报表", report.reportType(), "-",
                    report.year() + "-" + report.month() + "-xlsx");
            }
        } else {
            var audits = new ArrayList<ReportOutputAudit>(reports.size());
            for (int i = 0; i < reports.size(); i++) {
                var report = reports.get(i);
                var action = isFormalOutput(report) ? ReportReadAction.FORMAL_EXPORT : ReportReadAction.TRIAL_EXPORT;
                var facts = reportOutputFacts(report, "XLSX", "GENERATED")
                    .put("sheetNumber", i + 1).put("sheetCount", reports.size());
                audits.add(prepareReportOutputAudit(report.tenantCode(), action, "报表批量导出", reportOutputTarget(report), facts));
            }
            audits.forEach(ReportOutputAudit::append);
        }
        return file;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordPrint(
        String tenantCode, int year, int month, String reportKind, String periodType, String snapshotId
    ) {
        if (snapshotId != null && !snapshotId.isBlank()) {
            FinancialReportResponse snapshot = snapshotForFormalRead(
                tenantCode, ReportReadAction.FORMAL_PRINT, snapshotId, 2604, "正式报表快照不存在"
            );
            if (!snapshot.tenantCode().equals(tenantCode)) {
                throw new BusinessException(4031, "不能打印其他企业的正式报表", HttpStatus.FORBIDDEN);
            }
            if (tableRouteService == null) {
                auditService.record(tenantCode, "正式报表打印", "财务报表", snapshotId, "-", snapshot.reportType());
            } else {
                prepareReportOutputAudit(tenantCode, ReportReadAction.FORMAL_PRINT, "正式报表打印", snapshot.snapshotId(),
                    reportOutputFacts(snapshot, "PRINT", "REQUEST_REGISTERED")).append();
            }
            return;
        }
        if (tableRouteService != null) {
            var period = reportPeriod(periodType, month);
            String reportType = reportTypeForKind(reportKind);
            var facts = objectMapper.createObjectNode().put("basis", "TRIAL").put("reportType", reportType)
                .put("year", year).put("periodType", period.type()).put("periodStartMonth", period.startMonth())
                .put("periodEndMonth", period.endMonth()).put("format", "PRINT").put("result", "REQUEST_REGISTERED");
            prepareReportOutputAudit(tenantCode, ReportReadAction.TRIAL_PRINT, "试算报表打印",
                trialReportOutputTarget(reportType, year, period.type(), period.endMonth()), facts).append();
            return;
        }
        auditService.record(tenantCode, "试算报表打印", "财务报表", periodTarget(year, month), "-",
            reportKind + ":" + (periodType == null ? "MONTH" : periodType));
    }

    private FinancialReportFileResponse exportReport(
        FinancialReportResponse report, String tenantCode, String reportKind, String format, ReportReadAction action
    ) {
        String normalizedFormat = format == null ? "csv" : format.toLowerCase();
        String extension = "xlsx".equals(normalizedFormat) || "excel".equals(normalizedFormat) ? "xlsx" : "csv";
        List<List<String>> rows = reportRows(report);
        String periodFilePart = "MONTH".equals(report.periodType()) ? String.format("%02d", report.month()) : report.periodLabel();
        String baseName = "report-" + normalizedReportKind(reportKind) + "-" + tenantCode + "-" + report.year() + "-" + periodFilePart;
        FinancialReportFileResponse file = "xlsx".equals(extension)
            ? new FinancialReportFileResponse(
                baseName + ".xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                LedgerXlsxSupport.toBase64Workbook(rows)
            ) : new FinancialReportFileResponse(baseName + ".csv", "text/csv;charset=utf-8", toCsv(rows));
        if (tableRouteService == null) {
            auditService.record(tenantCode, "报表导出", "财务报表", report.reportType(), "-",
                report.year() + "-" + report.month() + "-" + extension);
        } else {
            prepareReportOutputAudit(tenantCode, action, "报表导出", reportOutputTarget(report),
                reportOutputFacts(report, extension.toUpperCase(java.util.Locale.ROOT), "GENERATED")).append();
        }
        return file;
    }

    private FinancialReportResponse trialReportForExport(String tenantCode, int year, int month, String reportKind,
        String periodType, String templateCode) {
        if (tableRouteService == null) return reportByKind(tenantCode, year, month, reportKind, periodType, templateCode);
        try (var scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.TRIAL_EXPORT)) {
            return routedTrial(scope, tenantCode, year, reportPeriod(periodType, month), reportTypeForKind(reportKind), templateCode)
                .withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
        }
    }

    private String reportTypeForKind(String reportKind) {
        return switch (normalizedReportKind(reportKind)) {
            case "balance-sheet" -> BALANCE_SHEET;
            case "profit-statement" -> PROFIT_STATEMENT;
            case "cash-flow-statement" -> CASH_FLOW_STATEMENT;
            default -> throw new BusinessException(2607, "不支持的报表类型", HttpStatus.BAD_REQUEST);
        };
    }

    private ReportOutputAudit prepareReportOutputAudit(String tenantCode, ReportReadAction action, String auditAction,
        String target, ObjectNode facts) {
        if (reportAuditWriter == null) throw new IllegalStateException("报表输出审计写入未配置");
        try (var scope = tableRouteService.currentReportRead(tenantCode, action)) {
            var auditScope = tableRouteService.currentReportOutputAuditAppend(scope);
            var audit = reportAuditWriter.begin(auditScope,
                new TenantBusinessAuditWriter.ActionFacts("10", auditAction, "财务报表", target, auditAction));
            return new ReportOutputAudit(audit, facts.toString());
        }
    }

    private ObjectNode reportOutputFacts(FinancialReportResponse report, String format, String result) {
        return objectMapper.createObjectNode().put("basis", isFormalOutput(report) ? "FORMAL" : "TRIAL")
            .put("snapshotId", report.snapshotId()).put("reportType", report.reportType())
            .put("year", report.year()).put("periodType", report.periodType())
            .put("periodStartMonth", report.periodStartMonth()).put("periodEndMonth", report.periodEndMonth())
            .put("templateCode", report.templateCode()).put("templateVersion", report.templateVersion())
            .put("dataBasis", report.dataBasis()).put("rowCount", report.rows().size()).put("format", format).put("result", result);
    }

    private static boolean isFormalOutput(FinancialReportResponse report) {
        return report.snapshotId() != null && !report.snapshotId().isBlank();
    }

    private static String reportOutputTarget(FinancialReportResponse report) {
        return isFormalOutput(report) ? report.snapshotId()
            : trialReportOutputTarget(report.reportType(), report.year(), report.periodType(), report.periodEndMonth());
    }

    private static String trialReportOutputTarget(String reportType, int year, String periodType, int endMonth) {
        return reportType + ":" + year + ":" + periodType + ":" + endMonth;
    }

    private record ReportOutputAudit(TenantBusinessAuditWriter.Context audit, String facts) {
        private void append() { audit.appendSuccess("{}", facts); }
    }

    public FinancialReportResponse saveCashFlowManualItem(CashFlowManualItemRequest request) {
        boolean routed = hasRoutedCashFlowWriter();
        return runReportEvent(routed, run -> routed ? saveCashFlowManualItemRouted(request, run)
            : saveCashFlowManualItemLegacy(request));
    }

    private FinancialReportResponse runReportEvent(boolean routed, Function<ReportArchiveRun, FinancialReportResponse> work) {
        boolean inTransaction = TransactionSynchronizationManager.isActualTransactionActive();
        if (inTransaction || !routed && reportEventTransaction == null) return work.apply(null);
        if (!routed) {
            return reportEventTransaction.execute(status -> work.apply(null));
        }
        if (reportEventTransaction == null || archivePrefetcher == null) {
            throw new IllegalStateException("报表事件归档读取未装配");
        }
        var run = new ReportArchiveRun();
        var unchanged = reportEventTransaction.execute(status -> {
            var response = work.apply(run);
            if (run.source != null) status.setRollbackOnly();
            return response;
        });
        if (run.source == null) return Objects.requireNonNull(unchanged);
        run.planning = false;
        for (int attempt = 1; ; attempt++) {
            run.archive = archivePrefetcher.prefetchReportEvent(run.source);
            var completion = new AtomicInteger(-1);
            try {
                return reportEventTransaction.execute(status -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    return work.apply(run);
                });
            } catch (ArchiveSnapshotChanged changed) {
                if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK || attempt == 3) throw changed;
            }
        }
    }

    private synchronized FinancialReportResponse saveCashFlowManualItemLegacy(CashFlowManualItemRequest request) {
        guardTenant(request.tenantCode());
        if (snapshotRepository.findByPeriod(request.tenantCode(), request.year(), request.month()).stream()
            .anyMatch(snapshot -> CASH_FLOW_STATEMENT.equals(snapshot.reportType()) && LOCKED_STATUS.equals(snapshot.status()))) {
            throw new BusinessException(2610, "现金流量表已锁定，请先解锁后再修改人工补录", HttpStatus.BAD_REQUEST);
        }
        if (!cashFlowItemCatalog.contains(request.tenantCode(), request.itemKey())) {
            throw new BusinessException(2606, "\u73b0\u91d1\u6d41\u91cf\u9879\u76ee\u4e0d\u5b58\u5728\u6216\u4e0d\u5141\u8bb8\u624b\u5de5\u586b\u5217", HttpStatus.BAD_REQUEST);
        }
        BigDecimal before = money(cashFlowManualItemRepository.findByPeriod(
            request.tenantCode(), request.year(), request.month()
        ).get(request.itemKey()));
        BigDecimal after = money(request.periodAmount());
        cashFlowManualItemRepository.save(
            request.tenantCode(), request.year(), request.month(), request.itemKey(), after, request.remark()
        );
        auditService.record(
            request.tenantCode(),
            "现金流量人工补录",
            "现金流量表",
            periodKey(request.tenantCode(), request.year(), request.month()) + ":" + request.itemKey(),
            "金额=" + before.toPlainString(),
            "金额=" + after.toPlainString() + ";备注=" + (request.remark() == null ? "" : request.remark().trim())
        );
        return trialCashFlowStatement(request.tenantCode(), request.year(), request.month());
    }

    private FinancialReportResponse saveCashFlowManualItemRouted(CashFlowManualItemRequest request, ReportArchiveRun run) {
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        if (!request.tenantCode().equals(route.getTenantCode())) {
            throw new BusinessException(4031, "不能修改其他企业的现金流补录", HttpStatus.FORBIDDEN);
        }
        guardTenant(request.tenantCode());
        BigDecimal afterAmount = money(request.periodAmount());
        String remark = request.remark() == null ? "" : request.remark().trim();
        try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, ReportWriteAction.CASHFLOW_MANUAL)) {
            ReportTemplateService.CalculationTemplate template = manualCashFlowTemplate(scope);
            if (template.lines().stream().noneMatch(line -> request.itemKey().equals(line.itemKey())
                && CashFlowItemCatalog.isEditableDataLine(line))) {
                throw new BusinessException(2606,
                    "现金流量项目不存在或不允许手工填列", HttpStatus.BAD_REQUEST);
            }
            if (snapshotMapper.hasStatus(scope, request.year(), request.month(), CASH_FLOW_STATEMENT, LOCKED_STATUS)) {
                throw new BusinessException(2610, "现金流量表已锁定，请先解锁后再修改人工补录", HttpStatus.BAD_REQUEST);
            }
            CashFlowManualItemRow next = new CashFlowManualItemRow(
                request.year(), request.month(), request.itemKey(), afterAmount, remark);
            var before = cashFlowManualItemMapper.findManualItemForUpdate(scope, next.year(), next.month(), next.itemKey());
            String auditAction = "现金流量人工补录";
            String target = next.year() + ":" + next.month() + ":" + next.itemKey();
            boolean changed = !next.hasSameValues(before);
            if (changed && run != null && run.prepare(route, CASH_FLOW_CHANGE_SOURCE)) return null;
            var audit = changed ? beginReportAudit(route, auditAction, "现金流量表", target) : null;
            CashFlowManualItemRow written = before;
            CashFlowManualItemChangeRow event = null;
            if (audit != null) {
                cashFlowManualItemMapper.writeLockedManualItem(scope, before, next);
                written = cashFlowManualItemMapper.findManualItemForUpdate(scope, next.year(), next.month(), next.itemKey());
                if (!next.hasSameValues(written)) throw new IllegalStateException("现金流人工补录读回不一致");
                event = cashFlowManualItemMapper.appendChange(scope,
                    cashFlowChangeEvent(reportEventId(run),
                        written.year(), written.month(), written.itemKey(),
                        before == null ? ZERO : before.periodAmount(), written.periodAmount(), written.remark()));
                if (event == null) throw new IllegalStateException("现金流人工补录新事件未确认");
            }
            var result = routedTrialForTemplate(scope, request.tenantCode(), request.year(),
                reportPeriod("MONTH", request.month()), template);
            if (audit != null) {
                boolean remarkChanged = before == null ? !written.remark().isEmpty() : !before.remark().equals(written.remark());
                var proof = new ReportEventAuditProof(route, "现金流量表", target, auditAction,
                    cashFlowAuditIdentity(event.eventId()), event.occurredAtIso());
                audit.appendReportEvent(proof, cashFlowAuditSnapshot(before, null, false),
                    cashFlowAuditSnapshot(written, event, remarkChanged), run == null ? null : run.archive);
            }
            return result.withGenerationMethod("TRIAL").withSignatures(currentOperator(), "");
        }
    }

    private static AuditEventIdentity cashFlowAuditIdentity(String eventId) {
        return new AuditEventIdentity(CASH_FLOW_CHANGE_SOURCE, eventId, null);
    }

    private static final class ReportArchiveRun {
        private boolean planning = true;
        private ReportEventArchiveSource source;
        private TenantBusinessArchive archive;

        private boolean prepare(BusinessWriteRoute route, String namespace) {
            if (planning) {
                source = new ReportEventArchiveSource(route, namespace);
                return true;
            }
            source.requireFor(route, namespace);
            return false;
        }
    }

    private static String reportEventId(ReportArchiveRun run) {
        return run == null ? UUID.randomUUID().toString() : run.source.identity().eventKey();
    }

    public static final class ReportEventArchiveSource {
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security = SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final long tenantId;
        private final String tenantCode;
        private final AuditEventIdentity identity;

        private ReportEventArchiveSource(BusinessWriteRoute route, String namespace) {
            tenantId = route.getTenantId();
            tenantCode = route.getTenantCode();
            identity = new AuditEventIdentity(namespace, UUID.randomUUID().toString(), null);
            requireCurrent();
        }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security || authentication == null
                || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null) throw new TenantLifecycleFenceException("报表事件归档来源已失效");
        }

        private void requireFor(BusinessWriteRoute route, String namespace) {
            requireCurrent();
            if (tenantId != route.getTenantId() || !tenantCode.equals(route.getTenantCode())
                || !identity.sourceNamespace().equals(namespace)) {
                throw new TenantLifecycleFenceException("报表事件来源已变化");
            }
        }

        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }
        public AuditEventIdentity identity() { requireCurrent(); return identity; }
    }

    private String cashFlowAuditSnapshot(CashFlowManualItemRow row, CashFlowManualItemChangeRow event, boolean remarkChanged) {
        if (row == null) return "{}";
        var snapshot = objectMapper.createObjectNode().put("year", row.year()).put("month", row.month())
            .put("itemKey", row.itemKey()).put("amount", row.periodAmount().toPlainString());
        if (event != null) snapshot.put("changeEventId", event.eventId()).put("remarkChanged", remarkChanged);
        return snapshot.toString();
    }

    private ReportTemplateService.CalculationTemplate manualCashFlowTemplate(ReportWriteScope scope) {
        List<ReportTemplateService.CalculationTemplate> templates = reportTemplateService
            .calculationTemplatesForWrite(scope, CASH_FLOW_STATEMENT);
        List<ReportGenerationRuleResponse> rules = reportTemplateService.generationRulesForWrite(scope);
        Optional<ReportTemplateService.CalculationTemplate> ruled = rules.stream()
            .filter(ReportGenerationRuleResponse::enabled)
            .filter(rule -> CASH_FLOW_STATEMENT.equals(rule.reportType()) && rule.supports("MONTH"))
            .map(rule -> templates.stream()
                .filter(template -> rule.templateCode().equals(template.template().templateCode()))
                .findFirst().orElse(null))
            .filter(java.util.Objects::nonNull)
            .findFirst();
        return ruled.or(() -> templates.stream().findFirst())
            .orElseThrow(() -> new BusinessException(2606,
                "现金流量项目不存在或不允许手工填列", HttpStatus.BAD_REQUEST));
    }

    private CashFlowManualItemChangeRow cashFlowChangeEvent(
        String eventId, int year, int month, String itemKey, BigDecimal before, BigDecimal after, String reason
    ) {
        CashFlowManualItemChangeRow event = new CashFlowManualItemChangeRow(
            eventId, FinancialReportIntegrity.cashFlowChangeEventKey(eventId, year, month, itemKey),
            year, month, itemKey, before, after, currentOperator(), java.time.Instant.now().toString(),
            reason, null, null, null);
        return new CashFlowManualItemChangeRow(event.eventId(), event.eventKey(), event.year(), event.month(),
            event.itemKey(), event.beforeAmount(), event.afterAmount(), event.operatorName(), event.occurredAtIso(),
            event.reason(), event.sourceAuditScope(), event.sourceAuditEventId(),
            FinancialReportIntegrity.cashFlowChangeContentSha256(event));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FinancialReportResponse> snapshots(String tenantCode, int year, int month) {
        return readSnapshots(tenantCode, year, month);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<FinancialReportResponse> snapshots(String tenantCode, int year) {
        return readSnapshots(tenantCode, year, null);
    }

    private List<FinancialReportResponse> readSnapshots(String tenantCode, int year, Integer month) {
        try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.FORMAL_VIEW)) {
            return snapshotMapper.findSnapshots(scope, year, month).stream()
                .map(row -> snapshotResponse(row, scope.getTenantCode(), year, month))
                .toList();
        }
    }

    private FinancialReportResponse snapshotResponse(
        FinancialReportSnapshotRow row, String tenantCode, int requestedYear, Integer requestedMonth
    ) {
        validateSnapshotRow(row, requestedYear, requestedMonth);
        try {
            JsonNode visibleColumnsJson = readSnapshotJson(row.visibleColumnsJson());
            JsonNode rowsJson = readSnapshotJson(row.rowsJson());
            JsonNode validationJson = readSnapshotJson(row.validationJson());
            validateVisibleColumns(visibleColumnsJson);
            validateSnapshotRows(rowsJson);
            validateSnapshotValidation(validationJson);
            return new FinancialReportResponse(
                row.snapshotId(), tenantCode, row.year(), row.month(), row.reportType(), row.status(),
                row.templateCode(), row.templateName(),
                objectMapper.readValue(row.rowsJson(), new TypeReference<List<FinancialReportRowResponse>>() { }),
                objectMapper.readValue(row.validationJson(), FinancialReportValidationResponse.class),
                row.periodType(), row.periodLabel(), row.templateVersion(), row.periodStartMonth(), row.periodEndMonth(),
                row.generationMethod(), row.dataBasis(), row.preparedBy(), row.reviewedBy(), row.responsiblePerson(),
                objectMapper.readValue(row.visibleColumnsJson(), new TypeReference<List<String>>() { })
            );
        } catch (JsonProcessingException | IllegalArgumentException ignored) {
            throw invalidSnapshot();
        }
    }

    private static void validateSnapshotRow(
        FinancialReportSnapshotRow row, int requestedYear, Integer requestedMonth
    ) {
        if (row == null || row.year() == null || row.month() == null || row.periodStartMonth() == null
            || row.periodEndMonth() == null || row.year() < 1 || row.year() != requestedYear
            || (requestedMonth != null && !row.month().equals(requestedMonth))
            || row.month() < 1 || row.month() > 12 || row.periodStartMonth() < 1 || row.periodStartMonth() > 12
            || row.periodEndMonth() < row.periodStartMonth() || row.periodEndMonth() > 12) {
            throw invalidSnapshot();
        }
        requireSnapshotText(row.snapshotId());
        requireSnapshotText(row.reportType());
        requireSnapshotText(row.status());
        requireSnapshotText(row.templateCode());
        requireSnapshotText(row.templateName());
        requireSnapshotText(row.templateVersion());
        requireSnapshotText(row.periodType());
        requireSnapshotText(row.periodLabel());
        requireSnapshotText(row.generationMethod());
        requireSnapshotText(row.dataBasis());
        if (row.visibleColumnsJson() == null || row.rowsJson() == null || row.validationJson() == null) {
            throw invalidSnapshot();
        }
    }

    private JsonNode readSnapshotJson(String json) throws JsonProcessingException {
        JsonNode value = objectMapper.readTree(json);
        if (value == null) throw invalidSnapshot();
        return value;
    }

    private static void validateVisibleColumns(JsonNode columns) {
        requireSnapshot(columns.isArray());
        for (JsonNode column : columns) requireSnapshot(column.isTextual());
    }

    private static void validateSnapshotRows(JsonNode rows) {
        requireSnapshot(rows.isArray());
        for (JsonNode row : rows) {
            requireSnapshot(row.isObject());
            requireSnapshot(row.size() == 16);
            requireSnapshotText(row, "itemKey", false);
            requireSnapshotText(row, "itemName", false);
            requireSnapshotNumber(row, "openingAmount", false);
            requireSnapshotNumber(row, "periodAmount", false);
            requireSnapshotNumber(row, "closingAmount", false);
            validateSnapshotStringArray(snapshotField(row, "sourceSubjects"));
            requireSnapshotText(row, "formula", true);
            requireSnapshotNumber(row, "linkedPeriodAmount", true);
            requireSnapshotNumber(row, "manualPeriodAmount", true);
            requireSnapshotInteger(row, "lineNo");
            requireSnapshotText(row, "itemType", false);
            requireSnapshotText(row, "displayType", false);
            requireSnapshotInteger(row, "indentLevel");
            requireSnapshot(snapshotField(row, "bold").isBoolean());
            requireSnapshot(snapshotField(row, "visible").isBoolean());
            JsonNode comparisonAmounts = snapshotField(row, "comparisonAmounts");
            requireSnapshot(comparisonAmounts.isObject());
            comparisonAmounts.elements().forEachRemaining(value -> requireSnapshot(value.isNumber()));
        }
    }

    private static void validateSnapshotValidation(JsonNode validation) {
        requireSnapshot(validation.isObject());
        requireSnapshot(validation.size() == 3);
        requireSnapshot(snapshotField(validation, "balanced").isBoolean());
        validateSnapshotStringArray(snapshotField(validation, "blockingItems"));
        validateSnapshotStringArray(snapshotField(validation, "reminders"));
    }

    private static void validateSnapshotStringArray(JsonNode values) {
        requireSnapshot(values.isArray());
        for (JsonNode value : values) requireSnapshot(value.isTextual());
    }

    private static JsonNode snapshotField(JsonNode object, String name) {
        JsonNode value = object.get(name);
        requireSnapshot(value != null);
        return value;
    }

    private static void requireSnapshotText(JsonNode object, String name, boolean emptyAllowed) {
        JsonNode value = snapshotField(object, name);
        requireSnapshot(value.isTextual() && (emptyAllowed || !value.textValue().isBlank()));
    }

    private static void requireSnapshotNumber(JsonNode object, String name, boolean nullable) {
        JsonNode value = snapshotField(object, name);
        requireSnapshot((nullable && value.isNull()) || value.isNumber());
    }

    private static void requireSnapshotInteger(JsonNode object, String name) {
        JsonNode value = snapshotField(object, name);
        requireSnapshot(value.isIntegralNumber() && value.canConvertToInt() && value.intValue() >= 0);
    }

    private static void requireSnapshotText(String value) {
        requireSnapshot(value != null && !value.isBlank());
    }

    private static void requireSnapshot(boolean valid) {
        if (!valid) throw invalidSnapshot();
    }

    private static IllegalStateException invalidSnapshot() {
        return new IllegalStateException("正式报表快照无法读取");
    }

    public FinancialReportResponse generateFormalReport(String tenantCode, int year, int month, String reportKind) {
        return generateFormalReport(tenantCode, year, month, reportKind, "MONTH", null);
    }

    public FinancialReportResponse generateFormalReport(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode
    ) {
        return runReportEvent(hasRoutedFormalReportWriter(), run ->
            generateFormalReport(tenantCode, year, month, reportKind, periodType, templateCode, run));
    }

    private FinancialReportResponse generateFormalReport(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode, ReportArchiveRun run
    ) {
        guardTenant(tenantCode, true);
        try {
            FinancialReportResponse generated;
            if (hasRoutedFormalReportWriter()) {
                AuditedReportWrite write = generateFormalReportRouted(tenantCode, year, month, reportKind, periodType,
                    templateCode, run);
                if (write == null) return null;
                write.appendAudit(run == null ? null : run.archive);
                return write.report();
            } else {
                if (!periodRepository.isAccountClosed(tenantCode, year, month)) {
                    throw new BusinessException(2608, "当前期间未结账，只能查看试算报表", HttpStatus.BAD_REQUEST);
                }
                ReportPeriod period = reportPeriod(periodType, month);
                if (period.endMonth() != month || !isGenerationBoundary(period.type(), month)) {
                    throw new BusinessException(2609, "当前月份不是所选报表期间的期末，不能生成正式报表", HttpStatus.BAD_REQUEST);
                }
                FinancialReportResponse trial = trialByKindAndTemplate(tenantCode, year, period, reportKind, templateCode).withoutSnapshot();
                if (snapshotRepository.findActive(
                    tenantCode, year, month, trial.reportType(), period.type(), trial.templateCode()).isPresent()) {
                    throw new BusinessException(2611, "所选模板在当前期间已有正式报表，无需重复生成", HttpStatus.BAD_REQUEST);
                }
                if (!trial.validation().balanced()) {
                    auditService.record(tenantCode, "报表生成阻断", "财务报表", periodTarget(year, month),
                        templateCode == null ? "默认启用模板" : templateCode,
                        String.join("；", trial.validation().blockingItems()));
                    throw new BusinessException(2609,
                        "存在勾稽未通过项，不能生成正式报表：" + String.join("；", trial.validation().blockingItems()),
                        HttpStatus.BAD_REQUEST);
                }
                generated = snapshotRepository.save(
                    trial.withGenerationMethod("MANUAL").withSignatures(currentOperator(), ""));
            }
            auditService.record(tenantCode, "报表手动生成", "财务报表", periodTarget(year, month), "原状态=无正式报表",
                "新状态=已生成；结果=成功；报表=" + generated.reportType() + ":" + generated.snapshotId());
            publishLegacyFormalReportsGenerated(tenantCode, year, month);
            return generated;
        } catch (BusinessException exception) {
            auditService.record(tenantCode, "报表手动生成", "财务报表", periodTarget(year, month), "原状态=未生成",
                "新状态=未生成；结果=失败；原因=" + exception.getMessage());
            throw exception;
        }
    }

    private AuditedReportWrite generateFormalReportRouted(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode, ReportArchiveRun run
    ) {
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new BusinessException(4031, "不能生成其他企业的正式报表", HttpStatus.FORBIDDEN);
        }
        try (ReportReadScope scope = tableRouteService.currentReportRead(route, ReportReadAction.FORMAL_GENERATE)) {
            if (!isClosedPeriod(scope, year, month)) {
                throw new BusinessException(2608, "当前期间未结账，只能查看试算报表", HttpStatus.BAD_REQUEST);
            }
            ReportPeriod period = reportPeriod(periodType, month);
            if (period.endMonth() != month || !isGenerationBoundary(period.type(), month)) {
                throw new BusinessException(2609, "当前月份不是所选报表期间的期末，不能生成正式报表", HttpStatus.BAD_REQUEST);
            }
            if (run != null && run.prepare(route, FORMAL_EVENT_SOURCE)) return null;
            FinancialReportResponse trial = routedTrialForKind(scope, tenantCode, year, period, reportKind, templateCode)
                .withoutSnapshot();
            List<FinancialReportSnapshotRow> snapshots = snapshotMapper.findSnapshots(scope, year, month);
            if (hasActiveSnapshot(snapshots, trial.reportType(), period, trial.templateCode())) {
                throw new BusinessException(2611, "所选模板在当前期间已有正式报表，无需重复生成", HttpStatus.BAD_REQUEST);
            }
            if (!trial.validation().balanced()) {
                auditService.record(tenantCode, "报表生成阻断", "财务报表", periodTarget(year, month),
                    templateCode == null ? "默认启用模板" : templateCode,
                    String.join("；", trial.validation().blockingItems()));
                throw new BusinessException(2609,
                    "存在勾稽未通过项，不能生成正式报表：" + String.join("；", trial.validation().blockingItems()),
                    HttpStatus.BAD_REQUEST);
            }
            return persistAuditedReport(route, scope, trial.withGenerationMethod("MANUAL").withSignatures(currentOperator(), ""),
                "报表手动生成", run);
        }
    }

    public FinancialReportResponse importFormalReport(
        String tenantCode,
        int year,
        int month,
        String reportKind,
        String periodType,
        String templateCode,
        String fileName,
        byte[] bytes
    ) {
        return runReportEvent(hasRoutedFormalReportWriter(), run ->
            importFormalReport(tenantCode, year, month, reportKind, periodType, templateCode, fileName, bytes, run));
    }

    private synchronized FinancialReportResponse importFormalReport(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode,
        String fileName, byte[] bytes, ReportArchiveRun run
    ) {
        boolean routed = hasRoutedFormalReportWriter();
        guardTenant(tenantCode, routed);
        if (bytes == null || bytes.length == 0) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=导入文件不能为空");
            throw new BusinessException(2612, "导入文件不能为空", HttpStatus.BAD_REQUEST);
        }
        if (routed) {
            try {
                AuditedReportWrite write = importFormalReportRouted(
                    tenantCode, year, month, reportKind, periodType, templateCode, fileName, bytes, run);
                if (write == null) return null;
                write.appendAudit(run == null ? null : run.archive);
                return write.report();
            } catch (BusinessException exception) {
                auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month),
                    "原状态=未导入", "新状态=未导入；结果=失败；原因=" + exception.getMessage());
                throw exception;
            }
        }
        if (!periodRepository.isAccountClosed(tenantCode, year, month)) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=当前期间未结账，不能导入正式报表");
            throw new BusinessException(2608, "当前期间未结账，不能导入正式报表", HttpStatus.BAD_REQUEST);
        }
        ReportPeriod period = reportPeriod(periodType, month);
        if (period.endMonth() != month || !isGenerationBoundary(period.type(), month)) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=当前月份不是所选报表期间的期末，不能导入正式报表");
            throw new BusinessException(2609, "当前月份不是所选报表期间的期末，不能导入正式报表", HttpStatus.BAD_REQUEST);
        }
        FinancialReportResponse trial = trialByKindAndTemplate(tenantCode, year, period, reportKind, templateCode).withoutSnapshot();
        if (snapshotRepository.findActive(tenantCode, year, month, trial.reportType(), period.type(), trial.templateCode()).isPresent()) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=所选模板在当前期间已有正式报表，无需重复生成");
            throw new BusinessException(2611, "所选模板在当前期间已有正式报表，无需重复生成", HttpStatus.BAD_REQUEST);
        }
        List<List<String>> importedTable;
        try {
            importedTable = readImportedReportRows(fileName, bytes);
        } catch (BusinessException exception) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=" + exception.getMessage());
            throw exception;
        }
        List<FinancialReportRowResponse> importedRows;
        try {
            importedRows = applyImportedAmounts(trial, importedTable);
        } catch (BusinessException exception) {
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=" + exception.getMessage());
            throw exception;
        }
        Map<String, FinancialReportRowResponse> byKey = importedRows.stream().collect(
            java.util.stream.Collectors.toMap(FinancialReportRowResponse::itemKey, row -> row, (first, ignored) -> first, LinkedHashMap::new)
        );
        FinancialReportValidationResponse validation;
        if (BALANCE_SHEET.equals(trial.reportType())) {
            validation = balanceValidation(byKey);
        } else if (PROFIT_STATEMENT.equals(trial.reportType())) {
            validation = profitValidation(byKey);
        } else {
            Map<String, FinancialReportRowResponse> trialByKey = trial.rows().stream().collect(
                java.util.stream.Collectors.toMap(FinancialReportRowResponse::itemKey, row -> row, (first, ignored) -> first)
            );
            validation = cashFlowValidation(importedRows,
                trialByKey.getOrDefault("cash_beginning", row("cash_beginning", "", ZERO, ZERO, ZERO, List.of(), "")).periodAmount(),
                trialByKey.getOrDefault("cash_ending", row("cash_ending", "", ZERO, ZERO, ZERO, List.of(), "")).periodAmount());
        }
        if (!validation.balanced()) {
            auditService.record(tenantCode, "报表导入阻断", "财务报表", periodTarget(year, month), fileName, String.join("；", validation.blockingItems()));
            auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), "原状态=未导入",
                "新状态=未导入；结果=失败；原因=导入报表勾稽未通过：" + String.join("；", validation.blockingItems()));
            throw new BusinessException(2613, "导入报表勾稽未通过：" + String.join("；", validation.blockingItems()), HttpStatus.BAD_REQUEST);
        }
        FinancialReportResponse imported = trial.withRowsAndValidation(importedRows, validation)
            .withGenerationMethod("IMPORT").withSignatures(currentOperator(), "");
        FinancialReportResponse saved = snapshotRepository.save(imported);
        auditService.record(tenantCode, "正式报表导入", "财务报表", periodTarget(year, month), fileName, saved.reportType() + ":" + saved.snapshotId());
        publishLegacyFormalReportsGenerated(tenantCode, year, month);
        return saved;
    }

    private AuditedReportWrite importFormalReportRouted(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode,
        String fileName, byte[] bytes, ReportArchiveRun run
    ) {
        if (templateCode == null || templateCode.isBlank()) {
            throw new BusinessException(2607, "导入正式报表必须选择企业报表模板", HttpStatus.BAD_REQUEST);
        }
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new BusinessException(4031, "不能为其他企业导入正式报表", HttpStatus.FORBIDDEN);
        }
        try (ReportReadScope scope = tableRouteService.currentReportRead(route, ReportReadAction.FORMAL_IMPORT)) {
            if (!isClosedPeriod(scope, year, month)) {
                throw new BusinessException(2608, "当前期间未结账，不能导入正式报表", HttpStatus.BAD_REQUEST);
            }
            ReportPeriod period = reportPeriod(periodType, month);
            if (period.endMonth() != month || !isGenerationBoundary(period.type(), month)) {
                throw new BusinessException(2609, "当前月份不是所选报表期间的期末，不能导入正式报表", HttpStatus.BAD_REQUEST);
            }
            if (run != null && run.prepare(route, FORMAL_EVENT_SOURCE)) return null;
            FinancialReportResponse trial = routedTrialForKind(scope, tenantCode, year, period, reportKind, templateCode)
                .withoutSnapshot();
            List<FinancialReportSnapshotRow> snapshots = snapshotMapper.findSnapshots(scope, year, month);
            if (hasActiveSnapshot(snapshots, trial.reportType(), period, trial.templateCode())) {
                throw new BusinessException(2611, "所选模板在当前期间已有正式报表，无需重复生成", HttpStatus.BAD_REQUEST);
            }
            FinancialReportResponse imported = applyImportedReport(scope, trial, period, fileName, bytes)
                .withGenerationMethod("IMPORT").withSignatures(currentOperator(), "");
            return persistAuditedReport(route, scope, imported, "正式报表导入", run);
        }
    }

    private FinancialReportResponse applyImportedReport(
        ReportReadScope scope, FinancialReportResponse trial, ReportPeriod period, String fileName, byte[] bytes
    ) {
        List<List<String>> table = readImportedReportRows(fileName, bytes);
        List<FinancialReportRowResponse> importedRows = applyImportedAmounts(trial, table);
        Map<String, FinancialReportRowResponse> byKey = importedRows.stream().collect(
            java.util.stream.Collectors.toMap(FinancialReportRowResponse::itemKey, row -> row,
                (first, ignored) -> first, LinkedHashMap::new));
        FinancialReportValidationResponse validation;
        if (BALANCE_SHEET.equals(trial.reportType())) {
            validation = balanceValidation(byKey);
        } else if (PROFIT_STATEMENT.equals(trial.reportType())) {
            validation = profitValidation(byKey);
        } else {
            Map<String, FinancialReportRowResponse> trialByKey = trial.rows().stream().collect(
                java.util.stream.Collectors.toMap(FinancialReportRowResponse::itemKey, row -> row, (first, ignored) -> first));
            validation = cashFlowValidation(importedRows,
                trialByKey.getOrDefault("cash_beginning", row("cash_beginning", "", ZERO, ZERO, ZERO, List.of(), "")).periodAmount(),
                trialByKey.getOrDefault("cash_ending", row("cash_ending", "", ZERO, ZERO, ZERO, List.of(), "")).periodAmount());
        }
        if (!validation.balanced()) {
            throw new BusinessException(2613,
                "导入报表勾稽未通过：" + String.join("；", validation.blockingItems()), HttpStatus.BAD_REQUEST);
        }
        return trial.withRowsAndValidation(importedRows, validation);
    }

    private List<List<String>> readImportedReportRows(String fileName, byte[] bytes) {
        String normalized = fileName == null ? "" : fileName.toLowerCase();
        if (normalized.endsWith(".xlsx")) return VoucherXlsxSupport.readRows(bytes);
        if (!normalized.endsWith(".csv")) {
            throw new BusinessException(2612, "仅支持导入 .xlsx 或 .csv 报表文件", HttpStatus.BAD_REQUEST);
        }
        return new String(bytes, StandardCharsets.UTF_8).replace("\uFEFF", "").lines()
            .filter(line -> !line.isBlank()).map(this::parseCsvLine).toList();
    }

    private List<String> parseCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char current = line.charAt(index);
            if (current == '"') {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    value.append('"');
                    index++;
                } else quoted = !quoted;
            } else if (current == ',' && !quoted) {
                values.add(value.toString().trim());
                value.setLength(0);
            } else value.append(current);
        }
        values.add(value.toString().trim());
        return values;
    }

    private List<FinancialReportRowResponse> applyImportedAmounts(FinancialReportResponse trial, List<List<String>> table) {
        if (table.size() < 2) throw new BusinessException(2612, "导入报表缺少表头或明细行", HttpStatus.BAD_REQUEST);
        List<String> headers = table.get(0);
        int itemIndex = headers.indexOf(PROFIT_STATEMENT.equals(trial.reportType()) ? "项目" : "报表项目");
        if (itemIndex < 0) throw new BusinessException(2612, "导入报表缺少项目列", HttpStatus.BAD_REQUEST);
        Map<String, List<String>> valuesByName = new LinkedHashMap<>();
        for (List<String> values : table.subList(1, table.size())) {
            if (values.size() > itemIndex && !values.get(itemIndex).isBlank()) valuesByName.put(values.get(itemIndex).trim(), values);
        }
        List<FinancialReportRowResponse> rows = new ArrayList<>();
        for (FinancialReportRowResponse source : trial.rows()) {
            List<String> values = valuesByName.get(source.itemName());
            if (values == null) throw new BusinessException(2612, "导入报表缺少模板项目：" + source.itemName(), HttpStatus.BAD_REQUEST);
            BigDecimal opening = valueAt(headers, values, "期初金额", source.openingAmount());
            BigDecimal periodAmount = valueAt(headers, values, "本期金额", source.periodAmount());
            BigDecimal closing = valueAt(headers, values, "期末金额", source.closingAmount());
            Map<String, BigDecimal> comparisons = new LinkedHashMap<>();
            if (PROFIT_STATEMENT.equals(trial.reportType())) {
                String currentColumn = trial.year() + "年" + trial.month() + "月金额";
                periodAmount = valueAt(headers, values, currentColumn, periodAmount);
                closing = valueAt(headers, values, "本年累计金额", closing);
                for (String column : trial.visibleColumns()) {
                    if (!List.of("项目", "行次", currentColumn, "本年累计金额").contains(column)) {
                        comparisons.put(column, valueAt(headers, values, column, ZERO));
                    }
                }
            }
            rows.add(new FinancialReportRowResponse(source.itemKey(), source.itemName(), opening, periodAmount, closing,
                source.sourceSubjects(), source.formula(), source.linkedPeriodAmount(), source.manualPeriodAmount(), source.lineNo(),
                source.itemType(), source.displayType(), source.indentLevel(), source.bold(), source.visible(), comparisons));
        }
        return List.copyOf(rows);
    }

    private BigDecimal valueAt(List<String> headers, List<String> values, String header, BigDecimal fallback) {
        int index = headers.indexOf(header);
        if (index < 0 || index >= values.size() || values.get(index).isBlank()) return money(fallback);
        try {
            return new BigDecimal(values.get(index).replace(",", "").trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (NumberFormatException exception) {
            throw new BusinessException(2612, "报表列“" + header + "”存在无效金额", HttpStatus.BAD_REQUEST);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void generateFormalReports(String tenantCode, int year, int month) {
        guardTenant(tenantCode, true);
        if (hasRoutedFormalReportWriter()) {
            generateFormalReportsRouted(tenantCode, year, month);
            return;
        }
        List<FinancialReportResponse> candidates = automaticGenerationCandidates(tenantCode, year, month);
        List<String> blockingItems = candidates.stream()
            .filter(report -> !report.validation().balanced())
            .flatMap(report -> report.validation().blockingItems().stream())
            .toList();
        if (!blockingItems.isEmpty()) {
            auditService.record(tenantCode, "报表生成阻断", "财务报表", periodTarget(year, month), "-", String.join("；", blockingItems));
            return;
        }
        List<FinancialReportResponse> generatedReports = candidates.stream()
            .map(report -> report.withGenerationMethod("AUTO").withSignatures(currentOperator(), ""))
            .map(snapshotRepository::save)
            .toList();
        auditService.record(tenantCode, "\u62a5\u8868\u751f\u6210", "\u8d22\u52a1\u62a5\u8868", periodTarget(year, month), "-", generatedTargets(generatedReports.toArray(FinancialReportResponse[]::new)));
        if (!generatedReports.isEmpty()) {
            publishLegacyFormalReportsGenerated(tenantCode, year, month);
        }
    }

    private void generateFormalReportsRouted(String tenantCode, int year, int month) {
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new BusinessException(4031, "不能为其他企业生成正式报表", HttpStatus.FORBIDDEN);
        }
        List<AuditedReportWrite> generatedReports;
        try (ReportReadScope scope = tableRouteService.currentReportRead(route, ReportReadAction.FORMAL_GENERATE)) {
            if (!isClosedPeriod(scope, year, month)) {
                auditService.record(tenantCode, "报表生成阻断", "财务报表", periodTarget(year, month), "-", "当前期间未结账");
                return;
            }
            List<FinancialReportSnapshotRow> existing = snapshotMapper.findSnapshots(scope, year, month);
            List<FinancialReportResponse> candidates = automaticGenerationCandidates(scope, tenantCode, year, month);
            List<String> blockingItems = candidates.stream()
                .filter(report -> !report.validation().balanced())
                .flatMap(report -> report.validation().blockingItems().stream())
                .toList();
            if (!blockingItems.isEmpty()) {
                auditService.record(tenantCode, "报表生成阻断", "财务报表", periodTarget(year, month), "-",
                    String.join("；", blockingItems));
                return;
            }
            generatedReports = candidates.stream()
                .filter(report -> !hasActiveSnapshot(existing, report.reportType(),
                    new ReportPeriod(report.periodType(), report.periodLabel(),
                        report.periodStartMonth(), report.periodEndMonth()), report.templateCode()))
                .map(report -> report.withGenerationMethod("AUTO").withSignatures(currentOperator(), ""))
                .map(report -> persistAuditedReport(route, scope, report, "报表生成", null))
                .toList();
        }
        if (generatedReports.isEmpty()) return;
        appendReportAuditsBeforeCommit(generatedReports, Map.of());
    }

    public PeriodVoidArchivePlan planPeriodVoid(String tenantCode, int year, int month) {
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) throw new TenantLifecycleFenceException("反结账报表企业不一致");
        try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, ReportWriteAction.FORMAL_VOID)) {
            var sources = new LinkedHashMap<String, ReportEventArchiveSource>();
            for (FinancialReportSnapshotRow row : periodVoidTargets(scope, year, month)) {
                if (sources.putIfAbsent(row.snapshotId(), new ReportEventArchiveSource(route, FORMAL_EVENT_SOURCE)) != null) {
                    throw invalidSnapshot();
                }
            }
            return new PeriodVoidArchivePlan(route.getTenantId(), tenantCode, year, month, Map.copyOf(sources));
        }
    }

    public void prefetchPeriodVoid(PeriodVoidArchivePlan plan) {
        var archives = new LinkedHashMap<String, TenantBusinessArchive>();
        plan.sources.forEach((snapshotId, source) -> archives.put(snapshotId, archivePrefetcher.prefetchReportEvent(source)));
        plan.archives = Map.copyOf(archives);
    }

    public static final class PeriodVoidArchivePlan {
        private final long tenantId;
        private final String tenantCode;
        private final int year;
        private final int month;
        private final Map<String, ReportEventArchiveSource> sources;
        private Map<String, TenantBusinessArchive> archives = Map.of();

        private PeriodVoidArchivePlan(long tenantId, String tenantCode, int year, int month,
            Map<String, ReportEventArchiveSource> sources) {
            this.tenantId = tenantId;
            this.tenantCode = tenantCode;
            this.year = year;
            this.month = month;
            this.sources = sources;
        }

        private void requireFor(BusinessWriteRoute route, int year, int month, List<FinancialReportSnapshotRow> targets) {
            var targetIds = targets.stream().map(FinancialReportSnapshotRow::snapshotId).collect(java.util.stream.Collectors.toSet());
            if (tenantId != route.getTenantId() || !tenantCode.equals(route.getTenantCode()) || this.year != year
                || this.month != month || targetIds.size() != targets.size() || !sources.keySet().equals(targetIds)
                || !archives.keySet().equals(targetIds)) {
                throw new BusinessException(2605, "反结账待作废报表范围已变化，请刷新后重试", HttpStatus.CONFLICT);
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void voidFormalReports(String tenantCode, int year, int month) {
        voidFormalReports(tenantCode, year, month, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void voidFormalReports(String tenantCode, int year, int month, PeriodVoidArchivePlan plan) {
        if (hasRoutedSnapshotWriter()) {
            BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
            if (!tenantCode.equals(route.getTenantCode())) {
                throw new BusinessException(4031, "不能作废其他企业的正式报表", HttpStatus.FORBIDDEN);
            }
            guardTenant(tenantCode);
            List<AuditedReportWrite> changes = new ArrayList<>();
            try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, ReportWriteAction.FORMAL_VOID)) {
                var targets = periodVoidTargets(scope, year, month);
                if (plan != null) plan.requireFor(route, year, month, targets);
                for (FinancialReportSnapshotRow row : targets) {
                    FinancialReportResponse current = snapshotResponse(row, scope.getTenantCode(), year, month);
                    String eventId = plan == null ? reportEventId(null) : plan.sources.get(row.snapshotId()).identity().eventKey();
                    changes.add(writeRoutedSnapshotStatus(route, scope, row, current, VOIDED_STATUS,
                        current.reviewedBy(), "VOIDED", "报表作废", eventId));
                }
            }
            appendReportAuditsBeforeCommit(changes, plan == null ? Map.of() : plan.archives);
            return;
        }
        guardTenant(tenantCode);
        snapshotRepository.markPeriodVoided(tenantCode, year, month);
        auditService.record(tenantCode, "\u62a5\u8868\u4f5c\u5e9f", "\u8d22\u52a1\u62a5\u8868", periodTarget(year, month), "-", "\u6b63\u5f0f\u62a5\u8868\u5df2\u4f5c\u5e9f");
    }

    private List<FinancialReportSnapshotRow> periodVoidTargets(ReportWriteScope scope, int year, int month) {
        var targets = snapshotMapper.findSnapshotsForWrite(scope, year, month);
        if (targets.stream().anyMatch(row -> LOCKED_STATUS.equals(row.status()))) {
            throw new BusinessException(2605, "已锁定报表阻止反结账，请先解锁报表", HttpStatus.BAD_REQUEST);
        }
        return targets.stream().filter(row -> !VOIDED_STATUS.equals(row.status())).toList();
    }

    private void appendReportAuditsBeforeCommit(List<AuditedReportWrite> writes, Map<String, TenantBusinessArchive> archives) {
        if (writes.isEmpty()) return;
        List<AuditedReportWrite> batch = List.copyOf(writes);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }

            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly) throw new IllegalStateException("期间报表审计要求原可写事务");
                // 原期间业务与通知已返回，原审计检查尚未执行。
                batch.forEach(write -> write.appendAudit(archives.get(write.report().snapshotId())));
            }
        });
    }

    public FinancialReportResponse reviewSnapshot(String snapshotId) {
        return runReportEvent(hasRoutedSnapshotWriter(), run -> reviewSnapshot(snapshotId, run));
    }

    private FinancialReportResponse reviewSnapshot(String snapshotId, ReportArchiveRun run) {
        if (hasRoutedSnapshotWriter()) {
            return transitionRoutedSnapshotWithValidation(snapshotId, ReportWriteAction.FORMAL_REVIEW,
                GENERATED_STATUS, REVIEWED_STATUS, "REVIEWED", 2602,
                "只有已生成报表允许复核", "报表复核", "复核", run);
        }
        FinancialReportResponse current = snapshot(snapshotId);
        guardTenant(current.tenantCode());
        try {
            if (!GENERATED_STATUS.equals(current.status())) {
                throw new BusinessException(2602, "\u53ea\u6709\u5df2\u751f\u6210\u62a5\u8868\u5141\u8bb8\u590d\u6838", HttpStatus.BAD_REQUEST);
            }
            validateBeforeStateChange(current, "复核");
            FinancialReportResponse updated = snapshotRepository.replace(
                snapshotRepository.updateStatus(snapshotId, REVIEWED_STATUS).withSignatures(current.preparedBy(), currentOperator())
            );
            auditSnapshotStatusChange("\u62a5\u8868\u590d\u6838", current, updated, true, "");
            return updated;
        } catch (BusinessException exception) {
            auditSnapshotStatusChange("\u62a5\u8868\u590d\u6838", current, current, false, exception.getMessage());
            throw exception;
        }
    }

    public FinancialReportResponse lockSnapshot(String snapshotId) {
        return runReportEvent(hasRoutedSnapshotWriter(), run -> lockSnapshot(snapshotId, run));
    }

    private FinancialReportResponse lockSnapshot(String snapshotId, ReportArchiveRun run) {
        if (hasRoutedSnapshotWriter()) {
            return transitionRoutedSnapshotWithValidation(snapshotId, ReportWriteAction.FORMAL_LOCK,
                REVIEWED_STATUS, LOCKED_STATUS, "LOCKED", 2603,
                "只有已复核报表允许锁定", "报表锁定", "锁定", run);
        }
        FinancialReportResponse current = snapshot(snapshotId);
        guardTenant(current.tenantCode());
        try {
            if (!REVIEWED_STATUS.equals(current.status())) {
                throw new BusinessException(2603, "\u53ea\u6709\u5df2\u590d\u6838\u62a5\u8868\u5141\u8bb8\u9501\u5b9a", HttpStatus.BAD_REQUEST);
            }
            validateBeforeStateChange(current, "锁定");
            FinancialReportResponse updated = snapshotRepository.updateStatus(snapshotId, LOCKED_STATUS);
            auditSnapshotStatusChange("\u62a5\u8868\u9501\u5b9a", current, updated, true, "");
            return updated;
        } catch (BusinessException exception) {
            auditSnapshotStatusChange("\u62a5\u8868\u9501\u5b9a", current, current, false, exception.getMessage());
            throw exception;
        }
    }

    public FinancialReportResponse unlockSnapshot(String snapshotId) {
        return runReportEvent(hasRoutedSnapshotWriter(), run -> unlockSnapshot(snapshotId, run));
    }

    private FinancialReportResponse unlockSnapshot(String snapshotId, ReportArchiveRun run) {
        if (hasRoutedSnapshotWriter()) {
            return transitionRoutedSnapshot(snapshotId, ReportWriteAction.FORMAL_UNLOCK,
                LOCKED_STATUS, REVIEWED_STATUS, "UNLOCKED", 2604,
                "只有已锁定报表允许解锁", "报表解锁", run);
        }
        FinancialReportResponse current = snapshot(snapshotId);
        guardTenant(current.tenantCode());
        try {
            if (!LOCKED_STATUS.equals(current.status())) {
                throw new BusinessException(2604, "\u53ea\u6709\u5df2\u9501\u5b9a\u62a5\u8868\u5141\u8bb8\u89e3\u9501", HttpStatus.BAD_REQUEST);
            }
            FinancialReportResponse updated = snapshotRepository.updateStatus(snapshotId, REVIEWED_STATUS);
            auditSnapshotStatusChange("\u62a5\u8868\u89e3\u9501", current, updated, true, "");
            return updated;
        } catch (BusinessException exception) {
            auditSnapshotStatusChange("\u62a5\u8868\u89e3\u9501", current, current, false, exception.getMessage());
            throw exception;
        }
    }

    private void publishLegacyFormalReportsGenerated(String tenantCode, int year, int month) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new FormalReportsGeneratedEvent(tenantCode, year, month));
        }
    }

    public FinancialReportResponse voidSnapshot(String snapshotId) {
        return runReportEvent(hasRoutedSnapshotWriter(), run -> voidSnapshot(snapshotId, run));
    }

    private FinancialReportResponse voidSnapshot(String snapshotId, ReportArchiveRun run) {
        if (hasRoutedSnapshotWriter()) {
            return voidRoutedSnapshot(snapshotId, run);
        }
        FinancialReportResponse current = snapshot(snapshotId);
        guardTenant(current.tenantCode());
        try {
            if (LOCKED_STATUS.equals(current.status())) {
                throw new BusinessException(2605, "已锁定报表请先解锁后再作废", HttpStatus.BAD_REQUEST);
            }
            if (!GENERATED_STATUS.equals(current.status()) && !REVIEWED_STATUS.equals(current.status())) {
                throw new BusinessException(2606, "只有已生成或已复核报表允许作废", HttpStatus.BAD_REQUEST);
            }
            FinancialReportResponse updated = snapshotRepository.updateStatus(snapshotId, VOIDED_STATUS);
            auditSnapshotStatusChange("报表手动作废", current, updated, true, "");
            return updated;
        } catch (BusinessException exception) {
            auditSnapshotStatusChange("报表手动作废", current, current, false, exception.getMessage());
            throw exception;
        }
    }

    private void auditSnapshotStatusChange(
        String action, FinancialReportResponse before, FinancialReportResponse after, boolean success, String failureReason
    ) {
        auditService.record(
            before.tenantCode(),
            action,
            "财务报表",
            before.snapshotId(),
            "原状态=" + before.status(),
            "新状态=" + after.status() + "；结果=" + (success ? "成功" : "失败")
                + (failureReason == null || failureReason.isBlank() ? "" : "；原因=" + failureReason)
        );
    }

    private FinancialReportResponse transitionRoutedSnapshot(
        String snapshotId, ReportWriteAction action, String expectedStatus, String nextStatus,
        String eventType, int failureCode, String failureMessage, String auditAction, ReportArchiveRun run
    ) {
        FinancialReportResponse current = null;
        AuditedReportWrite change;
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, action)) {
            FinancialReportSnapshotRow row = snapshotMapper.findSnapshotForWrite(scope, snapshotId);
            if (row == null) throw new BusinessException(2601, "报表快照不存在", HttpStatus.NOT_FOUND);
            current = snapshotResponse(row, scope.getTenantCode(), row.year(), row.month());
            guardTenant(current.tenantCode());
            if (!expectedStatus.equals(current.status())) {
                throw new BusinessException(failureCode, failureMessage, HttpStatus.BAD_REQUEST);
            }
            if (run != null && run.prepare(route, FORMAL_EVENT_SOURCE)) return null;
            change = writeRoutedSnapshotStatus(route, scope, row, current, nextStatus, current.reviewedBy(), eventType,
                auditAction, reportEventId(run));
        } catch (BusinessException exception) {
            if (current != null) auditSnapshotStatusChange(auditAction, current, current, false, exception.getMessage());
            throw exception;
        }
        change.appendAudit(run == null ? null : run.archive);
        return change.report();
    }

    private FinancialReportResponse transitionRoutedSnapshotWithValidation(
        String snapshotId, ReportWriteAction action, String expectedStatus, String nextStatus,
        String eventType, int failureCode, String failureMessage, String auditAction, String validationAction,
        ReportArchiveRun run
    ) {
        FinancialReportResponse current = null;
        AuditedReportWrite change;
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, action)) {
            FinancialReportSnapshotRow row = snapshotMapper.findSnapshotForWrite(scope, snapshotId);
            if (row == null) throw new BusinessException(2601, "报表快照不存在", HttpStatus.NOT_FOUND);
            current = snapshotResponse(row, scope.getTenantCode(), row.year(), row.month());
            guardTenant(current.tenantCode());
            if (!expectedStatus.equals(current.status())) {
                throw new BusinessException(failureCode, failureMessage, HttpStatus.BAD_REQUEST);
            }
            validateBeforeStateChange(scope, current, validationAction);
            if (run != null && run.prepare(route, FORMAL_EVENT_SOURCE)) return null;
            String reviewedBy = REVIEWED_STATUS.equals(nextStatus) ? currentOperator() : current.reviewedBy();
            change = writeRoutedSnapshotStatus(route, scope, row, current, nextStatus, reviewedBy, eventType,
                auditAction, reportEventId(run));
        } catch (BusinessException exception) {
            if (current != null) auditSnapshotStatusChange(auditAction, current, current, false, exception.getMessage());
            throw exception;
        }
        change.appendAudit(run == null ? null : run.archive);
        return change.report();
    }

    private FinancialReportResponse voidRoutedSnapshot(String snapshotId, ReportArchiveRun run) {
        FinancialReportResponse current = null;
        AuditedReportWrite change;
        BusinessWriteRoute route = tableRouteService.currentExclusiveWrite();
        try (ReportWriteScope scope = tableRouteService.currentReportWrite(route, ReportWriteAction.FORMAL_VOID)) {
            FinancialReportSnapshotRow row = snapshotMapper.findSnapshotForWrite(scope, snapshotId);
            if (row == null) throw new BusinessException(2601, "报表快照不存在", HttpStatus.NOT_FOUND);
            current = snapshotResponse(row, scope.getTenantCode(), row.year(), row.month());
            guardTenant(current.tenantCode());
            if (LOCKED_STATUS.equals(current.status())) {
                throw new BusinessException(2605, "已锁定报表请先解锁后再作废", HttpStatus.BAD_REQUEST);
            }
            if (!GENERATED_STATUS.equals(current.status()) && !REVIEWED_STATUS.equals(current.status())) {
                throw new BusinessException(2606, "只有已生成或已复核报表允许作废", HttpStatus.BAD_REQUEST);
            }
            if (run != null && run.prepare(route, FORMAL_EVENT_SOURCE)) return null;
            change = writeRoutedSnapshotStatus(route, scope, row, current, VOIDED_STATUS,
                current.reviewedBy(), "VOIDED", "报表手动作废", reportEventId(run));
        } catch (BusinessException exception) {
            if (current != null) auditSnapshotStatusChange("报表手动作废", current, current, false, exception.getMessage());
            throw exception;
        }
        change.appendAudit(run == null ? null : run.archive);
        return change.report();
    }

    private AuditedReportWrite writeRoutedSnapshotStatus(BusinessWriteRoute route, ReportWriteScope scope,
            FinancialReportSnapshotRow original, FinancialReportResponse before, String nextStatus, String reviewedBy,
            String eventType, String auditAction, String eventId) {
        var audit = beginReportAudit(route, auditAction, "财务报表", original.snapshotId());
        snapshotMapper.updateStatus(scope, original.snapshotId(), before.status(), nextStatus, reviewedBy, original.contentSha256());
        var written = snapshotMapper.findSnapshotForWrite(scope, original.snapshotId());
        if (written == null || !nextStatus.equals(written.status()) || !Objects.equals(reviewedBy, written.reviewedBy())
            || !original.contentSha256().equals(written.contentSha256())) {
            throw new IllegalStateException("正式报表状态读回不一致");
        }
        var saved = snapshotResponse(written, scope.getTenantCode(), original.year(), original.month());
        var event = financialReportEventMapper.appendEvent(scope,
            reportEvent(eventId, before, eventType, before.status(), saved.status(), null));
        var proof = ReportEventAuditProof.forFormalEvent(route, saved.snapshotId(), auditAction, event);
        return new AuditedReportWrite(saved, audit, proof, reportAuditSnapshot(before, null), reportAuditSnapshot(saved, event));
    }

    private TenantBusinessAuditWriter.Context beginReportAudit(BusinessWriteRoute route, String action, String targetType, String targetCode) {
        if (reportAuditWriter == null) throw new IllegalStateException("正式报表审计写入未配置");
        var scope = tableRouteService.currentHomeBusinessAuditAppend(route);
        return reportAuditWriter.begin(scope, new TenantBusinessAuditWriter.ActionFacts("10", action, targetType, targetCode, action));
    }

    private String reportAuditSnapshot(FinancialReportResponse report, FinancialReportEventRow event) {
        var snapshot = objectMapper.createObjectNode()
            .put("snapshotId", report.snapshotId()).put("reportType", report.reportType())
            .put("year", report.year()).put("month", report.month()).put("periodType", report.periodType())
            .put("templateCode", report.templateCode()).put("templateVersion", report.templateVersion())
            .put("generationMethod", report.generationMethod()).put("status", report.status());
        if (event != null) snapshot.put("reportEventId", event.eventId()).put("reportEventType", event.eventType());
        return snapshot.toString();
    }

    private record AuditedReportWrite(FinancialReportResponse report, TenantBusinessAuditWriter.Context audit,
            ReportEventAuditProof proof, String before, String after) {
        private void appendAudit(TenantBusinessArchive archive) { audit.appendReportEvent(proof, before, after, archive); }
    }

    public static final class ReportEventAuditProof {
        private final BusinessWriteRoute route;
        private final String targetType;
        private final String targetCode;
        private final String action;
        private final AuditEventIdentity sourceIdentity;
        private final String occurredAtIso;
        private boolean claimed;

        private static ReportEventAuditProof forFormalEvent(BusinessWriteRoute route, String snapshotId, String action,
            FinancialReportEventRow event) {
            if (event == null || !snapshotId.equals(event.snapshotId())) {
                throw new IllegalStateException("正式报表新事件未确认");
            }
            return new ReportEventAuditProof(route, "财务报表", snapshotId, action,
                new AuditEventIdentity(FORMAL_EVENT_SOURCE, event.eventId(), null), event.occurredAtIso());
        }

        private ReportEventAuditProof(BusinessWriteRoute route, String targetType, String targetCode, String action,
            AuditEventIdentity sourceIdentity, String occurredAtIso) {
            this.route = route;
            this.targetType = targetType;
            this.targetCode = targetCode;
            this.action = action;
            this.sourceIdentity = sourceIdentity;
            this.occurredAtIso = java.time.Instant.parse(occurredAtIso)
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        public boolean matches(String targetType, String targetCode, String action) {
            return this.targetType.equals(targetType) && this.targetCode.equals(targetCode) && this.action.equals(action);
        }

        public String occurredAtIso() { return occurredAtIso; }

        public AuditEventIdentity claimAuditSource(BusinessWriteRoute original) {
            if (route != original || claimed) throw new IllegalStateException("报表审计来源不一致");
            route.getTenantCode();
            claimed = true;
            return sourceIdentity;
        }
    }

    private FinancialReportEventRow reportEvent(
        String eventId, FinancialReportResponse snapshot, String eventType, String beforeStatus, String afterStatus, String reason
    ) {
        FinancialReportEventRow event = new FinancialReportEventRow(
            eventId, FinancialReportIntegrity.financialReportEventKey(eventId, snapshot.snapshotId()),
            snapshot.snapshotId(), eventType, beforeStatus, afterStatus, currentOperator(),
            java.time.Instant.now().toString(), reason, null, null, null
        );
        return new FinancialReportEventRow(
            event.eventId(), event.eventKey(), event.snapshotId(), event.eventType(), event.beforeStatus(),
            event.afterStatus(), event.operatorName(), event.occurredAtIso(), event.reason(),
            event.sourceAuditScope(), event.sourceAuditEventId(),
            FinancialReportIntegrity.financialReportEventContentSha256(event)
        );
    }

    private AuditedReportWrite persistAuditedReport(BusinessWriteRoute route, ReportReadScope scope,
            FinancialReportResponse report, String auditAction, ReportArchiveRun run) {
        FinancialReportResponse snapshot = report.asSnapshot(java.util.UUID.randomUUID().toString(), GENERATED_STATUS);
        FinancialReportSnapshotRow expected = sealRoutedSnapshot(snapshot);
        var audit = beginReportAudit(route, auditAction, "财务报表", snapshot.snapshotId());
        var event = insertRoutedSnapshot(scope, snapshot, expected, reportEventId(run));
        FinancialReportSnapshotRow written = snapshotMapper.findSnapshot(scope, snapshot.snapshotId());
        if (written == null || !GENERATED_STATUS.equals(written.status())
            || !Objects.equals(snapshot.reviewedBy(), written.reviewedBy())
            || !expected.contentSha256().equals(written.contentSha256())) {
            throw new IllegalStateException("正式报表生成读回不一致");
        }
        var saved = snapshotResponse(written, scope.getTenantCode(), snapshot.year(), snapshot.month());
        var proof = ReportEventAuditProof.forFormalEvent(route, saved.snapshotId(), auditAction, event);
        return new AuditedReportWrite(saved, audit, proof, "{}", reportAuditSnapshot(saved, event));
    }

    private FinancialReportEventRow insertRoutedSnapshot(ReportReadScope scope, FinancialReportResponse snapshot,
            FinancialReportSnapshotRow row, String eventId) {
        if (scope == null || snapshotMapper == null || financialReportEventMapper == null) {
            throw new IllegalStateException("正式报表快照路由未完整配置");
        }
        snapshotMapper.insertSnapshot(scope, row);
        return financialReportEventMapper.appendEvent(scope,
            reportEvent(eventId, snapshot, "GENERATED", null, snapshot.status(), null));
    }

    private FinancialReportSnapshotRow sealRoutedSnapshot(FinancialReportResponse snapshot) {
        return FinancialReportIntegrity.sealSnapshot(new FinancialReportSnapshotRow(
            snapshot.snapshotId(), snapshot.year(), snapshot.month(), snapshot.reportType(), snapshot.status(),
            snapshot.templateCode(), snapshot.templateName(), snapshot.templateVersion(), snapshot.periodType(),
            snapshot.periodLabel(), snapshot.periodStartMonth(), snapshot.periodEndMonth(), snapshot.generationMethod(),
            snapshot.dataBasis(), snapshot.preparedBy(), snapshot.reviewedBy(), snapshot.responsiblePerson(),
            snapshotJson(snapshot.visibleColumns()), snapshotJson(snapshot.rows()), snapshotJson(snapshot.validation()), null
        ));
    }

    private String snapshotJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("正式报表快照无法序列化", failure);
        }
    }

    private boolean hasRoutedSnapshotWriter() {
        boolean hasReader = hasRoutedSnapshotReader();
        if (hasReader && financialReportEventMapper == null) {
            throw new IllegalStateException("正式报表状态事件路由未完整配置");
        }
        return hasReader;
    }

    private String periodTarget(int year, int month) {
        return year + "-" + String.format("%02d", month);
    }

    private void guardTenant(String tenantCode) {
        guardTenant(tenantCode, false);
    }

    /** 正式生成与通知沿用主事务排他；其他报表写入口保持共享。 */
    private void guardTenant(String tenantCode, boolean publishesNotice) {
        if (lifecycleWriteGuard != null) {
            if (publishesNotice) lifecycleWriteGuard.lockForExclusiveEnabledTenant(tenantCode);
            else lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
        }
    }

    private boolean isClosedPeriod(ReportReadScope scope, int year, int month) {
        if (accountingPeriodMapper == null) throw new IllegalStateException("报表会计期间路由未配置");
        AccountingPeriodRow period = accountingPeriodMapper.findReportPeriodByMonth(scope, year, month);
        return period != null && "已结账".equals(period.getStatus());
    }

    private boolean hasActiveSnapshot(
        List<FinancialReportSnapshotRow> snapshots, String reportType, ReportPeriod period, String templateCode
    ) {
        return snapshots.stream().anyMatch(row -> !VOIDED_STATUS.equals(row.status())
            && reportType.equals(row.reportType()) && templateCode.equals(row.templateCode())
            && period.type().equals(row.periodType()) && period.startMonth() == row.periodStartMonth()
            && period.endMonth() == row.periodEndMonth());
    }

    private boolean hasRoutedFormalReportWriter() {
        if (!hasRoutedSnapshotReader()) return false;
        if (financialReportEventMapper == null || accountingPeriodMapper == null) {
            throw new IllegalStateException("正式报表生成路由未完整配置");
        }
        return true;
    }

    private boolean hasRoutedCashFlowWriter() {
        if (!hasRoutedSnapshotReader()) return false;
        if (cashFlowManualItemMapper == null) throw new IllegalStateException("现金流人工补录路由未完整配置");
        return true;
    }

    private String generatedTargets(FinancialReportResponse... reports) {
        List<String> names = new ArrayList<>();
        for (FinancialReportResponse report : reports) {
            names.add(report.reportType() + ":" + report.snapshotId());
        }
        return String.join(";", names);
    }

    private List<FinancialReportResponse> automaticGenerationCandidates(String tenantCode, int year, int month) {
        List<ReportGenerationRuleResponse> allRules = templateRepository.generationRules(tenantCode);
        List<FinancialReportResponse> candidates = new ArrayList<>();
        for (String reportType : List.of(BALANCE_SHEET, PROFIT_STATEMENT, CASH_FLOW_STATEMENT)) {
            List<ReportGenerationRuleResponse> applicable = allRules.stream()
                .filter(rule -> reportType.equals(rule.reportType()))
                .filter(rule -> rule.periodTypes().stream().anyMatch(periodType -> isGenerationBoundary(periodType, month)))
                .toList();
            if (applicable.isEmpty()) {
                selectedTemplate(tenantCode, reportType, "MONTH", null)
                    .ifPresent(template -> candidates.add(trialForTemplate(tenantCode, year, reportPeriod("MONTH", month), template)));
                continue;
            }
            applicable.stream()
                .filter(ReportGenerationRuleResponse::enabled)
                .filter(rule -> rule.generationMode() != null && rule.generationMode().contains("自动生成"))
                .flatMap(rule -> rule.periodTypes().stream()
                    .filter(periodType -> isGenerationBoundary(periodType, month))
                    .flatMap(periodType -> findTemplate(tenantCode, rule.templateCode(), reportType).stream()
                        .map(template -> trialForTemplate(tenantCode, year, reportPeriod(periodType, month), template))))
                .forEach(candidates::add);
        }
        return candidates;
    }

    private List<FinancialReportResponse> automaticGenerationCandidates(
        ReportReadScope scope, String tenantCode, int year, int month
    ) {
        Map<String, ReportTemplateService.CalculationTemplate> templates = new LinkedHashMap<>();
        for (String reportType : List.of(BALANCE_SHEET, PROFIT_STATEMENT, CASH_FLOW_STATEMENT)) {
            reportTemplateService.calculationTemplatesForRead(scope, reportType).forEach(template ->
                templates.put(template.template().templateCode(), template));
        }
        List<FinancialReportResponse> candidates = new ArrayList<>();
        for (ReportGenerationRuleResponse rule : reportTemplateService.generationRulesForRead(scope)) {
            if (!rule.enabled() || rule.generationMode() == null || !rule.generationMode().contains("自动生成")) continue;
            ReportTemplateService.CalculationTemplate template = templates.get(rule.templateCode());
            if (template == null || !rule.reportType().equals(template.template().reportType())) continue;
            for (String periodType : rule.periodTypes()) {
                if (isGenerationBoundary(periodType, month)) {
                    ReportPeriod period = reportPeriod(periodType, month);
                    candidates.add(routedTrialForTemplate(scope, tenantCode, year, period, template));
                }
            }
        }
        return candidates;
    }

    private String currentOperator() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) return "system";
        if (authentication.getPrincipal() instanceof JwtUserPrincipal principal) {
            return principal.username();
        }
        return authentication.getName() == null ? "system" : authentication.getName();
    }

    private boolean isGenerationBoundary(String periodType, int month) {
        String normalized = periodType == null ? "MONTH" : periodType.trim().toUpperCase();
        return switch (normalized) {
            case "MONTH" -> true;
            case "QUARTER" -> month == 3 || month == 6 || month == 9 || month == 12;
            case "HALF_YEAR" -> month == 6;
            case "YEAR" -> month == 12;
            default -> false;
        };
    }

    private FinancialReportResponse snapshot(String snapshotId) {
        return snapshotRepository.find(snapshotId)
            .orElseThrow(() -> new BusinessException(2601, "\u62a5\u8868\u5feb\u7167\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private FinancialReportResponse snapshotForFormalRead(
        String tenantCode, ReportReadAction action, String snapshotId, int missingCode, String missingMessage
    ) {
        if (!hasRoutedSnapshotReader()) {
            return snapshotRepository.find(snapshotId)
                .orElseThrow(() -> new BusinessException(missingCode, missingMessage, HttpStatus.NOT_FOUND));
        }
        try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, action)) {
            FinancialReportSnapshotRow row = snapshotMapper.findSnapshot(scope, snapshotId);
            if (row == null) throw new BusinessException(missingCode, missingMessage, HttpStatus.NOT_FOUND);
            return snapshotResponse(row, scope.getTenantCode(), row.year(), row.month());
        }
    }

    private boolean hasRoutedSnapshotReader() {
        if ((tableRouteService == null) != (snapshotMapper == null)) {
            throw new IllegalStateException("正式报表快照路由未完整配置");
        }
        return tableRouteService != null;
    }

    private String currentPrincipalTenantCode() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof JwtUserPrincipal principal) {
            return principal.tenantCode();
        }
        throw new BusinessException(4031, "不能导出其他企业的正式报表", HttpStatus.FORBIDDEN);
    }

    private void validateBeforeStateChange(FinancialReportResponse snapshot, String action) {
        FinancialReportResponse currentTrial = freshTrial(snapshot);
        if (!currentTrial.validation().balanced()) {
            throw new BusinessException(
                2609,
                "当前勾稽未通过，不能" + action + "正式报表：" + String.join("；", currentTrial.validation().blockingItems()),
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private void validateBeforeStateChange(ReportWriteScope scope, FinancialReportResponse snapshot, String action) {
        FinancialReportResponse currentTrial = freshTrial(scope, snapshot);
        if (!currentTrial.validation().balanced()) {
            throw new BusinessException(
                2609,
                "当前勾稽未通过，不能" + action + "正式报表：" + String.join("；", currentTrial.validation().blockingItems()),
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private FinancialReportResponse freshTrial(FinancialReportResponse snapshot) {
        ReportPeriod period = reportPeriod(snapshot.periodType(), snapshot.month());
        ReportTemplateResponse template = templateRepository.findEnterpriseTemplate(snapshot.tenantCode(), snapshot.templateCode())
            .or(() -> templateRepository.findSystemPreset(snapshot.templateCode()))
            .filter(item -> snapshot.reportType().equals(item.reportType()))
            .orElseThrow(() -> new BusinessException(2607, "正式报表固化的模板不存在", HttpStatus.BAD_REQUEST));
        return trialForTemplate(snapshot.tenantCode(), snapshot.year(), period, template);
    }

    private FinancialReportResponse freshTrial(ReportWriteScope scope, FinancialReportResponse snapshot) {
        ReportPeriod period = new ReportPeriod(snapshot.periodType(), snapshot.periodLabel(),
            snapshot.periodStartMonth(), snapshot.periodEndMonth());
        ReportTemplateService.CalculationTemplate template = reportTemplateService.calculationTemplateForWrite(
            scope, snapshot.templateCode(), snapshot.reportType());
        return routedTrialForTemplate(scope, snapshot.tenantCode(), snapshot.year(), period, template);
    }

    private FinancialReportResponse reportByKind(String tenantCode, int year, int month, String reportKind) {
        return reportByKind(tenantCode, year, month, reportKind, "MONTH");
    }

    private FinancialReportResponse reportByKind(String tenantCode, int year, int month, String reportKind, String periodType) {
        return reportByKind(tenantCode, year, month, reportKind, periodType, null);
    }

    private FinancialReportResponse reportByKind(
        String tenantCode, int year, int month, String reportKind, String periodType, String templateCode
    ) {
        return switch (normalizedReportKind(reportKind)) {
            case "balance-sheet" -> balanceSheet(tenantCode, year, month, periodType, templateCode);
            case "profit-statement" -> profitStatement(tenantCode, year, month, periodType, templateCode);
            case "cash-flow-statement" -> cashFlowStatement(tenantCode, year, month, periodType, templateCode);
            default -> throw new BusinessException(2607, "\u4e0d\u652f\u6301\u7684\u62a5\u8868\u7c7b\u578b", HttpStatus.BAD_REQUEST);
        };
    }

    private String normalizedReportKind(String reportKind) {
        if (reportKind == null || reportKind.isBlank()) {
            return "balance-sheet";
        }
        return reportKind.trim().toLowerCase();
    }

    private List<List<String>> reportRows(FinancialReportResponse report) {
        if (PROFIT_STATEMENT.equals(report.reportType()) && report.visibleColumns() != null
            && !report.visibleColumns().isEmpty()) {
            return profitReportRows(report);
        }
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("\u62a5\u8868\u9879\u76ee", "\u671f\u521d\u91d1\u989d", "\u672c\u671f\u91d1\u989d", "\u671f\u672b\u91d1\u989d", "\u62a5\u8868\u72b6\u6001"));
        for (FinancialReportRowResponse row : report.rows()) {
            rows.add(List.of(
                row.itemName(),
                money(row.openingAmount()).toPlainString(),
                money(row.periodAmount()).toPlainString(),
                money(row.closingAmount()).toPlainString(),
                report.status()
            ));
        }
        return rows;
    }

    private String toCsv(List<List<String>> rows) {
        StringBuilder csv = new StringBuilder();
        for (List<String> row : rows) {
            csv.append(row.stream().map(this::escapeCsv).reduce((left, right) -> left + "," + right).orElse(""))
                .append("\n");
        }
        return csv.toString();
    }

    private String escapeCsv(String value) {
        String safe = value == null ? "" : value;
        if (safe.contains(",") || safe.contains("\"") || safe.contains("\n") || safe.contains("\r")) {
            return "\"" + safe.replace("\"", "\"\"") + "\"";
        }
        return safe;
    }

    private FinancialReportResponse trialBalanceSheet(String tenantCode, int year, int month) {
        return trialBalanceSheet(tenantCode, year, reportPeriod("MONTH", month));
    }

    private FinancialReportResponse trialBalanceSheet(String tenantCode, int year, ReportPeriod period) {
        Optional<ReportTemplateResponse> template = activeTemplate(tenantCode, BALANCE_SHEET, period.type());
        return trialBalanceSheet(tenantCode, year, period, template);
    }

    private FinancialReportResponse trialBalanceSheet(
        String tenantCode, int year, ReportPeriod period, Optional<ReportTemplateResponse> template
    ) {
        if (template.isPresent()) {
            return templateBalanceSheet(tenantCode, year, period, template.get());
        }
        TrialBalanceResponse trialBalance = trialBalance(tenantCode, year, period);
        BigDecimal assets = closingBySubjectPrefix(trialBalance, "1");
        BigDecimal liabilities = closingBySubjectPrefix(trialBalance, "2");
        BigDecimal equity = closingBySubjectPrefix(trialBalance, "4");
        BigDecimal currentProfit = netProfit(trialBalance);
        BigDecimal rightSide = liabilities.add(equity).add(currentProfit).setScale(2, RoundingMode.HALF_UP);
        boolean balanced = assets.compareTo(rightSide) == 0;
        return new FinancialReportResponse(
            null,
            tenantCode,
            year,
            period.endMonth(),
            BALANCE_SHEET,
            TRIAL_STATUS,
            List.of(
                row("asset_total", "\u8d44\u4ea7\u5408\u8ba1", ZERO, ZERO, assets, List.of("1"), ""),
                row("liability_total", "\u8d1f\u503a\u5408\u8ba1", ZERO, ZERO, liabilities, List.of("2"), ""),
                row("equity_total", "\u6240\u6709\u8005\u6743\u76ca\u5408\u8ba1", ZERO, ZERO, equity, List.of("4"), ""),
                row("current_profit", "\u672c\u671f\u51c0\u5229\u6da6", ZERO, currentProfit, currentProfit, List.of("6"), "")
            ),
            new FinancialReportValidationResponse(
                balanced,
                balanced ? List.of() : List.of("\u8d44\u4ea7\u4e0d\u7b49\u4e8e\u8d1f\u503a\u52a0\u6240\u6709\u8005\u6743\u76ca"),
                List.of()
            )
        ).withPeriod(period.type(), period.label());
    }

    private FinancialReportResponse templateBalanceSheet(String tenantCode, int year, int month, ReportTemplateResponse template) {
        return templateBalanceSheet(tenantCode, year, reportPeriod("MONTH", month), template);
    }

    private FinancialReportResponse templateBalanceSheet(String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template) {
        TrialBalanceResponse trialBalance = trialBalance(tenantCode, year, period);
        List<ReportTemplateLineResponse> lines = templateRepository.templateLines(tenantCode, template.templateCode());
        return templateBalanceSheet(tenantCode, year, period, template, lines, trialBalance,
            templateVersion(tenantCode, template.templateCode()));
    }

    private FinancialReportResponse templateBalanceSheet(
        String tenantCode, int year, ReportPeriod period, ReportTemplateService.CalculationTemplate calculation,
        TrialBalanceResponse trialBalance
    ) {
        return templateBalanceSheet(tenantCode, year, period, calculation.template(), calculation.lines(), trialBalance,
            calculation.template().currentVersion());
    }

    private FinancialReportResponse templateBalanceSheet(
        String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, TrialBalanceResponse trialBalance, String version
    ) {
        Map<String, FinancialReportRowResponse> calculated = new HashMap<>();
        List<FinancialReportRowResponse> rows = new ArrayList<>();
        for (ReportTemplateLineResponse line : lines) {
            FinancialReportRowResponse row = templateRow(line, trialBalance, calculated)
                .withLayout(line.lineNo(), line.itemType(), line.displayType(), line.indentLevel(), line.bold(), line.visible());
            calculated.put(row.itemKey(), row);
            rows.add(row);
        }
        return new FinancialReportResponse(
            null,
            tenantCode,
            year,
            period.endMonth(),
            BALANCE_SHEET,
            TRIAL_STATUS,
            template.templateCode(),
            template.templateName(),
            rows,
            balanceValidation(calculated)
        ).withPeriod(period.type(), period.label())
            .withTemplateVersion(version == null || version.isBlank() ? "v1" : version);
    }

    private FinancialReportRowResponse templateRow(
        ReportTemplateLineResponse line,
        TrialBalanceResponse trialBalance,
        Map<String, FinancialReportRowResponse> calculated
    ) {
        if (line.formula() != null && !line.formula().isBlank()) {
            BigDecimal opening = evaluateFormula(line.formula(), calculated, AmountKind.OPENING);
            BigDecimal period = evaluateFormula(line.formula(), calculated, AmountKind.PERIOD);
            BigDecimal closing = evaluateFormula(line.formula(), calculated, AmountKind.CLOSING);
            return row(line.itemKey(), line.itemName(), opening, period, closing, formulaSourceSubjects(line.formula(), calculated), line.formula());
        }
        BigDecimal opening = amountByLineSource(trialBalance, line, AmountKind.OPENING);
        BigDecimal closing = amountByLineSource(trialBalance, line, AmountKind.CLOSING);
        List<String> sourceSubjects = line.sourceSubjects();
        if ("RETAINED_EARNINGS".equals(line.itemKey())) {
            opening = opening.add(profitBalance(trialBalance, AmountKind.OPENING)).setScale(2, RoundingMode.HALF_UP);
            closing = closing.add(profitBalance(trialBalance, AmountKind.CLOSING)).setScale(2, RoundingMode.HALF_UP);
            sourceSubjects = new ArrayList<>(line.sourceSubjects() == null ? List.of() : line.sourceSubjects());
            if (!sourceSubjects.contains("5")) sourceSubjects.add("5");
            if (!sourceSubjects.contains("6")) sourceSubjects.add("6");
        }
        return row(line.itemKey(), line.itemName(), opening, closing.subtract(opening), closing, sourceSubjects, line.formula());
    }

    static FinancialReportValidationResponse balanceValidation(Map<String, FinancialReportRowResponse> rows) {
        FinancialReportRowResponse assets = rows.get("ASSET_TOTAL");
        FinancialReportRowResponse liabilities = rows.get("LIABILITY_TOTAL");
        FinancialReportRowResponse equity = rows.get("EQUITY_TOTAL");
        if (assets == null || liabilities == null || equity == null) {
            List<String> missing = new ArrayList<>();
            if (assets == null) {
                missing.add("ASSET_TOTAL");
            }
            if (liabilities == null) {
                missing.add("LIABILITY_TOTAL");
            }
            if (equity == null) {
                missing.add("EQUITY_TOTAL");
            }
            return new FinancialReportValidationResponse(
                false,
                List.of("资产负债表缺少关键勾稽项目：" + String.join("、", missing)),
                List.of()
            );
        }
        BigDecimal rightSide = money(liabilities.closingAmount()).add(money(equity.closingAmount())).setScale(2, RoundingMode.HALF_UP);
        boolean balanced = money(assets.closingAmount()).compareTo(rightSide) == 0;
        return new FinancialReportValidationResponse(
            balanced,
            balanced ? List.of() : List.of("\u8d44\u4ea7\u4e0d\u7b49\u4e8e\u8d1f\u503a\u52a0\u6240\u6709\u8005\u6743\u76ca"),
            List.of()
        );
    }

    private FinancialReportResponse trialProfitStatement(String tenantCode, int year, int month) {
        return trialProfitStatement(tenantCode, year, reportPeriod("MONTH", month));
    }

    private FinancialReportResponse trialProfitStatement(String tenantCode, int year, ReportPeriod period) {
        Optional<ReportTemplateResponse> template = activeTemplate(tenantCode, PROFIT_STATEMENT, period.type());
        return trialProfitStatement(tenantCode, year, period, template);
    }

    private FinancialReportResponse trialProfitStatement(
        String tenantCode, int year, ReportPeriod period, Optional<ReportTemplateResponse> template
    ) {
        if (template.isPresent()) {
            return templateProfitStatement(tenantCode, year, period, template.get());
        }
        TrialBalanceResponse trialBalance = trialBalance(tenantCode, year, period);
        BigDecimal operatingRevenue = incomeAmount(trialBalance);
        BigDecimal operatingCost = costAmount(trialBalance);
        BigDecimal netProfit = operatingRevenue.subtract(operatingCost).setScale(2, RoundingMode.HALF_UP);
        return new FinancialReportResponse(
            null,
            tenantCode,
            year,
            period.endMonth(),
            PROFIT_STATEMENT,
            TRIAL_STATUS,
            List.of(
                row("operating_revenue", "\u8425\u4e1a\u6536\u5165", ZERO, operatingRevenue, ZERO),
                row("operating_cost", "\u8425\u4e1a\u6210\u672c\u53ca\u8d39\u7528", ZERO, operatingCost, ZERO),
                row("net_profit", "\u51c0\u5229\u6da6", ZERO, netProfit, ZERO)
            ),
            new FinancialReportValidationResponse(true, List.of(), List.of())
        ).withPeriod(period.type(), period.label());
    }

    private FinancialReportResponse templateProfitStatement(String tenantCode, int year, int month, ReportTemplateResponse template) {
        return templateProfitStatement(tenantCode, year, reportPeriod("MONTH", month), template);
    }

    private FinancialReportResponse templateProfitStatement(String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template) {
        List<ReportTemplateLineResponse> lines = templateRepository.templateLines(tenantCode, template.templateCode());
        List<String> visibleColumns = templateRepository.templateVisibleColumns(tenantCode, template.templateCode());
        return templateProfitStatement(tenantCode, year, period, template, lines, visibleColumns,
            (targetYear, targetPeriod) -> trialBalance(tenantCode, targetYear, targetPeriod),
            templateVersion(tenantCode, template.templateCode()));
    }

    private FinancialReportResponse templateProfitStatement(
        String tenantCode, int year, ReportPeriod period, ReportTemplateService.CalculationTemplate calculation,
        BiFunction<Integer, ReportPeriod, TrialBalanceResponse> trialReader
    ) {
        return templateProfitStatement(tenantCode, year, period, calculation.template(), calculation.lines(),
            calculation.visibleColumns(), trialReader,
            calculation.template().currentVersion());
    }

    private FinancialReportResponse templateProfitStatement(
        String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, List<String> savedColumns,
        BiFunction<Integer, ReportPeriod, TrialBalanceResponse> trialReader, String version
    ) {
        List<FinancialReportRowResponse> rows = calculateProfitRows(year, period, lines, trialReader);
        Map<String, FinancialReportRowResponse> calculated = new LinkedHashMap<>();
        rows.forEach(row -> calculated.put(row.itemKey(), row));
        List<String> visibleColumns = resolveProfitColumns(
            savedColumns, year, period.endMonth()
        );
        rows = attachProfitComparisons(year, period, lines, rows, visibleColumns, trialReader);
        return new FinancialReportResponse(
            null,
            tenantCode,
            year,
            period.endMonth(),
            PROFIT_STATEMENT,
            TRIAL_STATUS,
            template.templateCode(),
            template.templateName(),
            rows,
            profitValidation(calculated)
        ).withPeriod(period.type(), period.label())
            .withTemplateVersion(version == null || version.isBlank() ? "v1" : version)
            .withVisibleColumns(visibleColumns);
    }

    private List<FinancialReportRowResponse> calculateProfitRows(
        String tenantCode, int year, ReportPeriod period, List<ReportTemplateLineResponse> lines
    ) {
        return calculateProfitRows(year, period, lines,
            (targetYear, targetPeriod) -> trialBalance(tenantCode, targetYear, targetPeriod));
    }

    private List<FinancialReportRowResponse> calculateProfitRows(
        int year, ReportPeriod period, List<ReportTemplateLineResponse> lines,
        BiFunction<Integer, ReportPeriod, TrialBalanceResponse> trialReader
    ) {
        TrialBalanceResponse trialBalance = trialReader.apply(year, period);
        TrialBalanceResponse yearToDate = trialReader.apply(year,
            new ReportPeriod("YEAR_TO_DATE", "本年累计", 1, period.endMonth()));
        Map<String, FinancialReportRowResponse> calculated = new HashMap<>();
        List<FinancialReportRowResponse> rows = new ArrayList<>();
        for (ReportTemplateLineResponse line : lines) {
            FinancialReportRowResponse row;
            if (line.formula() != null && !line.formula().isBlank()) {
                row = row(line.itemKey(), line.itemName(), ZERO,
                    evaluateFormula(line.formula(), calculated, AmountKind.PERIOD),
                    evaluateFormula(line.formula(), calculated, AmountKind.CLOSING),
                    formulaSourceSubjects(line.formula(), calculated), line.formula());
            } else {
                row = row(line.itemKey(), line.itemName(), ZERO,
                    amountByLineSource(trialBalance, line, AmountKind.PERIOD),
                    amountByLineSource(yearToDate, line, AmountKind.PERIOD),
                    line.sourceSubjects(), line.formula());
            }
            row = row.withLayout(line.lineNo(), line.itemType(), line.displayType(), line.indentLevel(), line.bold(), line.visible());
            calculated.put(row.itemKey(), row);
            rows.add(row);
        }
        return rows;
    }

    private List<List<String>> profitReportRows(FinancialReportResponse report) {
        List<String> columns = report.visibleColumns();
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.copyOf(columns));
        for (FinancialReportRowResponse row : report.rows()) {
            if (Boolean.FALSE.equals(row.visible())) continue;
            rows.add(columns.stream().map(column -> profitColumnValue(row, column)).toList());
        }
        return rows;
    }

    private String profitColumnValue(FinancialReportRowResponse row, String column) {
        return switch (column) {
            case "项目" -> row.itemName();
            case "行次" -> Integer.toString(row.lineNo());
            case "月（本期金额）" -> money(row.periodAmount()).toPlainString();
            case "本年累计金额" -> money(row.closingAmount()).toPlainString();
            default -> money(row.comparisonAmounts() == null ? null : row.comparisonAmounts().get(column)).toPlainString();
        };
    }

    private List<FinancialReportRowResponse> attachProfitComparisons(
        String tenantCode,
        int year,
        ReportPeriod period,
        List<ReportTemplateLineResponse> lines,
        List<FinancialReportRowResponse> rows,
        List<String> visibleColumns
    ) {
        return attachProfitComparisons(year, period, lines, rows, visibleColumns,
            (comparisonYear, comparisonPeriod) -> trialBalance(tenantCode, comparisonYear, comparisonPeriod));
    }

    private List<FinancialReportRowResponse> attachProfitComparisons(
        int year,
        ReportPeriod period,
        List<ReportTemplateLineResponse> lines,
        List<FinancialReportRowResponse> rows,
        List<String> visibleColumns,
        BiFunction<Integer, ReportPeriod, TrialBalanceResponse> trialReader
    ) {
        Map<String, Map<String, BigDecimal>> amountsByColumn = new LinkedHashMap<>();
        for (String column : visibleColumns == null ? List.<String>of() : visibleColumns) {
            int comparisonYear;
            ReportPeriod comparisonPeriod;
            if ("上年同期累计金额".equals(column)) {
                comparisonYear = year - 1;
                comparisonPeriod = new ReportPeriod("YEAR_TO_DATE", "上年同期累计", 1, period.endMonth());
            } else if ("上年同期金额".equals(column)) {
                comparisonYear = year - 1;
                comparisonPeriod = period;
            } else {
                Matcher matcher = Pattern.compile("(\\d{4})年(\\d{1,2})月金额").matcher(column);
                if (!matcher.matches()) continue;
                comparisonYear = Integer.parseInt(matcher.group(1));
                comparisonPeriod = reportPeriod("MONTH", Integer.parseInt(matcher.group(2)));
            }
            Map<String, BigDecimal> values = new LinkedHashMap<>();
            calculateProfitRows(comparisonYear, comparisonPeriod, lines, trialReader)
                .forEach(row -> values.put(row.itemKey(), row.periodAmount()));
            amountsByColumn.put(column, values);
        }
        return rows.stream().map(row -> {
            Map<String, BigDecimal> comparisons = new LinkedHashMap<>();
            amountsByColumn.forEach((column, values) -> comparisons.put(column, money(values.get(row.itemKey()))));
            return row.withComparisonAmounts(comparisons);
        }).toList();
    }

    private List<String> resolveProfitColumns(List<String> settings, int year, int month) {
        List<String> selected = settings == null ? List.of() : settings;
        boolean currentOnly = selected.contains("期间模式：仅当前期间");
        boolean yearToDate = selected.contains("期间模式：年初至今");
        if (!currentOnly && !yearToDate) {
            return selected.isEmpty()
                ? List.of("项目", "行次", year + "年" + month + "月金额", "本年累计金额")
                : selected;
        }
        List<String> columns = new ArrayList<>();
        columns.add("项目");
        columns.add("行次");
        int startMonth = yearToDate ? 1 : month;
        for (int currentMonth = startMonth; currentMonth <= month; currentMonth++) {
            columns.add(year + "年" + currentMonth + "月金额");
        }
        columns.add("本年累计金额");
        if (selected.contains("上年同期累计：显示")) {
            columns.add("上年同期累计金额");
        }
        return List.copyOf(columns);
    }

    static FinancialReportValidationResponse profitValidation(Map<String, FinancialReportRowResponse> rows) {
        List<String> blocking = new ArrayList<>();
        List<String> required = List.of("OPERATING_PROFIT", "PROFIT_TOTAL", "NET_PROFIT");
        List<String> missing = required.stream().filter(key -> !rows.containsKey(key)).toList();
        if (!missing.isEmpty()) {
            blocking.add("利润表缺少关键勾稽项目：" + String.join("、", missing));
            return new FinancialReportValidationResponse(false, blocking, List.of());
        }

        BigDecimal expectedOperating = validationAmount(rows, "OPERATING_REVENUE")
            .subtract(validationAmount(rows, "OPERATING_COST"))
            .subtract(validationAmount(rows, "TAXES_AND_SURCHARGES"))
            .subtract(validationAmount(rows, "SELLING_EXPENSES"))
            .subtract(validationAmount(rows, "ADMIN_EXPENSES"))
            .subtract(validationAmount(rows, "R_AND_D_EXPENSES"))
            .subtract(validationAmount(rows, "FINANCE_EXPENSES"))
            .add(validationAmount(rows, "OTHER_INCOME"))
            .add(validationAmount(rows, "INVESTMENT_INCOME"))
            .add(validationAmount(rows, "NET_HEDGE_INCOME"))
            .add(validationAmount(rows, "FAIR_VALUE_CHANGE_INCOME"))
            .subtract(validationAmount(rows, "CREDIT_IMPAIRMENT_LOSS"))
            .subtract(validationAmount(rows, "ASSET_IMPAIRMENT_LOSS"))
            .add(validationAmount(rows, "ASSET_DISPOSAL_INCOME"))
            .setScale(2, RoundingMode.HALF_UP);
        addProfitDifference(blocking, "营业利润", rows, "OPERATING_PROFIT", expectedOperating);

        BigDecimal expectedTotal = validationAmount(rows, "OPERATING_PROFIT")
            .add(validationAmount(rows, "NON_OPERATING_INCOME"))
            .subtract(validationAmount(rows, "NON_OPERATING_EXPENSES"))
            .setScale(2, RoundingMode.HALF_UP);
        addProfitDifference(blocking, "利润总额", rows, "PROFIT_TOTAL", expectedTotal);

        BigDecimal expectedNet = validationAmount(rows, "PROFIT_TOTAL")
            .subtract(validationAmount(rows, "INCOME_TAX_EXPENSE"))
            .setScale(2, RoundingMode.HALF_UP);
        addProfitDifference(blocking, "净利润", rows, "NET_PROFIT", expectedNet);

        if (rows.containsKey("TOTAL_COMPREHENSIVE_INCOME")) {
            BigDecimal expectedComprehensive = validationAmount(rows, "NET_PROFIT")
                .add(validationAmount(rows, "OTHER_COMPREHENSIVE_AFTER_TAX"))
                .setScale(2, RoundingMode.HALF_UP);
            addProfitDifference(blocking, "综合收益总额", rows, "TOTAL_COMPREHENSIVE_INCOME", expectedComprehensive);
        }
        return new FinancialReportValidationResponse(blocking.isEmpty(), blocking, List.of());
    }

    private static void addProfitDifference(
        List<String> blocking,
        String label,
        Map<String, FinancialReportRowResponse> rows,
        String actualKey,
        BigDecimal expected
    ) {
        BigDecimal actual = validationAmount(rows, actualKey);
        if (actual.compareTo(expected) != 0) {
            blocking.add(label + "表内勾稽不一致，差额："
                + actual.subtract(expected).setScale(2, RoundingMode.HALF_UP).toPlainString());
        }
    }

    private static BigDecimal validationAmount(Map<String, FinancialReportRowResponse> rows, String key) {
        FinancialReportRowResponse row = rows.get(key);
        return row == null || row.periodAmount() == null
            ? BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
            : row.periodAmount().setScale(2, RoundingMode.HALF_UP);
    }

    private synchronized FinancialReportResponse trialCashFlowStatement(String tenantCode, int year, int month) {
        return trialCashFlowStatement(tenantCode, year, reportPeriod("MONTH", month));
    }

    private synchronized FinancialReportResponse trialCashFlowStatement(String tenantCode, int year, ReportPeriod period) {
        Map<String, BigDecimal> manualItems = cashFlowManualItems(tenantCode, year, period);
        Map<String, BigDecimal> linkedItems = linkedCashFlowItems(tenantCode, year, period);
        Optional<ReportTemplateResponse> template = activeTemplate(tenantCode, CASH_FLOW_STATEMENT, period.type());
        return trialCashFlowStatement(tenantCode, year, period, template, linkedItems, manualItems);
    }

    private synchronized FinancialReportResponse trialCashFlowStatement(
        String tenantCode, int year, ReportPeriod period, Optional<ReportTemplateResponse> template
    ) {
        return trialCashFlowStatement(
            tenantCode, year, period, template,
            linkedCashFlowItems(tenantCode, year, period), cashFlowManualItems(tenantCode, year, period)
        );
    }

    private synchronized FinancialReportResponse trialCashFlowStatement(
        String tenantCode, int year, ReportPeriod period, Optional<ReportTemplateResponse> template,
        ReportReadScope manualItemsScope
    ) {
        return trialCashFlowStatement(tenantCode, year, period, template,
            linkedCashFlowItems(tenantCode, year, period), cashFlowManualItems(manualItemsScope, year, period));
    }

    private FinancialReportResponse trialCashFlowStatement(
        String tenantCode,
        int year,
        ReportPeriod period,
        Optional<ReportTemplateResponse> template,
        Map<String, BigDecimal> linkedItems,
        Map<String, BigDecimal> manualItems
    ) {
        if (template.isPresent()) {
            return templateCashFlowStatement(tenantCode, year, period, template.get(), linkedItems, manualItems);
        }
        BigDecimal salesCash = money(linkedItems.get("cash_received_from_sales")).add(money(manualItems.get("cash_received_from_sales")));
        BigDecimal goodsCash = money(linkedItems.get("cash_paid_for_goods")).add(money(manualItems.get("cash_paid_for_goods")));
        BigDecimal investingCash = money(linkedItems.get("net_cash_from_investing")).add(money(manualItems.get("net_cash_from_investing")));
        BigDecimal financingCash = money(linkedItems.get("net_cash_from_financing")).add(money(manualItems.get("net_cash_from_financing")));
        BigDecimal operatingNet = salesCash.subtract(goodsCash).setScale(2, RoundingMode.HALF_UP);
        BigDecimal netIncrease = operatingNet.add(investingCash).add(financingCash).setScale(2, RoundingMode.HALF_UP);
        TrialBalanceResponse trialBalance = trialBalance(tenantCode, year, period);
        BigDecimal openingCash = amountBySubjects(trialBalance, List.of("1001", "1002", "1012"), AmountKind.OPENING);
        BigDecimal closingCash = amountBySubjects(trialBalance, List.of("1001", "1002", "1012"), AmountKind.CLOSING);
        List<FinancialReportRowResponse> rows = List.of(
            cashFlowRow("cash_received_from_sales", "\u9500\u552e\u5546\u54c1\u3001\u63d0\u4f9b\u52b3\u52a1\u6536\u5230\u7684\u73b0\u91d1", linkedItems, manualItems),
            cashFlowRow("cash_paid_for_goods", "\u8d2d\u4e70\u5546\u54c1\u3001\u63a5\u53d7\u52b3\u52a1\u652f\u4ed8\u7684\u73b0\u91d1", linkedItems, manualItems),
            row("net_cash_from_operating", "\u7ecf\u8425\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", ZERO, operatingNet, ZERO),
            cashFlowRow("net_cash_from_investing", "\u6295\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", linkedItems, manualItems),
            cashFlowRow("net_cash_from_financing", "\u7b79\u8d44\u6d3b\u52a8\u4ea7\u751f\u7684\u73b0\u91d1\u6d41\u91cf\u51c0\u989d", linkedItems, manualItems),
            row("exchange_rate_effect", "汇率变动对现金及现金等价物的影响", ZERO, ZERO, ZERO),
            row("net_cash_flow", "\u73b0\u91d1\u53ca\u73b0\u91d1\u7b49\u4ef7\u7269\u51c0\u589e\u52a0\u989d", ZERO, netIncrease, ZERO),
            row("cash_beginning", "加：期初现金及现金等价物余额", ZERO, openingCash, ZERO, List.of("1001", "1002", "1012"), ""),
            row("cash_ending", "期末现金及现金等价物余额", ZERO, openingCash.add(netIncrease), ZERO, List.of("1001", "1002", "1012"), "cash_beginning+net_cash_flow")
        );
        return new FinancialReportResponse(
            null,
            tenantCode,
            year,
            period.endMonth(),
            CASH_FLOW_STATEMENT,
            TRIAL_STATUS,
            rows,
            cashFlowValidation(rows, openingCash, closingCash)
        ).withPeriod(period.type(), period.label());
    }

    private FinancialReportResponse templateCashFlowStatement(
        String tenantCode,
        int year,
        ReportPeriod period,
        ReportTemplateResponse template,
        Map<String, BigDecimal> linkedItems,
        Map<String, BigDecimal> manualItems
    ) {
        TrialBalanceResponse trialBalance = trialBalance(tenantCode, year, period);
        return templateCashFlowStatement(tenantCode, year, period, template,
            templateRepository.templateLines(tenantCode, template.templateCode()), trialBalance,
            linkedItems, manualItems, templateVersion(tenantCode, template.templateCode()));
    }

    private FinancialReportResponse templateCashFlowStatement(
        String tenantCode, int year, ReportPeriod period, ReportTemplateService.CalculationTemplate calculation,
        TrialBalanceResponse trialBalance, Map<String, BigDecimal> linkedItems, Map<String, BigDecimal> manualItems
    ) {
        ReportTemplateResponse template = calculation.template();
        return templateCashFlowStatement(tenantCode, year, period, template, calculation.lines(), trialBalance,
            linkedItems, manualItems, template.currentVersion());
    }

    private FinancialReportResponse templateCashFlowStatement(
        String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, TrialBalanceResponse trialBalance,
        Map<String, BigDecimal> linkedItems, Map<String, BigDecimal> manualItems, String version
    ) {
        BigDecimal openingCash = amountBySubjects(trialBalance, List.of("1001", "1002", "1012"), AmountKind.OPENING);
        BigDecimal closingCash = amountBySubjects(trialBalance, List.of("1001", "1002", "1012"), AmountKind.CLOSING);
        Map<String, FinancialReportRowResponse> calculated = new LinkedHashMap<>();
        List<FinancialReportRowResponse> rows = new ArrayList<>();
        for (ReportTemplateLineResponse line : lines) {
            FinancialReportRowResponse result;
            if ("cash_beginning".equals(line.itemKey())) {
                result = row(line.itemKey(), line.itemName(), ZERO, openingCash, ZERO, line.sourceSubjects(), line.formula());
            } else if (line.formula() != null && !line.formula().isBlank()) {
                result = row(
                    line.itemKey(), line.itemName(),
                    ZERO,
                    evaluateFormula(line.formula(), calculated, AmountKind.PERIOD),
                    ZERO,
                    formulaSourceSubjects(line.formula(), calculated), line.formula()
                );
            } else if (CashFlowItemCatalog.isEditableDataLine(line)) {
                result = cashFlowRow(line.itemKey(), line.itemName(), linkedItems, manualItems);
            } else if (line.sourceSubjects() != null && !line.sourceSubjects().isEmpty()) {
                result = row(line.itemKey(), line.itemName(), ZERO, amountByLineSource(trialBalance, line, AmountKind.PERIOD), ZERO, line.sourceSubjects(), line.formula());
            } else {
                result = row(line.itemKey(), line.itemName(), ZERO, ZERO, ZERO, line.sourceSubjects(), line.formula());
            }
            result = result.withLayout(line.lineNo(), line.itemType(), line.displayType(), line.indentLevel(), line.bold(), line.visible());
            calculated.put(result.itemKey(), result);
            rows.add(result);
        }
        return new FinancialReportResponse(
            null, tenantCode, year, period.endMonth(), CASH_FLOW_STATEMENT, TRIAL_STATUS,
            template.templateCode(), template.templateName(), rows,
            cashFlowValidation(rows, openingCash, closingCash)
        ).withPeriod(period.type(), period.label())
            .withTemplateVersion(version == null || version.isBlank() ? "v1" : version);
    }

    private Map<String, BigDecimal> cashFlowManualItems(String tenantCode, int year, ReportPeriod period) {
        if (tableRouteService != null && cashFlowManualItemMapper != null) {
            try (ReportReadScope scope = tableRouteService.currentReportRead(tenantCode, ReportReadAction.TRIAL_VIEW)) {
                return cashFlowManualItems(scope, year, period);
            }
        }
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            Map<String, BigDecimal> monthly = cashFlowManualItemRepository.findByPeriod(tenantCode, year, currentMonth);
            for (Map.Entry<String, BigDecimal> entry : monthly.entrySet()) {
                result.merge(entry.getKey(), money(entry.getValue()), BigDecimal::add);
            }
        }
        return result;
    }

    private Map<String, BigDecimal> cashFlowManualItems(ReportReadScope scope, int year, ReportPeriod period) {
        if (scope == null || cashFlowManualItemMapper == null) throw new IllegalArgumentException("现金流人工补录读取作用域无效");
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            for (CashFlowManualItemRow row : cashFlowManualItemMapper.findManualItems(scope, year, currentMonth)) {
                result.merge(row.itemKey(), money(row.periodAmount()), BigDecimal::add);
            }
        }
        return result;
    }

    private Map<String, BigDecimal> cashFlowManualItems(ReportWriteScope scope, int year, ReportPeriod period) {
        if (scope == null || cashFlowManualItemMapper == null) throw new IllegalArgumentException("现金流人工补录读取作用域无效");
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            for (CashFlowManualItemRow row : cashFlowManualItemMapper.findManualItems(scope, year, currentMonth)) {
                result.merge(row.itemKey(), money(row.periodAmount()), BigDecimal::add);
            }
        }
        return result;
    }

    private FinancialReportValidationResponse cashFlowValidation(
        List<FinancialReportRowResponse> rows,
        BigDecimal openingCash,
        BigDecimal closingCash
    ) {
        Map<String, FinancialReportRowResponse> byKey = rows.stream()
            .collect(java.util.stream.Collectors.toMap(FinancialReportRowResponse::itemKey, row -> row, (first, ignored) -> first));
        List<String> blocking = new ArrayList<>();
        List<String> required = List.of(
            "net_cash_from_operating", "net_cash_from_investing", "net_cash_from_financing",
            "net_cash_flow", "cash_beginning", "cash_ending"
        );
        List<String> missing = required.stream().filter(key -> !byKey.containsKey(key)).toList();
        if (!missing.isEmpty()) {
            blocking.add("现金流量表缺少关键勾稽项目：" + String.join("、", missing));
            return new FinancialReportValidationResponse(false, blocking, List.of(CASH_FLOW_MANUAL_REMINDER));
        }

        BigDecimal operating = money(byKey.get("net_cash_from_operating").periodAmount());
        BigDecimal investing = money(byKey.get("net_cash_from_investing").periodAmount());
        BigDecimal financing = money(byKey.get("net_cash_from_financing").periodAmount());
        BigDecimal exchange = byKey.containsKey("exchange_rate_effect")
            ? money(byKey.get("exchange_rate_effect").periodAmount()) : ZERO;
        BigDecimal net = money(byKey.get("net_cash_flow").periodAmount());
        BigDecimal internalNet = operating.add(investing).add(financing).add(exchange).setScale(2, RoundingMode.HALF_UP);
        if (net.compareTo(internalNet) != 0) {
            blocking.add("现金及现金等价物净增加额不等于经营、投资、筹资及汇率影响合计，差额：" + net.subtract(internalNet).toPlainString());
        }

        BigDecimal beginning = money(byKey.get("cash_beginning").periodAmount());
        BigDecimal ending = money(byKey.get("cash_ending").periodAmount());
        BigDecimal calculatedEnding = beginning.add(net).setScale(2, RoundingMode.HALF_UP);
        if (ending.compareTo(calculatedEnding) != 0) {
            blocking.add("期末现金及现金等价物余额不等于期初余额加净增加额，差额：" + ending.subtract(calculatedEnding).toPlainString());
        }

        BigDecimal balanceChange = money(closingCash).subtract(money(openingCash)).setScale(2, RoundingMode.HALF_UP);
        if (net.compareTo(balanceChange) != 0) {
            blocking.add("现金及现金等价物净增加额与资产负债表货币资金变动不一致，差额：" + net.subtract(balanceChange).toPlainString());
        }
        if (ending.compareTo(money(closingCash)) != 0) {
            blocking.add("期末现金及现金等价物余额与资产负债表货币资金期末余额不一致，差额：" + ending.subtract(money(closingCash)).toPlainString());
        }
        return new FinancialReportValidationResponse(blocking.isEmpty(), blocking, List.of(CASH_FLOW_MANUAL_REMINDER));
    }

    private Map<String, BigDecimal> linkedCashFlowItems(String tenantCode, int year, ReportPeriod period) {
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            voucherService.postedCashFlowEntries(tenantCode, year, currentMonth).forEach(entry ->
                result.merge(entry.cashFlowItemKey(), money(entry.amount()), BigDecimal::add)
            );
        }
        return result;
    }

    private Map<String, BigDecimal> linkedCashFlowItems(ReportReadScope scope, int year, ReportPeriod period) {
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            voucherService.postedCashFlowEntries(scope, year, currentMonth).forEach(entry ->
                result.merge(entry.cashFlowItemKey(), money(entry.amount()), BigDecimal::add)
            );
        }
        return result;
    }

    private Map<String, BigDecimal> linkedCashFlowItems(ReportWriteScope scope, int year, ReportPeriod period) {
        Map<String, BigDecimal> result = new HashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            voucherService.postedCashFlowEntries(scope, year, currentMonth).forEach(entry ->
                result.merge(entry.cashFlowItemKey(), money(entry.amount()), BigDecimal::add)
            );
        }
        return result;
    }

    private List<String> cashFlowLeafItems() {
        return List.of(
            "cash_received_from_sales",
            "cash_paid_for_goods",
            "net_cash_from_investing",
            "net_cash_from_financing"
        );
    }

    private String periodKey(String tenantCode, int year, int month) {
        return tenantCode + "-" + year + "-" + month;
    }

    private ReportPeriod reportPeriod(String periodType, int month) {
        String normalized = periodType == null || periodType.isBlank() ? "MONTH" : periodType.trim().toUpperCase();
        return switch (normalized) {
            case "MONTH", "MONTHLY" -> new ReportPeriod("MONTH", month + "\u6708", month, month);
            case "QUARTER", "QUARTERLY" -> {
                int quarter = ((month - 1) / 3) + 1;
                int startMonth = (quarter - 1) * 3 + 1;
                yield new ReportPeriod("QUARTER", "\u7b2c" + quarter + "\u5b63\u5ea6", startMonth, startMonth + 2);
            }
            case "HALF_YEAR", "HALF-YEAR", "MID_YEAR" -> new ReportPeriod("HALF_YEAR", "\u4e2d\u62a5", 1, 6);
            case "YEAR", "ANNUAL" -> new ReportPeriod("YEAR", "\u5e74\u62a5", 1, 12);
            default -> throw new BusinessException(2609, "\u4e0d\u652f\u6301\u7684\u62a5\u8868\u671f\u95f4\u7c7b\u578b", HttpStatus.BAD_REQUEST);
        };
    }

    private TrialBalanceResponse trialBalance(String tenantCode, int year, ReportPeriod period) {
        return trialBalance(tenantCode, year, period, month -> ledgerService.trialBalance(tenantCode, year, month));
    }

    private TrialBalanceResponse trialBalance(
        ReportReadScope scope, String tenantCode, int year, ReportPeriod period
    ) {
        return trialBalance(tenantCode, year, period, month -> ledgerService.trialBalance(scope, year, month));
    }

    private TrialBalanceResponse trialBalance(
        ReportWriteScope scope, String tenantCode, int year, ReportPeriod period
    ) {
        return trialBalance(tenantCode, year, period, month -> ledgerService.trialBalance(scope, year, month));
    }

    private TrialBalanceResponse trialBalance(
        String tenantCode, int year, ReportPeriod period, IntFunction<TrialBalanceResponse> monthReader
    ) {
        if (period.isMonthly()) {
            return monthReader.apply(period.endMonth());
        }
        Map<String, ReportBalanceAccumulator> rows = new LinkedHashMap<>();
        for (int currentMonth = period.startMonth(); currentMonth <= period.endMonth(); currentMonth++) {
            TrialBalanceResponse monthly = monthReader.apply(currentMonth);
            for (LedgerBalanceRowResponse row : monthly.rows()) {
                ReportBalanceAccumulator accumulator = rows.computeIfAbsent(
                    row.subjectCode(),
                    ignored -> new ReportBalanceAccumulator(row.subjectCode(), row.subjectName(), row.category(), row.direction())
                );
                if (currentMonth == period.startMonth()) {
                    accumulator.openingDebit = money(row.openingDebit());
                    accumulator.openingCredit = money(row.openingCredit());
                }
                accumulator.periodDebit = accumulator.periodDebit.add(money(row.periodDebit())).setScale(2, RoundingMode.HALF_UP);
                accumulator.periodCredit = accumulator.periodCredit.add(money(row.periodCredit())).setScale(2, RoundingMode.HALF_UP);
            }
        }
        List<LedgerBalanceRowResponse> responseRows = rows.values().stream()
            .filter(ReportBalanceAccumulator::hasAmount)
            .map(ReportBalanceAccumulator::toResponse)
            .toList();
        BigDecimal openingDebitTotal = sum(responseRows, LedgerBalanceRowResponse::openingDebit);
        BigDecimal openingCreditTotal = sum(responseRows, LedgerBalanceRowResponse::openingCredit);
        BigDecimal periodDebitTotal = sum(responseRows, LedgerBalanceRowResponse::periodDebit);
        BigDecimal periodCreditTotal = sum(responseRows, LedgerBalanceRowResponse::periodCredit);
        BigDecimal closingDebitTotal = sum(responseRows, LedgerBalanceRowResponse::closingDebit);
        BigDecimal closingCreditTotal = sum(responseRows, LedgerBalanceRowResponse::closingCredit);
        return new TrialBalanceResponse(
            tenantCode,
            year,
            period.endMonth(),
            responseRows,
            new com.fms.ledger.LedgerSummaryResponse(
                openingDebitTotal,
                openingCreditTotal,
                periodDebitTotal,
                periodCreditTotal,
                closingDebitTotal,
                closingCreditTotal,
                periodDebitTotal.compareTo(periodCreditTotal) == 0
            )
        );
    }

    private BigDecimal sum(List<LedgerBalanceRowResponse> rows, java.util.function.Function<LedgerBalanceRowResponse, BigDecimal> mapper) {
        return rows.stream().map(mapper).map(FinancialReportService::money).reduce(ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal closingBySubjectPrefix(TrialBalanceResponse trialBalance, String subjectPrefix) {
        return trialBalance.rows().stream()
            .filter(row -> row.subjectCode() != null && row.subjectCode().startsWith(subjectPrefix))
            .map(this::closingNet)
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private FinancialReportResponse routedTrialForKind(
        ReportReadScope scope, String tenantCode, int year, ReportPeriod period, String reportKind, String templateCode
    ) {
        String reportType = switch (normalizedReportKind(reportKind)) {
            case "balance-sheet" -> BALANCE_SHEET;
            case "profit-statement" -> PROFIT_STATEMENT;
            case "cash-flow-statement" -> CASH_FLOW_STATEMENT;
            default -> throw new BusinessException(2607, "不支持的报表类型", HttpStatus.BAD_REQUEST);
        };
        return routedTrial(scope, tenantCode, year, period, reportType, templateCode);
    }

    private FinancialReportResponse routedTrial(
        ReportReadScope scope, String tenantCode, int year, ReportPeriod period, String reportType, String templateCode
    ) {
        List<ReportTemplateService.CalculationTemplate> templates = reportTemplateService
            .calculationTemplatesForRead(scope, reportType);
        ReportTemplateService.CalculationTemplate selected;
        if (templateCode != null && !templateCode.isBlank()) {
            selected = templates.stream()
                .filter(template -> templateCode.equals(template.template().templateCode()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(2607,
                    "所选报表模板不存在、已停用或类型不匹配", HttpStatus.BAD_REQUEST));
        } else if (templates.size() == 1) {
            selected = templates.get(0);
        } else if (templates.isEmpty()) {
            throw new BusinessException(2607, "请先创建并启用企业报表模板", HttpStatus.BAD_REQUEST);
        } else {
            throw new BusinessException(2607, "存在多张可用企业模板，请选择报表模板", HttpStatus.BAD_REQUEST);
        }
        return routedTrialForTemplate(scope, tenantCode, year, period, selected);
    }

    private FinancialReportResponse routedTrialForTemplate(
        ReportReadScope scope, String tenantCode, int year, ReportPeriod period,
        ReportTemplateService.CalculationTemplate calculation
    ) {
        ReportTemplateResponse template = calculation.template();
        TrialBalanceResponse balances = trialBalance(scope, tenantCode, year, period);
        return switch (template.reportType()) {
            case BALANCE_SHEET -> templateBalanceSheet(tenantCode, year, period, calculation, balances);
            case PROFIT_STATEMENT -> templateProfitStatement(tenantCode, year, period, calculation,
                (targetYear, targetPeriod) -> trialBalance(scope, tenantCode, targetYear, targetPeriod));
            case CASH_FLOW_STATEMENT -> templateCashFlowStatement(tenantCode, year, period, calculation, balances,
                linkedCashFlowItems(scope, year, period), cashFlowManualItems(scope, year, period));
            default -> throw new BusinessException(2607, "模板报表类型不受支持", HttpStatus.BAD_REQUEST);
        };
    }

    private FinancialReportResponse routedTrialForTemplate(
        ReportWriteScope scope, String tenantCode, int year, ReportPeriod period,
        ReportTemplateService.CalculationTemplate calculation
    ) {
        ReportTemplateResponse template = calculation.template();
        TrialBalanceResponse balances = trialBalance(scope, tenantCode, year, period);
        return switch (template.reportType()) {
            case BALANCE_SHEET -> templateBalanceSheet(tenantCode, year, period, calculation, balances);
            case PROFIT_STATEMENT -> templateProfitStatement(tenantCode, year, period, calculation,
                (targetYear, targetPeriod) -> trialBalance(scope, tenantCode, targetYear, targetPeriod));
            case CASH_FLOW_STATEMENT -> templateCashFlowStatement(tenantCode, year, period, calculation, balances,
                linkedCashFlowItems(scope, year, period), cashFlowManualItems(scope, year, period));
            default -> throw new BusinessException(2607, "模板报表类型不受支持", HttpStatus.BAD_REQUEST);
        };
    }

    private FinancialReportResponse trialByKindAndTemplate(
        String tenantCode, int year, ReportPeriod period, String reportKind, String templateCode
    ) {
        String reportType = switch (normalizedReportKind(reportKind)) {
            case "balance-sheet" -> BALANCE_SHEET;
            case "profit-statement" -> PROFIT_STATEMENT;
            case "cash-flow-statement" -> CASH_FLOW_STATEMENT;
            default -> throw new BusinessException(2607, "不支持的报表类型", HttpStatus.BAD_REQUEST);
        };
        Optional<ReportTemplateResponse> template = selectedTemplate(tenantCode, reportType, period.type(), templateCode);
        return switch (reportType) {
            case BALANCE_SHEET -> trialBalanceSheet(tenantCode, year, period, template);
            case PROFIT_STATEMENT -> trialProfitStatement(tenantCode, year, period, template);
            case CASH_FLOW_STATEMENT -> trialCashFlowStatement(tenantCode, year, period, template);
            default -> throw new BusinessException(2607, "不支持的报表类型", HttpStatus.BAD_REQUEST);
        };
    }

    private FinancialReportResponse trialForTemplate(
        String tenantCode, int year, ReportPeriod period, ReportTemplateResponse template
    ) {
        return switch (template.reportType()) {
            case BALANCE_SHEET -> templateBalanceSheet(tenantCode, year, period, template);
            case PROFIT_STATEMENT -> templateProfitStatement(tenantCode, year, period, template);
            case CASH_FLOW_STATEMENT -> templateCashFlowStatement(
                tenantCode, year, period, template,
                linkedCashFlowItems(tenantCode, year, period), cashFlowManualItems(tenantCode, year, period)
            );
            default -> throw new BusinessException(2607, "模板报表类型不受支持", HttpStatus.BAD_REQUEST);
        };
    }

    private Optional<ReportTemplateResponse> selectedTemplate(
        String tenantCode, String reportType, String periodType, String templateCode
    ) {
        if (templateCode == null || templateCode.isBlank()) {
            return activeTemplate(tenantCode, reportType, periodType);
        }
        return Optional.of(findTemplate(tenantCode, templateCode, reportType)
            .orElseThrow(() -> new BusinessException(2607, "所选报表模板不存在、已停用或类型不匹配", HttpStatus.BAD_REQUEST)));
    }

    private Optional<ReportTemplateResponse> findTemplate(String tenantCode, String templateCode, String reportType) {
        if (templateCode == null || templateCode.isBlank()) return Optional.empty();
        return templateRepository.findEnterpriseTemplate(tenantCode, templateCode)
            .filter(ReportTemplateResponse::enabled)
            .filter(template -> reportType.equals(template.reportType()));
    }

    private Optional<ReportTemplateResponse> activeTemplate(String tenantCode, String reportType, String periodType) {
        Optional<ReportTemplateResponse> ruled = templateRepository.generationRules(tenantCode).stream()
            .filter(ReportGenerationRuleResponse::enabled)
            .filter(rule -> reportType.equals(rule.reportType()))
            .filter(rule -> rule.supports(periodType))
            .map(rule -> templateRepository.findEnterpriseTemplate(tenantCode, rule.templateCode())
                .orElse(null))
            .filter(java.util.Objects::nonNull)
            .filter(ReportTemplateResponse::enabled)
            .findFirst();
        if (ruled.isPresent()) return ruled;

        Optional<ReportTemplateResponse> enterprise = templateRepository.enterpriseTemplates(tenantCode).stream()
            .filter(ReportTemplateResponse::enabled)
            .filter(template -> reportType.equals(template.reportType()))
            .sorted(Comparator.comparing(ReportTemplateResponse::templateCode))
            .findFirst();
        if (enterprise.isPresent()) return enterprise;

        AccountingStandard standard;
        try {
            standard = tenantService.detail(tenantCode).accountingStandard();
        } catch (RuntimeException ignored) {
            standard = AccountingStandard.enterprise;
        }
        String standardName = standard == AccountingStandard.enterprise ? "一般企业会计准则" : "小企业会计准则";
        Optional<ReportTemplateResponse> preset = templateRepository.systemPresets().stream()
            .filter(ReportTemplateResponse::enabled)
            .filter(template -> reportType.equals(template.reportType()))
            .filter(template -> standardName.equals(template.accountingStandard()))
            .sorted(Comparator.comparing(ReportTemplateResponse::templateCode))
            .findFirst();
        return preset.map(template -> reportTemplateService.copySystemPreset(tenantCode, template.templateCode()));
    }

    private String templateVersion(String tenantCode, String templateCode) {
        List<ReportTemplateVersionSnapshot> versions = templateRepository.templateVersions(tenantCode, templateCode);
        return versions.isEmpty() ? "v1" : versions.get(versions.size() - 1).versionCode();
    }

    private BigDecimal amountBySubjects(TrialBalanceResponse trialBalance, List<String> sourceSubjects, AmountKind amountKind) {
        if (sourceSubjects == null || sourceSubjects.isEmpty()) {
            return ZERO;
        }
        return trialBalance.rows().stream()
            .filter(row -> sourceSubjects.stream().anyMatch(source -> subjectMatches(row.subjectCode(), source)))
            .map(row -> switch (amountKind) {
                case OPENING -> openingNet(row);
                case PERIOD -> closingNet(row).subtract(openingNet(row)).setScale(2, RoundingMode.HALF_UP);
                case CLOSING -> closingNet(row);
            })
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal amountByLineSource(TrialBalanceResponse trialBalance, ReportTemplateLineResponse line, AmountKind amountKind) {
        if (line.sourceSubjectMappings() != null && !line.sourceSubjectMappings().isEmpty()) {
            return amountBySubjectMappings(trialBalance, line.sourceSubjectMappings(), amountKind);
        }
        if (amountKind == AmountKind.PERIOD) {
            return periodAmountBySubjects(trialBalance, line.sourceSubjects());
        }
        return amountBySubjects(trialBalance, line.sourceSubjects(), amountKind);
    }

    private BigDecimal amountBySubjectMappings(
        TrialBalanceResponse trialBalance,
        List<ReportTemplateSubjectMappingResponse> mappings,
        AmountKind amountKind
    ) {
        if (mappings == null || mappings.isEmpty()) {
            return ZERO;
        }
        BigDecimal total = ZERO;
        for (ReportTemplateSubjectMappingResponse mapping : mappings) {
            BigDecimal amount = trialBalance.rows().stream()
                .filter(row -> subjectMatches(row.subjectCode(), mapping.subjectCode()))
                .map(row -> amountByMappingBasis(row, mapping.balanceBasis(), amountKind))
                .reduce(ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
            total = total.add(isSubtractMapping(mapping.direction()) ? amount.negate() : amount);
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal amountByMappingBasis(LedgerBalanceRowResponse row, String balanceBasis, AmountKind amountKind) {
        String basis = balanceBasis == null ? "" : balanceBasis.trim();
        if ("借方发生额".equals(basis) || "period-debit".equalsIgnoreCase(basis)) {
            return money(row.periodDebit());
        }
        if ("贷方发生额".equals(basis) || "period-credit".equalsIgnoreCase(basis)) {
            return money(row.periodCredit());
        }
        if ("\u660e\u7ec6\u501f\u65b9\u4f59\u989d".equals(basis) || "debit-detail".equalsIgnoreCase(basis)) {
            return switch (amountKind) {
                case OPENING -> money(row.openingDebit());
                case PERIOD -> money(row.periodDebit());
                case CLOSING -> money(row.closingDebit());
            };
        }
        if ("\u660e\u7ec6\u8d37\u65b9\u4f59\u989d".equals(basis) || "credit-detail".equalsIgnoreCase(basis)) {
            return switch (amountKind) {
                case OPENING -> money(row.openingCredit());
                case PERIOD -> money(row.periodCredit());
                case CLOSING -> money(row.closingCredit());
            };
        }
        return switch (amountKind) {
            case OPENING -> openingNet(row);
            case PERIOD -> periodNet(row);
            case CLOSING -> closingNet(row);
        };
    }

    private boolean isSubtractMapping(String direction) {
        String value = direction == null ? "" : direction.trim();
        return "\u62b5\u51cf".equals(value)
            || "\u8d1f\u6570".equals(value)
            || "subtract".equalsIgnoreCase(value)
            || "minus".equalsIgnoreCase(value);
    }

    private BigDecimal periodAmountBySubjects(TrialBalanceResponse trialBalance, List<String> sourceSubjects) {
        if (sourceSubjects == null || sourceSubjects.isEmpty()) {
            return ZERO;
        }
        return trialBalance.rows().stream()
            .filter(row -> sourceSubjects.stream().anyMatch(source -> subjectMatches(row.subjectCode(), source)))
            .map(this::periodNet)
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private boolean subjectMatches(String subjectCode, String sourceSubject) {
        if (subjectCode == null || sourceSubject == null || sourceSubject.isBlank()) {
            return false;
        }
        String normalizedSource = sourceSubject.trim();
        return subjectCode.equals(normalizedSource) || subjectCode.startsWith(normalizedSource);
    }

    private BigDecimal evaluateFormula(
        String formula,
        Map<String, FinancialReportRowResponse> calculated,
        AmountKind amountKind
    ) {
        BigDecimal total = ZERO;
        int sign = 1;
        StringBuilder token = new StringBuilder();
        for (int index = 0; index < formula.length(); index++) {
            char current = formula.charAt(index);
            if (current == '+' || current == '-') {
                total = total.add(formulaTokenAmount(token.toString(), calculated, amountKind).multiply(BigDecimal.valueOf(sign)));
                token.setLength(0);
                sign = current == '-' ? -1 : 1;
            } else {
                token.append(current);
            }
        }
        total = total.add(formulaTokenAmount(token.toString(), calculated, amountKind).multiply(BigDecimal.valueOf(sign)));
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal formulaTokenAmount(
        String token,
        Map<String, FinancialReportRowResponse> calculated,
        AmountKind amountKind
    ) {
        String itemKey = token == null ? "" : token.trim();
        if (itemKey.isBlank()) {
            return ZERO;
        }
        FinancialReportRowResponse row = calculated.get(itemKey);
        if (row == null) {
            throw new BusinessException(2608, "\u62a5\u8868\u516c\u5f0f\u5f15\u7528\u7684\u9879\u76ee\u4e0d\u5b58\u5728", HttpStatus.BAD_REQUEST);
        }
        return switch (amountKind) {
            case OPENING -> money(row.openingAmount());
            case PERIOD -> money(row.periodAmount());
            case CLOSING -> money(row.closingAmount());
        };
    }

    private BigDecimal netProfit(TrialBalanceResponse trialBalance) {
        return incomeAmount(trialBalance).subtract(costAmount(trialBalance)).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal profitBalance(TrialBalanceResponse trialBalance, AmountKind amountKind) {
        return trialBalance.rows().stream()
            .filter(row -> row.subjectCode() != null
                && (row.subjectCode().startsWith("5") || row.subjectCode().startsWith("6")))
            .map(row -> switch (amountKind) {
                case OPENING -> money(row.openingCredit()).subtract(money(row.openingDebit()));
                case PERIOD -> money(row.periodCredit()).subtract(money(row.periodDebit()));
                case CLOSING -> money(row.closingCredit()).subtract(money(row.closingDebit()));
            })
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal incomeAmount(TrialBalanceResponse trialBalance) {
        return trialBalance.rows().stream()
            .filter(row -> row.subjectCode().startsWith("6") && "\u8d37".equals(row.direction()))
            .map(row -> money(row.periodCredit()).subtract(money(row.periodDebit())))
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal costAmount(TrialBalanceResponse trialBalance) {
        return trialBalance.rows().stream()
            .filter(row -> row.subjectCode().startsWith("6") && "\u501f".equals(row.direction()))
            .map(row -> money(row.periodDebit()).subtract(money(row.periodCredit())))
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal closingNet(LedgerBalanceRowResponse row) {
        if ("\u8d37".equals(row.direction())) {
            return money(row.closingCredit()).subtract(money(row.closingDebit())).setScale(2, RoundingMode.HALF_UP);
        }
        return money(row.closingDebit()).subtract(money(row.closingCredit())).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal periodNet(LedgerBalanceRowResponse row) {
        if ("\u8d37".equals(row.direction())) {
            return money(row.periodCredit()).subtract(money(row.periodDebit())).setScale(2, RoundingMode.HALF_UP);
        }
        return money(row.periodDebit()).subtract(money(row.periodCredit())).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal openingNet(LedgerBalanceRowResponse row) {
        if ("\u8d37".equals(row.direction())) {
            return money(row.openingCredit()).subtract(money(row.openingDebit())).setScale(2, RoundingMode.HALF_UP);
        }
        return money(row.openingDebit()).subtract(money(row.openingCredit())).setScale(2, RoundingMode.HALF_UP);
    }

    private FinancialReportRowResponse row(String itemKey, String itemName, BigDecimal opening, BigDecimal period, BigDecimal closing) {
        return new FinancialReportRowResponse(itemKey, itemName, money(opening), money(period), money(closing));
    }

    private List<String> formulaSourceSubjects(
        String formula,
        Map<String, FinancialReportRowResponse> calculated
    ) {
        if (formula == null || formula.isBlank()) {
            return List.of();
        }
        java.util.LinkedHashSet<String> subjects = new java.util.LinkedHashSet<>();
        for (String token : formula.split("[+-]")) {
            FinancialReportRowResponse referenced = calculated.get(token.trim());
            if (referenced != null && referenced.sourceSubjects() != null) {
                subjects.addAll(referenced.sourceSubjects());
            }
        }
        return List.copyOf(subjects);
    }

    private FinancialReportRowResponse cashFlowRow(
        String itemKey,
        String itemName,
        Map<String, BigDecimal> linkedItems,
        Map<String, BigDecimal> manualItems
    ) {
        BigDecimal linked = money(linkedItems.get(itemKey));
        BigDecimal manual = money(manualItems.get(itemKey));
        return new FinancialReportRowResponse(itemKey, itemName, ZERO, linked.add(manual), ZERO, List.of(), "", linked, manual);
    }

    private FinancialReportRowResponse row(
        String itemKey,
        String itemName,
        BigDecimal opening,
        BigDecimal period,
        BigDecimal closing,
        List<String> sourceSubjects,
        String formula
    ) {
        return new FinancialReportRowResponse(
            itemKey,
            itemName,
            money(opening),
            money(period),
            money(closing),
            sourceSubjects == null ? List.of() : sourceSubjects,
            formula == null ? "" : formula
        );
    }

    private static BigDecimal money(BigDecimal value) {
        return (value == null ? ZERO : value).setScale(2, RoundingMode.HALF_UP);
    }

    private record ReportPeriod(String type, String label, int startMonth, int endMonth) {
        private boolean isMonthly() {
            return startMonth == endMonth;
        }
    }

    private static final class ReportBalanceAccumulator {
        private final String subjectCode;
        private final String subjectName;
        private final String category;
        private final String direction;
        private BigDecimal openingDebit = ZERO;
        private BigDecimal openingCredit = ZERO;
        private BigDecimal periodDebit = ZERO;
        private BigDecimal periodCredit = ZERO;

        private ReportBalanceAccumulator(String subjectCode, String subjectName, String category, String direction) {
            this.subjectCode = subjectCode;
            this.subjectName = subjectName;
            this.category = category;
            this.direction = direction;
        }

        private boolean hasAmount() {
            return openingDebit.compareTo(ZERO) != 0
                || openingCredit.compareTo(ZERO) != 0
                || periodDebit.compareTo(ZERO) != 0
                || periodCredit.compareTo(ZERO) != 0;
        }

        private LedgerBalanceRowResponse toResponse() {
            BigDecimal net = openingDebit.subtract(openingCredit).add(periodDebit).subtract(periodCredit).setScale(2, RoundingMode.HALF_UP);
            BigDecimal closingDebit = net.compareTo(ZERO) > 0 ? net : ZERO;
            BigDecimal closingCredit = net.compareTo(ZERO) < 0 ? net.abs().setScale(2, RoundingMode.HALF_UP) : ZERO;
            return new LedgerBalanceRowResponse(
                subjectCode,
                subjectName,
                category,
                direction,
                openingDebit,
                openingCredit,
                periodDebit,
                periodCredit,
                closingDebit,
                closingCredit
            );
        }
    }

    private enum AmountKind {
        OPENING,
        PERIOD,
        CLOSING
    }
}

