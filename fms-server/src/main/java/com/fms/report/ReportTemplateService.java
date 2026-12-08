package com.fms.report;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.voucher.VoucherXlsxSupport;
import com.fms.period.AccountingPeriodService;
import com.fms.period.EnabledAccountingPeriodResponse;
import com.fms.security.JwtUserPrincipal;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AccountingSubjectService;
import com.fms.subject.AccountingSubjectTreeResponse;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectVersionMapper;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import java.time.Instant;
import java.time.Year;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.ResourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

@Service
public class ReportTemplateService {
    private static final String SYSTEM_SOURCE = "\u7cfb\u7edf\u6a21\u677f";
    private static final String ENTERPRISE_SOURCE = "\u4f01\u4e1a\u6a21\u677f";
    private static final String DRAFT = "\u8349\u7a3f";
    private static final String PUBLISHED = "\u5df2\u53d1\u5e03";
    private static final String PROFIT_STATEMENT = "\u5229\u6da6\u8868";
    private static final String PROFIT_PERIOD_CURRENT = "期间模式：仅当前期间";
    private static final String PROFIT_PERIOD_YTD = "期间模式：年初至今";
    private static final String PROFIT_PRIOR_YTD = "上年同期累计：显示";
    private static final List<String> PROFIT_COLUMNS = List.of("项目", "行次", PROFIT_PERIOD_CURRENT, PROFIT_PERIOD_YTD, "本年累计金额", PROFIT_PRIOR_YTD);
    private static final List<String> REQUIRED_PROFIT_COLUMNS = List.of("\u9879\u76ee", "\u884c\u6b21", "\u672c\u5e74\u7d2f\u8ba1\u91d1\u989d");
    private static final int SUBJECT_VALIDATION_YEAR = 2026;
    private static final Pattern FORMULA_TOKEN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FORMULA_EXPRESSION = Pattern.compile(
        FORMULA_TOKEN.pattern() + "(?:\\s*[+-]\\s*" + FORMULA_TOKEN.pattern() + ")*");

    record CalculationTemplate(
        ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines,
        List<String> visibleColumns
    ) {
        CalculationTemplate {
            lines = List.copyOf(lines);
            visibleColumns = List.copyOf(visibleColumns);
        }
    }

    private final ReportTemplateRepository repository;
    private final AccountingSubjectService subjectService;
    private final AccountingPeriodService accountingPeriodService;
    private final AuditService auditService;
    private final FinancialReportSnapshotRepository snapshotRepository;
    private final FinancialReportSnapshotMapper snapshotMapper;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTableRouteService reportRoutes;
    private final EnterpriseReportTemplateCurrentMapper enterpriseTemplateCurrentMapper;
    private final EnterpriseReportTemplateVersionMapper enterpriseTemplateVersionMapper;
    private final SystemReportTemplateCurrentMapper systemTemplateCurrentMapper;
    private final SystemReportTemplateVersionMapper systemTemplateVersionMapper;
    private final ObjectMapper objectMapper;
    private final EnterpriseReportGenerationRuleMapper enterpriseGenerationRuleMapper;
    private final TenantBusinessAuditWriter tenantBusinessAuditWriter;
    private final AccountingSubjectMapper accountingSubjectMapper;
    private final AccountingSubjectVersionMapper accountingSubjectVersionMapper;
    private final SystemReportTemplateConfigurationMapper systemTemplateConfigurationMapper;
    private final SystemReportTemplatePublication systemTemplatePublication;
    private TransactionTemplate systemPublicationTransaction;
    private PlatformIdentityAuthorizationReader creationAuthorization;
    private SqlSessionTemplate initializationSessions;
    private DataSource primaryDataSource;

    @Autowired
    void setInitializationSources(PlatformIdentityAuthorizationReader authorization, SqlSessionTemplate sessions,
        DataSource dataSource) {
        creationAuthorization = authorization;
        initializationSessions = sessions;
        primaryDataSource = dataSource;
    }

    @Autowired
    void setSystemPublicationTransactionManager(PlatformTransactionManager transactionManager) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        systemPublicationTransaction = transaction;
    }

    public ReportTemplateService(
        ReportTemplateRepository repository,
        AccountingSubjectService subjectService,
        AccountingPeriodService accountingPeriodService,
        AuditService auditService,
        FinancialReportSnapshotRepository snapshotRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard
    ) {
        this(repository, subjectService, accountingPeriodService, auditService, snapshotRepository, lifecycleWriteGuard,
            null, null, null, null, null, null);
    }

    ReportTemplateService(
        ReportTemplateRepository repository,
        AccountingSubjectService subjectService,
        AccountingPeriodService accountingPeriodService,
        AuditService auditService,
        FinancialReportSnapshotRepository snapshotRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService reportRoutes,
        EnterpriseReportTemplateCurrentMapper enterpriseTemplateCurrentMapper,
        EnterpriseReportTemplateVersionMapper enterpriseTemplateVersionMapper,
        SystemReportTemplateCurrentMapper systemTemplateCurrentMapper,
        SystemReportTemplateVersionMapper systemTemplateVersionMapper,
        ObjectMapper objectMapper
    ) {
        this(repository, subjectService, accountingPeriodService, auditService, snapshotRepository, lifecycleWriteGuard,
            reportRoutes, enterpriseTemplateCurrentMapper, enterpriseTemplateVersionMapper,
            systemTemplateCurrentMapper, systemTemplateVersionMapper, objectMapper, null,
            null, null, null, null, null);
    }

    ReportTemplateService(
        ReportTemplateRepository repository,
        AccountingSubjectService subjectService,
        AccountingPeriodService accountingPeriodService,
        AuditService auditService,
        FinancialReportSnapshotRepository snapshotRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService reportRoutes,
        EnterpriseReportTemplateCurrentMapper enterpriseTemplateCurrentMapper,
        EnterpriseReportTemplateVersionMapper enterpriseTemplateVersionMapper,
        SystemReportTemplateCurrentMapper systemTemplateCurrentMapper,
        SystemReportTemplateVersionMapper systemTemplateVersionMapper,
        ObjectMapper objectMapper,
        EnterpriseReportGenerationRuleMapper enterpriseGenerationRuleMapper
    ) {
        this(repository, subjectService, accountingPeriodService, auditService, snapshotRepository, lifecycleWriteGuard,
            reportRoutes, enterpriseTemplateCurrentMapper, enterpriseTemplateVersionMapper, systemTemplateCurrentMapper,
            systemTemplateVersionMapper, objectMapper, enterpriseGenerationRuleMapper, null, null, null, null, null);
    }

    ReportTemplateService(
        ReportTemplateRepository repository,
        AccountingSubjectService subjectService,
        AccountingPeriodService accountingPeriodService,
        AuditService auditService,
        FinancialReportSnapshotRepository snapshotRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService reportRoutes,
        EnterpriseReportTemplateCurrentMapper enterpriseTemplateCurrentMapper,
        EnterpriseReportTemplateVersionMapper enterpriseTemplateVersionMapper,
        SystemReportTemplateCurrentMapper systemTemplateCurrentMapper,
        SystemReportTemplateVersionMapper systemTemplateVersionMapper,
        ObjectMapper objectMapper,
        EnterpriseReportGenerationRuleMapper enterpriseGenerationRuleMapper,
        TenantBusinessAuditWriter tenantBusinessAuditWriter,
        AccountingSubjectMapper accountingSubjectMapper,
        AccountingSubjectVersionMapper accountingSubjectVersionMapper,
        SystemReportTemplateConfigurationMapper systemTemplateConfigurationMapper,
        SystemReportTemplatePublication systemTemplatePublication
    ) {
        this(repository, subjectService, accountingPeriodService, auditService, snapshotRepository, lifecycleWriteGuard,
            reportRoutes, enterpriseTemplateCurrentMapper, enterpriseTemplateVersionMapper, systemTemplateCurrentMapper,
            systemTemplateVersionMapper, objectMapper, enterpriseGenerationRuleMapper, tenantBusinessAuditWriter,
            accountingSubjectMapper, accountingSubjectVersionMapper, systemTemplateConfigurationMapper,
            systemTemplatePublication, null);
    }

    @Autowired
    ReportTemplateService(
        ReportTemplateRepository repository,
        AccountingSubjectService subjectService,
        AccountingPeriodService accountingPeriodService,
        AuditService auditService,
        FinancialReportSnapshotRepository snapshotRepository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTableRouteService reportRoutes,
        EnterpriseReportTemplateCurrentMapper enterpriseTemplateCurrentMapper,
        EnterpriseReportTemplateVersionMapper enterpriseTemplateVersionMapper,
        SystemReportTemplateCurrentMapper systemTemplateCurrentMapper,
        SystemReportTemplateVersionMapper systemTemplateVersionMapper,
        ObjectMapper objectMapper,
        EnterpriseReportGenerationRuleMapper enterpriseGenerationRuleMapper,
        TenantBusinessAuditWriter tenantBusinessAuditWriter,
        AccountingSubjectMapper accountingSubjectMapper,
        AccountingSubjectVersionMapper accountingSubjectVersionMapper,
        SystemReportTemplateConfigurationMapper systemTemplateConfigurationMapper,
        SystemReportTemplatePublication systemTemplatePublication,
        FinancialReportSnapshotMapper snapshotMapper
    ) {
        this.repository = repository;
        this.subjectService = subjectService;
        this.accountingPeriodService = accountingPeriodService;
        this.auditService = auditService;
        this.snapshotRepository = snapshotRepository;
        this.snapshotMapper = snapshotMapper;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.reportRoutes = reportRoutes;
        this.enterpriseTemplateCurrentMapper = enterpriseTemplateCurrentMapper;
        this.enterpriseTemplateVersionMapper = enterpriseTemplateVersionMapper;
        this.systemTemplateCurrentMapper = systemTemplateCurrentMapper;
        this.systemTemplateVersionMapper = systemTemplateVersionMapper;
        this.objectMapper = objectMapper;
        this.enterpriseGenerationRuleMapper = enterpriseGenerationRuleMapper;
        this.tenantBusinessAuditWriter = tenantBusinessAuditWriter;
        this.accountingSubjectMapper = accountingSubjectMapper;
        this.accountingSubjectVersionMapper = accountingSubjectVersionMapper;
        this.systemTemplateConfigurationMapper = systemTemplateConfigurationMapper;
        this.systemTemplatePublication = systemTemplatePublication;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<ReportTemplateResponse> list(String tenantCode, String reportType, String source, String status) {
        List<ReportTemplateResponse> templates;
        if (reportRoutes == null) {
            if (!"system".equals(tenantCode) && SYSTEM_SOURCE.equals(source)) return List.of();
            var legacy = "system".equals(tenantCode)
                ? repository.systemPresets().stream().filter(ReportTemplateResponse::systemPreset)
                : java.util.stream.Stream.concat(repository.systemPresets().stream().filter(this::isEnterpriseVisiblePreset),
                    repository.enterpriseTemplates(tenantCode).stream());
            templates = legacy.map(template -> withVersionMetadata(tenantCode, template)).toList();
        } else if ("system".equals(tenantCode)) {
            templates = systemTemplateCurrentMapper.findCurrentTemplates().stream()
                .map(this::toSystemListResponse)
                .toList();
        } else {
            try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
                tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VIEW)) {
                var systemRows = systemTemplateCurrentMapper.findCurrentTemplatesForRead(scope);
                if (SYSTEM_SOURCE.equals(source)) {
                    templates = eligibleSystemPresets(scope, systemRows);
                } else {
                    var systemTemplates = systemRows.stream().map(this::toSystemListResponse)
                        .filter(this::isEnterpriseVisiblePreset);
                    var enterpriseTemplates = enterpriseTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
                        .map(this::toEnterpriseListResponse);
                    templates = java.util.stream.Stream.concat(systemTemplates, enterpriseTemplates).toList();
                }
            }
        }
        return templates.stream()
            .filter(template -> reportType == null || reportType.isBlank() || template.reportType().equals(reportType))
            .filter(template -> source == null || source.isBlank() || source.equals(template.source()))
            .filter(template -> status == null || status.isBlank() || statusMatches(template, status))
            .sorted(Comparator
                .comparing(ReportTemplateResponse::accountingStandard)
                .thenComparing(this::reportTypeOrder)
                .thenComparing(ReportTemplateResponse::systemPreset, Comparator.reverseOrder())
                .thenComparing(ReportTemplateResponse::templateCode))
            .toList();
    }

    private List<ReportTemplateResponse> eligibleSystemPresets(TenantTableRouteService.ReportReadScope scope,
        List<SystemReportTemplateCurrentRow> systemRows) {
        String standard = reportStandardName(enterpriseTemplateCurrentMapper.accountingStandardForPresetList(scope));
        var subjects = enterpriseTemplateCurrentMapper.activeSubjectsForPresetList(scope, currentBusinessYear());
        if (subjects.isEmpty()) return List.of();
        var target = subjects.getFirst();
        if (target.year() <= 0 || target.versionCode() == null || target.versionCode().isBlank()) throw unknownSubjectVersion();
        var facts = checkedReportTemplateSubjectFacts(subjects, scope.getTenantCode(), target.year(), target.versionCode());
        var eligible = new ArrayList<ReportTemplateResponse>();
        for (var current : systemRows) {
            if (!standard.equals(current.accountingStandard()) || !Integer.valueOf(1).equals(current.enabled())
                || !PUBLISHED.equals(current.publishStatus()) || current.currentVersion() == null) continue;
            ReportTemplateVersionRow version;
            try {
                version = systemTemplateVersionMapper.findVersionForReportRead(scope, current.templateCode(),
                    current.currentVersion()).orElse(null);
            } catch (IllegalArgumentException invalidVersion) {
                continue;
            }
            if (version == null || !"COMPLETE".equals(version.configurationState())) continue;
            var storedLines = systemTemplateCurrentMapper.findLinesForRead(scope, current.templateCode());
            try {
                var preset = toSystemListResponse(current);
                var lines = systemReportLineResponses(storedLines);
                requireTemplateLineCount(preset.lineCount(), lines);
                checkedPublishedPresetConfiguration(current, version, lines);
                normalizeLines(lines, line -> normalizeSubjectMappings(facts, line));
                eligible.add(preset);
            } catch (BusinessException | IllegalArgumentException | IllegalStateException invalidConfiguration) {
                // 候选只接纳能证明完整且适配的配置。数据库读与作用域核权在上方完成。
                continue;
            }
        }
        return eligible;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<ReportGenerationRuleResponse> generationRules(String tenantCode) {
        if (reportRoutes == null) {
            Set<String> enabledTemplateCodes = repository.enterpriseTemplates(tenantCode).stream()
                .filter(ReportTemplateResponse::enabled)
                .map(ReportTemplateResponse::templateCode)
                .collect(java.util.stream.Collectors.toSet());
            return sortedGenerationRules(repository.generationRules(tenantCode).stream()
                .filter(rule -> enabledTemplateCodes.contains(rule.templateCode())).toList());
        }
        try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
            tenantCode, TenantTableRouteService.ReportReadAction.RULE_VIEW)) {
            Set<String> enabledTemplateCodes = enterpriseTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
                .filter(template -> Integer.valueOf(1).equals(template.enabled()))
                .map(EnterpriseReportTemplateCurrentRow::templateCode)
                .collect(java.util.stream.Collectors.toSet());
            return sortedGenerationRules(enterpriseGenerationRuleMapper.findRulesForRead(scope).stream()
                .filter(rule -> enabledTemplateCodes.contains(rule.templateCode()))
                .map(this::toGenerationRuleResponse)
                .toList());
        }
    }

    List<ReportGenerationRuleResponse> generationRulesForRead(TenantTableRouteService.ReportReadScope scope) {
        if (scope == null) throw invalidGenerationRule();
        Set<String> enabledTemplateCodes = enterpriseTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
            .filter(template -> Integer.valueOf(1).equals(template.enabled()))
            .map(EnterpriseReportTemplateCurrentRow::templateCode)
            .collect(java.util.stream.Collectors.toSet());
        return sortedGenerationRules(enterpriseGenerationRuleMapper.findRulesForRead(scope).stream()
            .filter(rule -> enabledTemplateCodes.contains(rule.templateCode()))
            .map(this::toGenerationRuleResponse)
            .toList());
    }

    List<ReportGenerationRuleResponse> generationRulesForWrite(TenantTableRouteService.ReportWriteScope scope) {
        if (scope == null) throw invalidGenerationRule();
        Set<String> enabledTemplateCodes = enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope).stream()
            .filter(template -> Integer.valueOf(1).equals(template.enabled()))
            .map(EnterpriseReportTemplateCurrentRow::templateCode)
            .collect(java.util.stream.Collectors.toSet());
        return sortedGenerationRules(enterpriseGenerationRuleMapper.findRulesForWrite(scope).stream()
            .filter(rule -> enabledTemplateCodes.contains(rule.templateCode()))
            .map(this::toGenerationRuleResponse)
            .toList());
    }

    List<CalculationTemplate> calculationTemplatesForRead(
        TenantTableRouteService.ReportReadScope scope, String reportType
    ) {
        if (scope == null || reportType == null || reportType.isBlank()) throw invalidTemplateCalculation();
        return enterpriseTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
            .filter(row -> Integer.valueOf(1).equals(row.enabled()) && reportType.equals(row.reportType()))
            .map(row -> calculationTemplate(
                toEnterpriseListResponse(row),
                reportLineResponses(enterpriseTemplateCurrentMapper.findLinesForRead(scope, row.templateCode())),
                visibleColumns(row.reportType(), row.visibleColumnsJson())))
            .toList();
    }

    List<CalculationTemplate> calculationTemplatesForWrite(
        TenantTableRouteService.ReportWriteScope scope, String reportType
    ) {
        if (scope == null || reportType == null || reportType.isBlank()) throw invalidTemplateCalculation();
        return enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope).stream()
            .filter(row -> Integer.valueOf(1).equals(row.enabled()) && reportType.equals(row.reportType()))
            .map(row -> calculationTemplate(
                toEnterpriseListResponse(row),
                reportLineResponses(enterpriseTemplateCurrentMapper.findLinesForWrite(scope, row.templateCode())),
                visibleColumns(row.reportType(), row.visibleColumnsJson())))
            .toList();
    }

    CalculationTemplate calculationTemplateForRead(
        TenantTableRouteService.ReportReadScope scope, String templateCode, String reportType
    ) {
        if (templateCode == null || templateCode.isBlank()) throw invalidTemplateCalculation();
        return calculationTemplatesForRead(scope, reportType).stream()
            .filter(template -> templateCode.equals(template.template().templateCode()))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2607, "所选报表模板不存在、已停用或类型不匹配", HttpStatus.BAD_REQUEST));
    }

    CalculationTemplate calculationTemplateForWrite(
        TenantTableRouteService.ReportWriteScope scope, String templateCode, String reportType
    ) {
        if (scope == null || templateCode == null || templateCode.isBlank() || reportType == null || reportType.isBlank()) {
            throw invalidTemplateCalculation();
        }
        EnterpriseReportTemplateCurrentRow enterprise = enterpriseTemplateCurrentMapper
            .findCurrentTemplateForWrite(scope, templateCode);
        if (enterprise != null) {
            ReportTemplateResponse template = toEnterpriseListResponse(enterprise);
            if (!reportType.equals(template.reportType())) throw invalidTemplateCalculation();
            return calculationTemplate(template,
                reportLineResponses(enterpriseTemplateCurrentMapper.findLinesForWrite(scope, templateCode)),
                visibleColumns(enterprise.reportType(), enterprise.visibleColumnsJson()));
        }
        SystemReportTemplateCurrentRow system = systemTemplateCurrentMapper.findCurrentForWrite(scope, templateCode)
            .orElseThrow(() -> new BusinessException(2607, "正式报表固化的模板不存在", HttpStatus.BAD_REQUEST));
        ReportTemplateResponse template = toSystemListResponse(system);
        if (!isEnterpriseVisiblePreset(template) || !reportType.equals(template.reportType())) {
            throw new BusinessException(2607, "正式报表固化的模板不存在", HttpStatus.BAD_REQUEST);
        }
        return calculationTemplate(template,
            systemReportLineResponses(systemTemplateCurrentMapper.findLinesForWrite(scope, templateCode)),
            visibleColumns(system.reportType(), system.visibleColumnsJson()));
    }

    private CalculationTemplate calculationTemplate(
        ReportTemplateResponse template, List<ReportTemplateLineResponse> lines, List<String> columns
    ) {
        return new CalculationTemplate(template, lines, columns);
    }

    private IllegalArgumentException invalidTemplateCalculation() {
        return new IllegalArgumentException("报表模板计算来源不符合身份约束");
    }

    private List<ReportGenerationRuleResponse> sortedGenerationRules(List<ReportGenerationRuleResponse> rules) {
        return rules.stream()
            .sorted(Comparator
                .comparing((ReportGenerationRuleResponse rule) -> reportTypeOrder(rule.reportType()))
                .thenComparing(ReportGenerationRuleResponse::templateCode))
            .toList();
    }

    private ReportGenerationRuleResponse toGenerationRuleResponse(
        EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow row) {
        try {
            JsonNode json = objectMapper.readTree(row.periodTypesJson());
            if (json == null || !json.isArray() || json.size() == 0) throw invalidGenerationRule();
            List<String> periodTypes = new ArrayList<>(json.size());
            Set<String> seen = new HashSet<>();
            Set<String> supported = Set.of("MONTH", "QUARTER", "HALF_YEAR", "YEAR");
            json.forEach(value -> {
                if (!value.isTextual() || !supported.contains(value.textValue()) || !seen.add(value.textValue())) {
                    throw invalidGenerationRule();
                }
                periodTypes.add(value.textValue());
            });
            return new ReportGenerationRuleResponse(row.templateCode(), row.templateName(), row.reportType(),
                "MULTI", row.periodLabel(), row.trialBasis(), row.generationMode(), row.enabled() == 1,
                row.ruleName(), periodTypes);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("企业报表生成规则期间JSON不符合结构约束", failure);
        }
    }

    private static IllegalArgumentException invalidGenerationRule() {
        return new IllegalArgumentException("企业报表生成规则期间JSON不符合结构约束");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse copySystemPreset(String tenantCode, String sourceTemplateCode) {
        return copySystemPreset(tenantCode, sourceTemplateCode, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse copySystemPreset(String tenantCode, String sourceTemplateCode, String expectedSourceVersion) {
        if (reportRoutes == null) {
            if (expectedSourceVersion != null) throw presetVersionConflict();
            return copySystemPresetInternal(tenantCode, sourceTemplateCode, null);
        }
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_CREATE)) {
            PublishedPresetForCopy published = requirePublishedPresetForCopy(scope, sourceTemplateCode, expectedSourceVersion);
            ReportTemplateResponse source = published.template();
            List<EnterpriseReportTemplateCurrentRow> enterpriseRows =
                enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope);
            String baseCode = tenantCode + "-" + source.templateCode();
            requireGeneratedTemplateCode(baseCode);
            EnterpriseReportTemplateCurrentRow existing = enterpriseRows.stream()
                .filter(row -> baseCode.equals(row.templateCode())).findFirst().orElse(null);
            if (existing != null) {
                ReportTemplateResponse current = toEnterpriseListResponse(existing);
                if (!ENTERPRISE_SOURCE.equals(current.source())
                    || !source.templateCode().equals(current.sourceTemplateCode())) {
                    throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
                }
                if (PUBLISHED.equals(current.publishStatus())) {
                    throw new BusinessException(2719, "已发布模板不能作为草稿返回", HttpStatus.BAD_REQUEST);
                }
                if (expectedSourceVersion != null) {
                    requireMatchingCopySource(scope, current, published.version());
                    compatiblePresetLines(scope, requireSingleActiveEnterpriseSubjectVersion(scope), published.lines(), null);
                }
                return current;
            }

            String subjectVersionCode = requireSingleActiveEnterpriseSubjectVersion(scope);
            List<ReportTemplateLineResponse> lines = compatiblePresetLines(scope, subjectVersionCode, published.lines(), null);
            List<String> columns = published.columns();
            String copyCode = nextSystemCopyCode(tenantCode, source.templateCode(), enterpriseRows);
            ReportTemplateResponse proposed = new ReportTemplateResponse(copyCode,
                source.templateName() + "（企业副本）", source.accountingStandard(), source.reportType(),
                ENTERPRISE_SOURCE, source.templateCode(), true, false, lines.size(), DRAFT, subjectVersionCode);
            var audit = beginEnterpriseReportAudit(route, "报表模板复制", "报表模板", copyCode);
            boolean initializeRule = enterpriseGenerationRuleMapper.findRuleForWrite(scope, copyCode) == null;
            var ruleAudit = initializeRule
                ? beginEnterpriseReportAudit(route, "报表生成规则保存", "报表生成规则", copyCode) : null;
            ReportTemplateResponse copy = persistEnterpriseTemplate(scope, proposed, lines, columns, null, true, published.version());
            ReportGenerationRuleResponse initializedRule = null;
            if (initializeRule) {
                var rule = defaultGenerationRule(copy);
                enterpriseGenerationRuleMapper.insertRule(scope, rule);
                initializedRule = requireSavedGenerationRule(scope, rule);
            }
            ReportTemplateResponse actual = readSavedEnterpriseTemplateHeader(scope, copy, columns);
            var version = verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns, published.version());
            audit.appendSuccess(auditJson(publishedPresetCopyBefore(source, published.version())),
                auditJson(templateAuditState(actual, version)));
            if (ruleAudit != null) ruleAudit.appendSuccess(auditJson(Map.of()), auditJson(initializedRule));
            return actual;
        }
    }

    /** 在创建预留的主事务内冻结准则对应的三个当前发布版本。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ReportInitializationPlan captureInitializationPlan(AccountingStandard standard, List<String> selectedTemplateCodes) {
        var actor = creationAuthorization.requireCurrentTenantCreationActor(true);
        if (!ReportInitializationPlan.templateCodes(standard).equals(selectedTemplateCodes)) throw presetVersionConflict();
        var environment = initializationSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment.getDataSource() != primaryDataSource
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || !(TransactionSynchronizationManager.getResource(primaryDataSource) instanceof ConnectionHolder holder)
            || holder.getConnection() != initializationSessions.getConnection()) {
            throw new TenantLifecycleFenceException("报表模板来源读取未绑定企业受理主事务连接");
        }
        var currentMapper = initializationSessions.getMapper(SystemReportTemplateCurrentMapper.class);
        var versionMapper = initializationSessions.getMapper(SystemReportTemplateVersionMapper.class);
        var sources = new ArrayList<ReportInitializationPlan.Source>();
        for (String code : selectedTemplateCodes) {
            if (!code.equals(currentMapper.lockCreationPublication(code))) throw presetVersionConflict();
            var current = currentMapper.findCurrent(code).orElseThrow(ReportTemplateService::presetVersionConflict);
            var preset = requireInitializationPreset(code, current);
            var version = versionMapper.findVersion(code, current.currentVersion())
                .orElseThrow(ReportTemplateService::presetVersionConflict);
            var lines = systemReportLineResponses(currentMapper.findLines(code));
            requireTemplateLineCount(preset.lineCount(), lines);
            SystemReportInitialDefinition.requireProvisioningLines(code, lines);
            var columns = checkedPublishedPresetConfiguration(current, version, lines);
            sources.add(initializationSource(preset, version, columns));
        }
        if (!actor.userId().equals(creationAuthorization.requireCurrentTenantCreationActor(true).userId())) {
            throw new TenantLifecycleFenceException("报表模板来源读取期间企业创建主体已变化");
        }
        return ReportInitializationPlan.freeze(sources);
    }

    private ReportTemplateResponse requireInitializationPreset(String code, SystemReportTemplateCurrentRow current) {
        var preset = toSystemListResponse(current);
        requireInitializationPreset(code, preset);
        return preset;
    }

    private void requireInitializationPreset(String code, ReportTemplateResponse preset) {
        String reportType = switch (code) {
            case "SMALL-BS", "GENERAL-BS" -> "资产负债表";
            case "SMALL-PS", "GENERAL-PS" -> "利润表";
            case "SMALL-CF", "GENERAL-CF" -> "现金流量表";
            default -> throw presetVersionConflict();
        };
        String standard = code.startsWith("SMALL-") ? "small" : "enterprise";
        if (!code.equals(preset.templateCode()) || !isEnterpriseVisiblePreset(preset)
            || !reportStandardName(standard).equals(preset.accountingStandard())
            || !reportType.equals(preset.reportType()) || preset.currentVersion() == null
            || preset.currentVersion().isBlank()) throw presetVersionConflict();
    }

    /** 新模板冻结当前发布版，仅补规则时冻结本企三个既有副本已采用的版本。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public ReportInitializationPlan captureManualInitializationPlan(TenantTableRouteService.ReportWriteScope scope,
        AccountingStandard standard, boolean initializeTemplates) {
        scope.requireManualInitialization();
        var sources = new ArrayList<ReportInitializationPlan.Source>();
        for (var code : ReportInitializationPlan.templateCodes(standard)) {
            var published = initializationPresetForManual(scope, code, initializeTemplates, false);
            requireInitializationPreset(code, published.template());
            sources.add(initializationSource(published.template(), published.version(), published.columns()));
        }
        return ReportInitializationPlan.freeze(sources);
    }

    /** 仅补本次选择且尚未完成的组件。另一组件如作为依赖，必须能从本企现有数据核实。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public List<ProvisionedReport> applyManualInitializationPlan(TenantTableRouteService.ReportWriteScope scope,
        AccountingStandard standard, ReportInitializationPlan frozen, int fiscalYear, AccountingSubjectTreeResponse subjectTree,
        boolean initializeTemplates, boolean initializeRules) {
        scope.requireManualInitialization();
        if (frozen == null) {
            scope.rejectUnverifiedRetrySource();
            throw presetVersionConflict();
        }
        if (!ReportInitializationPlan.templateCodes(standard).equals(
            frozen.sources().stream().map(ReportInitializationPlan.Source::templateCode).toList())) {
            scope.rejectChangedRetrySource();
            throw presetVersionConflict();
        }
        var facts = checkedProvisioningSubjectFacts(scope.getTenantCode(), fiscalYear, subjectTree);
        if (facts.isEmpty()) throw unknownSubjectVersion();
        var reports = new ArrayList<ProvisionedReport>();
        for (var source : frozen.sources()) {
            var published = verifyFrozenManualInitializationSource(scope, source, initializeTemplates);
            String target = scope.getTenantCode() + "-" + source.templateCode();
            requireGeneratedTemplateCode(target);
            var current = enterpriseTemplateCurrentMapper.findCurrentTemplateForWrite(scope, target);
            ReportTemplateResponse copy;
            if (current == null) {
                // 规则自带目标模板编码。不能用新模板接管悬空规则，或把遗留明细拼入新副本。
                if (!initializeTemplates || enterpriseGenerationRuleMapper.findRuleForWrite(scope, target) != null
                    || !enterpriseTemplateCurrentMapper.findLinesForWrite(scope, target).isEmpty()) throw invalidTemplateReadback();
                var lines = normalizeLines(published.lines(), line -> normalizeSubjectMappings(facts, line));
                copy = createManualInitializationCopy(scope, published, target, subjectTree.versionCode(), lines);
            } else {
                copy = verifyManualInitializationCopy(scope, published, current, subjectTree.versionCode(), facts);
            }
            if (initializeRules) {
                var existingRule = enterpriseGenerationRuleMapper.findRuleForWrite(scope, target);
                if (existingRule == null) {
                    var audit = beginManualReportAudit(scope, "报表生成规则保存", "报表生成规则", target);
                    var expectedRule = defaultGenerationRule(copy);
                    enterpriseGenerationRuleMapper.insertRule(scope, expectedRule);
                    var writtenRule = requireSavedGenerationRule(scope, expectedRule);
                    audit.appendSuccess(auditJson(Map.of()), auditJson(writtenRule));
                } else {
                    requireExistingInitializationRule(copy, existingRule);
                }
            }
            // 仅补模板时不产生规则完成事实，即使企业已经单独维护过规则。
            reports.add(new ProvisionedReport(source.templateCode(), target, copy.currentVersion(), initializeRules ? target : null));
        }
        scope.requireManualInitialization();
        return List.copyOf(reports);
    }

    private PublishedPresetForCopy verifyFrozenManualInitializationSource(TenantTableRouteService.ReportWriteScope scope,
        ReportInitializationPlan.Source source, boolean initializeTemplates) {
        PublishedPresetForCopy published;
        ReportInitializationPlan.Source actual;
        try {
            // 新采用重读当前发布版；仅补规则时反读本企首版的真实来源。沿原受理算法核正文与复制配置。
            published = initializationPresetForManual(scope, source.templateCode(), initializeTemplates, true);
            requireInitializationPreset(source.templateCode(), published.template());
            actual = initializationSource(published.template(), published.version(), published.columns());
        } catch (BusinessException failure) {
            if (failure.code() == 2701 || failure.code() == 409102) scope.rejectUnverifiedRetrySource();
            throw failure;
        } catch (RuntimeException failure) {
            // 缺历史行、摘要损坏或读库失败均不能证明来源已变化，只对读来源阶段作此分类。
            scope.rejectUnverifiedRetrySource();
            throw failure;
        }
        if (!source.equals(actual)) {
            scope.rejectChangedRetrySource();
            throw presetVersionConflict();
        }
        return published;
    }

    private PublishedPresetForCopy initializationPresetForManual(TenantTableRouteService.ReportWriteScope scope,
        String code, boolean initializeTemplates, boolean frozenSelection) {
        if (initializeTemplates) {
            var source = requirePublishedPresetForCopy(scope, code, null, frozenSelection);
            SystemReportInitialDefinition.requireProvisioningLines(code, source.lines());
            return source;
        }

        // 模板已成功的企业只补其配套规则。发布方后来换版或停用，均不能改写企业已经采用的来源。
        String target = scope.getTenantCode() + "-" + code;
        var first = enterpriseTemplateVersionMapper.findFirstVersionForCopy(scope, target)
            .orElseThrow(ReportTemplateService::presetVersionConflict);
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, first);
        String originalVersion = ReportTemplateVersionIntegrity.parse(first.templateMetadataJson()).path("sourceVersion").textValue();
        if (originalVersion == null) throw presetVersionConflict();
        var version = systemTemplateVersionMapper.findVersionForEnterpriseCopy(scope, code, originalVersion)
            .orElseThrow(ReportTemplateService::presetVersionConflict);
        requireMatchingCopySource(first, version);
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.SYSTEM, version);
        if (!"SYSTEM_PUBLISH".equals(version.versionOrigin()) || version.subjectVersionCode().contains("{年度}")) {
            throw presetVersionConflict();
        }
        var preset = readReportJson(version.templateMetadataJson(), new TypeReference<ReportTemplateResponse>() {});
        if (!preset.accountingStandard().equals(reportStandardName(enterpriseTemplateCurrentMapper.accountingStandardForPresetCopy(scope)))) {
            throw presetVersionConflict();
        }
        var lines = readReportJson(version.linesJson(), new TypeReference<List<ReportTemplateLineResponse>>() {});
        var columns = readReportJson(version.visibleColumnsJson(), new TypeReference<List<String>>() {});
        if (lines.isEmpty()) throw presetVersionConflict();
        return new PublishedPresetForCopy(preset, version, lines, columns.isEmpty() ? defaultVisibleColumns(preset.reportType()) : columns);
    }

    private ReportTemplateResponse createManualInitializationCopy(TenantTableRouteService.ReportWriteScope scope,
        PublishedPresetForCopy published, String target, String subjectVersionCode, List<ReportTemplateLineResponse> lines) {
        var preset = published.template();
        var proposed = new ReportTemplateResponse(target, preset.templateName() + "（企业副本）", preset.accountingStandard(),
            preset.reportType(), ENTERPRISE_SOURCE, preset.templateCode(), true, false, lines.size(), DRAFT, subjectVersionCode);
        var audit = beginManualReportAudit(scope, "报表模板复制", "报表模板", target);
        var saved = persistEnterpriseTemplate(scope, proposed, lines, published.columns(), null, true, published.version());
        var actual = readSavedEnterpriseTemplate(scope, saved, lines, published.columns());
        var version = verifySavedEnterpriseTemplateVersion(scope, actual, lines, published.columns(), published.version());
        audit.appendSuccess(auditJson(publishedPresetCopyBefore(preset, published.version())), auditJson(templateAuditState(actual, version)));
        return actual;
    }

    private ReportTemplateResponse verifyManualInitializationCopy(TenantTableRouteService.ReportWriteScope scope,
        PublishedPresetForCopy published, EnterpriseReportTemplateCurrentRow row, String subjectVersionCode,
        Map<String, AccountingSubjectResponse> facts) {
        var copy = toEnterpriseListResponse(row);
        var preset = published.template();
        if (!copy.enabled() || !ENTERPRISE_SOURCE.equals(copy.source()) || !preset.templateCode().equals(copy.sourceTemplateCode())
            || !preset.accountingStandard().equals(copy.accountingStandard()) || !preset.reportType().equals(copy.reportType())
            || !subjectVersionCode.equals(copy.subjectVersionCode())) throw invalidTemplateReadback();
        // 首版证明采用来源，企业后续独立编辑的合法版本按当前正文和本年度科目核对。
        requireMatchingCopySource(scope, copy, published.version());
        var lines = reportLineResponses(enterpriseTemplateCurrentMapper.findLinesForWrite(scope, copy.templateCode()));
        requireTemplateLineCount(copy.lineCount(), lines);
        normalizeLines(lines, line -> normalizeSubjectMappings(facts, line));
        var version = enterpriseTemplateVersionMapper.readCompleteVersionForWrite(scope, copy.templateCode(), copy.currentVersion());
        if (!subjectVersionCode.equals(version.subjectVersionCode())) throw invalidTemplateReadback();
        ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, version);
        requireInitializationVersionMatchesCurrent(row, version, lines);
        return copy;
    }

    private void requireExistingInitializationRule(ReportTemplateResponse copy,
        EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow row) {
        // 企业可独立改名和调整期间顺序。核对实际四种期间、正式口径和自动方式，保留已维护的规则。
        var actual = toGenerationRuleResponse(row);
        var expected = toGenerationRuleResponse(defaultGenerationRule(copy));
        if (!actual.enabled() || !copy.templateCode().equals(actual.templateCode())
            || !copy.templateName().equals(actual.templateName()) || !copy.reportType().equals(actual.reportType())
            || !expected.trialBasis().equals(actual.trialBasis()) || !expected.generationMode().equals(actual.generationMode())
            || !Set.copyOf(expected.periodTypes()).equals(Set.copyOf(actual.periodTypes()))
            || !periodLabels(actual.periodTypes()).equals(actual.periodLabel())) throw invalidGenerationRule();
    }

    private TenantBusinessAuditWriter.Context beginManualReportAudit(TenantTableRouteService.ReportWriteScope scope,
        String action, String targetType, String templateCode) {
        return tenantBusinessAuditWriter.begin(reportRoutes.currentManualReportAudit(scope),
            new TenantBusinessAuditWriter.ActionFacts("10", action, targetType, templateCode, action));
    }

    private ReportInitializationPlan.Source initializationSource(ReportTemplateResponse preset,
        ReportTemplateVersionRow version, List<String> columns) {
        // 使用来源编码作为相对标识，企业副本的实际编码由创建事务的受控路由给出。
        return new ReportInitializationPlan.Source(preset.templateCode(), version.versionCode(), version.contentSha256(),
            initializationCopyConfigurationSha256(preset.templateCode(), preset.templateName() + "（企业副本）",
                preset.reportType(), columns));
    }

    private String initializationCopyConfigurationSha256(String sourceCode, String targetName, String reportType,
        List<String> columns) {
        var rule = defaultGenerationRule(sourceCode, targetName, reportType);
        var configuration = ReportTemplateVersionIntegrity.canonical(objectMapper.valueToTree(List.of(columns, rule)));
        return ReportTemplateVersionIntegrity.sha256Utf8(configuration.toString());
    }

    /**
     * 企业创建事务中的受控系统模板复制入口。创建事务尚未落生命周期围栏，
     * 因此必须使用当前事务绑定的 ProvisioningContext，并通过受控科目树只读入口
     * 取得模板绑定版本；普通报表入口继续使用企业生命周期守卫语义。
     */
    public ReportTemplateResponse copySystemPresetForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        String sourceTemplateCode
    ) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        if (reportRoutes != null) {
            requireProductionReportInfrastructure();
            return copySystemPresetForProvisioningWithFixedTables(provisioningContext, sourceTemplateCode);
        }
        return copySystemPresetInternal(tenantCode, sourceTemplateCode, provisioningContext);
    }

    private ReportTemplateResponse copySystemPresetForProvisioningWithFixedTables(
        TenantService.ProvisioningContext provisioningContext, String sourceTemplateCode
    ) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        if (sourceTemplateCode == null || sourceTemplateCode.isBlank()) {
            throw new BusinessException(2701, "系统预置报表模板不存在或未启用", HttpStatus.NOT_FOUND);
        }
        var scope = reportRoutes.currentReportInitialization(provisioningContext, sourceTemplateCode);
        boolean auditDeferred = false;
        try {
            SystemReportTemplateCurrentRow sourceRow = systemTemplateCurrentMapper
                .findCurrentForInitialization(scope, sourceTemplateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在或未启用", HttpStatus.NOT_FOUND));
            ReportTemplateResponse preset = requireInitializationPreset(sourceTemplateCode, sourceRow);
            ReportTemplateVersionRow sourceVersion = systemTemplateVersionMapper
                .findVersionForInitialization(scope, sourceTemplateCode, sourceRow.currentVersion())
                .orElseThrow(() -> new TenantLifecycleFenceException("系统预置报表模板发布版本缺失或未对应"));
            List<ReportTemplateLineResponse> sourceLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForInitialization(scope, sourceTemplateCode));
            requireTemplateLineCount(preset.lineCount(), sourceLines);
            SystemReportInitialDefinition.requireProvisioningLines(sourceTemplateCode, sourceLines);
            List<String> columns = checkedPublishedPresetConfiguration(sourceRow, sourceVersion, sourceLines);
            var frozen = provisioningContext.getFrozenReportInitializationPlan();
            if (frozen == null || !frozen.sources().contains(initializationSource(preset, sourceVersion, columns))) {
                throw new BusinessException(409104, "系统报表模板或生成规则与企业创建预留不一致", HttpStatus.CONFLICT);
            }

            int frozenYear = provisioningContext.getFrozenBusinessYear();
            var subjectTree = subjectService.treeForProvisioning(provisioningContext, frozenYear);
            Map<String, AccountingSubjectResponse> subjectFacts = checkedProvisioningSubjectFacts(
                tenantCode, frozenYear, subjectTree);
            String subjectVersionCode = subjectTree.versionCode();
            List<ReportTemplateLineResponse> copiedLines = normalizeLines(sourceLines,
                line -> normalizeSubjectMappings(subjectFacts, line));

            String targetTemplateCode = scope.getTargetTemplateCode();
            EnterpriseReportTemplateCurrentRow existingRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForInitialization(scope, targetTemplateCode);
            if (existingRow != null) {
                ReportTemplateResponse current = toEnterpriseListResponse(existingRow);
                if (!ENTERPRISE_SOURCE.equals(current.source())
                    || !sourceTemplateCode.equals(current.sourceTemplateCode())) {
                    throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
                }
                var first = enterpriseTemplateVersionMapper.findVersionsForInitialization(scope, targetTemplateCode)
                    .stream().filter(row -> "v1".equals(row.versionCode())).findFirst().orElse(null);
                requireMatchingCopySource(first, sourceVersion);
                var rule = enterpriseGenerationRuleMapper.findRuleForInitialization(scope, targetTemplateCode);
                if (!sameInitializationReadbackRecord(defaultGenerationRule(current), rule)) {
                    throw new TenantLifecycleFenceException("企业初始化报表生成规则与所选配置不一致");
                }
                if (!subjectVersionCode.equals(current.subjectVersionCode())) {
                    String updatedAt = Instant.now().toString();
                    ReportTemplateResponse migrated = new ReportTemplateResponse(current.templateCode(),
                        current.templateName(), current.accountingStandard(), current.reportType(), current.source(),
                        current.sourceTemplateCode(), current.enabled(), false, current.lineCount(),
                        current.publishStatus(), subjectVersionCode, current.currentVersion(), Instant.parse(updatedAt));
                    EnterpriseReportTemplateCurrentRow updatedRow = new EnterpriseReportTemplateCurrentRow(
                        existingRow.templateCode(), existingRow.templateName(), existingRow.accountingStandard(),
                        existingRow.reportType(), existingRow.source(), existingRow.sourceTemplateCode(),
                        existingRow.enabled(), existingRow.lineCount(), existingRow.publishStatus(), subjectVersionCode,
                        existingRow.currentVersion(), existingRow.visibleColumnsJson(), updatedAt);
                    if (enterpriseTemplateCurrentMapper.updateCurrentForInitialization(scope, updatedRow) != 1) {
                        throw new IllegalStateException("企业初始化报表模板科目版本对齐结果不符合约束");
                    }
                    requireCompleteInitializationTemplateReadback(scope, updatedRow, null, null, null);
                    tenantBusinessAuditWriter.appendReportTemplateInitializationSuccess(scope,
                        new TenantTableRouteService.ReportInitializationAuditFacts("报表模板科目版本迁移",
                            targetTemplateCode, "科目版本由" + current.subjectVersionCode() + "迁移至" + subjectVersionCode,
                            auditJson(current.subjectVersionCode()), auditJson(subjectVersionCode)));
                    auditDeferred = true;
                    scope.requireAuditPrepared();
                    return migrated;
                }
                return current;
            }

            ReportTemplateResponse proposed = new ReportTemplateResponse(targetTemplateCode,
                preset.templateName() + "（企业副本）", preset.accountingStandard(), preset.reportType(),
                ENTERPRISE_SOURCE, sourceTemplateCode, true, false, copiedLines.size(), DRAFT, subjectVersionCode);
            String updatedAt = Instant.now().toString();
            String versionCode = "v1";
            ReportTemplateResponse saved = new ReportTemplateResponse(proposed.templateCode(), proposed.templateName(),
                proposed.accountingStandard(), proposed.reportType(), proposed.source(), proposed.sourceTemplateCode(),
                proposed.enabled(), false, copiedLines.size(), proposed.publishStatus(), subjectVersionCode,
                versionCode, Instant.parse(updatedAt));
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseCurrentRow(saved, columns, updatedAt);
            if (enterpriseTemplateCurrentMapper.insertCurrentForInitialization(scope, currentRow) != 1) {
                throw new IllegalStateException("企业初始化报表模板当前行写入结果不符合约束");
            }
            for (ReportTemplateLineResponse line : copiedLines) {
                if (enterpriseTemplateCurrentMapper.insertLineForInitialization(scope,
                    enterpriseLineRow(targetTemplateCode, line)) != 1) {
                    throw new IllegalStateException("企业初始化报表模板项目行写入结果不符合约束");
                }
            }
            ReportTemplateVersionRow version = completeVersionRow(saved, copiedLines, columns, versionCode,
                updatedAt, "BUSINESS_SAVE", "首次形成配置版本", sourceVersion);
            if (enterpriseTemplateVersionMapper.appendForInitialization(scope, version) != 1) {
                throw new IllegalStateException("企业初始化报表模板完整版本追加结果不符合约束");
            }
            var savedRule = ensureGenerationRulesForInitialization(scope, saved);
            requireCompleteInitializationTemplateReadback(scope, currentRow, copiedLines, version, savedRule);
            tenantBusinessAuditWriter.appendReportTemplateInitializationSuccess(scope,
                new TenantTableRouteService.ReportInitializationAuditFacts("报表模板复制", targetTemplateCode,
                    "来源模板：" + sourceTemplateCode, auditJson(publishedPresetCopyBefore(preset, sourceVersion)),
                    auditJson(saved)));
            auditDeferred = true;
            scope.requireAuditPrepared();
            return saved;
        } finally {
            if (!auditDeferred) scope.close();
        }
    }

    private ReportTemplateResponse copySystemPresetInternal(
        String tenantCode,
        String sourceTemplateCode,
        TenantService.ProvisioningContext provisioningContext
    ) {
        ReportTemplateResponse preset = provisioningContext == null
            ? requirePublicPresetForWrite(tenantCode, sourceTemplateCode)
            : requireEnterpriseVisiblePreset(sourceTemplateCode);
        String enterpriseCode = tenantCode + "-" + preset.templateCode();
        return repository.findEnterpriseTemplate(tenantCode, enterpriseCode)
            .map(template -> provisioningContext == null
                ? alignEnterpriseSubjectVersion(tenantCode, template)
                : alignEnterpriseSubjectVersionForProvisioning(provisioningContext, template))
            .orElseGet(() -> {
                ReportTemplateResponse copy = repository.saveEnterpriseTemplate(
                    tenantCode,
                    provisioningContext == null
                        ? enterpriseCopy(tenantCode, preset, enterpriseCode, true)
                        : enterpriseCopyForProvisioning(provisioningContext, preset, enterpriseCode, true)
                );
                List<ReportTemplateLineResponse> copiedLines = repository.templateLines(tenantCode, preset.templateCode());
                repository.saveTemplateLines(tenantCode, enterpriseCode, copiedLines);
                repository.saveTemplateVisibleColumns(tenantCode, enterpriseCode, visibleColumns(tenantCode, preset));
                savePublishedVersion(tenantCode, copy, copiedLines);
                ensureGenerationRules(tenantCode, copy);
                auditService.record(tenantCode, "报表模板复制", "报表模板", enterpriseCode, preset.templateCode(), copy);
                return copy;
            });
    }

    /** 仅供企业创建事务统计已实际写入的报表模板，不触发普通入口的科目版本对齐。 */
    public int countTemplatesForProvisioning(TenantService.ProvisioningContext provisioningContext) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        if (reportRoutes != null) {
            requireProductionReportInfrastructure();
            try (var scope = reportRoutes.currentReportInitializationRead(provisioningContext)) {
                return enterpriseTemplateCurrentMapper.findCurrentTemplatesForInitializationRead(scope).size();
            }
        }
        return repository.enterpriseTemplates(tenantCode).size();
    }

    /** 仅统计已实际写入的规范化 MULTI 生成规则，不以预期数量代替仓储事实。 */
    public int countGenerationRulesForProvisioning(TenantService.ProvisioningContext provisioningContext) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        if (reportRoutes != null) {
            requireProductionReportInfrastructure();
            try (var scope = reportRoutes.currentReportInitializationRead(provisioningContext)) {
                return Math.toIntExact(enterpriseGenerationRuleMapper.findRulesForInitializationRead(scope).stream()
                    .map(this::toGenerationRuleResponse)
                    .filter(rule -> "MULTI".equals(rule.periodType()))
                    .count());
            }
        }
        return (int) repository.generationRules(tenantCode).stream()
            .filter(rule -> "MULTI".equals(rule.periodType()))
            .count();
    }

    public record ProvisionedReport(String sourceTemplateCode, String templateCode, String versionCode,
        String ruleTemplateCode) { }

    /**
     * 校验企业创建事务实际生成的报表方案包，防止只依赖预期数量而启用半成品企业。
     */
    public List<ProvisionedReport> verifyProvisioningPackage(
        TenantService.ProvisioningContext provisioningContext,
        List<String> sourceTemplateCodes
    ) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        if (reportRoutes != null) {
            requireProductionReportInfrastructure();
            return verifyProvisioningPackageWithFixedTables(provisioningContext, sourceTemplateCodes);
        }
        List<String> expectedCodes = sourceTemplateCodes == null ? List.of() : sourceTemplateCodes.stream()
            .filter(code -> code != null && !code.isBlank())
            .map(code -> tenantCode + "-" + code.trim())
            .distinct()
            .toList();
        List<ReportTemplateResponse> templates = repository.enterpriseTemplates(tenantCode);
        Set<String> actualCodes = templates.stream().map(ReportTemplateResponse::templateCode).collect(java.util.stream.Collectors.toSet());
        if (actualCodes.size() != expectedCodes.size() || !actualCodes.containsAll(expectedCodes)) {
            throw new TenantLifecycleFenceException(
                "企业初始化报表模板不完整：实际 " + actualCodes.size() + "/" + expectedCodes.size()
            );
        }
        List<ProvisionedReport> copies = new ArrayList<>();
        for (String templateCode : expectedCodes) {
            ReportTemplateResponse template = repository.findEnterpriseTemplate(tenantCode, templateCode)
                .orElseThrow(() -> new TenantLifecycleFenceException("企业初始化报表模板缺失：" + templateCode));
            List<ReportTemplateLineResponse> lines = repository.templateLines(tenantCode, templateCode);
            if (lines.isEmpty() || lines.size() != template.lineCount()) {
                throw new TenantLifecycleFenceException("企业初始化报表模板行配置缺失：" + templateCode);
            }
            String versionCode = template.currentVersion();
            if (versionCode == null || repository.templateVersions(tenantCode, templateCode).stream()
                .noneMatch(version -> versionCode.equals(version.versionCode()))) {
                throw new TenantLifecycleFenceException("企业初始化报表模板版本缺失：" + templateCode);
            }
            ReportGenerationRuleResponse rule = repository.findGenerationRule(tenantCode, templateCode, "MULTI")
                .orElseThrow(() -> new TenantLifecycleFenceException("企业初始化报表生成规则缺失：" + templateCode));
            if (!rule.enabled()) {
                throw new TenantLifecycleFenceException("企业初始化报表生成规则未启用：" + templateCode);
            }
            if (!template.enabled()) {
                throw new TenantLifecycleFenceException("企业初始化报表模板未启用：" + templateCode);
            }
            copies.add(new ProvisionedReport(template.sourceTemplateCode(), template.templateCode(), versionCode,
                rule.templateCode()));
        }
        return List.copyOf(copies);
    }

    private List<ProvisionedReport> verifyProvisioningPackageWithFixedTables(
        TenantService.ProvisioningContext provisioningContext, List<String> sourceTemplateCodes
    ) {
        String tenantCode = requireProvisioningTenant(provisioningContext);
        var sources = provisioningContext.getFrozenReportInitializationPlan().sources();
        if (!sources.stream().map(ReportInitializationPlan.Source::templateCode).toList().equals(sourceTemplateCodes)) {
            throw new TenantLifecycleFenceException("企业初始化报表来源模板清单与原预留不一致");
        }
        Map<String, ReportInitializationPlan.Source> expected = new LinkedHashMap<>();
        for (var source : sources) {
            String targetCode = tenantCode + "-" + source.templateCode();
            try { requireGeneratedTemplateCode(targetCode); }
            catch (RuntimeException failure) { throw new TenantLifecycleFenceException("企业初始化报表目标模板编码无效"); }
            expected.put(targetCode, source);
        }
        Set<String> expectedCodes = expected.keySet();

        try (var scope = reportRoutes.currentReportInitializationRead(provisioningContext)) {
            List<EnterpriseReportTemplateCurrentRow> currentRows =
                enterpriseTemplateCurrentMapper.findCurrentTemplatesForInitializationRead(scope);
            Set<String> actualCodes = currentRows.stream().map(EnterpriseReportTemplateCurrentRow::templateCode)
                .collect(java.util.stream.Collectors.toSet());
            if (actualCodes.size() != currentRows.size() || !actualCodes.equals(expectedCodes)) {
                throw new TenantLifecycleFenceException(
                    "企业初始化报表模板集合不完整：实际 " + actualCodes.size() + "/" + expectedCodes.size());
            }

            List<EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow> ruleRows =
                enterpriseGenerationRuleMapper.findRulesForInitializationRead(scope);
            Map<String, EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow> rules = new LinkedHashMap<>();
            for (var rule : ruleRows) {
                if (rules.putIfAbsent(rule.templateCode(), rule) != null) {
                    throw new TenantLifecycleFenceException("企业初始化报表生成规则重复");
                }
            }
            if (!rules.keySet().equals(expectedCodes)) {
                throw new TenantLifecycleFenceException(
                    "企业初始化报表生成规则集合不完整：实际 " + rules.size() + "/" + expectedCodes.size());
            }

            List<ProvisionedReport> copies = new ArrayList<>(expected.size());
            for (var entry : expected.entrySet()) {
                String targetCode = entry.getKey();
                var source = entry.getValue();
                EnterpriseReportTemplateCurrentRow row = enterpriseTemplateCurrentMapper
                    .findCurrentTemplateForInitialization(scope, targetCode);
                if (row == null || row.enabled() != 1 || !ENTERPRISE_SOURCE.equals(row.source())
                    || !source.templateCode().equals(row.sourceTemplateCode())
                    || row.currentVersion() == null || row.currentVersion().isBlank()) {
                    throw new TenantLifecycleFenceException("企业初始化报表模板未启用或绑定缺失：" + targetCode);
                }
                List<ReportTemplateLineResponse> lines = reportLineResponses(
                    enterpriseTemplateCurrentMapper.findLinesForInitialization(scope, targetCode));
                if (lines.isEmpty() || lines.size() != row.lineCount()) {
                    throw new TenantLifecycleFenceException("企业初始化报表模板行配置缺失：" + targetCode);
                }
                List<ReportTemplateVersionRow> versions =
                    enterpriseTemplateVersionMapper.findVersionsForInitialization(scope, targetCode);
                ReportTemplateVersionRow currentVersion = versions.stream()
                    .filter(version -> row.currentVersion().equals(version.versionCode()))
                    .findFirst()
                    .orElseThrow(() -> new TenantLifecycleFenceException("企业初始化报表模板当前版本缺失：" + targetCode));
                for (ReportTemplateVersionRow version : versions) {
                    ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, version);
                }
                requireInitializationVersionMatchesCurrent(row, currentVersion, lines);
                var first = versions.stream().filter(version -> "v1".equals(version.versionCode())).findFirst().orElse(null);
                requireMatchingCopySource(first, source.templateCode(), source.versionCode(), source.contentSha256());

                var rule = rules.get(targetCode);
                var expectedRule = defaultGenerationRule(targetCode, row.templateName(), row.reportType());
                if (!sameInitializationReadbackRecord(expectedRule, rule)) {
                    throw new TenantLifecycleFenceException("企业初始化报表生成规则未启用或不匹配：" + targetCode);
                }
                List<String> columns = readReportJson(row.visibleColumnsJson(), new TypeReference<List<String>>() {});
                if (columns == null || !source.copyConfigurationSha256().equals(initializationCopyConfigurationSha256(
                    source.templateCode(), row.templateName(), row.reportType(), columns))) {
                    throw new TenantLifecycleFenceException("企业初始化报表副本配置与原预留不一致：" + targetCode);
                }
                copies.add(new ProvisionedReport(row.sourceTemplateCode(), row.templateCode(),
                    currentVersion.versionCode(), rule.templateCode()));
            }
            return List.copyOf(copies);
        }
    }

    private record PublishedPresetForCopy(ReportTemplateResponse template, ReportTemplateVersionRow version,
        List<ReportTemplateLineResponse> lines, List<String> columns) { }

    private static BusinessException presetVersionConflict() {
        return new BusinessException(409102, "预置模板来源版本无法确认或已变化，请重新选择当前发布版", HttpStatus.CONFLICT);
    }

    private void requireMatchingCopySource(TenantTableRouteService.ReportWriteScope scope,
        ReportTemplateResponse copy, ReportTemplateVersionRow source) {
        var first = enterpriseTemplateVersionMapper.findFirstVersionForCopy(scope, copy.templateCode()).orElse(null);
        requireMatchingCopySource(first, source);
    }

    private void requireMatchingCopySource(ReportTemplateVersionRow first, ReportTemplateVersionRow source) {
        requireMatchingCopySource(first, source.templateCode(), source.versionCode(), source.contentSha256());
    }

    private void requireMatchingCopySource(ReportTemplateVersionRow first, String sourceTemplateCode,
        String sourceVersionCode, String sourceContentSha256) {
        if (first != null && "COMPLETE".equals(first.configurationState()) && "BUSINESS_SAVE".equals(first.versionOrigin())) {
            ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, first);
            var metadata = ReportTemplateVersionIntegrity.parse(first.templateMetadataJson());
            if (textFieldEquals(metadata, "source", ENTERPRISE_SOURCE)
                && textFieldEquals(metadata, "sourceTemplateCode", sourceTemplateCode)
                && textFieldEquals(metadata, "sourceVersion", sourceVersionCode)
                && textFieldEquals(metadata, "sourceContentSha256", sourceContentSha256)) return;
        }
        throw new BusinessException(409102, "已有副本无法证明来自所选版本，请从当前预置新建独立副本", HttpStatus.CONFLICT);
    }

    private PublishedPresetForCopy requirePublishedPresetForCopy(TenantTableRouteService.ReportWriteScope scope,
        String sourceTemplateCode, String expectedSourceVersion) {
        return requirePublishedPresetForCopy(scope, sourceTemplateCode, expectedSourceVersion, false);
    }

    private PublishedPresetForCopy requirePublishedPresetForCopy(TenantTableRouteService.ReportWriteScope scope,
        String sourceTemplateCode, String expectedSourceVersion, boolean frozenInitialization) {
        var current = systemTemplateCurrentMapper.findCurrentForWrite(scope, sourceTemplateCode, true)
            .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在或未启用", HttpStatus.NOT_FOUND));
        var preset = toSystemListResponse(current);
        if (!isEnterpriseVisiblePreset(preset)) {
            if (frozenInitialization && (!preset.enabled() || DRAFT.equals(preset.publishStatus()))) {
                scope.rejectChangedRetrySource();
            }
            throw new BusinessException(2701, "系统预置报表模板不存在或未启用", HttpStatus.NOT_FOUND);
        }
        if (current.currentVersion() == null || current.currentVersion().isBlank()) {
            throw new TenantLifecycleFenceException("系统预置报表模板发布版本缺失或未对应");
        }
        if (expectedSourceVersion != null && !expectedSourceVersion.equals(current.currentVersion())) {
            throw presetVersionConflict();
        }
        String reportStandard = reportStandardName(enterpriseTemplateCurrentMapper.accountingStandardForPresetCopy(scope));
        if (!reportStandard.equals(preset.accountingStandard())) {
            throw new BusinessException(2701, "系统预置报表模板不适用于本企业会计准则", HttpStatus.NOT_FOUND);
        }
        var version = systemTemplateVersionMapper.findVersionForEnterpriseCopy(scope, sourceTemplateCode, current.currentVersion())
            .orElseThrow(() -> new TenantLifecycleFenceException("系统预置报表模板发布版本缺失或未对应"));
        var lines = systemReportLineResponses(systemTemplateCurrentMapper.findLinesForWrite(scope, sourceTemplateCode));
        requireTemplateLineCount(preset.lineCount(), lines);
        var columns = checkedPublishedPresetConfiguration(current, version, lines);
        return new PublishedPresetForCopy(preset, version, lines, columns);
    }

    private static String reportStandardName(String tenantStandard) {
        if ("enterprise".equals(tenantStandard)) return "一般企业会计准则";
        if ("small".equals(tenantStandard)) return "小企业会计准则";
        throw new TenantLifecycleFenceException("无法核实报表模板目标企业的会计准则");
    }

    private List<ReportTemplateLineResponse> compatiblePresetLines(TenantTableRouteService.ReportWriteScope scope,
        String targetVersion, List<ReportTemplateLineResponse> sourceLines, ReportTemplateDraftRequest draft) {
        var facts = enterpriseTemplateSubjectFacts(scope, scope.getTenantCode(), targetVersion, false);
        if (facts.isEmpty()) throw unknownSubjectVersion();
        var source = normalizeLines(sourceLines, line -> normalizeSubjectMappings(facts, line));
        if (draft == null || draft.lines() == null || draft.lines().isEmpty()) return source;
        var candidate = normalizeLines(draft.lines(), line -> normalizeSubjectMappings(facts, line));
        requireFixedLineDefinitionsPreserved(source, candidate);
        return candidate;
    }

    private List<String> checkedPublishedPresetConfiguration(SystemReportTemplateCurrentRow current,
        ReportTemplateVersionRow version, List<ReportTemplateLineResponse> lines) {
        try {
            ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.SYSTEM, version);
            if (!"SYSTEM_PUBLISH".equals(version.versionOrigin())
                || !"COMPLETE".equals(version.configurationState())
                || lines.isEmpty()
                || !current.templateCode().equals(version.templateCode())
                || !current.currentVersion().equals(version.versionCode())
                || !Objects.equals(current.subjectVersionCode(), version.subjectVersionCode())) {
                throw new TenantLifecycleFenceException("系统预置报表模板发布版本未对应");
            }
            JsonNode metadata = ReportTemplateVersionIntegrity.parse(version.templateMetadataJson());
            if (!textFieldEquals(metadata, "templateCode", current.templateCode())
                || !textFieldEquals(metadata, "templateName", current.templateName())
                || !textFieldEquals(metadata, "accountingStandard", current.accountingStandard())
                || !textFieldEquals(metadata, "reportType", current.reportType())
                || !textFieldEquals(metadata, "source", current.source())
                || !nullableTextFieldEquals(metadata, "sourceTemplateCode", current.sourceTemplateCode())
                || !metadata.has("enabled") || metadata.get("enabled").asBoolean() != (current.enabled() == 1)
                || !metadata.has("systemPreset") || !metadata.get("systemPreset").asBoolean()
                || !metadata.has("lineCount") || metadata.get("lineCount").asInt(-1) != lines.size()
                || !textFieldEquals(metadata, "publishStatus", current.publishStatus())
                || !textFieldEquals(metadata, "subjectVersionCode", current.subjectVersionCode())
                || !textFieldEquals(metadata, "currentVersion", current.currentVersion())) {
                throw new TenantLifecycleFenceException("系统预置报表模板当前配置与发布版本不一致");
            }
            List<ReportTemplateLineResponse> versionLines = readReportJson(version.linesJson(),
                new TypeReference<List<ReportTemplateLineResponse>>() {});
            List<String> versionColumns = readReportJson(version.visibleColumnsJson(), new TypeReference<List<String>>() {});
            List<String> currentColumns = readReportJson(current.visibleColumnsJson(), new TypeReference<List<String>>() {});
            if (versionLines == null || !versionLines.equals(lines) || versionColumns == null
                || !(currentColumns == null ? List.<String>of() : currentColumns).equals(versionColumns)) {
                throw new TenantLifecycleFenceException("系统预置报表模板行或列设置与发布版本不一致");
            }
            return versionColumns.isEmpty() ? defaultVisibleColumns(current.reportType()) : versionColumns;
        } catch (TenantLifecycleFenceException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new TenantLifecycleFenceException("系统预置报表模板完整发布配置不可核实");
        }
    }

    private Map<String, AccountingSubjectResponse> checkedProvisioningSubjectFacts(
        String tenantCode, int year, com.fms.subject.AccountingSubjectTreeResponse tree
    ) {
        if (tree == null || !tenantCode.equals(tree.tenantCode()) || tree.year() != year
            || tree.versionCode() == null || tree.versionCode().isBlank() || tree.versionCode().contains("{年度}")
            || tree.subjects() == null) throw unknownSubjectVersion();
        Map<String, AccountingSubjectResponse> facts = new LinkedHashMap<>();
        for (AccountingSubjectResponse subject : tree.subjects()) {
            if (subject == null || !tenantCode.equals(subject.tenantCode()) || subject.year() != year
                || !tree.versionCode().equals(subject.versionCode()) || subject.subjectCode() == null
                || subject.subjectCode().isBlank() || subject.subjectCode().codePointCount(0, subject.subjectCode().length()) > 64
                || subject.subjectName() == null || subject.category() == null || subject.direction() == null
                || subject.level() < 1 || subject.level() > 4
                || facts.putIfAbsent(subject.subjectCode(), subject) != null) throw unknownSubjectVersion();
        }
        return Map.copyOf(facts);
    }

    private void requireInitializationVersionMatchesCurrent(EnterpriseReportTemplateCurrentRow current,
        ReportTemplateVersionRow version, List<ReportTemplateLineResponse> currentLines) {
        try {
            JsonNode metadata = ReportTemplateVersionIntegrity.parse(version.templateMetadataJson());
            List<ReportTemplateLineResponse> versionLines = readReportJson(version.linesJson(),
                new TypeReference<List<ReportTemplateLineResponse>>() {});
            List<String> versionColumns = readReportJson(version.visibleColumnsJson(), new TypeReference<List<String>>() {});
            List<String> currentColumns = visibleColumns(current.reportType(), current.visibleColumnsJson());
            if (!textFieldEquals(metadata, "templateCode", current.templateCode())
                || !textFieldEquals(metadata, "templateName", current.templateName())
                || !textFieldEquals(metadata, "accountingStandard", current.accountingStandard())
                || !textFieldEquals(metadata, "reportType", current.reportType())
                || !textFieldEquals(metadata, "source", current.source())
                || !nullableTextFieldEquals(metadata, "sourceTemplateCode", current.sourceTemplateCode())
                || !metadata.has("enabled") || metadata.get("enabled").asBoolean() != (current.enabled() == 1)
                || !metadata.has("systemPreset") || metadata.get("systemPreset").asBoolean()
                || !metadata.has("lineCount") || metadata.get("lineCount").asInt(-1) != current.lineCount()
                || !textFieldEquals(metadata, "publishStatus", current.publishStatus())
                || !textFieldEquals(metadata, "currentVersion", current.currentVersion())
                || versionLines == null || !versionLines.equals(currentLines)
                || versionColumns == null || !versionColumns.equals(currentColumns)) {
                throw new TenantLifecycleFenceException("企业初始化报表模板当前配置与完整版本不一致：" + current.templateCode());
            }
        } catch (TenantLifecycleFenceException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw new TenantLifecycleFenceException("企业初始化报表模板完整版本不可核实");
        }
    }

    private EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow ensureGenerationRulesForInitialization(
        TenantTableRouteService.ReportInitializationScope scope, ReportTemplateResponse template
    ) {
        var existing = enterpriseGenerationRuleMapper.findRuleForInitialization(scope, template.templateCode());
        var row = defaultGenerationRule(template);
        if (existing != null) {
            if (!sameInitializationReadbackRecord(row, existing)) {
                throw new TenantLifecycleFenceException("企业初始化报表生成规则与所选配置不一致");
            }
            return existing;
        }
        if (enterpriseGenerationRuleMapper.insertRuleForInitialization(scope, row) != 1) {
            throw new IllegalStateException("企业初始化报表生成规则写入结果不符合约束");
        }
        return row;
    }

    private void requireCompleteInitializationTemplateReadback(
        TenantTableRouteService.ReportInitializationScope scope,
        EnterpriseReportTemplateCurrentRow expectedCurrent,
        List<ReportTemplateLineResponse> expectedLines,
        ReportTemplateVersionRow expectedVersion,
        EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow expectedRule
    ) {
        String templateCode = scope.getTargetTemplateCode();
        EnterpriseReportTemplateCurrentRow current = enterpriseTemplateCurrentMapper
            .findCurrentTemplateForInitialization(scope, templateCode);
        if (current == null || (expectedCurrent != null
            && !sameInitializationReadbackRecord(expectedCurrent, current))) {
            throw new TenantLifecycleFenceException("企业初始化报表模板当前配置回读不完整：" + templateCode);
        }
        scope.recordSuccessfulTemplateReadback(templateCode, "report_template");
        List<EnterpriseReportTemplateLineRow> lineRows = enterpriseTemplateCurrentMapper
            .findLinesForInitialization(scope, templateCode);
        List<ReportTemplateLineResponse> lines = reportLineResponses(lineRows);
        if (lines.isEmpty() || lines.size() != current.lineCount()
            || (expectedLines != null && !expectedLines.equals(lines))) {
            throw new TenantLifecycleFenceException("企业初始化报表模板项目行回读不完整：" + templateCode);
        }
        scope.recordSuccessfulTemplateReadback(templateCode, "report_template_line");
        List<ReportTemplateVersionRow> versions = enterpriseTemplateVersionMapper
            .findVersionsForInitialization(scope, templateCode);
        if (versions.isEmpty()) {
            throw new TenantLifecycleFenceException("企业初始化报表模板完整版本回读缺失：" + templateCode);
        }
        for (ReportTemplateVersionRow version : versions) {
            ReportTemplateVersionIntegrity.requireComplete(ReportTemplateVersionIntegrity.Scope.ENTERPRISE, version);
        }
        ReportTemplateVersionRow currentVersion = versions.stream()
            .filter(version -> java.util.Objects.equals(current.currentVersion(), version.versionCode()))
            .findFirst()
            .orElseThrow(() -> new TenantLifecycleFenceException("企业初始化报表模板当前版本回读缺失：" + templateCode));
        if (expectedVersion != null && (versions.size() != 1
            || !sameInitializationReadbackRecord(expectedVersion, currentVersion))) {
            throw new TenantLifecycleFenceException("企业初始化报表模板新建完整版本回读不一致：" + templateCode);
        }
        requireInitializationVersionMatchesCurrent(current, currentVersion, lines);
        scope.recordSuccessfulTemplateReadback(templateCode, "report_template_version");
        var rule = enterpriseGenerationRuleMapper.findRuleForInitialization(scope, templateCode);
        if (rule == null || !templateCode.equals(rule.templateCode()) || rule.enabled() != 1
            || !current.reportType().equals(rule.reportType())
            || (expectedRule != null && !sameInitializationReadbackRecord(expectedRule, rule))) {
            throw new TenantLifecycleFenceException("企业初始化报表模板生成规则回读不完整：" + templateCode);
        }
        scope.recordSuccessfulTemplateReadback(templateCode, "report_generation_rule");
        scope.recordCompleteTemplateReadback(templateCode);
    }

    private boolean sameInitializationReadbackRecord(Object expected, Object actual) {
        if (expected == null || actual == null) return expected == actual;
        if (expected instanceof EnterpriseReportTemplateCurrentRow expectedCurrent
            && actual instanceof EnterpriseReportTemplateCurrentRow actualCurrent) {
            return initializationJsonFieldsMatch(
                new String[] { expectedCurrent.visibleColumnsJson() },
                new String[] { actualCurrent.visibleColumnsJson() })
                && expectedCurrent.equals(new EnterpriseReportTemplateCurrentRow(actualCurrent.templateCode(),
                    actualCurrent.templateName(), actualCurrent.accountingStandard(), actualCurrent.reportType(),
                    actualCurrent.source(), actualCurrent.sourceTemplateCode(), actualCurrent.enabled(),
                    actualCurrent.lineCount(), actualCurrent.publishStatus(), actualCurrent.subjectVersionCode(),
                    actualCurrent.currentVersion(), expectedCurrent.visibleColumnsJson(),
                    actualCurrent.originalUpdatedAtIso()));
        }
        if (expected instanceof ReportTemplateVersionRow expectedVersion
            && actual instanceof ReportTemplateVersionRow actualVersion) {
            return initializationJsonFieldsMatch(
                new String[] { expectedVersion.missingFieldsJson(), expectedVersion.templateMetadataJson(),
                    expectedVersion.linesJson(), expectedVersion.visibleColumnsJson() },
                new String[] { actualVersion.missingFieldsJson(), actualVersion.templateMetadataJson(),
                    actualVersion.linesJson(), actualVersion.visibleColumnsJson() })
                && expectedVersion.equals(new ReportTemplateVersionRow(actualVersion.templateCode(),
                    actualVersion.versionCode(), actualVersion.configurationState(), actualVersion.versionOrigin(),
                    expectedVersion.missingFieldsJson(), actualVersion.originalPayloadJson(),
                    actualVersion.originalPayloadSha256(), expectedVersion.templateMetadataJson(),
                    expectedVersion.linesJson(), expectedVersion.visibleColumnsJson(),
                    actualVersion.subjectVersionCode(), actualVersion.originalPublishedAtIso(),
                    actualVersion.reason(), actualVersion.operatorName(), actualVersion.changeSummary(),
                    actualVersion.contentSha256()));
        }
        if (expected instanceof EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow expectedRule
            && actual instanceof EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow actualRule) {
            return initializationJsonFieldsMatch(
                new String[] { expectedRule.periodTypesJson() }, new String[] { actualRule.periodTypesJson() })
                && expectedRule.equals(new EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow(
                    actualRule.templateCode(), actualRule.ruleName(), actualRule.templateName(),
                    actualRule.reportType(), expectedRule.periodTypesJson(), actualRule.periodLabel(),
                    actualRule.trialBasis(), actualRule.generationMode(), actualRule.enabled()));
        }
        return false;
    }

    private boolean initializationJsonFieldsMatch(String[] expected, String[] actual) {
        if (expected == null || actual == null || expected.length != actual.length) return false;
        for (int index = 0; index < expected.length; index++) {
            String expectedJson = expected[index];
            String actualJson = actual[index];
            if (expectedJson == null || actualJson == null) {
                if (expectedJson != actualJson) return false;
            } else {
                try {
                    if (!ReportTemplateVersionIntegrity.canonical(
                            ReportTemplateVersionIntegrity.parse(expectedJson)).equals(
                                ReportTemplateVersionIntegrity.canonical(
                                    ReportTemplateVersionIntegrity.parse(actualJson)))) {
                        return false;
                    }
                } catch (IllegalArgumentException malformedJson) {
                    return false;
                }
            }
        }
        return true;
    }

    private boolean textFieldEquals(JsonNode object, String name, String expected) {
        JsonNode value = object == null ? null : object.get(name);
        return expected != null && value != null && value.isTextual() && expected.equals(value.textValue());
    }

    private boolean nullableTextFieldEquals(JsonNode object, String name, String expected) {
        JsonNode value = object == null ? null : object.get(name);
        if (expected == null) return value == null || value.isNull();
        return value != null && value.isTextual() && expected.equals(value.textValue());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse createFromSystemPreset(
        String tenantCode,
        String sourceTemplateCode,
        ReportTemplateDraftRequest request
    ) {
        return createFromSystemPreset(tenantCode, sourceTemplateCode, request, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse createFromSystemPreset(String tenantCode, String sourceTemplateCode,
        ReportTemplateDraftRequest request, String expectedSourceVersion) {
        if (reportRoutes != null) return createFromSystemPresetWithFixedTables(tenantCode, sourceTemplateCode, request, expectedSourceVersion);
        if (expectedSourceVersion != null) throw presetVersionConflict();
        ReportTemplateResponse preset = repository.findSystemPreset(sourceTemplateCode)
            .filter(this::isEnterpriseVisiblePreset)
            .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在或未启用", HttpStatus.NOT_FOUND));
        lockForWrite(tenantCode);
        lockForWrite("system");
        preset = requireEnterpriseVisiblePreset(sourceTemplateCode);
        String subjectVersionCode = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        String templateCode = nextSystemCopyCode(tenantCode, sourceTemplateCode);
        List<ReportTemplateLineResponse> sourceLines = repository.templateLines("system", sourceTemplateCode);
        List<ReportTemplateLineResponse> lines = request != null && request.lines() != null && !request.lines().isEmpty()
            ? normalizeLines(tenantCode, request.lines()) : sourceLines;
        String templateName = request == null || request.templateName() == null || request.templateName().isBlank()
            ? preset.templateName() + "（企业模板）" : request.templateName().trim();
        ReportTemplateResponse created = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            templateCode, templateName, preset.accountingStandard(), preset.reportType(), ENTERPRISE_SOURCE,
            sourceTemplateCode, false, false, lines.size(), DRAFT,
            subjectVersionCode
        ));
        repository.saveTemplateLines(tenantCode, templateCode, lines);
        repository.saveTemplateVisibleColumns(tenantCode, templateCode, visibleColumns("system", preset));
        savePublishedVersion(tenantCode, created, lines);
        auditService.record(tenantCode, "企业报表模板新建", "报表模板", templateCode, sourceTemplateCode, created);
        return withVersionMetadata(tenantCode, created);
    }

    private ReportTemplateResponse createFromSystemPresetWithFixedTables(
        String tenantCode, String sourceTemplateCode, ReportTemplateDraftRequest request, String expectedSourceVersion
    ) {
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_CREATE)) {
            PublishedPresetForCopy published = requirePublishedPresetForCopy(scope, sourceTemplateCode, expectedSourceVersion);
            ReportTemplateResponse preset = published.template();
            String subjectVersionCode = requireSingleActiveEnterpriseSubjectVersion(scope);
            List<ReportTemplateLineResponse> lines = compatiblePresetLines(scope, subjectVersionCode, published.lines(), request);
            List<EnterpriseReportTemplateCurrentRow> enterpriseRows =
                enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope);
            String templateCode = nextSystemCopyCode(tenantCode, preset.templateCode(), enterpriseRows);
            String templateName = request == null || request.templateName() == null || request.templateName().isBlank()
                ? preset.templateName() + "（企业模板）" : request.templateName().trim();
            ReportTemplateResponse proposed = new ReportTemplateResponse(templateCode, templateName,
                preset.accountingStandard(), preset.reportType(), ENTERPRISE_SOURCE, preset.templateCode(),
                false, false, lines.size(), DRAFT, subjectVersionCode);
            List<String> columns = published.columns();
            var audit = beginEnterpriseReportAudit(route, "企业报表模板新建", "报表模板", templateCode);
            ReportTemplateResponse created = persistEnterpriseTemplate(scope, proposed, lines, columns, null, true, published.version());
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, created, lines, columns);
            var version = verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns, published.version());
            audit.appendSuccess(auditJson(publishedPresetCopyBefore(preset, published.version())),
                auditJson(templateAuditState(actual, version)));
            return actual;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = TemplateDeletionRejectedException.class)
    public void deleteEnterpriseTemplate(String tenantCode, String templateCode) {
        if (reportRoutes != null) {
            deleteEnterpriseTemplateWithFixedTables(tenantCode, templateCode);
            return;
        }
        ReportTemplateResponse current = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        if (current.enabled()) {
            auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "模板仍为启用状态");
            throw new TemplateDeletionRejectedException(2742, "请先停用企业模板，再删除", HttpStatus.BAD_REQUEST);
        }
        boolean enabledRule = repository.generationRules(tenantCode).stream()
            .anyMatch(rule -> templateCode.equals(rule.templateCode()) && rule.enabled());
        if (enabledRule) {
            auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "存在启用的自动生成规则");
            throw new TemplateDeletionRejectedException(2743, "模板仍被启用的自动生成规则引用，不能删除", HttpStatus.CONFLICT);
        }
        if (snapshotRepository.existsByTemplate(tenantCode, templateCode)) {
            auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "存在正式报表快照引用");
            throw new TemplateDeletionRejectedException(2744, "模板已有正式报表快照引用，不能删除", HttpStatus.CONFLICT);
        }
        repository.deleteEnterpriseTemplate(tenantCode, templateCode);
        auditService.record(tenantCode, "报表模板删除", "报表模板", templateCode, current, "已删除");
    }

    private void deleteEnterpriseTemplateWithFixedTables(String tenantCode, String templateCode) {
        requireProductionReportInfrastructure();
        if (snapshotMapper == null) {
            throw new IllegalStateException("报表模板删除快照校验依赖未装配");
        }
        requireEnterpriseTenant(tenantCode);
        requireGeneratedTemplateCode(templateCode);
        lockForWrite(tenantCode);
        TenantTableRouteService.BusinessWriteRoute route = reportRoutes.currentExclusiveWrite();
        requireEnterpriseRoute(route, tenantCode);
        try (TenantTableRouteService.ReportWriteScope scope = reportRoutes.currentReportWrite(
            route, TenantTableRouteService.ReportWriteAction.TEMPLATE_DELETE)) {
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentRow == null) {
                throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
            }
            ReportTemplateResponse current = toEnterpriseListResponse(currentRow);
            if (current.enabled()) {
                auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "模板仍为启用状态");
                throw new TemplateDeletionRejectedException(2742, "请先停用企业模板，再删除", HttpStatus.BAD_REQUEST);
            }
            boolean enabledRule = enterpriseGenerationRuleMapper.findRulesForWrite(scope).stream()
                .anyMatch(rule -> templateCode.equals(rule.templateCode()) && Integer.valueOf(1).equals(rule.enabled()));
            if (enabledRule) {
                auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "存在启用的自动生成规则");
                throw new TemplateDeletionRejectedException(2743, "模板仍被启用的自动生成规则引用，不能删除", HttpStatus.CONFLICT);
            }
            scope.beforeSql();
            int snapshotCount;
            try { snapshotCount = snapshotMapper.countRawByTemplate(scope, templateCode); }
            finally { scope.afterSql(); }
            if (snapshotCount > 0) {
                auditService.record(tenantCode, "报表模板删除拒绝", "报表模板", templateCode, current, "存在正式报表快照引用");
                throw new TemplateDeletionRejectedException(2744, "模板已有正式报表快照引用，不能删除", HttpStatus.CONFLICT);
            }
            enterpriseTemplateCurrentMapper.deleteLinesForWrite(scope, templateCode);
            enterpriseTemplateVersionMapper.deleteVersionsForWrite(scope, templateCode);
            enterpriseTemplateCurrentMapper.deleteGenerationRulesForWrite(scope, templateCode);
            enterpriseTemplateCurrentMapper.deleteCurrentForWrite(scope, templateCode);
            appendEnterpriseTemplateAudit(route, "报表模板删除", templateCode, "已删除", current, "已删除");
        }
    }

    public ReportTemplateResponse copySystemPresetDraft(String sourceTemplateCode) {
        if (reportRoutes != null) {
            return writeSystemTemplateWithArchive(() -> planSystemDraftCopy(sourceTemplateCode),
                (plan, archive) -> copySystemPresetDraftWithFixedTables(sourceTemplateCode, plan.templateCode, archive));
        }
        if (systemPublicationTransaction != null) {
            return systemPublicationTransaction.execute(status -> copyLegacySystemPresetDraft(sourceTemplateCode));
        }
        return copyLegacySystemPresetDraft(sourceTemplateCode);
    }

    private ReportTemplateResponse copyLegacySystemPresetDraft(String sourceTemplateCode) {
        ReportTemplateResponse preset = requireSystemPresetForWrite(sourceTemplateCode);
        String draftCode = "SYS-" + preset.templateCode() + "-DRAFT";
        return repository.findSystemPreset(draftCode)
            .map(draft -> {
                if (!draft.systemPreset()) {
                    throw new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND);
                }
                if (PUBLISHED.equals(draft.publishStatus())) {
                    throw new BusinessException(2719, "已发布的系统模板不能作为草稿返回", HttpStatus.BAD_REQUEST);
                }
                return draft;
            })
            .orElseGet(() -> {
                ReportTemplateResponse draft = repository.saveSystemPreset(new ReportTemplateResponse(
                    draftCode,
                    preset.templateName() + "\uff08\u7cfb\u7edf\u8349\u7a3f\uff09",
                    preset.accountingStandard(),
                    preset.reportType(),
                    SYSTEM_SOURCE,
                    preset.templateCode(),
                    false,
                    true,
                    repository.templateLines("system", sourceTemplateCode).size(),
                    DRAFT
                ));
                repository.saveSystemTemplateLines(draftCode, repository.templateLines("system", sourceTemplateCode));
                repository.saveTemplateVisibleColumns("system", draftCode, visibleColumns("system", preset));
                auditService.record("system", "系统报表模板草稿复制", "报表模板", draftCode, preset.templateCode(), draft);
                return draft;
            });
    }

    private SystemTemplateWritePreparation<ReportTemplateResponse> planSystemDraftCopy(String sourceTemplateCode) {
        try (var scope = reportRoutes.currentSystemReportTemplateWrite(
            TenantTableRouteService.SystemReportTemplateWriteAction.COPY_DRAFT)) {
            var sourceRow = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, sourceTemplateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            ReportTemplateResponse source = toSystemListResponse(sourceRow);
            String draftCode = systemDraftCode(source);
            ReportTemplateResponse existing = readExistingSystemDraft(scope, draftCode);
            if (existing != null) {
                requireTemplateLineCount(source.lineCount(), systemReportLineResponses(
                    systemTemplateCurrentMapper.findLinesForSystemWrite(scope, source.templateCode())));
                return new SystemTemplateWritePreparation<>(null, existing);
            }
            return new SystemTemplateWritePreparation<>(new SystemTemplateAuditArchivePlan(
                TenantTableRouteService.SystemReportTemplateWriteAction.COPY_DRAFT, draftCode, null), null);
        }
    }

    private ReportTemplateResponse copySystemPresetDraftWithFixedTables(String sourceTemplateCode, String expectedDraftCode,
        TenantTableRouteService.SystemReportTemplateArchive archive) {
        try (var scope = reportRoutes.currentSystemReportTemplateWrite(
            TenantTableRouteService.SystemReportTemplateWriteAction.COPY_DRAFT)) {
            SystemReportTemplateCurrentRow sourceRow = systemTemplateCurrentMapper
                .findCurrentForSystemWrite(scope, sourceTemplateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            ReportTemplateResponse source = toSystemListResponse(sourceRow);
            List<SystemReportTemplateLineRow> sourceRows = systemTemplateCurrentMapper.findLinesForSystemWrite(
                scope, source.templateCode());
            List<ReportTemplateLineResponse> sourceLines = systemReportLineResponses(sourceRows);
            requireTemplateLineCount(source.lineCount(), sourceLines);
            String draftCode = systemDraftCode(source);
            if (!expectedDraftCode.equals(draftCode)) throw new SystemTemplateSourceChanged();
            ReportTemplateResponse existing = readExistingSystemDraft(scope, draftCode);
            if (existing != null) return existing;
            List<String> orphanVersions = systemTemplateConfigurationMapper
                .lockExistingVersionOwnersForSystemWrite(scope, draftCode);
            List<String> orphanLines = systemTemplateConfigurationMapper
                .lockExistingLineOwnersForSystemWrite(scope, draftCode);
            if (orphanVersions == null || !orphanVersions.isEmpty() || orphanLines == null || !orphanLines.isEmpty()) {
                throw new TenantLifecycleFenceException("公共报表模板草稿目标存在孤立版本或项目行，拒绝复制");
            }
            List<ReportTemplateLineResponse> lines = normalizeSystemTemplateLines(
                scope, source.subjectVersionCode(), sourceLines);
            List<String> columns = visibleColumns(source.reportType(), sourceRow.visibleColumnsJson());
            ReportTemplateResponse proposed = new ReportTemplateResponse(draftCode,
                source.templateName() + "（系统草稿）", source.accountingStandard(), source.reportType(),
                SYSTEM_SOURCE, source.templateCode(), false, true, lines.size(), DRAFT,
                source.subjectVersionCode(), null, null);
            ReportTemplateResponse draft = persistSystemDraft(scope, proposed, lines, columns, null);
            var written = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, draftCode)
                .orElseThrow(ReportTemplateService::invalidTemplateReadback);
            ReportTemplateResponse actual = toSystemListResponse(written);
            List<ReportTemplateLineResponse> actualLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForSystemWrite(scope, draftCode));
            requireSavedTemplateConfiguration(draft, lines, columns, actual, actualLines, written.visibleColumnsJson());
            var auditSource = new SystemTemplateDraftCopyAuditSource(scope, actual);
            reportRoutes.appendSystemReportTemplateSourceAudit(scope, new TenantTableRouteService.SystemReportTemplateAuditFacts(
                "系统报表模板草稿复制", draftCode, "来源模板：" + source.templateCode(), auditJson(templateCopyBefore(source)),
                auditJson(templateAuditState(actual, null)), auditSource), archive);
            return actual;
        }
    }

    private String systemDraftCode(ReportTemplateResponse source) {
        String draftCode = "SYS-" + source.templateCode() + "-DRAFT";
        requireGeneratedTemplateCode(draftCode);
        return draftCode;
    }

    private ReportTemplateResponse readExistingSystemDraft(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        String draftCode) {
        var row = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, draftCode).orElse(null);
        if (row == null) return null;
        ReportTemplateResponse existing = toSystemListResponse(row);
        if (!existing.systemPreset()) throw new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND);
        if (PUBLISHED.equals(existing.publishStatus())) {
            throw new BusinessException(2719, "已发布的系统模板不能作为草稿返回", HttpStatus.BAD_REQUEST);
        }
        requireTemplateLineCount(existing.lineCount(), systemReportLineResponses(
            systemTemplateCurrentMapper.findLinesForSystemWrite(scope, draftCode)));
        return existing;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse copyEnterpriseTemplate(String tenantCode, String sourceTemplateCode) {
        if (reportRoutes != null) return copyEnterpriseTemplateWithFixedTables(tenantCode, sourceTemplateCode);
        ReportTemplateResponse source = requireEnterpriseTemplateForWrite(tenantCode, sourceTemplateCode);
        String activeVersion = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        String copyCode = nextDuplicateTemplateCode(tenantCode);
        List<ReportTemplateLineResponse> copiedLines = repository.templateLines(tenantCode, sourceTemplateCode);
        ReportTemplateResponse copy = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            copyCode,
            source.templateName() + "（副本）",
            source.accountingStandard(),
            source.reportType(),
            ENTERPRISE_SOURCE,
            sourceTemplateCode,
            false,
            false,
            copiedLines.size(),
            DRAFT,
            source.subjectVersionCode() == null || source.subjectVersionCode().isBlank()
                ? activeVersion : source.subjectVersionCode()
        ));
        repository.saveTemplateLines(tenantCode, copyCode, copiedLines);
        repository.saveTemplateVisibleColumns(tenantCode, copyCode, visibleColumns(tenantCode, source));
        savePublishedVersion(tenantCode, copy, copiedLines);
        auditService.record(tenantCode, "报表模板复制", "报表模板", copyCode, sourceTemplateCode, copy);
        return copy;
    }

    private ReportTemplateResponse copyEnterpriseTemplateWithFixedTables(String tenantCode, String sourceTemplateCode) {
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_COPY)) {
            EnterpriseReportTemplateCurrentRow sourceRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, sourceTemplateCode);
            if (sourceRow == null) throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
            ReportTemplateResponse source = toEnterpriseListResponse(sourceRow);
            List<ReportTemplateLineResponse> sourceLines = reportLineResponses(
                enterpriseTemplateCurrentMapper.findLinesForWrite(scope, sourceTemplateCode));
            requireTemplateLineCount(source.lineCount(), sourceLines);
            String activeSubjectVersionCode = requireSingleActiveEnterpriseSubjectVersion(scope);
            String subjectVersionCode = source.subjectVersionCode();
            if (subjectVersionCode == null || subjectVersionCode.isBlank()) {
                subjectVersionCode = activeSubjectVersionCode;
            }
            List<ReportTemplateLineResponse> lines = normalizeEnterpriseTemplateLines(
                scope, tenantCode, subjectVersionCode, sourceLines);
            List<EnterpriseReportTemplateCurrentRow> currentRows =
                enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope);
            String copyCode = nextDuplicateTemplateCode(tenantCode, currentRows);
            List<String> columns = visibleColumns(source.reportType(), sourceRow.visibleColumnsJson());
            ReportTemplateResponse proposed = new ReportTemplateResponse(copyCode,
                source.templateName() + "（副本）", source.accountingStandard(), source.reportType(),
                ENTERPRISE_SOURCE, sourceTemplateCode, false, false, lines.size(), DRAFT, subjectVersionCode);
            var audit = beginEnterpriseReportAudit(route, "报表模板复制", "报表模板", copyCode);
            ReportTemplateResponse copy = persistEnterpriseTemplate(scope, proposed, lines, columns, null, true);
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, copy, lines, columns);
            var version = verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns);
            audit.appendSuccess(auditJson(templateCopyBefore(source)), auditJson(templateAuditState(actual, version)));
            return actual;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateDetailResponse importEnterpriseTemplate(String tenantCode, ReportTemplateImportRequest request) {
        if (reportRoutes != null) return importEnterpriseTemplateWithFixedTables(tenantCode, request);
        if ("system".equals(tenantCode)) {
            throw new BusinessException(2721, "\u7cfb\u7edf\u9884\u7f6e\u6a21\u677f\u8bf7\u901a\u8fc7\u7cfb\u7edf\u8349\u7a3f\u7ef4\u62a4", HttpStatus.BAD_REQUEST);
        }
        lockForWrite(tenantCode);
        String subjectVersionCode = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        String templateName = requireText(request.templateName(), "\u6a21\u677f\u540d\u79f0\u4e0d\u80fd\u4e3a\u7a7a");
        String accountingStandard = requireText(request.accountingStandard(), "\u4f1a\u8ba1\u51c6\u5219\u4e0d\u80fd\u4e3a\u7a7a");
        String reportType = requireText(request.reportType(), "\u62a5\u8868\u7c7b\u578b\u4e0d\u80fd\u4e3a\u7a7a");
        List<ReportTemplateLineResponse> lines = normalizeLines(tenantCode, parseImportedLines(request.content()));
        String templateCode = nextImportedTemplateCode(tenantCode);
        ReportTemplateResponse imported = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            templateCode,
            templateName,
            accountingStandard,
            reportType,
            ENTERPRISE_SOURCE,
            null,
            false,
            false,
            lines.size(),
            DRAFT,
            subjectVersionCode
        ));
        repository.saveTemplateLines(tenantCode, templateCode, lines);
        savePublishedVersion(tenantCode, imported, lines);
        ReportTemplateDetailResponse detail = toDetail(tenantCode, imported);
        auditService.record(tenantCode, "报表模板导入", "报表模板", templateCode, "-", detail);
        return detail;
    }

    private ReportTemplateDetailResponse importEnterpriseTemplateWithFixedTables(
        String tenantCode, ReportTemplateImportRequest request
    ) {
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_IMPORT)) {
            String templateName = requireText(request == null ? null : request.templateName(), "模板名称不能为空");
            String accountingStandard = requireText(request == null ? null : request.accountingStandard(), "会计准则不能为空");
            String reportType = requireText(request == null ? null : request.reportType(), "报表类型不能为空");
            String subjectVersionCode = requireSingleActiveEnterpriseSubjectVersion(scope);
            List<ReportTemplateLineResponse> lines = normalizeEnterpriseTemplateLines(scope, tenantCode,
                subjectVersionCode, parseImportedLines(request.content()));
            List<EnterpriseReportTemplateCurrentRow> currentRows =
                enterpriseTemplateCurrentMapper.findCurrentTemplatesForWrite(scope);
            String templateCode = nextImportedTemplateCode(tenantCode, currentRows);
            ReportTemplateResponse proposed = new ReportTemplateResponse(templateCode, templateName,
                accountingStandard, reportType, ENTERPRISE_SOURCE, null, false, false, lines.size(), DRAFT,
                subjectVersionCode);
            List<String> columns = defaultVisibleColumns(reportType);
            var audit = beginEnterpriseReportAudit(route, "报表模板导入", "报表模板", templateCode);
            ReportTemplateResponse imported = persistEnterpriseTemplate(scope, proposed, lines, columns, null, true);
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, imported, lines, columns);
            var version = verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns);
            ReportTemplateDetailResponse detail = toDetail(actual, lines);
            audit.appendSuccess(auditJson(Map.of("exists", false)), auditJson(templateAuditState(actual, version)));
            return detail;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateDetailResponse importEnterpriseTemplateXlsx(
        String tenantCode,
        String templateName,
        String accountingStandard,
        String reportType,
        byte[] content
    ) {
        List<List<String>> rows = VoucherXlsxSupport.readRows(content);
        if (rows.isEmpty()) {
            throw new BusinessException(2722, "导入内容至少需要表头和一行报表项目", HttpStatus.BAD_REQUEST);
        }
        String csv = rows.stream().map(this::csvLine).collect(java.util.stream.Collectors.joining("\n"));
        return importEnterpriseTemplate(tenantCode, new ReportTemplateImportRequest(templateName, accountingStandard, reportType, csv));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse enable(String tenantCode, String templateCode) {
        if (reportRoutes != null) return setRoutedTemplateEnabled(tenantCode, templateCode, true);
        ReportTemplateResponse current = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        ReportTemplateResponse enabled = repository.saveEnterpriseTemplate(tenantCode, withEnabled(current, true));
        ensureGenerationRules(tenantCode, enabled);
        auditService.record(tenantCode, "报表模板启用", "报表模板", templateCode, current, enabled);
        return enabled;
    }

    private ReportTemplateResponse setRoutedTemplateEnabled(String tenantCode, String templateCode, boolean enabled) {
        if (tenantCode == null || tenantCode.isBlank() || "system".equals(tenantCode)
            || templateCode == null || templateCode.isBlank()
            || templateCode.codePointCount(0, templateCode.length()) > 128) {
            throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
        }
        var route = currentRoutedReportWrite(tenantCode);
        var action = enabled ? TenantTableRouteService.ReportWriteAction.TEMPLATE_ENABLE
            : TenantTableRouteService.ReportWriteAction.TEMPLATE_DISABLE;
        try (var scope = reportRoutes.currentReportWrite(route, action)) {
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentRow == null) {
                throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
            }
            ReportTemplateResponse current = toEnterpriseListResponse(currentRow);
            boolean templateChanged = enabled != current.enabled();
            boolean initializeRule = enabled && enterpriseGenerationRuleMapper.findRuleForWrite(scope, templateCode) == null;
            if (!templateChanged && !initializeRule) return current;

            String actionName = enabled ? "报表模板启用" : "报表模板停用";
            var templateAudit = templateChanged
                ? beginEnterpriseReportAudit(route, actionName, "报表模板", templateCode) : null;
            var ruleAudit = initializeRule
                ? beginEnterpriseReportAudit(route, "报表生成规则保存", "报表生成规则", templateCode) : null;
            if (templateAudit != null) enterpriseTemplateCurrentMapper.updateEnabled(scope, templateCode, enabled ? 1 : 0);

            ReportGenerationRuleResponse initializedRule = null;
            if (initializeRule) {
                var newRule = defaultGenerationRule(current);
                enterpriseGenerationRuleMapper.insertRule(scope, newRule);
                initializedRule = requireSavedGenerationRule(scope, newRule);
            }
            var written = enterpriseTemplateCurrentMapper.findCurrentTemplateForWrite(scope, templateCode);
            if (written == null || (written.enabled() == 1) != enabled) {
                throw new IllegalStateException("报表模板启停读回不一致");
            }
            ReportTemplateResponse saved = toEnterpriseListResponse(written);
            if (templateAudit != null) {
                templateAudit.appendSuccess(auditJson(Map.of("templateCode", templateCode, "enabled", current.enabled())),
                    auditJson(Map.of("templateCode", saved.templateCode(), "enabled", saved.enabled())));
            }
            if (ruleAudit != null) ruleAudit.appendSuccess(auditJson(Map.of()), auditJson(initializedRule));
            return saved;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateResponse disable(String tenantCode, String templateCode) {
        if (reportRoutes != null) return setRoutedTemplateEnabled(tenantCode, templateCode, false);
        ReportTemplateResponse current = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        ReportTemplateResponse disabled = repository.saveEnterpriseTemplate(tenantCode, withEnabled(current, false));
        auditService.record(tenantCode, "报表模板停用", "报表模板", templateCode, current, disabled);
        return disabled;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportGenerationRuleResponse updateGenerationRuleStatus(
        String tenantCode,
        String templateCode,
        String periodType,
        boolean enabled
    ) {
        return updateGenerationRuleStatus(tenantCode, templateCode, enabled);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportGenerationRuleResponse updateGenerationRuleStatus(
        String tenantCode,
        String templateCode,
        boolean enabled
    ) {
        if (reportRoutes != null) {
            return updateRoutedGenerationRuleStatus(tenantCode, templateCode, enabled);
        }
        ReportTemplateResponse template = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        if (!template.enabled()) {
            throw new BusinessException(2733, "请先启用企业模板，再维护自动生成规则", HttpStatus.BAD_REQUEST);
        }
        // 停用规则是风险收敛动作，不应被当前科目或结转配置缺口阻断；
        // 只有重新启用时才执行完整生成前检查。
        if (enabled) {
            validateGenerationRulePreflight(tenantCode, template);
        }
        ensureGenerationRules(tenantCode, template);
        ReportGenerationRuleResponse current = repository.findGenerationRule(tenantCode, templateCode, "MULTI")
            .orElseThrow(() -> new BusinessException(2720, "\u62a5\u8868\u751f\u6210\u89c4\u5219\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
        ReportGenerationRuleResponse saved = repository.saveGenerationRule(tenantCode, new ReportGenerationRuleResponse(
            current.templateCode(),
            current.templateName(),
            current.reportType(),
            current.periodType(),
            current.periodLabel(),
            current.trialBasis(),
            current.generationMode(),
            enabled,
            current.ruleName(),
            current.periodTypes()
        ));
        auditService.record(tenantCode, "报表生成规则状态修改", "报表生成规则", templateCode, current, saved);
        return saved;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportGenerationRuleResponse saveGenerationRule(
        String tenantCode,
        String templateCode,
        String periodType,
        ReportGenerationRuleSaveRequest request
    ) {
        List<String> requestedTypes = request != null && request.periodTypes() != null && !request.periodTypes().isEmpty()
            ? request.periodTypes() : List.of(periodType);
        return saveGenerationRule(tenantCode, templateCode, new ReportGenerationRuleSaveRequest(
            request == null ? null : request.ruleName(),
            request == null ? null : request.trialBasis(),
            request == null ? null : request.generationMode(),
            request != null && request.enabled(),
            requestedTypes
        ));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportGenerationRuleResponse saveGenerationRule(
        String tenantCode,
        String templateCode,
        ReportGenerationRuleSaveRequest request
    ) {
        if (reportRoutes != null) {
            return saveRoutedGenerationRule(tenantCode, templateCode, request);
        }
        ReportTemplateResponse template = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        if (!template.enabled()) {
            throw new BusinessException(2733, "请先启用企业模板，再维护自动生成规则", HttpStatus.BAD_REQUEST);
        }
        validateGenerationRulePreflight(tenantCode, template);
        List<String> periodTypes = normalizePeriodTypes(request == null ? null : request.periodTypes());
        String ruleName = requireText(request == null ? null : request.ruleName(), "规则名称不能为空");
        String trialBasis = request == null || request.trialBasis() == null || request.trialBasis().isBlank()
            ? "正式口径（仅已记账凭证）"
            : request.trialBasis().trim();
        if (!"正式口径（仅已记账凭证）".equals(trialBasis)) {
            throw new BusinessException(2731, "正式报表生成规则只能使用正式口径（仅已记账凭证）", HttpStatus.BAD_REQUEST);
        }
        String generationMode = request == null || request.generationMode() == null || request.generationMode().isBlank()
            ? "结账自动生成并支持手动生成"
            : request.generationMode().trim();
        if (!List.of("结账自动生成并支持手动生成", "仅手动生成").contains(generationMode)) {
            throw new BusinessException(2732, "报表生成方式不支持", HttpStatus.BAD_REQUEST);
        }
        ReportGenerationRuleResponse before = repository.findGenerationRule(tenantCode, templateCode, "MULTI").orElse(null);
        ReportGenerationRuleResponse saved = repository.saveGenerationRule(tenantCode, new ReportGenerationRuleResponse(
            template.templateCode(), template.templateName(), template.reportType(),
            "MULTI", periodLabels(periodTypes), trialBasis,
            generationMode, request != null && request.enabled(), ruleName, periodTypes
        ));
        repository.deleteLegacyGenerationRules(tenantCode, templateCode);
        auditService.record(tenantCode, "报表生成规则保存", "报表生成规则", templateCode, before, saved);
        return saved;
    }

    private ReportGenerationRuleResponse updateRoutedGenerationRuleStatus(
        String tenantCode, String templateCode, boolean enabled
    ) {
        var route = currentRoutedReportWrite(tenantCode);
        try (TenantTableRouteService.ReportWriteScope scope = reportRoutes.currentReportWrite(
            route, TenantTableRouteService.ReportWriteAction.RULE_STATUS)) {
            EnterpriseReportTemplateCurrentRow currentTemplate = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentTemplate == null) {
                throw new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND);
            }
            ReportTemplateResponse template = toEnterpriseListResponse(currentTemplate);
            if (!template.enabled()) {
                throw new BusinessException(2733, "请先启用企业模板，再维护自动生成规则", HttpStatus.BAD_REQUEST);
            }
            EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow current =
                enterpriseGenerationRuleMapper.findRuleForWrite(scope, templateCode);
            if (current == null) {
                throw new BusinessException(2720, "报表生成规则不存在", HttpStatus.NOT_FOUND);
            }
            if (enabled) validateGenerationRulePreflight(scope, tenantCode, template);
            ReportGenerationRuleResponse before = toGenerationRuleResponse(current);
            if (before.enabled() == enabled) return before;
            var updated = new EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow(
                current.templateCode(), current.ruleName(), current.templateName(), current.reportType(),
                current.periodTypesJson(), current.periodLabel(), current.trialBasis(), current.generationMode(),
                enabled ? 1 : 0
            );
            var audit = beginEnterpriseReportAudit(route, "报表生成规则状态修改", "报表生成规则", templateCode);
            enterpriseGenerationRuleMapper.updateRule(scope, updated);
            ReportGenerationRuleResponse saved = requireSavedGenerationRule(scope, updated);
            audit.appendSuccess(auditJson(before), auditJson(saved));
            return saved;
        }
    }

    private ReportGenerationRuleResponse saveRoutedGenerationRule(
        String tenantCode, String templateCode, ReportGenerationRuleSaveRequest request
    ) {
        var route = currentRoutedReportWrite(tenantCode);
        try (TenantTableRouteService.ReportWriteScope scope = reportRoutes.currentReportWrite(
            route, TenantTableRouteService.ReportWriteAction.RULE_EDIT)) {
            EnterpriseReportTemplateCurrentRow currentTemplate = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentTemplate == null) {
                throw new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND);
            }
            ReportTemplateResponse template = toEnterpriseListResponse(currentTemplate);
            if (!template.enabled()) {
                throw new BusinessException(2733, "请先启用企业模板，再维护自动生成规则", HttpStatus.BAD_REQUEST);
            }
            validateGenerationRulePreflight(scope, tenantCode, template);
            List<String> periodTypes = normalizePeriodTypes(request == null ? null : request.periodTypes());
            String ruleName = requireText(request == null ? null : request.ruleName(), "规则名称不能为空");
            String trialBasis = request == null || request.trialBasis() == null || request.trialBasis().isBlank()
                ? "正式口径（仅已记账凭证）" : request.trialBasis().trim();
            if (!"正式口径（仅已记账凭证）".equals(trialBasis)) {
                throw new BusinessException(2731, "正式报表生成规则只能使用正式口径（仅已记账凭证）", HttpStatus.BAD_REQUEST);
            }
            String generationMode = request == null || request.generationMode() == null || request.generationMode().isBlank()
                ? "结账自动生成并支持手动生成" : request.generationMode().trim();
            if (!List.of("结账自动生成并支持手动生成", "仅手动生成").contains(generationMode)) {
                throw new BusinessException(2732, "报表生成方式不支持", HttpStatus.BAD_REQUEST);
            }
            requireGenerationRuleCapacity(ruleName, template.templateName(), template.reportType(),
                periodLabels(periodTypes), trialBasis, generationMode);
            EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow beforeRow =
                enterpriseGenerationRuleMapper.findRuleForWrite(scope, templateCode);
            ReportGenerationRuleResponse before = beforeRow == null ? null : toGenerationRuleResponse(beforeRow);
            EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow next =
                new EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow(templateCode, ruleName,
                    template.templateName(), template.reportType(), encodePeriodTypes(periodTypes),
                    periodLabels(periodTypes), trialBasis, generationMode, request != null && request.enabled() ? 1 : 0);
            if (before != null && before.equals(toGenerationRuleResponse(next))) return before;
            var audit = beginEnterpriseReportAudit(route, "报表生成规则保存", "报表生成规则", templateCode);
            if (beforeRow == null) enterpriseGenerationRuleMapper.insertRule(scope, next);
            else enterpriseGenerationRuleMapper.updateRule(scope, next);
            ReportGenerationRuleResponse saved = requireSavedGenerationRule(scope, next);
            audit.appendSuccess(auditJson(before == null ? Map.of() : before), auditJson(saved));
            return saved;
        }
    }

    private TenantTableRouteService.BusinessWriteRoute currentRoutedReportWrite(String tenantCode) {
        if (enterpriseTemplateCurrentMapper == null || enterpriseGenerationRuleMapper == null
            || tenantBusinessAuditWriter == null || objectMapper == null) {
            throw new IllegalStateException("企业报表生成规则及审计依赖不完整");
        }
        requireEnterpriseTenant(tenantCode);
        var route = reportRoutes.currentExclusiveWrite();
        if (!tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("报表企业与当前身份不一致");
        }
        lockForWrite(tenantCode);
        return route;
    }

    private ReportGenerationRuleResponse requireSavedGenerationRule(TenantTableRouteService.ReportWriteScope scope,
            EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow expected) {
        var written = enterpriseGenerationRuleMapper.findRuleForWrite(scope, expected.templateCode());
        if (written == null) throw invalidGenerationRule();
        var saved = toGenerationRuleResponse(written);
        if (!saved.equals(toGenerationRuleResponse(expected))) throw invalidGenerationRule();
        return saved;
    }

    private String encodePeriodTypes(List<String> periodTypes) {
        try { return objectMapper.writeValueAsString(periodTypes); }
        catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("企业报表生成规则期间JSON无法编码", failure);
        }
    }

    private static void requireGenerationRuleCapacity(String ruleName, String templateName, String reportType,
        String periodLabel, String trialBasis, String generationMode) {
        if (ruleName.codePointCount(0, ruleName.length()) > 256
            || templateName.codePointCount(0, templateName.length()) > 256
            || reportType.codePointCount(0, reportType.length()) > 64
            || periodLabel.codePointCount(0, periodLabel.length()) > 128
            || trialBasis.codePointCount(0, trialBasis.length()) > 64
            || generationMode.codePointCount(0, generationMode.length()) > 64) {
            throw new BusinessException(2721, "报表生成规则字段超出可保存范围", HttpStatus.BAD_REQUEST);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public ReportTemplateDetailResponse detail(String tenantCode, String templateCode) {
        if (reportRoutes == null) {
            ReportTemplateResponse template = requireTemplate(tenantCode, templateCode);
            return toDetail(tenantCode, template);
        }
        if ("system".equals(tenantCode)) {
            ReportTemplateResponse template = systemTemplateCurrentMapper.findCurrent(templateCode)
                .map(this::toSystemListResponse)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            return toDetail(template, systemReportLineResponses(systemTemplateCurrentMapper.findLines(templateCode)));
        }
        try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
            tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VIEW)) {
            return routedDetail(scope, templateCode);
        }
    }

    private ReportTemplateDetailResponse routedDetail(
        TenantTableRouteService.ReportReadScope scope, String templateCode
    ) {
        EnterpriseReportTemplateCurrentRow enterprise = enterpriseTemplateCurrentMapper
            .findCurrentTemplatesForRead(scope).stream()
            .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
            .findFirst().orElse(null);
        if (enterprise != null) {
            return toDetail(toEnterpriseListResponse(enterprise), reportLineResponses(
                enterpriseTemplateCurrentMapper.findLinesForRead(scope, templateCode)));
        }
        ReportTemplateResponse system = systemTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
            .map(this::toSystemListResponse)
            .filter(this::isEnterpriseVisiblePreset)
            .filter(template -> templateCode != null && templateCode.equals(template.templateCode()))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND));
        return toDetail(system, systemReportLineResponses(
            systemTemplateCurrentMapper.findLinesForRead(scope, templateCode)));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void recordOutputOperation(String tenantCode, String templateCode, String operation) {
        boolean print = "print".equalsIgnoreCase(operation);
        String auditAction = print ? "报表模板打印" : "报表模板导出";
        if (reportRoutes == null) {
            var template = requireTemplate(tenantCode, templateCode);
            auditService.record(tenantCode, auditAction, "报表模板", templateCode, "-", template.currentVersion());
            return;
        }
        if ("system".equals(tenantCode)) {
            var action = print ? TenantTableRouteService.SystemReportTemplateWriteAction.REGISTER_PRINT
                : TenantTableRouteService.SystemReportTemplateWriteAction.REGISTER_EXPORT;
            try (var scope = reportRoutes.currentSystemReportTemplateWrite(action)) {
                var template = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                    .map(this::toSystemListResponse)
                    .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
                reportRoutes.appendSystemReportTemplateAudit(scope, new TenantTableRouteService.SystemReportTemplateAuditFacts(
                    auditAction, template.templateCode(), auditAction, "{}", outputAuditSnapshot(template, print)));
            }
            return;
        }
        if (tenantBusinessAuditWriter == null) throw new IllegalStateException("报表模板输出审计未装配");
        var action = print ? TenantTableRouteService.ReportReadAction.TEMPLATE_PRINT
            : TenantTableRouteService.ReportReadAction.TEMPLATE_EXPORT;
        try (var scope = reportRoutes.currentReportRead(tenantCode, action)) {
            var template = enterpriseTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
                .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
                .findFirst().map(this::toEnterpriseListResponse)
                .orElseGet(() -> systemTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
                    .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
                    .map(this::toSystemListResponse).filter(this::isEnterpriseVisiblePreset)
                    .findFirst().orElseThrow(() -> new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND)));
            var appendScope = reportRoutes.currentReportOutputAuditAppend(scope);
            tenantBusinessAuditWriter.begin(appendScope, new TenantBusinessAuditWriter.ActionFacts(
                "10", auditAction, "报表模板", template.templateCode(), auditAction))
                .appendSuccess("{}", outputAuditSnapshot(template, print));
        }
    }

    private String outputAuditSnapshot(ReportTemplateResponse template, boolean print) {
        return objectMapper.createObjectNode().put("templateCode", template.templateCode())
            .put("templateVersionAtRegistration", template.currentVersion()).put("reportType", template.reportType())
            .put("source", template.source()).put("operation", print ? "PRINT" : "EXPORT")
            .put("result", "REQUEST_REGISTERED").toString();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public ReportTemplateColumnSettingResponse columnSettings(String tenantCode, String templateCode) {
        if (reportRoutes == null) {
            ReportTemplateResponse template = requireTemplate(tenantCode, templateCode);
            return new ReportTemplateColumnSettingResponse(template.templateCode(), visibleColumns(tenantCode, template));
        }
        if ("system".equals(tenantCode)) {
            SystemReportTemplateCurrentRow row = systemTemplateCurrentMapper.findCurrent(templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            ReportTemplateResponse template = toSystemListResponse(row);
            return new ReportTemplateColumnSettingResponse(template.templateCode(),
                visibleColumns(template.reportType(), row.visibleColumnsJson()));
        }
        try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
            tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VIEW)) {
            EnterpriseReportTemplateCurrentRow enterprise = enterpriseTemplateCurrentMapper
                .findCurrentTemplatesForRead(scope).stream()
                .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
                .findFirst().orElse(null);
            if (enterprise != null) {
                ReportTemplateResponse template = toEnterpriseListResponse(enterprise);
                return new ReportTemplateColumnSettingResponse(template.templateCode(),
                    visibleColumns(template.reportType(), enterprise.visibleColumnsJson()));
            }
            SystemReportTemplateCurrentRow system = systemTemplateCurrentMapper.findCurrentTemplatesForRead(scope).stream()
                .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND));
            ReportTemplateResponse template = toSystemListResponse(system);
            if (!isEnterpriseVisiblePreset(template)) {
                throw new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND);
            }
            return new ReportTemplateColumnSettingResponse(template.templateCode(),
                visibleColumns(template.reportType(), system.visibleColumnsJson()));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateColumnSettingResponse saveColumnSettings(
        String tenantCode,
        String templateCode,
        ReportTemplateColumnSettingRequest request
    ) {
        if (reportRoutes != null) return saveColumnSettingsWithFixedTables(tenantCode, templateCode, request);
        ReportTemplateResponse template = requireTemplateForWrite(tenantCode, templateCode);
        if ("system".equals(tenantCode) && template.systemPreset() && PUBLISHED.equals(template.publishStatus())) {
            throw new BusinessException(2719, "已发布的系统模板不能直接修改", HttpStatus.BAD_REQUEST);
        }
        if (!PROFIT_STATEMENT.equals(template.reportType())) {
            throw new BusinessException(2729, "仅利润表模板支持列设置", HttpStatus.BAD_REQUEST);
        }
        List<String> selected = request == null || request.visibleColumns() == null ? List.of() : request.visibleColumns().stream()
            .filter(this::supportedProfitColumn)
            .distinct()
            .toList();
        if (!selected.containsAll(REQUIRED_PROFIT_COLUMNS)) {
            throw new BusinessException(2730, "项目、行次和本年累计金额为必显列，不能取消", HttpStatus.BAD_REQUEST);
        }
        List<String> before = visibleColumns(tenantCode, template);
        repository.saveTemplateVisibleColumns(tenantCode, templateCode, selected);
        if (!before.equals(selected) && !template.systemPreset()) {
            savePublishedVersion(tenantCode, template, repository.templateLines(tenantCode, templateCode));
        }
        ReportTemplateColumnSettingResponse saved = new ReportTemplateColumnSettingResponse(templateCode, selected);
        auditService.record(tenantCode, "报表模板列设置", "报表模板", templateCode, before, selected);
        return saved;
    }

    private ReportTemplateColumnSettingResponse saveColumnSettingsWithFixedTables(
        String tenantCode, String templateCode, ReportTemplateColumnSettingRequest request
    ) {
        requireProductionReportInfrastructure();
        if ("system".equals(tenantCode)) {
            requireProductionReportInfrastructure();
            try (var scope = reportRoutes.currentSystemReportTemplateWrite(
                TenantTableRouteService.SystemReportTemplateWriteAction.EDIT_DRAFT)) {
                var lockedReference = systemTemplateVersionMapper.lockCurrentReferenceForSystemWrite(scope, templateCode)
                    .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
                SystemReportTemplateCurrentRow currentRow = systemTemplateCurrentMapper
                    .findCurrentForSystemWrite(scope, templateCode)
                    .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
                if (!java.util.Objects.equals(lockedReference.currentVersion(), currentRow.currentVersion())) {
                    throw new IllegalStateException("公共报表模板当前版本引用在锁定后发生变化");
                }
                ReportTemplateResponse current = toSystemListResponse(currentRow);
                if (PUBLISHED.equals(current.publishStatus())) {
                    throw new BusinessException(2719, "已发布的系统模板不能直接修改", HttpStatus.BAD_REQUEST);
                }
                List<String> selected = normalizeVisibleColumnRequest(current.reportType(), request);
                List<String> before = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
                if (before.equals(selected)) return new ReportTemplateColumnSettingResponse(templateCode, before);
                String updatedAt = Instant.now().toString();
                ReportTemplateResponse updated = new ReportTemplateResponse(current.templateCode(), current.templateName(),
                    current.accountingStandard(), current.reportType(), current.source(), current.sourceTemplateCode(),
                    current.enabled(), true, current.lineCount(), current.publishStatus(), current.subjectVersionCode(),
                    current.currentVersion(), Instant.parse(updatedAt));
                SystemReportTemplateCurrentRow updatedRow = systemCurrentRow(updated, selected, updatedAt);
                if (systemTemplateConfigurationMapper.updateCurrentForSystemWrite(scope, updatedRow) != 1) {
                    throw new IllegalStateException("公共报表模板列设置写入结果不符合约束");
                }
                var written = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                    .orElseThrow(ReportTemplateService::invalidTemplateReadback);
                ReportTemplateResponse actual = toSystemListResponse(written);
                requireSavedTemplateColumns(updated, selected, actual, written.visibleColumnsJson());
                appendSystemTemplateAudit(scope, "报表模板列设置", templateCode,
                    "公共报表模板列设置更新", columnAuditState(current, before), columnAuditState(actual, selected));
                return new ReportTemplateColumnSettingResponse(templateCode, selected);
            }
        }

        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_EDIT)) {
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentRow == null) throw new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND);
            ReportTemplateResponse current = toEnterpriseListResponse(currentRow);
            List<String> selected = normalizeVisibleColumnRequest(current.reportType(), request);
            List<String> before = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
            List<ReportTemplateLineResponse> lines = reportLineResponses(
                enterpriseTemplateCurrentMapper.findLinesForWrite(scope, templateCode));
            requireTemplateLineCount(current.lineCount(), lines);
            if (before.equals(selected)) return new ReportTemplateColumnSettingResponse(templateCode, before);
            var audit = beginEnterpriseReportAudit(route, "报表模板列设置", "报表模板", templateCode, "企业报表模板列设置更新");
            ReportTemplateResponse saved = persistEnterpriseTemplate(scope, current, lines, selected, lines, true);
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, saved, lines, selected);
            verifySavedEnterpriseTemplateVersion(scope, actual, lines, selected);
            ReportTemplateColumnSettingResponse result = new ReportTemplateColumnSettingResponse(templateCode, selected);
            audit.appendSuccess(auditJson(columnAuditState(current, before)), auditJson(columnAuditState(actual, selected)));
            return result;
        }
    }

    private List<String> normalizeVisibleColumnRequest(String reportType, ReportTemplateColumnSettingRequest request) {
        if (!PROFIT_STATEMENT.equals(reportType)) {
            throw new BusinessException(2729, "仅利润表模板支持列设置", HttpStatus.BAD_REQUEST);
        }
        List<String> selected = request == null || request.visibleColumns() == null ? List.of() : request.visibleColumns().stream()
            .filter(this::supportedProfitColumn)
            .distinct()
            .toList();
        if (!selected.containsAll(REQUIRED_PROFIT_COLUMNS)) {
            throw new BusinessException(2730, "项目、行次和本年累计金额为必显列，不能取消", HttpStatus.BAD_REQUEST);
        }
        return selected;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateDetailResponse saveDraft(String tenantCode, String templateCode, ReportTemplateDraftRequest request) {
        if ("system".equals(tenantCode)) {
            return saveSystemDraft(templateCode, request);
        }
        if (reportRoutes != null) return saveEnterpriseDraftWithFixedTables(tenantCode, templateCode, request);
        ReportTemplateResponse current = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        List<ReportTemplateLineResponse> beforeLines = repository.templateLines(tenantCode, templateCode);
        List<ReportTemplateLineResponse> lines = normalizeLines(tenantCode, request.lines());
        ReportTemplateResponse updated = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            current.templateCode(),
            requireText(request.templateName(), "\u6a21\u677f\u540d\u79f0\u4e0d\u80fd\u4e3a\u7a7a"),
            current.accountingStandard(),
            current.reportType(),
            current.source(),
            current.sourceTemplateCode(),
            current.enabled(),
            current.systemPreset(),
            lines.size(),
            DRAFT,
            current.subjectVersionCode()
        ));
        repository.saveTemplateLines(tenantCode, templateCode, lines);
        if (!beforeLines.equals(lines)) {
            savePublishedVersion(tenantCode, updated, lines);
        }
        ReportTemplateDetailResponse detail = toDetail(tenantCode, updated);
        auditService.record(tenantCode, "报表模板编辑", "报表模板", templateCode, current, detail);
        return detail;
    }

    private ReportTemplateDetailResponse saveEnterpriseDraftWithFixedTables(
        String tenantCode, String templateCode, ReportTemplateDraftRequest request
    ) {
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_EDIT)) {
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentRow == null) throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
            ReportTemplateResponse current = toEnterpriseListResponse(currentRow);
            List<ReportTemplateLineResponse> beforeLines = reportLineResponses(
                enterpriseTemplateCurrentMapper.findLinesForWrite(scope, templateCode));
            requireTemplateLineCount(current.lineCount(), beforeLines);
            String subjectVersionCode = current.subjectVersionCode();
            if (subjectVersionCode == null || subjectVersionCode.isBlank()) throw unknownSubjectVersion();
            List<ReportTemplateLineResponse> lines = normalizeEnterpriseTemplateLines(scope, tenantCode,
                subjectVersionCode, request == null ? null : request.lines());
            requireFixedLineDefinitionsPreserved(beforeLines, lines);
            ReportTemplateResponse proposed = new ReportTemplateResponse(current.templateCode(),
                requireText(request == null ? null : request.templateName(), "模板名称不能为空"),
                current.accountingStandard(), current.reportType(), current.source(), current.sourceTemplateCode(),
                current.enabled(), false, lines.size(), DRAFT, subjectVersionCode,
                current.currentVersion(), current.updatedAt());
            boolean linesChanged = !beforeLines.equals(lines);
            if (!linesChanged && current.equals(proposed)) return toDetail(current, beforeLines);
            List<String> columns = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
            var audit = beginEnterpriseReportAudit(route, "报表模板编辑", "报表模板", templateCode, "企业报表模板配置更新");
            ReportTemplateResponse updated = persistEnterpriseTemplate(scope, proposed, lines, columns, beforeLines, linesChanged);
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, updated, lines, columns);
            ReportTemplateVersionRow version = linesChanged ? verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns) : null;
            ReportTemplateDetailResponse detail = toDetail(actual, lines);
            var after = templateAuditState(actual, version);
            recordChangedTemplateItems(after, beforeLines, lines);
            audit.appendSuccess(auditJson(templateAuditState(current, null)), auditJson(after));
            return detail;
        }
    }

    private ReportTemplateDetailResponse saveSystemDraft(String templateCode, ReportTemplateDraftRequest request) {
        if (reportRoutes != null) return saveSystemDraftWithFixedTables(templateCode, request);
        ReportTemplateResponse current = requireSystemPresetForWrite(templateCode);
        if (PUBLISHED.equals(current.publishStatus())) {
            throw new BusinessException(2719, "\u5df2\u53d1\u5e03\u7684\u7cfb\u7edf\u6a21\u677f\u4e0d\u80fd\u76f4\u63a5\u4fee\u6539", HttpStatus.BAD_REQUEST);
        }
        List<ReportTemplateLineResponse> lines = normalizeLines("system", request.lines());
        ReportTemplateResponse updated = repository.saveSystemPreset(new ReportTemplateResponse(
            current.templateCode(),
            requireText(request.templateName(), "\u6a21\u677f\u540d\u79f0\u4e0d\u80fd\u4e3a\u7a7a"),
            current.accountingStandard(),
            current.reportType(),
            current.source(),
            current.sourceTemplateCode(),
            current.enabled(),
            true,
            lines.size(),
            DRAFT
        ));
        repository.saveSystemTemplateLines(templateCode, lines);
        ReportTemplateDetailResponse detail = toDetail("system", updated);
        auditService.record("system", "系统报表模板编辑", "报表模板", templateCode, current, detail);
        return detail;
    }

    private ReportTemplateDetailResponse saveSystemDraftWithFixedTables(
        String templateCode, ReportTemplateDraftRequest request
    ) {
        requireProductionReportInfrastructure();
        try (var scope = reportRoutes.currentSystemReportTemplateWrite(
            TenantTableRouteService.SystemReportTemplateWriteAction.EDIT_DRAFT)) {
            var lockedReference = systemTemplateVersionMapper.lockCurrentReferenceForSystemWrite(scope, templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            SystemReportTemplateCurrentRow currentRow = systemTemplateCurrentMapper
                .findCurrentForSystemWrite(scope, templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            if (!java.util.Objects.equals(lockedReference.currentVersion(), currentRow.currentVersion())) {
                throw new IllegalStateException("公共报表模板当前版本引用在锁定后发生变化");
            }
            ReportTemplateResponse current = toSystemListResponse(currentRow);
            if (PUBLISHED.equals(current.publishStatus())) {
                throw new BusinessException(2719, "已发布的系统模板不能直接修改", HttpStatus.BAD_REQUEST);
            }
            List<ReportTemplateLineResponse> lines = normalizeSystemTemplateLines(scope,
                current.subjectVersionCode(), request == null ? null : request.lines());
            List<ReportTemplateLineResponse> beforeLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForSystemWrite(scope, templateCode));
            requireTemplateLineCount(current.lineCount(), beforeLines);
            requireFixedLineDefinitionsPreserved(beforeLines, lines);
            List<String> columns = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
            ReportTemplateResponse proposed = new ReportTemplateResponse(current.templateCode(),
                requireText(request == null ? null : request.templateName(), "模板名称不能为空"),
                current.accountingStandard(), current.reportType(), current.source(), current.sourceTemplateCode(),
                current.enabled(), true, lines.size(), DRAFT, current.subjectVersionCode(),
                current.currentVersion(), current.updatedAt());
            boolean linesChanged = !beforeLines.equals(lines);
            if (!linesChanged && current.equals(proposed)) return toDetail(current, beforeLines);
            ReportTemplateResponse updated = persistSystemDraft(scope, proposed, lines, columns, beforeLines);
            var written = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                .orElseThrow(ReportTemplateService::invalidTemplateReadback);
            ReportTemplateResponse actual = toSystemListResponse(written);
            List<ReportTemplateLineResponse> actualLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForSystemWrite(scope, templateCode));
            requireSavedTemplateConfiguration(updated, lines, columns, actual, actualLines, written.visibleColumnsJson());
            ReportTemplateDetailResponse detail = toDetail(actual, actualLines);
            var after = templateAuditState(actual, null);
            recordChangedTemplateItems(after, beforeLines, actualLines);
            appendSystemTemplateAudit(scope, "系统报表模板编辑", templateCode,
                "公共报表模板配置更新", templateAuditState(current, null), after);
            return detail;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ReportTemplateDetailResponse publish(String tenantCode, String templateCode) {
        if (reportRoutes != null) return publishEnterpriseTemplateWithFixedTables(tenantCode, templateCode);
        ReportTemplateResponse current = requireEnterpriseTemplateForWrite(tenantCode, templateCode);
        List<ReportTemplateLineResponse> lines = repository.templateLines(tenantCode, templateCode);
        if (lines.isEmpty()) {
            throw new BusinessException(2705, "\u62a5\u8868\u6a21\u677f\u884c\u4e0d\u80fd\u4e3a\u7a7a", HttpStatus.BAD_REQUEST);
        }
        ReportTemplateResponse published = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            current.templateCode(),
            current.templateName(),
            current.accountingStandard(),
            current.reportType(),
            current.source(),
            current.sourceTemplateCode(),
            current.enabled(),
            current.systemPreset(),
            lines.size(),
            PUBLISHED,
            current.subjectVersionCode()
        ));
        savePublishedVersion(tenantCode, published, lines);
        ReportTemplateDetailResponse detail = toDetail(tenantCode, published);
        auditService.record(tenantCode, "报表模板发布", "报表模板", templateCode, current, detail);
        return detail;
    }

    private ReportTemplateDetailResponse publishEnterpriseTemplateWithFixedTables(String tenantCode, String templateCode) {
        requireProductionReportInfrastructure();
        var route = currentRoutedReportWrite(tenantCode);
        try (var scope = reportRoutes.currentReportWrite(route, TenantTableRouteService.ReportWriteAction.TEMPLATE_EDIT)) {
            EnterpriseReportTemplateCurrentRow currentRow = enterpriseTemplateCurrentMapper
                .findCurrentTemplateForWrite(scope, templateCode);
            if (currentRow == null) throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
            ReportTemplateResponse current = toEnterpriseListResponse(currentRow);
            List<ReportTemplateLineResponse> storedLines = reportLineResponses(
                enterpriseTemplateCurrentMapper.findLinesForWrite(scope, templateCode));
            requireTemplateLineCount(current.lineCount(), storedLines);
            if (storedLines.isEmpty()) throw new BusinessException(2705, "报表模板行不能为空", HttpStatus.BAD_REQUEST);
            if (current.subjectVersionCode() == null || current.subjectVersionCode().isBlank()) throw unknownSubjectVersion();
            List<ReportTemplateLineResponse> lines = normalizeEnterpriseTemplateLines(scope, tenantCode,
                current.subjectVersionCode(), storedLines);
            ReportTemplateResponse proposed = new ReportTemplateResponse(current.templateCode(), current.templateName(),
                current.accountingStandard(), current.reportType(), current.source(), current.sourceTemplateCode(),
                current.enabled(), false, lines.size(), PUBLISHED, current.subjectVersionCode(),
                current.currentVersion(), current.updatedAt());
            List<String> columns = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
            var audit = beginEnterpriseReportAudit(route, "报表模板发布", "报表模板", templateCode, "企业报表模板发布");
            ReportTemplateResponse published = persistEnterpriseTemplate(scope, proposed, lines, columns, storedLines, true);
            ReportTemplateResponse actual = readSavedEnterpriseTemplate(scope, published, lines, columns);
            var actualVersion = verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns);
            ReportTemplateDetailResponse detail = toDetail(actual, lines);
            audit.appendSuccess(auditJson(templateAuditState(current, null)), auditJson(templateAuditState(actual, actualVersion)));
            return detail;
        }
    }

    public ReportTemplateDetailResponse publishSystemPreset(String templateCode) {
        if (reportRoutes != null) {
            return writeSystemTemplateWithArchive(
                () -> new SystemTemplateWritePreparation<>(planSystemPublication(templateCode), null),
                (plan, archive) -> publishSystemPresetWithFixedTables(templateCode, plan.versionCode, archive));
        }
        if (systemPublicationTransaction != null) {
            return systemPublicationTransaction.execute(status -> publishLegacySystemPreset(templateCode));
        }
        return publishLegacySystemPreset(templateCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<SystemReportInitialDefinition.Option> listSystemInitialDefinitions() {
        if (creationAuthorization == null
            || !creationAuthorization.currentPlatformAllows("report:template_system_manage")
            || !creationAuthorization.currentPlatformAllows("report:template_publish")) {
            throw new BusinessException(3001, "无系统报表模板发布权限", HttpStatus.FORBIDDEN);
        }
        return SystemReportInitialDefinition.registered(objectMapper);
    }

    public ReportTemplateDetailResponse publishInitialSystemPreset(String templateCode, String expectedDefinitionSha256) {
        var action = TenantTableRouteService.SystemReportTemplateWriteAction.PUBLISH;
        return writeSystemTemplateWithArchive(() -> {
            try (var scope = reportRoutes.currentSystemReportTemplateWrite(action)) {
                SystemReportInitialDefinition.load(objectMapper, templateCode, expectedDefinitionSha256);
                if (systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode).isPresent()) {
                    throw SystemReportTemplatePublication.firstPublicationConflict();
                }
                return new SystemTemplateWritePreparation<>(
                    new SystemTemplateAuditArchivePlan(action, templateCode, "v1"), null);
            }
        }, (ignored, archive) -> {
            try (var scope = reportRoutes.currentSystemReportTemplateWrite(action)) {
                var definition = SystemReportInitialDefinition.load(objectMapper, templateCode, expectedDefinitionSha256);
                String subjectVersion = AccountingSubjectService.initializationPresetCode(definition.accountingStandard(),
                    definition.subjectFiscalYear(), null);
                var subjects = systemTemplateSubjectFacts(scope, subjectVersion, definition.subjectFiscalYear());
                AccountingSubjectService.requireFixedSystemPresetForReport(definition.subjectFiscalYear(), subjectVersion, subjects);
                var lines = normalizeLines(definition.lines(), line -> normalizeSubjectMappings(subjects, line));
                String time = Instant.now().toString();
                var published = new ReportTemplateResponse(templateCode, definition.templateName(),
                    reportStandardName(definition.accountingStandard().name()), definition.reportType(), SYSTEM_SOURCE,
                    null, true, true, lines.size(), PUBLISHED, subjectVersion, "v1", Instant.parse(time));
                var columns = definition.visibleColumns();
                var version = completeVersionRow(published, lines, columns, "v1", time, "SYSTEM_PUBLISH", "首次形成配置版本");
                systemTemplatePublication.create(scope, version, systemCurrentRow(published, columns, time),
                    lines.stream().map(line -> systemLineRow(templateCode, line)).toList());

                var written = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                    .orElseThrow(ReportTemplateService::invalidTemplateReadback);
                var actual = toSystemListResponse(written);
                var actualLines = systemReportLineResponses(systemTemplateCurrentMapper.findLinesForSystemWrite(scope, templateCode));
                requireSavedTemplateConfiguration(published, lines, columns, actual, actualLines, written.visibleColumnsJson());
                var actualVersion = systemTemplateVersionMapper.readCompleteVersionForWrite(scope, templateCode, "v1");
                requireSavedTemplateVersion(version, actualVersion);
                var after = templateAuditState(actual, actualVersion).put("initialDefinitionSha256",
                    expectedDefinitionSha256.toLowerCase(java.util.Locale.ROOT));
                reportRoutes.appendSystemReportTemplateSourceAudit(scope, new TenantTableRouteService.SystemReportTemplateAuditFacts(
                    "系统报表模板发布", templateCode, "公共报表模板首次发布", auditJson(Map.of("exists", false)),
                    auditJson(after), new SystemTemplatePublicationAuditSource(scope, actualVersion)), archive);
                return toDetail(actual, actualLines);
            }
        });
    }

    private <T> T writeSystemTemplateWithArchive(Supplier<SystemTemplateWritePreparation<T>> prepare,
        BiFunction<SystemTemplateAuditArchivePlan, TenantTableRouteService.SystemReportTemplateArchive, T> write) {
        requireProductionReportInfrastructure();
        if (systemPublicationTransaction == null || TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || (systemPublicationTransaction.getTransactionManager() instanceof ResourceTransactionManager manager
                && TransactionSynchronizationManager.hasResource(manager.getResourceFactory()))) {
            throw new TenantLifecycleFenceException("系统报表模板写入需要独立准备归档候选");
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            var preparation = Objects.requireNonNull(systemPublicationTransaction.execute(status -> prepare.get()));
            if (preparation.existing() != null) return preparation.existing();
            var plan = preparation.archivePlan();
            var archive = reportRoutes.prefetchSystemReportTemplateArchive(plan);
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return systemPublicationTransaction.execute(status -> {
                    if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("系统报表模板需要独立写入事务");
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    return write.apply(plan, archive);
                });
            } catch (SystemTemplateSourceChanged | ArchiveSnapshotChanged changed) {
                if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw changed;
            }
        }
        throw new TenantLifecycleFenceException("系统报表模板来源已变化，请重试");
    }

    private record SystemTemplateWritePreparation<T>(SystemTemplateAuditArchivePlan archivePlan, T existing) { }

    private ReportTemplateDetailResponse publishLegacySystemPreset(String templateCode) {
        ReportTemplateResponse current = requireSystemPresetForWrite(templateCode);
        List<ReportTemplateLineResponse> lines = repository.templateLines("system", templateCode);
        if (lines.isEmpty()) {
            throw new BusinessException(2705, "\u62a5\u8868\u6a21\u677f\u884c\u4e0d\u80fd\u4e3a\u7a7a", HttpStatus.BAD_REQUEST);
        }
        ReportTemplateResponse published = repository.saveSystemPreset(new ReportTemplateResponse(
            current.templateCode(),
            current.templateName(),
            current.accountingStandard(),
            current.reportType(),
            current.source(),
            current.sourceTemplateCode(),
            true,
            true,
            lines.size(),
            PUBLISHED
        ));
        savePublishedVersion("system", published, lines);
        ReportTemplateDetailResponse detail = toDetail("system", published);
        auditService.record("system", "系统报表模板发布", "报表模板", templateCode, current, detail);
        return detail;
    }

    private SystemTemplateAuditArchivePlan planSystemPublication(String templateCode) {
        try (var scope = reportRoutes.currentSystemReportTemplateWrite(
            TenantTableRouteService.SystemReportTemplateWriteAction.PUBLISH)) {
            systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            String versionCode = systemTemplateVersionMapper.planNextVersionForSystemPublication(scope, templateCode);
            return new SystemTemplateAuditArchivePlan(TenantTableRouteService.SystemReportTemplateWriteAction.PUBLISH,
                templateCode, versionCode);
        }
    }

    private ReportTemplateDetailResponse publishSystemPresetWithFixedTables(String templateCode, String plannedVersion,
        TenantTableRouteService.SystemReportTemplateArchive archive) {
        try (var scope = reportRoutes.currentSystemReportTemplateWrite(
            TenantTableRouteService.SystemReportTemplateWriteAction.PUBLISH)) {
            var lockedReference = systemTemplateVersionMapper.lockCurrentReferenceForSystemWrite(scope, templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            SystemReportTemplateCurrentRow currentRow = systemTemplateCurrentMapper
                .findCurrentForSystemWrite(scope, templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            if (!java.util.Objects.equals(lockedReference.currentVersion(), currentRow.currentVersion())) {
                throw new IllegalStateException("公共报表模板当前版本引用在锁定后发生变化");
            }
            ReportTemplateResponse current = toSystemListResponse(currentRow);
            List<ReportTemplateLineResponse> storedLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForSystemWrite(scope, templateCode));
            requireTemplateLineCount(current.lineCount(), storedLines);
            if (storedLines.isEmpty()) {
                throw new BusinessException(2705, "报表模板行不能为空", HttpStatus.BAD_REQUEST);
            }
            List<ReportTemplateLineResponse> lines = normalizeSystemTemplateLines(scope,
                current.subjectVersionCode(), storedLines);
            List<String> columns = visibleColumns(current.reportType(), currentRow.visibleColumnsJson());
            List<ReportTemplateVersionRow> versions = systemTemplateVersionMapper
                .findVersionsForSystemWrite(scope, templateCode);
            String versionCode = ReportTemplateVersionCode.next(versionCodes(versions));
            if (!versionCode.equals(plannedVersion)) throw new SystemTemplateSourceChanged();
            String updatedAt = Instant.now().toString();
            ReportTemplateResponse published = new ReportTemplateResponse(current.templateCode(),
                current.templateName(), current.accountingStandard(), current.reportType(), current.source(),
                current.sourceTemplateCode(), true, true, lines.size(), PUBLISHED, current.subjectVersionCode(),
                versionCode, Instant.parse(updatedAt));
            ReportTemplateVersionRow version = completeVersionRow(published, lines, columns, versionCode,
                updatedAt, "SYSTEM_PUBLISH", versionCode.equals("v1") ? "首次形成配置版本" : "影响表样或报表结果的配置变更");
            SystemReportTemplateCurrentRow updatedRow = systemCurrentRow(published, columns, updatedAt);
            List<SystemReportTemplateLineRow> persistedLines = lines.stream()
                .map(line -> systemLineRow(templateCode, line)).toList();
            systemTemplatePublication.publish(scope, version, updatedRow, persistedLines, storedLines.size());
            var written = systemTemplateCurrentMapper.findCurrentForSystemWrite(scope, templateCode)
                .orElseThrow(ReportTemplateService::invalidTemplateReadback);
            ReportTemplateResponse actual = toSystemListResponse(written);
            List<ReportTemplateLineResponse> actualLines = systemReportLineResponses(
                systemTemplateCurrentMapper.findLinesForSystemWrite(scope, templateCode));
            requireSavedTemplateConfiguration(published, lines, columns, actual, actualLines, written.visibleColumnsJson());
            var actualVersion = systemTemplateVersionMapper.readCompleteVersionForWrite(scope, templateCode, versionCode);
            requireSavedTemplateVersion(version, actualVersion);
            ReportTemplateDetailResponse detail = toDetail(actual, actualLines);
            var source = new SystemTemplatePublicationAuditSource(scope, actualVersion);
            reportRoutes.appendSystemReportTemplateSourceAudit(scope, new TenantTableRouteService.SystemReportTemplateAuditFacts(
                "系统报表模板发布", templateCode, "公共报表模板发布", auditJson(templateAuditState(current, null)),
                auditJson(templateAuditState(actual, actualVersion)), source), archive);
            return detail;
        }
    }

    private static final class SystemTemplateSourceChanged extends RuntimeException { }

    /** 经原写权限定位的草稿编码或预计发布版本，仅用于锁外预取。 */
    public static final class SystemTemplateAuditArchivePlan {
        private final TenantTableRouteService.SystemReportTemplateWriteAction action;
        private final String templateCode;
        private final String versionCode;
        private final AuditEventIdentity identity;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security = SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request = RequestContextHolder.getRequestAttributes();

        private SystemTemplateAuditArchivePlan(TenantTableRouteService.SystemReportTemplateWriteAction action,
            String templateCode, String versionCode) {
            this.action = action;
            this.templateCode = templateCode;
            this.versionCode = versionCode;
            this.identity = switch (action) {
                case COPY_DRAFT -> systemDraftCopyIdentity(templateCode);
                case PUBLISH -> systemPublicationIdentity(templateCode, versionCode);
                default -> throw new IllegalArgumentException("模板动作不支持来源审计预取");
            };
            requireCurrent();
        }

        public AuditEventIdentity identity() {
            requireCurrent();
            return identity;
        }

        public TenantTableRouteService.SystemReportTemplateWriteAction action() { return action; }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
                || !"system".equals(principal.tenantCode()) || !"system".equals(principal.homeTenantCode())
                || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("系统报表模板归档来源已失效");
            }
        }
    }

    private static AuditEventIdentity systemPublicationIdentity(String templateCode, String versionCode) {
        // 版本号无斜杠，最后一个斜杠无歧义地分开两个原值。
        return new AuditEventIdentity("report.system-template.publication.v1", templateCode + "/" + versionCode, null);
    }

    private static AuditEventIdentity systemDraftCopyIdentity(String templateCode) {
        return new AuditEventIdentity("report.system-template.copy-created.v1", templateCode, null);
    }

    public sealed interface SystemTemplateAuditSource
        permits SystemTemplatePublicationAuditSource, SystemTemplateDraftCopyAuditSource {
        TenantTableRouteService.SystemReportTemplateWriteAction action();
        AuditEventIdentity claim(TenantTableRouteService.SystemReportTemplateWriteScope scope, String templateCode);
        Instant occurredAt();
    }

    /** 只在当前发布事务追加并读回从未使用的不可变版本后签发。 */
    public static final class SystemTemplatePublicationAuditSource implements SystemTemplateAuditSource {
        private final TenantTableRouteService.SystemReportTemplateWriteScope scope;
        private final ReportTemplateVersionRow version;
        private boolean consumed;

        private SystemTemplatePublicationAuditSource(TenantTableRouteService.SystemReportTemplateWriteScope scope,
            ReportTemplateVersionRow version) {
            this.scope = scope;
            this.version = version;
        }

        @Override public TenantTableRouteService.SystemReportTemplateWriteAction action() {
            return TenantTableRouteService.SystemReportTemplateWriteAction.PUBLISH;
        }

        @Override public AuditEventIdentity claim(TenantTableRouteService.SystemReportTemplateWriteScope current, String templateCode) {
            scope.checkCurrentAction();
            if (current != scope || consumed || !version.templateCode().equals(templateCode)) {
                throw new TenantLifecycleFenceException("报表发布审计来源不属于当前发布事务");
            }
            consumed = true;
            return systemPublicationIdentity(version.templateCode(), version.versionCode());
        }

        @Override public Instant occurredAt() { return Instant.parse(version.originalPublishedAtIso()); }
    }

    /** 只由固定复制入口在草稿主行和项目行完整写后读回后签发。 */
    private static final class SystemTemplateDraftCopyAuditSource implements SystemTemplateAuditSource {
        private final TenantTableRouteService.SystemReportTemplateWriteScope scope;
        private final ReportTemplateResponse draft;
        private boolean consumed;

        private SystemTemplateDraftCopyAuditSource(TenantTableRouteService.SystemReportTemplateWriteScope scope,
            ReportTemplateResponse draft) {
            this.scope = scope;
            this.draft = draft;
        }

        @Override public TenantTableRouteService.SystemReportTemplateWriteAction action() {
            return TenantTableRouteService.SystemReportTemplateWriteAction.COPY_DRAFT;
        }

        @Override public AuditEventIdentity claim(TenantTableRouteService.SystemReportTemplateWriteScope current, String templateCode) {
            scope.checkCurrentAction();
            if (current != scope || consumed || !draft.systemPreset() || !DRAFT.equals(draft.publishStatus())
                || !draft.templateCode().equals(templateCode)) throw invalidTemplateReadback();
            consumed = true;
            return systemDraftCopyIdentity(draft.templateCode());
        }

        @Override public Instant occurredAt() { return Objects.requireNonNull(draft.updatedAt()); }
    }

    private ReportTemplateResponse readSavedEnterpriseTemplate(TenantTableRouteService.ReportWriteScope scope,
        ReportTemplateResponse expected, List<ReportTemplateLineResponse> lines, List<String> columns) {
        ReportTemplateResponse actual = readSavedEnterpriseTemplateHeader(scope, expected, columns);
        List<ReportTemplateLineResponse> actualLines = reportLineResponses(
            enterpriseTemplateCurrentMapper.findLinesForWrite(scope, expected.templateCode()));
        if (!lines.equals(actualLines)) throw invalidTemplateReadback();
        return actual;
    }

    private ReportTemplateResponse readSavedEnterpriseTemplateHeader(TenantTableRouteService.ReportWriteScope scope,
        ReportTemplateResponse expected, List<String> columns) {
        var written = enterpriseTemplateCurrentMapper.findCurrentTemplateForWrite(scope, expected.templateCode());
        if (written == null) throw invalidTemplateReadback();
        ReportTemplateResponse actual = toEnterpriseListResponse(written);
        requireSavedTemplateColumns(expected, columns, actual, written.visibleColumnsJson());
        return actual;
    }

    private ReportTemplateVersionRow verifySavedEnterpriseTemplateVersion(TenantTableRouteService.ReportWriteScope scope,
        ReportTemplateResponse actual, List<ReportTemplateLineResponse> lines, List<String> columns) {
        return verifySavedEnterpriseTemplateVersion(scope, actual, lines, columns, null);
    }

    private ReportTemplateVersionRow verifySavedEnterpriseTemplateVersion(TenantTableRouteService.ReportWriteScope scope,
        ReportTemplateResponse actual, List<ReportTemplateLineResponse> lines, List<String> columns,
        ReportTemplateVersionRow systemSource) {
        var version = enterpriseTemplateVersionMapper.readCompleteVersionForWrite(scope, actual.templateCode(), actual.currentVersion());
        requireSavedTemplateVersion(businessTemplateVersion(actual, lines, columns, systemSource), version);
        return version;
    }

    private void requireSavedTemplateConfiguration(ReportTemplateResponse expected, List<ReportTemplateLineResponse> expectedLines,
        List<String> expectedColumns, ReportTemplateResponse actual, List<ReportTemplateLineResponse> actualLines,
        String storedColumns) {
        if (!expectedLines.equals(actualLines)) throw invalidTemplateReadback();
        requireSavedTemplateColumns(expected, expectedColumns, actual, storedColumns);
    }

    private void requireSavedTemplateColumns(ReportTemplateResponse expected, List<String> expectedColumns,
        ReportTemplateResponse actual, String storedColumns) {
        List<String> actualColumns = readReportJson(storedColumns, new TypeReference<List<String>>() {});
        if (!expected.equals(actual) || !expectedColumns.equals(actualColumns)) {
            throw invalidTemplateReadback();
        }
    }

    private static void requireSavedTemplateVersion(ReportTemplateVersionRow expected, ReportTemplateVersionRow actual) {
        if (!expected.templateCode().equals(actual.templateCode()) || !expected.versionCode().equals(actual.versionCode())
            || !expected.contentSha256().equals(actual.contentSha256()) || !expected.versionOrigin().equals(actual.versionOrigin())
            || !expected.originalPublishedAtIso().equals(actual.originalPublishedAtIso()) || !expected.reason().equals(actual.reason())
            || !expected.operatorName().equals(actual.operatorName()) || !expected.changeSummary().equals(actual.changeSummary())) {
            throw invalidTemplateReadback();
        }
    }

    private ObjectNode templateAuditState(ReportTemplateResponse template, ReportTemplateVersionRow version) {
        var state = objectMapper.createObjectNode().put("templateCode", template.templateCode())
            .put("templateName", template.templateName()).put("currentVersion", template.currentVersion())
            .put("publishStatus", template.publishStatus())
            .put("enabled", template.enabled()).put("subjectVersionCode", template.subjectVersionCode())
            .put("lineCount", template.lineCount());
        if (version != null) {
            state.put("configurationSha256", version.contentSha256()).put("versionCreatedAt", version.originalPublishedAtIso())
                .put("versionOrigin", version.versionOrigin()).put("reason", version.reason());
        }
        return state;
    }

    private ObjectNode columnAuditState(ReportTemplateResponse template, List<String> columns) {
        var state = objectMapper.createObjectNode().put("currentVersion", template.currentVersion());
        var values = state.putArray("visibleColumns");
        columns.forEach(values::add);
        return state;
    }

    private ObjectNode templateCopyBefore(ReportTemplateResponse source) {
        return objectMapper.createObjectNode().put("exists", false).put("sourceTemplateCode", source.templateCode())
            .put("sourceVersion", source.currentVersion());
    }

    private ObjectNode publishedPresetCopyBefore(ReportTemplateResponse source, ReportTemplateVersionRow version) {
        return templateCopyBefore(source).put("sourceContentSha256", version.contentSha256());
    }

    private static void recordChangedTemplateItems(ObjectNode after, List<ReportTemplateLineResponse> beforeLines,
        List<ReportTemplateLineResponse> afterLines) {
        var oldItems = new LinkedHashMap<String, ReportTemplateLineResponse>();
        beforeLines.forEach(line -> oldItems.put(line.itemKey(), line));
        var changed = after.putArray("changedItemKeys");
        for (var line : afterLines) {
            if (!line.equals(oldItems.remove(line.itemKey()))) changed.add(line.itemKey());
        }
        oldItems.keySet().forEach(changed::add);
    }

    private static IllegalStateException invalidTemplateReadback() {
        return new IllegalStateException("报表模板保存后的当前配置或不可变版本与本次写入不符");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<ReportTemplateVersionResponse> versions(String tenantCode, String templateCode) {
        if (reportRoutes == null) {
            ReportTemplateResponse template = requireTemplate(tenantCode, templateCode);
            return versionsForTemplate(tenantCode, template).stream()
                .map(version -> new ReportTemplateVersionResponse(version.versionCode(), version.publishedAt(),
                    version.reason(), displayOperator(version.operator()), version.changeSummary()))
                .toList();
        }
        if ("system".equals(tenantCode)) {
            systemTemplateCurrentMapper.findCurrent(templateCode)
                .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
            return systemTemplateVersionMapper.findVersions(templateCode).stream()
                .map(version -> reportVersionResponse(version,
                    SystemReportInitialDefinition.isRegistered(templateCode) && "v1".equals(version.versionCode())
                        ? version.contentSha256() : null))
                .toList();
        }
        try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
            tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VERSION_VIEW)) {
            EnterpriseReportTemplateCurrentRow enterprise = enterpriseTemplateCurrentMapper
                .findCurrentTemplatesForRead(scope).stream()
                .filter(row -> templateCode != null && templateCode.equals(row.templateCode()))
                .findFirst().orElse(null);
            if (enterprise != null) {
                List<ReportTemplateVersionRow> versions = enterpriseTemplateVersionMapper
                    .findVersionsForReportRead(scope, templateCode);
                if (!versions.isEmpty() || enterprise.sourceTemplateCode() == null
                    || enterprise.sourceTemplateCode().isBlank()) {
                    return reportVersionResponses(versions);
                }
                return reportVersionResponses(systemTemplateVersionMapper.findVersions(enterprise.sourceTemplateCode()));
            }
            ReportTemplateResponse preset = systemTemplateCurrentMapper.findCurrent(templateCode)
                .map(this::toSystemListResponse)
                .filter(this::isEnterpriseVisiblePreset)
                .orElseThrow(() -> new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND));
            return reportVersionResponses(systemTemplateVersionMapper.findVersions(preset.templateCode()));
        }
    }

    private List<ReportTemplateVersionResponse> reportVersionResponses(List<ReportTemplateVersionRow> versions) {
        return versions.stream().map(version -> reportVersionResponse(version, null)).toList();
    }

    private ReportTemplateVersionResponse reportVersionResponse(ReportTemplateVersionRow version, String configurationSha256) {
        return new ReportTemplateVersionResponse(
            version.versionCode(), version.originalPublishedAtIso() == null ? null : Instant.parse(version.originalPublishedAtIso()),
            version.reason(), displayOperator(version.operatorName()), version.changeSummary(), configurationSha256);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public ReportTemplatePreviewResponse preview(String tenantCode, String templateCode) {
        return preview(tenantCode, templateCode, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public ReportTemplatePreviewResponse preview(String tenantCode, String templateCode, String versionCode) {
        ReportTemplateDetailResponse detail;
        List<ReportTemplateLineResponse> lines;
        if (reportRoutes == null) {
            detail = detail(tenantCode, templateCode);
            lines = versionCode == null || versionCode.isBlank()
                ? detail.lines()
                : versionsForTemplate(tenantCode, requireTemplate(tenantCode, templateCode)).stream()
                    .filter(version -> versionCode.equals(version.versionCode()))
                    .findFirst()
                    .orElseThrow(() -> new BusinessException(2731, "已发布模板版本不存在", HttpStatus.NOT_FOUND))
                    .lines();
        } else if ("system".equals(tenantCode)) {
            detail = detail(tenantCode, templateCode);
            lines = versionCode == null || versionCode.isBlank()
                ? detail.lines()
                : reportVersionLines(systemTemplateVersionMapper.findVersion(templateCode, versionCode));
        } else {
            try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
                tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VIEW)) {
                detail = routedDetail(scope, templateCode);
                lines = versionCode == null || versionCode.isBlank()
                    ? detail.lines()
                    : reportVersionLines(detail.systemPreset()
                        ? systemTemplateVersionMapper.findVersionForReportRead(scope, templateCode, versionCode)
                        : enterpriseTemplateVersionMapper.findVersionForReportRead(scope, templateCode, versionCode));
            }
        }
        EnabledAccountingPeriodResponse period = previewPeriod(tenantCode);
        List<ReportTemplatePreviewRowResponse> rows = lines.stream()
            .map(line -> new ReportTemplatePreviewRowResponse(
                line.lineNo(),
                line.itemKey(),
                line.itemCode(),
                line.itemName(),
                line.itemType(),
                line.displayType(),
                line.displayFormat(),
                line.indentLevel(),
                Boolean.TRUE.equals(line.bold()),
                Boolean.TRUE.equals(line.visible()),
                line.remark(),
                line.sourceSubjects(),
                line.sourceSubjectMappings(),
                line.formula(),
                ""
            ))
            .toList();
        return new ReportTemplatePreviewResponse(
            detail.templateCode(),
            detail.templateName(),
            detail.reportType(),
            period.year(),
            period.month(),
            rows
        );
    }

    private List<ReportTemplateLineResponse> reportVersionLines(
        java.util.Optional<ReportTemplateVersionRow> version
    ) {
        ReportTemplateVersionRow row = version.orElseThrow(
            () -> new BusinessException(2731, "已发布模板版本不存在", HttpStatus.NOT_FOUND));
        List<ReportTemplateLineResponse> lines = readReportJson(
            row.linesJson(), new TypeReference<List<ReportTemplateLineResponse>>() {});
        if (lines == null) throw new IllegalArgumentException("报表模板版本行配置缺失");
        return lines;
    }

    private void savePublishedVersion(String tenantCode, ReportTemplateResponse template, List<ReportTemplateLineResponse> lines) {
        int next = repository.templateVersions(tenantCode, template.templateCode()).size() + 1;
        repository.saveTemplateVersion(tenantCode, template.templateCode(), new ReportTemplateVersionSnapshot(
            "v" + next,
            java.time.Instant.now(),
            List.copyOf(lines),
            next == 1 ? "首次形成配置版本" : "影响表样或报表结果的配置变更",
            currentOperator(),
            template.reportType() + "模板配置，共" + lines.size() + "行"
        ));
    }

    private ReportTemplateResponse withVersionMetadata(String tenantCode, ReportTemplateResponse template) {
        if (reportRoutes != null) {
            ReportTemplateVersionRow currentVersion = null;
            if (template.systemPreset()) {
                if (template.currentVersion() != null && !template.currentVersion().isBlank()) {
                    currentVersion = systemTemplateVersionMapper.findVersion(template.templateCode(),
                        template.currentVersion()).orElse(null);
                }
            } else {
                try (TenantTableRouteService.ReportReadScope scope = reportRoutes.currentReportRead(
                    tenantCode, TenantTableRouteService.ReportReadAction.TEMPLATE_VERSION_VIEW)) {
                    if (template.currentVersion() != null && !template.currentVersion().isBlank()) {
                        currentVersion = enterpriseTemplateVersionMapper.findVersionForReportRead(scope,
                            template.templateCode(), template.currentVersion()).orElse(null);
                    }
                }
            }
            return new ReportTemplateResponse(template.templateCode(), template.templateName(),
                template.accountingStandard(), template.reportType(), template.source(), template.sourceTemplateCode(),
                template.enabled(), template.systemPreset(), template.lineCount(), template.publishStatus(),
                template.subjectVersionCode(), currentVersion == null ? template.currentVersion() : currentVersion.versionCode(),
                currentVersion == null ? template.updatedAt() : Instant.parse(currentVersion.originalPublishedAtIso()));
        }
        String scope = template.systemPreset() ? "system" : tenantCode;
        ReportTemplateVersionSnapshot latest = repository.templateVersions(scope, template.templateCode()).stream()
            .max(Comparator.comparing(ReportTemplateVersionSnapshot::publishedAt)).orElse(null);
        return new ReportTemplateResponse(template.templateCode(), template.templateName(), template.accountingStandard(),
            template.reportType(), template.source(), template.sourceTemplateCode(), template.enabled(), template.systemPreset(),
            template.lineCount(), template.publishStatus(), template.subjectVersionCode(),
            latest == null ? null : latest.versionCode(), latest == null ? null : latest.publishedAt());
    }

    private ReportTemplateVersionRow completeVersionRow(ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, List<String> visibleColumns, String versionCode,
        String updatedAt, String origin, String reason) {
        return completeVersionRow(template, lines, visibleColumns, versionCode, updatedAt, origin, reason, null);
    }

    private ReportTemplateVersionRow completeVersionRow(ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, List<String> visibleColumns, String versionCode,
        String updatedAt, String origin, String reason, ReportTemplateVersionRow systemSource) {
        if (template == null || lines == null || visibleColumns == null || versionCode == null
            || template.subjectVersionCode() == null || template.subjectVersionCode().isBlank()
            || !versionCode.matches("v[1-9][0-9]*")) throw unknownSubjectVersion();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("templateCode", template.templateCode());
        metadata.put("templateName", template.templateName());
        metadata.put("accountingStandard", template.accountingStandard());
        metadata.put("reportType", template.reportType());
        metadata.put("source", template.source());
        metadata.put("sourceTemplateCode", template.sourceTemplateCode());
        if (systemSource != null) {
            if (!"v1".equals(versionCode) || !ENTERPRISE_SOURCE.equals(template.source())
                || !systemSource.templateCode().equals(template.sourceTemplateCode())) throw invalidTemplateReadback();
            metadata.put("sourceVersion", systemSource.versionCode());
            metadata.put("sourceContentSha256", systemSource.contentSha256());
        }
        metadata.put("enabled", template.enabled());
        metadata.put("systemPreset", template.systemPreset());
        metadata.put("lineCount", lines.size());
        metadata.put("publishStatus", template.publishStatus());
        metadata.put("subjectVersionCode", template.subjectVersionCode());
        metadata.put("currentVersion", versionCode);
        metadata.put("updatedAt", updatedAt);
        String metadataJson = writeJson(metadata, "报表模板版本元数据无法编码");
        String linesJson = writeJson(lines, "报表模板版本行无法编码");
        String columnsJson = writeJson(visibleColumns, "报表模板列设置无法编码");
        String digest = ReportTemplateVersionIntegrity.configurationSha256(metadataJson, linesJson,
            columnsJson, template.subjectVersionCode());
        return new ReportTemplateVersionRow(template.templateCode(), versionCode, "COMPLETE", origin, "[]",
            null, null, metadataJson, linesJson, columnsJson, template.subjectVersionCode(), updatedAt,
            reason, currentOperator(), template.reportType() + "模板配置，共" + lines.size() + "行", digest);
    }

    private String writeJson(Object value, String message) {
        try { return objectMapper.writeValueAsString(value); }
        catch (JsonProcessingException failure) { throw new IllegalArgumentException(message, failure); }
    }

    private EnterpriseReportTemplateCurrentRow enterpriseCurrentRow(ReportTemplateResponse template,
        List<String> columns, String updatedAt) {
        return new EnterpriseReportTemplateCurrentRow(template.templateCode(), template.templateName(),
            template.accountingStandard(), template.reportType(), template.source(), template.sourceTemplateCode(),
            template.enabled() ? 1 : 0, (long) template.lineCount(), template.publishStatus(),
            template.subjectVersionCode(), template.currentVersion(), writeJson(columns, "企业模板列设置无法编码"), updatedAt);
    }

    private SystemReportTemplateCurrentRow systemCurrentRow(ReportTemplateResponse template,
        List<String> columns, String updatedAt) {
        return new SystemReportTemplateCurrentRow(template.templateCode(), template.templateName(),
            template.accountingStandard(), template.reportType(), template.source(), template.sourceTemplateCode(),
            template.enabled() ? 1 : 0, (long) template.lineCount(), template.publishStatus(),
            template.subjectVersionCode(), template.currentVersion(), writeJson(columns, "公共模板列设置无法编码"), updatedAt);
    }

    private EnterpriseReportTemplateLineRow enterpriseLineRow(String templateCode, ReportTemplateLineResponse line) {
        return new EnterpriseReportTemplateLineRow(templateCode, line.itemKey(), line.lineNo(), line.itemCode(),
            line.itemName(), line.itemType(), line.displayType(), line.displayFormat(), line.indentLevel(),
            flagValue(line.bold()), flagValue(line.visible()), line.remark(),
            writeJson(line.sourceSubjects(), "企业模板科目列表无法编码"),
            ReportTemplateLineSources.encode(line), line.formula());
    }

    private SystemReportTemplateLineRow systemLineRow(String templateCode, ReportTemplateLineResponse line) {
        return new SystemReportTemplateLineRow(templateCode, line.itemKey(), line.lineNo(), line.itemCode(),
            line.itemName(), line.itemType(), line.displayType(), line.displayFormat(), line.indentLevel(),
            flagValue(line.bold()), flagValue(line.visible()), line.remark(),
            writeJson(line.sourceSubjects(), "公共模板科目列表无法编码"),
            ReportTemplateLineSources.encode(line), line.formula());
    }

    private Integer flagValue(Boolean value) { return value == null ? null : value ? 1 : 0; }

    private List<String> versionCodes(List<ReportTemplateVersionRow> versions) {
        if (versions == null) throw new IllegalStateException("报表模板历史版本读取结果无效");
        return versions.stream().map(ReportTemplateVersionRow::versionCode).toList();
    }

    private ReportTemplateResponse persistEnterpriseTemplate(
        TenantTableRouteService.ReportWriteScope scope, ReportTemplateResponse proposed,
        List<ReportTemplateLineResponse> lines, List<String> visibleColumns,
        List<ReportTemplateLineResponse> previousLines, boolean appendVersion
    ) {
        return persistEnterpriseTemplate(scope, proposed, lines, visibleColumns, previousLines, appendVersion, null);
    }

    private ReportTemplateResponse persistEnterpriseTemplate(
        TenantTableRouteService.ReportWriteScope scope, ReportTemplateResponse proposed,
        List<ReportTemplateLineResponse> lines, List<String> visibleColumns,
        List<ReportTemplateLineResponse> previousLines, boolean appendVersion, ReportTemplateVersionRow systemSource
    ) {
        if (scope == null || proposed == null || lines == null || lines.isEmpty()) {
            throw new BusinessException(2705, "报表模板行不能为空", HttpStatus.BAD_REQUEST);
        }
        boolean insertParent = previousLines == null;
        String updatedAt = Instant.now().toString();
        String versionCode = proposed.currentVersion();
        if (appendVersion) {
            List<ReportTemplateVersionRow> retained = enterpriseTemplateVersionMapper
                .findVersionsForWrite(scope, proposed.templateCode());
            if (insertParent && !retained.isEmpty()) {
                throw new IllegalStateException("新建企业报表模板编码已有历史版本事实");
            }
            if (!insertParent && ((proposed.currentVersion() == null && !retained.isEmpty())
                || (proposed.currentVersion() != null && retained.stream()
                    .noneMatch(row -> proposed.currentVersion().equals(row.versionCode()))))) {
                throw new IllegalStateException("企业报表模板当前版本未对应真实历史版本");
            }
            versionCode = ReportTemplateVersionCode.next(versionCodes(retained));
        }
        ReportTemplateResponse saved = new ReportTemplateResponse(proposed.templateCode(), proposed.templateName(),
            proposed.accountingStandard(), proposed.reportType(), proposed.source(), proposed.sourceTemplateCode(),
            proposed.enabled(), false, lines.size(), proposed.publishStatus(), proposed.subjectVersionCode(),
            versionCode, Instant.parse(updatedAt));
        EnterpriseReportTemplateCurrentRow row = enterpriseCurrentRow(saved, visibleColumns, updatedAt);
        int affected = insertParent ? enterpriseTemplateCurrentMapper.insertCurrentForWrite(scope, row)
            : enterpriseTemplateCurrentMapper.updateCurrentForWrite(scope, row);
        if (affected != 1) throw new IllegalStateException("企业报表模板当前行写入结果不符合约束");
        if (insertParent || !previousLines.equals(lines)) {
            if (!insertParent && enterpriseTemplateCurrentMapper.deleteLinesForWrite(scope, saved.templateCode())
                    != previousLines.size()) throw invalidTemplateReadback();
            for (ReportTemplateLineResponse line : lines) {
                if (enterpriseTemplateCurrentMapper.insertLineForWrite(scope,
                    enterpriseLineRow(saved.templateCode(), line)) != 1) {
                    throw new IllegalStateException("企业报表模板项目行写入结果不符合约束");
                }
            }
        }
        if (appendVersion) {
            ReportTemplateVersionRow version = businessTemplateVersion(saved, lines, visibleColumns, systemSource);
            if (enterpriseTemplateVersionMapper.appendForWrite(scope, version) != 1) {
                throw new IllegalStateException("企业报表模板完整版本追加结果不符合约束");
            }
        }
        return saved;
    }

    private ReportTemplateVersionRow businessTemplateVersion(ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines, List<String> columns, ReportTemplateVersionRow systemSource) {
        String versionCode = template.currentVersion();
        return completeVersionRow(template, lines, columns, versionCode, template.updatedAt().toString(), "BUSINESS_SAVE",
            "v1".equals(versionCode) ? "首次形成配置版本" : "影响表样或报表结果的配置变更", systemSource);
    }

    private ReportTemplateResponse persistSystemDraft(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        ReportTemplateResponse proposed, List<ReportTemplateLineResponse> lines, List<String> visibleColumns,
        List<ReportTemplateLineResponse> previousLines) {
        if (scope == null || proposed == null || lines == null || lines.isEmpty()) {
            throw new BusinessException(2705, "报表模板行不能为空", HttpStatus.BAD_REQUEST);
        }
        boolean insertParent = previousLines == null;
        String updatedAt = Instant.now().toString();
        ReportTemplateResponse saved = new ReportTemplateResponse(proposed.templateCode(), proposed.templateName(),
            proposed.accountingStandard(), proposed.reportType(), proposed.source(), proposed.sourceTemplateCode(),
            proposed.enabled(), true, lines.size(), DRAFT, proposed.subjectVersionCode(),
            proposed.currentVersion(), Instant.parse(updatedAt));
        SystemReportTemplateCurrentRow row = systemCurrentRow(saved, visibleColumns, updatedAt);
        int affected = insertParent ? systemTemplateConfigurationMapper.insertCurrentForSystemWrite(scope, row)
            : systemTemplateConfigurationMapper.updateCurrentForSystemWrite(scope, row);
        if (affected != 1) throw new IllegalStateException("公共报表模板当前行写入结果不符合约束");
        if (!insertParent) {
            if (previousLines.equals(lines)) return saved;
            if (systemTemplateConfigurationMapper.deleteCurrentLinesForSystemWrite(scope, saved.templateCode())
                    != previousLines.size()) throw invalidTemplateReadback();
        }
        for (ReportTemplateLineResponse line : lines) {
            if (systemTemplateConfigurationMapper.insertCurrentLineForSystemWrite(scope,
                systemLineRow(saved.templateCode(), line)) != 1) {
                throw new IllegalStateException("公共报表模板项目行写入结果不符合约束");
            }
        }
        return saved;
    }

    private String auditJson(Object snapshot) {
        JsonNode value = objectMapper.valueToTree(snapshot);
        JsonNode object = value != null && value.isObject()
            ? value : objectMapper.createObjectNode().set("value", value);
        return writeJson(object, "报表模板审计快照无法编码");
    }

    private void appendEnterpriseTemplateAudit(TenantTableRouteService.BusinessWriteRoute route,
        String action, String templateCode, String summary, Object before, Object after) {
        beginEnterpriseReportAudit(route, action, "报表模板", templateCode, summary)
            .appendSuccess(auditJson(before), auditJson(after));
    }

    private TenantBusinessAuditWriter.Context beginEnterpriseReportAudit(TenantTableRouteService.BusinessWriteRoute route,
        String action, String targetType, String templateCode) {
        return beginEnterpriseReportAudit(route, action, targetType, templateCode, action);
    }

    private TenantBusinessAuditWriter.Context beginEnterpriseReportAudit(TenantTableRouteService.BusinessWriteRoute route,
        String action, String targetType, String templateCode, String summary) {
        var appendScope = reportRoutes.currentHomeBusinessAuditAppend(route);
        return tenantBusinessAuditWriter.begin(appendScope,
            new TenantBusinessAuditWriter.ActionFacts("10", action, targetType, templateCode, summary));
    }

    private void appendSystemTemplateAudit(TenantTableRouteService.SystemReportTemplateWriteScope scope,
        String action, String templateCode, String summary, Object before, Object after) {
        reportRoutes.appendSystemReportTemplateAudit(scope,
            new TenantTableRouteService.SystemReportTemplateAuditFacts(action, templateCode, summary,
                auditJson(before), auditJson(after)));
    }

    private void requireProductionReportInfrastructure() {
        if (reportRoutes == null || enterpriseTemplateCurrentMapper == null || enterpriseTemplateVersionMapper == null
            || systemTemplateCurrentMapper == null || systemTemplateVersionMapper == null || objectMapper == null
            || enterpriseGenerationRuleMapper == null || tenantBusinessAuditWriter == null
            || accountingSubjectMapper == null || accountingSubjectVersionMapper == null
            || systemTemplateConfigurationMapper == null || systemTemplatePublication == null) {
            throw new IllegalStateException("报表模板固定表生产依赖不完整");
        }
    }

    private void requireEnterpriseTenant(String tenantCode) {
        if (tenantCode == null || tenantCode.isBlank() || "system".equals(tenantCode)) {
            throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
        }
    }

    private void requireTemplateLineCount(int expected, List<ReportTemplateLineResponse> lines) {
        if (expected < 0 || lines == null || expected != lines.size()) {
            throw new IllegalStateException("报表模板当前行数与项目行事实不一致");
        }
    }

    private void requireGeneratedTemplateCode(String templateCode) {
        if (templateCode == null || templateCode.isBlank() || templateCode.codePointCount(0, templateCode.length()) > 128) {
            throw new BusinessException(2706, "报表模板编码超出可保存范围", HttpStatus.BAD_REQUEST);
        }
    }

    private EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow defaultGenerationRule(ReportTemplateResponse template) {
        return defaultGenerationRule(template.templateCode(), template.templateName(), template.reportType());
    }

    private EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow defaultGenerationRule(String templateCode,
        String templateName, String reportType) {
        List<String> periodTypes = List.of("MONTH", "QUARTER", "HALF_YEAR", "YEAR");
        String ruleName = templateName + "自动生成规则";
        String periodLabel = periodLabels(periodTypes);
        String trialBasis = "正式口径（仅已记账凭证）";
        String generationMode = "结账自动生成并支持手动生成";
        requireGenerationRuleCapacity(ruleName, templateName, reportType, periodLabel, trialBasis, generationMode);
        return new EnterpriseReportGenerationRuleMapper.ReportGenerationRuleRow(templateCode, ruleName,
            templateName, reportType, encodePeriodTypes(periodTypes), periodLabel, trialBasis, generationMode, 1);
    }

    private void requireEnterpriseRoute(TenantTableRouteService.BusinessWriteRoute route, String tenantCode) {
        if (route == null || tenantCode == null || !tenantCode.equals(route.getTenantCode())) {
            throw new TenantLifecycleFenceException("报表模板企业与当前身份不一致");
        }
    }

    private ReportTemplateResponse toEnterpriseListResponse(EnterpriseReportTemplateCurrentRow row) {
        return toListResponse(row.templateCode(), row.templateName(), row.accountingStandard(), row.reportType(),
            row.source(), row.sourceTemplateCode(), row.enabled(), row.lineCount(), row.publishStatus(),
            row.subjectVersionCode(), row.currentVersion(), row.originalUpdatedAtIso(), false);
    }

    private ReportTemplateResponse toSystemListResponse(SystemReportTemplateCurrentRow row) {
        return toListResponse(row.templateCode(), row.templateName(), row.accountingStandard(), row.reportType(),
            row.source(), row.sourceTemplateCode(), row.enabled(), row.lineCount(), row.publishStatus(),
            row.subjectVersionCode(), row.currentVersion(), row.originalUpdatedAtIso(), true);
    }

    private ReportTemplateResponse toListResponse(
        String templateCode, String templateName, String accountingStandard, String reportType, String source,
        String sourceTemplateCode, Integer enabled, Long lineCount, String publishStatus, String subjectVersionCode,
        String currentVersion, String updatedAt, boolean systemPreset
    ) {
        if (enabled == null || (enabled != 0 && enabled != 1) || lineCount == null || lineCount < 0) {
            throw new IllegalArgumentException("报表模板当前列表行字段不符合接口约束");
        }
        if (subjectVersionCode != null && subjectVersionCode.contains("{年度}")) throw unknownSubjectVersion();
        return new ReportTemplateResponse(templateCode, templateName, accountingStandard, reportType, source,
            sourceTemplateCode, enabled == 1, systemPreset, Math.toIntExact(lineCount), publishStatus,
            subjectVersionCode, currentVersion, updatedAt == null ? null : Instant.parse(updatedAt));
    }

    private String currentOperator() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) return "system";
        if (authentication.getPrincipal() instanceof JwtUserPrincipal principal) {
            return principal.username();
        }
        return authentication.getName() == null ? "system" : authentication.getName();
    }

    /**
     * 兼容早期版本误将 JwtUserPrincipal.toString() 持久化到版本记录的历史数据，
     * 面向用户的版本信息只展示账号名。
     */
    private String displayOperator(String operator) {
        if (operator == null || operator.isBlank()) return operator;
        String marker = "username=";
        int start = operator.indexOf(marker);
        if (!operator.startsWith("JwtUserPrincipal[") || start < 0) return operator;
        start += marker.length();
        int end = operator.indexOf(',', start);
        return end > start ? operator.substring(start, end).trim() : "system";
    }

    private List<ReportTemplateVersionSnapshot> versionsForTemplate(String tenantCode, ReportTemplateResponse template) {
        List<ReportTemplateVersionSnapshot> own = repository.templateVersions(tenantCode, template.templateCode());
        if (!own.isEmpty() || template.sourceTemplateCode() == null || template.sourceTemplateCode().isBlank()) {
            return own;
        }
        if ("system".equals(tenantCode)) {
            requireSystemPreset(template.sourceTemplateCode());
        }
        return repository.templateVersions("system", template.sourceTemplateCode());
    }

    private EnabledAccountingPeriodResponse previewPeriod(String tenantCode) {
        int year = Year.now().getValue();
        return accountingPeriodService.enabledPeriod(tenantCode, year);
    }

    private static final class TemplateDeletionRejectedException extends BusinessException {
        private TemplateDeletionRejectedException(int code, String message, HttpStatus status) {
            super(code, message, status);
        }
    }

    private void lockForWrite(String tenantCode) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new TenantLifecycleFenceException("报表修改必须处于可写的READ_COMMITTED事务中");
        }
        lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }

    private ReportTemplateResponse requireEnterpriseTemplateForWrite(String tenantCode, String templateCode) {
        requireEnterpriseTemplate(tenantCode, templateCode);
        lockForWrite(tenantCode);
        return requireEnterpriseTemplate(tenantCode, templateCode);
    }

    private ReportTemplateResponse requireTemplateForWrite(String tenantCode, String templateCode) {
        requireTemplate(tenantCode, templateCode);
        lockForWrite(tenantCode);
        return requireTemplate(tenantCode, templateCode);
    }

    private ReportTemplateResponse requireSystemPresetForWrite(String templateCode) {
        requireSystemPreset(templateCode);
        lockForWrite("system");
        return requireSystemPreset(templateCode);
    }

    private ReportTemplateResponse requirePublicPresetForWrite(String tenantCode, String templateCode) {
        requireEnterpriseVisiblePreset(templateCode);
        lockForWrite(tenantCode);
        lockForWrite("system");
        return requireEnterpriseVisiblePreset(templateCode);
    }

    private ReportTemplateResponse requireEnterpriseVisiblePreset(String templateCode) {
        return repository.findSystemPreset(templateCode).filter(this::isEnterpriseVisiblePreset)
            .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
    }

    private ReportTemplateResponse requireEnterpriseTemplate(String tenantCode, String templateCode) {
        if ("system".equals(tenantCode)) {
            throw new BusinessException(2702, "企业报表模板不存在", HttpStatus.NOT_FOUND);
        }
        return repository.findEnterpriseTemplate(tenantCode, templateCode)
            .orElseThrow(() -> new BusinessException(2702, "\u4f01\u4e1a\u62a5\u8868\u6a21\u677f\u4e0d\u5b58\u5728", HttpStatus.NOT_FOUND));
    }

    private ReportTemplateResponse requireTemplate(String tenantCode, String templateCode) {
        if ("system".equals(tenantCode)) {
            return requireSystemPreset(templateCode);
        }
        return repository.findEnterpriseTemplate(tenantCode, templateCode)
            .or(() -> repository.findSystemPreset(templateCode).filter(this::isEnterpriseVisiblePreset))
            .orElseThrow(() -> new BusinessException(2704, "报表模板不存在", HttpStatus.NOT_FOUND));
    }

    private boolean isEnterpriseVisiblePreset(ReportTemplateResponse template) {
        return template.systemPreset() && template.enabled() && PUBLISHED.equals(template.publishStatus());
    }

    private ReportTemplateResponse requireSystemPreset(String templateCode) {
        return repository.findSystemPreset(templateCode).filter(ReportTemplateResponse::systemPreset)
            .orElseThrow(() -> new BusinessException(2701, "系统预置报表模板不存在", HttpStatus.NOT_FOUND));
    }

    private List<String> visibleColumns(String tenantCode, ReportTemplateResponse template) {
        List<String> saved = repository.templateVisibleColumns(tenantCode, template.templateCode());
        if (!saved.isEmpty()) {
            return saved;
        }
        return defaultVisibleColumns(template.reportType());
    }

    private List<String> visibleColumns(String reportType, String visibleColumnsJson) {
        List<String> saved = readReportJson(visibleColumnsJson, new TypeReference<List<String>>() {});
        return saved == null || saved.isEmpty() ? defaultVisibleColumns(reportType) : saved;
    }

    private List<String> defaultVisibleColumns(String reportType) {
        return PROFIT_STATEMENT.equals(reportType)
            ? List.of("项目", "行次", PROFIT_PERIOD_CURRENT, "本年累计金额")
            : List.of("项目", "行次", "金额");
    }

    private boolean supportedProfitColumn(String column) {
        return column != null && (PROFIT_COLUMNS.contains(column) || column.matches("\\d{4}年(?:[1-9]|1[0-2])月金额"));
    }

    private ReportTemplateResponse enterpriseCopy(
        String tenantCode,
        ReportTemplateResponse preset,
        String enterpriseCode,
        boolean enabled
    ) {
        List<ReportTemplateLineResponse> lines = repository.templateLines(tenantCode, preset.templateCode());
        String subjectVersionCode = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        return enterpriseCopy(preset, enterpriseCode, enabled, lines, subjectVersionCode);
    }

    private ReportTemplateResponse enterpriseCopyForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        ReportTemplateResponse preset,
        String enterpriseCode,
        boolean enabled
    ) {
        String tenantCode = provisioningContext.tenantCode();
        List<ReportTemplateLineResponse> lines = repository.templateLines(tenantCode, preset.templateCode());
        String subjectVersionCode = subjectService.treeForProvisioning(
            provisioningContext,
            provisioningContext.getFrozenBusinessYear()
        ).versionCode();
        return enterpriseCopy(preset, enterpriseCode, enabled, lines, subjectVersionCode);
    }

    private ReportTemplateResponse enterpriseCopy(
        ReportTemplateResponse preset,
        String enterpriseCode,
        boolean enabled,
        List<ReportTemplateLineResponse> lines,
        String subjectVersionCode
    ) {
        return new ReportTemplateResponse(
            enterpriseCode,
            preset.templateName() + "\uff08\u4f01\u4e1a\u526f\u672c\uff09",
            preset.accountingStandard(),
            preset.reportType(),
            ENTERPRISE_SOURCE,
            preset.templateCode(),
            enabled,
            false,
            lines.size(),
            DRAFT,
            subjectVersionCode
        );
    }

    private ReportTemplateResponse withEnabled(ReportTemplateResponse current, boolean enabled) {
        return new ReportTemplateResponse(
            current.templateCode(),
            current.templateName(),
            current.accountingStandard(),
            current.reportType(),
            current.source(),
            current.sourceTemplateCode(),
            enabled,
            current.systemPreset(),
            current.lineCount(),
            current.publishStatus(),
            current.subjectVersionCode()
        );
    }

    private ReportTemplateResponse alignEnterpriseSubjectVersion(String tenantCode, ReportTemplateResponse current) {
        String activeVersion = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        return alignEnterpriseSubjectVersion(tenantCode, current, activeVersion);
    }

    private ReportTemplateResponse alignEnterpriseSubjectVersionForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        ReportTemplateResponse current
    ) {
        String activeVersion = subjectService.treeForProvisioning(
            provisioningContext,
            provisioningContext.getFrozenBusinessYear()
        ).versionCode();
        return alignEnterpriseSubjectVersion(provisioningContext.tenantCode(), current, activeVersion);
    }

    private ReportTemplateResponse alignEnterpriseSubjectVersion(
        String tenantCode,
        ReportTemplateResponse current,
        String activeVersion
    ) {
        if (activeVersion.equals(current.subjectVersionCode())) return current;
        ReportTemplateResponse migrated = repository.saveEnterpriseTemplate(tenantCode, new ReportTemplateResponse(
            current.templateCode(), current.templateName(), current.accountingStandard(), current.reportType(), current.source(),
            current.sourceTemplateCode(), current.enabled(), current.systemPreset(), current.lineCount(), current.publishStatus(), activeVersion
        ));
        auditService.record(tenantCode, "报表模板科目版本迁移", "报表模板", current.templateCode(), current.subjectVersionCode(), activeVersion);
        return migrated;
    }

    private String requireProvisioningTenant(TenantService.ProvisioningContext provisioningContext) {
        if (provisioningContext == null) {
            throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
        }
        return provisioningContext.tenantCode();
    }

    private ReportTemplateDetailResponse toDetail(String tenantCode, ReportTemplateResponse template) {
        return toDetail(template, repository.templateLines(tenantCode, template.templateCode()));
    }

    private ReportTemplateDetailResponse toDetail(
        ReportTemplateResponse template, List<ReportTemplateLineResponse> lines) {
        return new ReportTemplateDetailResponse(
            template.templateCode(),
            template.templateName(),
            template.accountingStandard(),
            template.reportType(),
            template.source(),
            template.sourceTemplateCode(),
            template.enabled(),
            template.systemPreset(),
            lines.size(),
            template.publishStatus(),
            template.subjectVersionCode(),
            lines
        );
    }

    private List<ReportTemplateLineResponse> reportLineResponses(List<EnterpriseReportTemplateLineRow> rows) {
        return rows.stream().map(row -> reportLineResponse(row.lineNo(), row.itemKey(), row.itemCode(), row.itemName(),
            row.itemType(), row.displayType(), row.displayFormat(), row.indentLevel(), row.bold(), row.visible(),
            row.remark(), row.sourceSubjectsJson(), row.sourceSubjectMappingsJson(), row.formula())).toList();
    }

    private List<ReportTemplateLineResponse> systemReportLineResponses(List<SystemReportTemplateLineRow> rows) {
        return rows.stream().map(row -> reportLineResponse(row.lineNo(), row.itemKey(), row.itemCode(), row.itemName(),
            row.itemType(), row.displayType(), row.displayFormat(), row.indentLevel(), row.bold(), row.visible(),
            row.remark(), row.sourceSubjectsJson(), row.sourceSubjectMappingsJson(), row.formula())).toList();
    }

    private ReportTemplateLineResponse reportLineResponse(
        Integer lineNo, String itemKey, String itemCode, String itemName, String itemType,
        String displayType, String displayFormat, Integer indentLevel, Integer bold, Integer visible,
        String remark, String sourceSubjectsJson, String sourceSubjectMappingsJson, String formula) {
        if (lineNo == null || indentLevel == null) {
            throw new IllegalArgumentException("报表模板行缺少接口必需的序号或缩进字段");
        }
        var sources = ReportTemplateLineSources.decode(sourceSubjectMappingsJson);
        return new ReportTemplateLineResponse(lineNo, itemKey, itemCode, itemName, itemType, displayType,
            displayFormat, indentLevel, reportFlag(bold), reportFlag(visible), remark,
            readReportJson(sourceSubjectsJson, new TypeReference<List<String>>() {}),
            sources.mappings(), formula, sources.definition());
    }

    private Boolean reportFlag(Integer value) {
        if (value == null) return null;
        if (value == 0) return false;
        if (value == 1) return true;
        throw new IllegalArgumentException("报表模板行开关字段不符合接口约束");
    }

    private <T> T readReportJson(String json, TypeReference<T> type) {
        if (json == null) return null;
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("报表模板行JSON字段无法读取", failure);
        }
    }

    private String nextImportedTemplateCode(String tenantCode) {
        int next = repository.enterpriseTemplates(tenantCode).stream()
            .map(ReportTemplateResponse::templateCode)
            .filter(code -> code.startsWith(tenantCode + "-IMPORT-"))
            .map(code -> code.substring((tenantCode + "-IMPORT-").length()))
            .mapToInt(value -> {
                try {
                    return Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            })
            .max()
            .orElse(0) + 1;
        return tenantCode + "-IMPORT-" + String.format("%03d", next);
    }

    private String nextImportedTemplateCode(String tenantCode, List<EnterpriseReportTemplateCurrentRow> rows) {
        String prefix = tenantCode + "-IMPORT-";
        int next = rows.stream().map(EnterpriseReportTemplateCurrentRow::templateCode)
            .filter(code -> code.startsWith(prefix)).map(code -> code.substring(prefix.length()))
            .mapToInt(this::numericSuffix).max().orElse(0) + 1;
        String generated = prefix + String.format("%03d", next);
        requireGeneratedTemplateCode(generated);
        return generated;
    }

    private String nextDuplicateTemplateCode(String tenantCode) {
        int next = repository.enterpriseTemplates(tenantCode).stream()
            .map(ReportTemplateResponse::templateCode)
            .filter(code -> code.startsWith(tenantCode + "-COPY-"))
            .map(code -> code.substring((tenantCode + "-COPY-").length()))
            .mapToInt(value -> {
                try {
                    return Integer.parseInt(value);
                } catch (NumberFormatException ignored) {
                    return 0;
                }
            })
            .max()
            .orElse(0) + 1;
        return tenantCode + "-COPY-" + String.format("%03d", next);
    }

    private String nextDuplicateTemplateCode(String tenantCode, List<EnterpriseReportTemplateCurrentRow> rows) {
        String prefix = tenantCode + "-COPY-";
        int next = rows.stream().map(EnterpriseReportTemplateCurrentRow::templateCode)
            .filter(code -> code.startsWith(prefix)).map(code -> code.substring(prefix.length()))
            .mapToInt(this::numericSuffix).max().orElse(0) + 1;
        String generated = prefix + String.format("%03d", next);
        requireGeneratedTemplateCode(generated);
        return generated;
    }

    private String nextSystemCopyCode(String tenantCode, String sourceTemplateCode) {
        String base = tenantCode + "-" + sourceTemplateCode;
        if (repository.findEnterpriseTemplate(tenantCode, base).isEmpty()) return base;
        int suffix = 2;
        while (repository.findEnterpriseTemplate(tenantCode, base + "-" + suffix).isPresent()) suffix++;
        return base + "-" + suffix;
    }

    private String nextSystemCopyCode(String tenantCode, String sourceTemplateCode,
        List<EnterpriseReportTemplateCurrentRow> rows) {
        String base = tenantCode + "-" + sourceTemplateCode;
        Set<String> existing = rows.stream().map(EnterpriseReportTemplateCurrentRow::templateCode)
            .collect(java.util.stream.Collectors.toSet());
        if (!existing.contains(base)) {
            requireGeneratedTemplateCode(base);
            return base;
        }
        int suffix = 2;
        while (existing.contains(base + "-" + suffix)) suffix++;
        String generated = base + "-" + suffix;
        requireGeneratedTemplateCode(generated);
        return generated;
    }

    private int numericSuffix(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private List<ReportTemplateLineResponse> parseImportedLines(String content) {
        String csv = requireText(content, "\u5bfc\u5165\u5185\u5bb9\u4e0d\u80fd\u4e3a\u7a7a");
        List<String> rawLines = csv.lines()
            .map(String::trim)
            .filter(line -> !line.isBlank())
            .toList();
        if (rawLines.size() < 2) {
            throw new BusinessException(2722, "\u5bfc\u5165\u5185\u5bb9\u81f3\u5c11\u9700\u8981\u8868\u5934\u548c\u4e00\u884c\u62a5\u8868\u9879\u76ee", HttpStatus.BAD_REQUEST);
        }
        Map<String, Integer> header = headerIndex(parseCsvLine(rawLines.get(0)));
        List<ReportTemplateLineResponse> imported = new ArrayList<>();
        for (int index = 1; index < rawLines.size(); index++) {
            List<String> cells = parseCsvLine(rawLines.get(index));
            if (cells.stream().allMatch(String::isBlank)) {
                continue;
            }
            String itemCode = optionalCell(header, cells, "项目编码", "ITEM" + String.format("%03d", index));
            String itemKey = optionalCell(header, cells, "项目标识", itemCode);
            String itemName = requiredCell(header, cells, "项目名称", "\u9879\u76ee\u540d\u79f0\u4e0d\u80fd\u4e3a\u7a7a");
            List<ReportTemplateSubjectMappingResponse> mappings = importedMappings(header, cells);
            imported.add(new ReportTemplateLineResponse(
                index,
                itemKey,
                itemCode,
                itemName,
                optionalCell(header, cells, "项目类型", "\u6570\u636e\u884c"),
                optionalCell(header, cells, "显示类型", "\u9879\u76ee"),
                optionalCell(header, cells, "显示格式", "#,##0.00"),
                parseInteger(optionalCell(header, cells, "缩进级次", "0")),
                parseBoolean(optionalCell(header, cells, "加粗", "\u5426")),
                parseBoolean(optionalCell(header, cells, "是否显示", "\u662f")),
                optionalCell(header, cells, "备注", ""),
                mappings.stream().map(ReportTemplateSubjectMappingResponse::subjectCode).toList(),
                mappings,
                optionalCell(header, cells, "公式", "")
            ));
        }
        return imported;
    }

    private Map<String, Integer> headerIndex(List<String> columns) {
        Map<String, Integer> header = new LinkedHashMap<>();
        for (int index = 0; index < columns.size(); index++) {
            String name = columns.get(index).trim();
            if (!name.isBlank()) {
                header.put(name, index);
            }
        }
        return header;
    }

    private List<String> parseCsvLine(String line) {
        List<String> values = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (int index = 0; index < line.length(); index++) {
            char ch = line.charAt(index);
            if (ch == '"') {
                if (quoted && index + 1 < line.length() && line.charAt(index + 1) == '"') {
                    current.append('"');
                    index++;
                } else {
                    quoted = !quoted;
                }
                continue;
            }
            if (ch == ',' && !quoted) {
                values.add(current.toString().trim());
                current.setLength(0);
                continue;
            }
            current.append(ch);
        }
        values.add(current.toString().trim());
        return values;
    }

    private String csvLine(List<String> values) {
        return values.stream()
            .map(value -> {
                String cell = value == null ? "" : value;
                return '"' + cell.replace("\"", "\"\"") + '"';
            })
            .collect(java.util.stream.Collectors.joining(","));
    }

    private List<ReportTemplateSubjectMappingResponse> importedMappings(Map<String, Integer> header, List<String> cells) {
        List<String> subjects = splitImportedList(optionalCell(header, cells, "取数科目", ""));
        if (subjects.isEmpty()) {
            return List.of();
        }
        List<String> directions = splitImportedList(optionalCell(header, cells, "取数方向", "\u52a0\u9879"));
        List<String> basis = splitImportedList(optionalCell(header, cells, "余额口径", "\u4f59\u989d"));
        List<String> displays = splitImportedList(optionalCell(header, cells, "展示状态", "\u662f"));
        List<ReportTemplateSubjectMappingResponse> mappings = new ArrayList<>();
        for (int index = 0; index < subjects.size(); index++) {
            mappings.add(new ReportTemplateSubjectMappingResponse(
                subjects.get(index),
                valueAt(directions, index, "\u52a0\u9879"),
                valueAt(basis, index, "\u4f59\u989d"),
                parseBoolean(valueAt(displays, index, "\u662f")),
                ""
            ));
        }
        return mappings;
    }

    private List<String> splitImportedList(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split("[;；]"))
            .map(String::trim)
            .filter(item -> !item.isBlank())
            .toList();
    }

    private String valueAt(List<String> values, int index, String defaultValue) {
        if (values.isEmpty()) {
            return defaultValue;
        }
        return index < values.size() ? values.get(index) : values.get(values.size() - 1);
    }

    private String requiredCell(Map<String, Integer> header, List<String> cells, String column, String message) {
        return requireText(optionalCell(header, cells, column, ""), message);
    }

    private String optionalCell(Map<String, Integer> header, List<String> cells, String column, String defaultValue) {
        Integer index = header.get(column);
        if (index == null || index >= cells.size()) {
            return defaultValue;
        }
        String value = cells.get(index);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private int parseInteger(String value) {
        try {
            return Integer.parseInt(optionalText(value, "0"));
        } catch (NumberFormatException ex) {
            throw new BusinessException(2723, "\u7f29\u8fdb\u7ea7\u6b21\u5fc5\u987b\u4e3a\u6570\u5b57", HttpStatus.BAD_REQUEST);
        }
    }

    private Boolean parseBoolean(String value) {
        String normalized = optionalText(value, "\u5426");
        return "\u662f".equals(normalized)
            || "\u663e\u793a".equals(normalized)
            || "\u52a0\u7c97".equals(normalized)
            || "true".equalsIgnoreCase(normalized)
            || "yes".equalsIgnoreCase(normalized)
            || "1".equals(normalized);
    }

    private static void requireFixedLineDefinitionsPreserved(List<ReportTemplateLineResponse> original,
        List<ReportTemplateLineResponse> candidate) {
        var before = original.stream().filter(line -> line.definition() != null).toList();
        var after = candidate.stream().filter(line -> line.definition() != null).toList();
        if (!before.equals(after)) {
            throw new BusinessException(409102, "该草稿不能完整保留固定报表行的取数定义", HttpStatus.CONFLICT);
        }
    }

    private List<ReportTemplateLineResponse> normalizeLines(String tenantCode, List<ReportTemplateLineResponse> lines) {
        return normalizeLines(lines, line -> normalizeSubjectMappings(tenantCode, line));
    }

    private List<ReportTemplateLineResponse> normalizeLines(
        List<ReportTemplateLineResponse> lines,
        Function<ReportTemplateLineResponse, List<ReportTemplateSubjectMappingResponse>> subjectMappingNormalizer
    ) {
        if (lines == null || lines.isEmpty()) {
            throw new BusinessException(2705, "\u62a5\u8868\u6a21\u677f\u884c\u4e0d\u80fd\u4e3a\u7a7a", HttpStatus.BAD_REQUEST);
        }
        List<ReportTemplateLineResponse> normalized = new ArrayList<>();
        for (int index = 0; index < lines.size(); index++) {
            ReportTemplateLineResponse line = lines.get(index);
            if (line == null) {
                throw new BusinessException(4002, "报表模板第" + (index + 1) + "行缺少配置", HttpStatus.BAD_REQUEST);
            }
            String displayType = line.displayType() == null || line.displayType().isBlank()
                ? defaultDisplayType(line.itemType())
                : line.displayType().trim();
            String itemType = line.itemType() == null || line.itemType().isBlank()
                ? defaultItemType(displayType)
                : line.itemType().trim();
            List<ReportTemplateSubjectMappingResponse> subjectMappings = subjectMappingNormalizer.apply(line);
            validateLineCanUseSubjects(line, itemType, displayType, subjectMappings);
            var subjectCodes = subjectMappings.stream().map(ReportTemplateSubjectMappingResponse::subjectCode);
            if (line.definition() != null) {
                if (line.definition().sources() == null) throw SystemReportInitialDefinition.unavailable();
                subjectCodes = java.util.stream.Stream.concat(subjectCodes, line.definition().sources().stream()
                    .flatMap(ReportTemplateLineDefinition.Source::subjectCodes));
            }
            List<String> sourceSubjects = subjectCodes.distinct().toList();
            normalized.add(new ReportTemplateLineResponse(
                index + 1,
                requireText(line.itemKey(), "\u9879\u76ee\u6807\u8bc6\u4e0d\u80fd\u4e3a\u7a7a"),
                optionalText(line.itemCode(), requireText(line.itemKey(), "\u9879\u76ee\u6807\u8bc6\u4e0d\u80fd\u4e3a\u7a7a")),
                requireText(line.itemName(), "\u9879\u76ee\u540d\u79f0\u4e0d\u80fd\u4e3a\u7a7a"),
                itemType,
                displayType,
                optionalText(line.displayFormat(), "#,##0.00"),
                Math.max(0, line.indentLevel()),
                Boolean.TRUE.equals(line.bold()),
                line.visible() == null || Boolean.TRUE.equals(line.visible()),
                optionalText(line.remark(), ""),
                sourceSubjects,
                subjectMappings,
                line.formula() == null ? "" : line.formula().trim(), line.definition()
            ));
        }
        validateTemplateStructure(normalized);
        validateFormulaReferences(normalized);
        validateFormulaCycles(normalized);
        return normalized;
    }

    private void validateTemplateStructure(List<ReportTemplateLineResponse> lines) {
        Set<String> itemKeys = new HashSet<>();
        for (int index = 0; index < lines.size(); index++) {
            ReportTemplateLineResponse line = lines.get(index);
            if (!itemKeys.add(line.itemKey())) {
                throw new BusinessException(2734, "报表项目标识重复：" + line.itemKey(), HttpStatus.BAD_REQUEST);
            }
            if ("空白行".equals(line.displayType()) && (index == 0 || index == lines.size() - 1)) {
                throw new BusinessException(2735, "空白行不能位于模板首行或末行", HttpStatus.BAD_REQUEST);
            }
            Set<String> mappingKeys = new HashSet<>();
            for (ReportTemplateSubjectMappingResponse mapping : line.sourceSubjectMappings()) {
                String key = mapping.subjectCode() + "|" + mapping.direction() + "|" + mapping.balanceBasis();
                if (!mappingKeys.add(key)) {
                    throw new BusinessException(2736, "同一报表项目存在重复取数科目：" + line.itemKey() + "-" + mapping.subjectCode(), HttpStatus.BAD_REQUEST);
                }
            }
        }
        int liabilityTotal = java.util.stream.IntStream.range(0, lines.size())
            .filter(index -> "LIABILITY_EQUITY_TOTAL".equals(lines.get(index).itemKey())).findFirst().orElse(-1);
        if (liabilityTotal >= 0 && liabilityTotal != lines.size() - 1) {
            throw new BusinessException(2737, "负债和所有者权益总计必须为模板最后一行", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateLineCanUseSubjects(
        ReportTemplateLineResponse line,
        String itemType,
        String displayType,
        List<ReportTemplateSubjectMappingResponse> subjectMappings
    ) {
        if (subjectMappings.isEmpty()) {
            return;
        }
        if (isNonSubjectLine(itemType, displayType)) {
            throw new BusinessException(
                2718,
                "\u6807\u9898\u5206\u7ec4\u884c\u3001\u7a7a\u767d\u884c\u3001\u7eaf\u516c\u5f0f\u884c\u4e0d\u53ef\u914d\u7f6e\u53d6\u6570\u79d1\u76ee\uff1a" + requireText(line.itemKey(), "\u9879\u76ee\u6807\u8bc6\u4e0d\u80fd\u4e3a\u7a7a"),
                HttpStatus.BAD_REQUEST
            );
        }
    }

    private boolean isNonSubjectLine(String itemType, String displayType) {
        return "\u6587\u672c\u884c".equals(itemType)
            || "\u516c\u5f0f\u884c".equals(itemType)
            || "\u5408\u8ba1\u884c".equals(itemType)
            || "\u5c0f\u8ba1\u884c".equals(itemType)
            || "\u6807\u9898".equals(displayType)
            || "\u7a7a\u767d\u884c".equals(displayType)
            || "\u5408\u8ba1".equals(displayType)
            || "\u5c0f\u8ba1".equals(displayType);
    }

    private void validateFormulaReferences(List<ReportTemplateLineResponse> lines) {
        Map<String, ReportTemplateLineResponse> items = new LinkedHashMap<>();
        for (ReportTemplateLineResponse line : lines) {
            items.put(line.itemKey(), line);
        }
        for (ReportTemplateLineResponse line : lines) {
            if (line.formula() == null || line.formula().isBlank()) {
                continue;
            }
            if (!FORMULA_EXPRESSION.matcher(line.formula()).matches() || isNonAmountLine(line)) {
                throw new BusinessException(4002, "报表公式只能在金额行使用项目标识进行加减：" + line.itemKey(),
                    HttpStatus.BAD_REQUEST);
            }
            Matcher matcher = FORMULA_TOKEN.matcher(line.formula());
            while (matcher.find()) {
                String token = matcher.group();
                if (token.equals(line.itemKey())) {
                    throw new BusinessException(2709, "\u62a5\u8868\u516c\u5f0f\u4e0d\u80fd\u5f15\u7528\u81ea\u8eab\uff1a" + token, HttpStatus.BAD_REQUEST);
                }
                ReportTemplateLineResponse referenced = items.get(token);
                if (referenced == null) {
                    throw new BusinessException(2710, "\u62a5\u8868\u516c\u5f0f\u5f15\u7528\u7684\u9879\u76ee\u4e0d\u5b58\u5728\uff1a" + token, HttpStatus.BAD_REQUEST);
                }
                if (isNonAmountLine(referenced)) {
                    throw new BusinessException(4002, "报表公式不能引用没有金额的项目：" + token, HttpStatus.BAD_REQUEST);
                }
            }
        }
    }

    private static boolean isNonAmountLine(ReportTemplateLineResponse line) {
        return "文本行".equals(line.itemType()) || "标题".equals(line.displayType()) || "空白行".equals(line.displayType());
    }

    private void validateFormulaCycles(List<ReportTemplateLineResponse> lines) {
        Map<String, Set<String>> dependencies = new LinkedHashMap<>();
        for (ReportTemplateLineResponse line : lines) {
            Set<String> referenced = new HashSet<>();
            Matcher matcher = FORMULA_TOKEN.matcher(optionalText(line.formula(), ""));
            while (matcher.find()) referenced.add(matcher.group());
            dependencies.put(line.itemKey(), referenced);
        }
        Set<String> visiting = new HashSet<>();
        Set<String> visited = new HashSet<>();
        for (String itemKey : dependencies.keySet()) {
            if (hasFormulaCycle(itemKey, dependencies, visiting, visited)) {
                throw new BusinessException(2738, "报表公式存在循环引用：" + itemKey, HttpStatus.BAD_REQUEST);
            }
        }
    }

    private boolean hasFormulaCycle(
        String itemKey, Map<String, Set<String>> dependencies, Set<String> visiting, Set<String> visited
    ) {
        if (visited.contains(itemKey)) return false;
        if (!visiting.add(itemKey)) return true;
        for (String dependency : dependencies.getOrDefault(itemKey, Set.of())) {
            if (dependencies.containsKey(dependency) && hasFormulaCycle(dependency, dependencies, visiting, visited)) return true;
        }
        visiting.remove(itemKey);
        visited.add(itemKey);
        return false;
    }

    private List<ReportTemplateSubjectMappingResponse> normalizeSubjectMappings(String tenantCode, ReportTemplateLineResponse line) {
        List<ReportTemplateSubjectMappingResponse> mappings = new ArrayList<>();
        if (line.sourceSubjectMappings() != null && !line.sourceSubjectMappings().isEmpty()) {
            for (ReportTemplateSubjectMappingResponse mapping : line.sourceSubjectMappings()) {
                String subjectCode = requireText(mapping.subjectCode(), "\u53d6\u6570\u79d1\u76ee\u4e0d\u80fd\u4e3a\u7a7a");
                String direction = normalizeMappingDirection(mapping.direction());
                String balanceBasis = normalizeBalanceBasis(mapping.balanceBasis());
                AccountingSubjectResponse subject = validateSubjectMapping(tenantCode, subjectCode, balanceBasis);
                Boolean display = mapping.display() == null || Boolean.TRUE.equals(mapping.display());
                String remark = optionalText(mapping.remark(), "");
                mappings.add(new ReportTemplateSubjectMappingResponse(subject.subjectCode(), direction, balanceBasis, display, remark));
            }
            return List.copyOf(mappings);
        }
        if (line.sourceSubjects() == null) {
            return List.of();
        }
        for (String subjectCode : line.sourceSubjects()) {
            AccountingSubjectResponse subject = validateSubjectMapping(
                tenantCode,
                requireText(subjectCode, "\u53d6\u6570\u79d1\u76ee\u4e0d\u80fd\u4e3a\u7a7a"),
                "\u4f59\u989d"
            );
            mappings.add(new ReportTemplateSubjectMappingResponse(
                subject.subjectCode(),
                "\u52a0\u9879"
            ));
        }
        return List.copyOf(mappings);
    }

    private List<ReportTemplateSubjectMappingResponse> normalizeSubjectMappings(
        Map<String, AccountingSubjectResponse> subjectFacts, ReportTemplateLineResponse line
    ) {
        if (line.definition() != null) {
            if (line.definition().sources() == null
                || (line.sourceSubjectMappings() != null && !line.sourceSubjectMappings().isEmpty())) {
                throw SystemReportInitialDefinition.unavailable();
            }
            for (var source : line.definition().sources()) {
                if (source == null) throw SystemReportInitialDefinition.unavailable();
                for (String subjectCode : source.subjectCodes().toList()) {
                    var fact = subjectFacts.get(subjectCode);
                    if (fact == null || !fact.enabled()) throw unknownSubjectVersion();
                    requireFixedSubjectIdentity(line.definition().contractKey(), fact);
                }
            }
            return List.of();
        }
        List<ReportTemplateSubjectMappingResponse> mappings = new ArrayList<>();
        if (line.sourceSubjectMappings() != null && !line.sourceSubjectMappings().isEmpty()) {
            for (ReportTemplateSubjectMappingResponse mapping : line.sourceSubjectMappings()) {
                String subjectCode = requireText(mapping.subjectCode(), "取数科目不能为空");
                String direction = normalizeMappingDirection(mapping.direction());
                String balanceBasis = normalizeBalanceBasis(mapping.balanceBasis());
                AccountingSubjectResponse subject = validateSubjectMapping(subjectFacts, subjectCode, balanceBasis);
                mappings.add(new ReportTemplateSubjectMappingResponse(subject.subjectCode(), direction, balanceBasis,
                    mapping.display() == null || Boolean.TRUE.equals(mapping.display()), optionalText(mapping.remark(), "")));
            }
            return List.copyOf(mappings);
        }
        if (line.sourceSubjects() == null) return List.of();
        for (String rawSubjectCode : line.sourceSubjects()) {
            AccountingSubjectResponse subject = validateSubjectMapping(subjectFacts,
                requireText(rawSubjectCode, "取数科目不能为空"), "余额");
            mappings.add(new ReportTemplateSubjectMappingResponse(subject.subjectCode(), "加项"));
        }
        return List.copyOf(mappings);
    }

    private void requireFixedSubjectIdentity(String contractKey, AccountingSubjectResponse fact) {
        String expectedName = switch (contractKey) {
            case "GA25" -> switch (fact.subjectCode()) {
                case "1641" -> "使用权资产";
                case "1642" -> "使用权资产累计折旧";
                case "1643" -> "使用权资产减值准备";
                default -> null;
            };
            case "GA30" -> "递延所得税资产";
            case "GL11", "GL16" -> "2702".equals(fact.subjectCode()) ? "未确认融资费用" : null;
            case "GL29" -> "其他综合收益";
            case "GL30" -> "专项储备";
            default -> null;
        };
        if (expectedName != null && !expectedName.equals(fact.subjectName())) throw unknownSubjectVersion();
        if (("GL11".equals(contractKey) || "GL16".equals(contractKey))
            && "2702".equals(fact.subjectCode()) && !"借".equals(fact.direction())) throw unknownSubjectVersion();
        if (("GL11".equals(contractKey) || "GL17".equals(contractKey))
            && Set.of("264101", "264102").contains(fact.subjectCode()) && !"2641".equals(fact.parentCode())) {
            throw unknownSubjectVersion();
        }
        if (("GP28".equals(contractKey) || "GP33".equals(contractKey)) && !"4003".equals(fact.parentCode())) {
            throw unknownSubjectVersion();
        }
    }

    private List<ReportTemplateLineResponse> normalizeEnterpriseTemplateLines(
        TenantTableRouteService.ReportWriteScope scope, String tenantCode, String subjectVersionCode,
        List<ReportTemplateLineResponse> lines
    ) {
        Map<String, AccountingSubjectResponse> facts = enterpriseTemplateSubjectFacts(scope, tenantCode,
            subjectVersionCode, false);
        return normalizeLines(lines, line -> normalizeSubjectMappings(facts, line));
    }

    private List<ReportTemplateLineResponse> normalizeSystemTemplateLines(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String subjectVersionCode,
        List<ReportTemplateLineResponse> lines
    ) {
        Map<String, AccountingSubjectResponse> facts = systemTemplateSubjectFacts(scope, subjectVersionCode);
        return normalizeLines(lines, line -> normalizeSubjectMappings(facts, line));
    }

    private String requireSingleActiveEnterpriseSubjectVersion(TenantTableRouteService.ReportWriteScope scope) {
        int currentBusinessYear = currentBusinessYear();
        List<AccountingSubjectVersionMapper.ReportTemplateActiveYearBinding> bindings =
            accountingSubjectVersionMapper.findReportTemplateActiveYearBindings(scope, currentBusinessYear);
        if (bindings == null || bindings.size() != 1) throw unknownSubjectVersion();
        var binding = bindings.getFirst();
        if (binding.year() != currentBusinessYear || binding.versionCode() == null || binding.versionCode().isBlank()
            || !"启用".equals(binding.status()) || !Integer.valueOf(binding.year()).equals(binding.activeYear())
            || binding.versionIdentityCount() != 1) throw unknownSubjectVersion();
        return binding.versionCode();
    }

    private static int currentBusinessYear() {
        return Year.now(ZoneId.of("Asia/Shanghai")).getValue();
    }

    private Map<String, AccountingSubjectResponse> enterpriseTemplateSubjectFacts(
        TenantTableRouteService.ReportWriteScope scope, String tenantCode, String subjectVersionCode,
        boolean allowUniqueActiveTarget
    ) {
        if (accountingSubjectMapper == null || accountingSubjectVersionMapper == null || scope == null) {
            throw unknownSubjectVersion();
        }
        String versionCode = subjectVersionCode;
        int year;
        if (versionCode == null || versionCode.isBlank()) {
            if (!allowUniqueActiveTarget) throw unknownSubjectVersion();
            versionCode = requireSingleActiveEnterpriseSubjectVersion(scope);
            int currentBusinessYear = currentBusinessYear();
            var active = accountingSubjectVersionMapper.findReportTemplateActiveYearBindings(scope, currentBusinessYear);
            if (active == null || active.size() != 1 || active.getFirst().year() != currentBusinessYear) {
                throw unknownSubjectVersion();
            }
            year = active.getFirst().year();
        } else {
            if (versionCode.contains("{年度}")) throw unknownSubjectVersion();
            List<AccountingSubjectVersionMapper.ReportTemplateVersionBinding> versions =
                accountingSubjectVersionMapper.findReportTemplateVersionBinding(scope, versionCode);
            if (versions == null || versions.size() != 1 || !versionCode.equals(versions.getFirst().versionCode())
                || versions.getFirst().originYear() <= 0) throw unknownSubjectVersion();
            year = versions.getFirst().originYear();
        }
        List<AccountingSubjectMapper.ReportTemplateSubjectFact> rows =
            accountingSubjectMapper.findReportTemplateSubjects(scope, year, versionCode);
        return checkedReportTemplateSubjectFacts(rows, tenantCode, year, versionCode);
    }

    private Map<String, AccountingSubjectResponse> systemTemplateSubjectFacts(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String versionCode
    ) {
        return systemTemplateSubjectFacts(scope, versionCode, null);
    }

    private Map<String, AccountingSubjectResponse> systemTemplateSubjectFacts(
        TenantTableRouteService.SystemReportTemplateWriteScope scope, String versionCode, Integer fixedFiscalYear
    ) {
        if (accountingSubjectMapper == null || accountingSubjectVersionMapper == null
            || versionCode == null || versionCode.isBlank() || versionCode.contains("{年度}")) {
            throw unknownSubjectVersion();
        }
        List<AccountingSubjectVersionMapper.SystemReportTemplateSubjectVersion> versions =
            accountingSubjectVersionMapper.findSystemReportTemplateSubjectVersion(scope, versionCode);
        if (versions == null || versions.size() != 1 || !versionCode.equals(versions.getFirst().versionCode())
            || versions.getFirst().year() <= 0 || !"已发布".equals(versions.getFirst().status())) {
            throw unknownSubjectVersion();
        }
        var version = versions.getFirst();
        int year = version.year();
        if (fixedFiscalYear != null && (year != fixedFiscalYear || !fixedFiscalYear.toString().equals(version.effectiveYears()))) {
            throw unknownSubjectVersion();
        }
        List<AccountingSubjectMapper.ReportTemplateSubjectFact> rows =
            accountingSubjectMapper.findSystemReportTemplateSubjects(scope, year, versionCode);
        return checkedReportTemplateSubjectFacts(rows, "system", year, versionCode);
    }

    private Map<String, AccountingSubjectResponse> checkedReportTemplateSubjectFacts(
        List<AccountingSubjectMapper.ReportTemplateSubjectFact> rows, String tenantCode, int year, String versionCode
    ) {
        if (rows == null) throw unknownSubjectVersion();
        Map<String, AccountingSubjectResponse> subjects = new LinkedHashMap<>();
        for (var row : rows) {
            if (row == null || row.year() != year || !versionCode.equals(row.versionCode())
                || row.versionIdentityCount() != 1 || row.subjectCode() == null || row.subjectCode().isBlank()
                || row.parentCode() == null || row.subjectName() == null || row.category() == null
                || row.direction() == null || row.level() < 1 || row.level() > 4
                || (row.enabled() != 0 && row.enabled() != 1) || (row.leaf() != 0 && row.leaf() != 1)) {
                throw unknownSubjectVersion();
            }
            AccountingSubjectResponse fact = new AccountingSubjectResponse(tenantCode, year, versionCode,
                row.subjectCode(), row.parentCode(), row.subjectName(), row.category(), row.direction(),
                row.level(), row.enabled() == 1, null, row.leaf() == 1, "", Set.of());
            if (subjects.putIfAbsent(row.subjectCode(), fact) != null) throw unknownSubjectVersion();
        }
        return Map.copyOf(subjects);
    }

    private AccountingSubjectResponse validateSubjectMapping(
        Map<String, AccountingSubjectResponse> subjectFacts, String rawSubjectCode, String balanceBasis
    ) {
        String subjectCode = requireText(rawSubjectCode, "取数科目不能为空");
        if (subjectCode.startsWith("-")) {
            throw new BusinessException(2712, "取数方向请使用加项或抵减，不要在科目编码前加负号：" + subjectCode, HttpStatus.BAD_REQUEST);
        }
        AccountingSubjectResponse subject = subjectFacts == null ? null : subjectFacts.get(subjectCode);
        if (subject == null) {
            throw new BusinessException(2713, "取数科目不存在：" + subjectCode, HttpStatus.BAD_REQUEST);
        }
        validateSubjectFacts(subject, balanceBasis);
        return subject;
    }

    private BusinessException unknownSubjectVersion() {
        return new BusinessException(2713, "取数科目版本不存在、缺失或不唯一", HttpStatus.BAD_REQUEST);
    }

    private AccountingSubjectResponse validateSubjectMapping(String tenantCode, String rawSubjectCode, String balanceBasis) {
        String subjectCode = requireText(rawSubjectCode, "\u53d6\u6570\u79d1\u76ee\u4e0d\u80fd\u4e3a\u7a7a");
        if (subjectCode.startsWith("-")) {
            throw new BusinessException(2712, "\u53d6\u6570\u65b9\u5411\u8bf7\u4f7f\u7528\u52a0\u9879\u6216\u62b5\u51cf\uff0c\u4e0d\u8981\u5728\u79d1\u76ee\u7f16\u7801\u524d\u52a0\u8d1f\u53f7\uff1a" + subjectCode, HttpStatus.BAD_REQUEST);
        }
        AccountingSubjectResponse subject;
        try {
            subject = subjectService.find(tenantCode, SUBJECT_VALIDATION_YEAR, subjectCode);
        } catch (BusinessException ex) {
            throw new BusinessException(2713, "\u53d6\u6570\u79d1\u76ee\u4e0d\u5b58\u5728\uff1a" + subjectCode, HttpStatus.BAD_REQUEST);
        }
        validateSubjectFacts(subject, balanceBasis);
        return subject;
    }

    private void validateSubjectFacts(AccountingSubjectResponse subject, String balanceBasis) {
        if (!subject.enabled()) {
            throw new BusinessException(2714, "取数科目已停用：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
        if (subject.level() < 1 || subject.level() > 4) {
            throw new BusinessException(2715, "取数科目只能选择一级至四级：" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
        validateBalanceBasisSubject(subject, balanceBasis);
    }

    private void validateBalanceBasisSubject(AccountingSubjectResponse subject, String balanceBasis) {
        if ("\u660e\u7ec6\u501f\u65b9\u4f59\u989d".equals(balanceBasis) && !isDebitDetailSubject(subject.subjectCode())) {
            throw new BusinessException(2716, "\u660e\u7ec6\u501f\u65b9\u4f59\u989d\u4ec5\u7528\u4e8e\u5e94\u6536\u3001\u9884\u4ed8\u3001\u5176\u4ed6\u5e94\u6536\u79d1\u76ee\uff1a" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
        if ("\u660e\u7ec6\u8d37\u65b9\u4f59\u989d".equals(balanceBasis) && !isCreditDetailSubject(subject.subjectCode())) {
            throw new BusinessException(2717, "\u660e\u7ec6\u8d37\u65b9\u4f59\u989d\u4ec5\u7528\u4e8e\u5e94\u4ed8\u3001\u9884\u6536\u3001\u5176\u4ed6\u5e94\u4ed8\u79d1\u76ee\uff1a" + subject.subjectCode(), HttpStatus.BAD_REQUEST);
        }
    }

    private boolean isDebitDetailSubject(String subjectCode) {
        return List.of("1121", "1122", "1123", "1131", "1132", "1221", "2202", "2203")
            .stream().anyMatch(subjectCode::startsWith);
    }

    private boolean isCreditDetailSubject(String subjectCode) {
        return List.of("1231", "1122", "1123", "2202", "2203", "2241")
            .stream().anyMatch(subjectCode::startsWith);
    }

    private String normalizeMappingDirection(String value) {
        String direction = optionalText(value, "\u52a0\u9879");
        if ("\u6b63\u6570".equals(direction) || "\u52a0\u9879".equals(direction) || "add".equalsIgnoreCase(direction)) {
            return "\u52a0\u9879";
        }
        if ("\u8d1f\u6570".equals(direction) || "\u62b5\u51cf".equals(direction) || "subtract".equalsIgnoreCase(direction)) {
            return "\u62b5\u51cf";
        }
        throw new BusinessException(2708, "\u53d6\u6570\u65b9\u5411\u53ea\u80fd\u4e3a\u52a0\u9879\u6216\u62b5\u51cf", HttpStatus.BAD_REQUEST);
    }

    private String normalizeBalanceBasis(String value) {
        String basis = optionalText(value, "\u4f59\u989d");
        if ("\u4f59\u989d".equals(basis) || "balance".equalsIgnoreCase(basis)) {
            return "\u4f59\u989d";
        }
        if ("\u660e\u7ec6\u501f\u65b9\u4f59\u989d".equals(basis) || "debit-detail".equalsIgnoreCase(basis)) {
            return "\u660e\u7ec6\u501f\u65b9\u4f59\u989d";
        }
        if ("\u660e\u7ec6\u8d37\u65b9\u4f59\u989d".equals(basis) || "credit-detail".equalsIgnoreCase(basis)) {
            return "\u660e\u7ec6\u8d37\u65b9\u4f59\u989d";
        }
        if ("借方发生额".equals(basis) || "period-debit".equalsIgnoreCase(basis)) {
            return "借方发生额";
        }
        if ("贷方发生额".equals(basis) || "period-credit".equalsIgnoreCase(basis)) {
            return "贷方发生额";
        }
        throw new BusinessException(2711, "取数口径只能为余额、明细借方余额、明细贷方余额、借方发生额或贷方发生额", HttpStatus.BAD_REQUEST);
    }

    private String defaultItemType(String displayType) {
        return switch (displayType) {
            case "\u5408\u8ba1" -> "\u5408\u8ba1\u884c";
            case "\u5c0f\u8ba1" -> "\u5c0f\u8ba1\u884c";
            case "\u6807\u9898", "\u7a7a\u767d\u884c" -> "\u6587\u672c\u884c";
            default -> "\u6570\u636e\u884c";
        };
    }

    private String defaultDisplayType(String itemType) {
        if (itemType == null || itemType.isBlank()) {
            return "\u9879\u76ee";
        }
        return switch (itemType.trim()) {
            case "\u5408\u8ba1\u884c" -> "\u5408\u8ba1";
            case "\u5c0f\u8ba1\u884c" -> "\u5c0f\u8ba1";
            case "\u6587\u672c\u884c" -> "\u6807\u9898";
            default -> "\u9879\u76ee";
        };
    }

    private String requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new BusinessException(2706, message, HttpStatus.BAD_REQUEST);
        }
        return value.trim();
    }

    private String optionalText(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private boolean statusMatches(ReportTemplateResponse template, String status) {
        if ("\u542f\u7528".equals(status)) {
            return template.enabled();
        }
        if ("\u505c\u7528".equals(status)) {
            return !template.enabled();
        }
        return true;
    }

    private int reportTypeOrder(ReportTemplateResponse template) {
        return reportTypeOrder(template.reportType());
    }

    private int reportTypeOrder(String reportType) {
        return switch (reportType) {
            case "\u8d44\u4ea7\u8d1f\u503a\u8868" -> 1;
            case "\u5229\u6da6\u8868" -> 2;
            case "\u73b0\u91d1\u6d41\u91cf\u8868" -> 3;
            default -> 99;
        };
    }

    private void ensureGenerationRules(String tenantCode, ReportTemplateResponse template) {
        if (repository.findGenerationRule(tenantCode, template.templateCode(), "MULTI").isPresent()) return;
        List<ReportGenerationRuleResponse> legacy = repository.generationRules(tenantCode).stream()
            .filter(rule -> template.templateCode().equals(rule.templateCode()))
            .filter(rule -> !"MULTI".equals(rule.periodType()))
            .toList();
        List<String> periodTypes = legacy.isEmpty()
            ? List.of("MONTH", "QUARTER", "HALF_YEAR", "YEAR")
            : normalizePeriodTypes(legacy.stream().flatMap(rule -> rule.periodTypes().stream()).toList());
        boolean enabled = legacy.isEmpty() || legacy.stream().allMatch(ReportGenerationRuleResponse::enabled);
        String generationMode = legacy.stream().map(ReportGenerationRuleResponse::generationMode).distinct().count() <= 1
            ? legacy.stream().findFirst().map(ReportGenerationRuleResponse::generationMode).orElse("结账自动生成并支持手动生成")
            : "仅手动生成";
        repository.saveGenerationRule(tenantCode, new ReportGenerationRuleResponse(
            template.templateCode(), template.templateName(), template.reportType(), "MULTI", periodLabels(periodTypes),
            "正式口径（仅已记账凭证）", generationMode, enabled, template.templateName() + "自动生成规则", periodTypes
        ));
        repository.deleteLegacyGenerationRules(tenantCode, template.templateCode());
    }

    private void validateGenerationRulePreflight(String tenantCode, ReportTemplateResponse template) {
        validateGenerationRulePreflight(tenantCode, template,
            repository.templateLines(tenantCode, template.templateCode()));
    }

    private void validateGenerationRulePreflight(TenantTableRouteService.ReportWriteScope scope,
        String tenantCode, ReportTemplateResponse template) {
        String activeVersion = requireSingleActiveEnterpriseSubjectVersion(scope);
        if (!activeVersion.equals(template.subjectVersionCode())) {
            throw new BusinessException(2739, "企业模板绑定的科目版本不是当前有效版本，请先刷新会计方案包", HttpStatus.BAD_REQUEST);
        }
        List<ReportTemplateLineResponse> lines = reportLineResponses(
            enterpriseTemplateCurrentMapper.findLinesForWrite(scope, template.templateCode()));
        List<ReportTemplateLineResponse> normalized = normalizeEnterpriseTemplateLines(scope, tenantCode,
            template.subjectVersionCode(), lines);
        if (PROFIT_STATEMENT.equals(template.reportType()) && accountingPeriodService.rules(tenantCode).stream().noneMatch(rule -> rule.enabled())) {
            throw new BusinessException(2740, "利润表生成前至少需要一条已启用的结转规则", HttpStatus.BAD_REQUEST);
        }
        if ("现金流量表".equals(template.reportType()) && normalized.stream().noneMatch(line ->
            line.itemKey() != null && !line.itemKey().isBlank() && (line.formula() == null || line.formula().isBlank())
                && (line.sourceSubjects() == null || line.sourceSubjects().isEmpty())
                && "数据行".equals(line.itemType()))) {
            throw new BusinessException(2741, "现金流量表缺少可关联凭证或人工补录的稳定项目", HttpStatus.BAD_REQUEST);
        }
    }

    private void validateGenerationRulePreflight(String tenantCode, ReportTemplateResponse template,
        List<ReportTemplateLineResponse> lines) {
        String activeVersion = subjectService.requireEnabledVersionForBusinessWrite(tenantCode, Year.now().getValue());
        if (!activeVersion.equals(template.subjectVersionCode())) {
            throw new BusinessException(2739, "企业模板绑定的科目版本不是当前有效版本，请先刷新会计方案包", HttpStatus.BAD_REQUEST);
        }
        normalizeLines(tenantCode, lines);
        if (PROFIT_STATEMENT.equals(template.reportType()) && accountingPeriodService.rules(tenantCode).stream().noneMatch(rule -> rule.enabled())) {
            throw new BusinessException(2740, "利润表生成前至少需要一条已启用的结转规则", HttpStatus.BAD_REQUEST);
        }
        if ("现金流量表".equals(template.reportType()) && lines.stream().noneMatch(line ->
            line.itemKey() != null && !line.itemKey().isBlank() && (line.formula() == null || line.formula().isBlank())
                && (line.sourceSubjects() == null || line.sourceSubjects().isEmpty())
                && "数据行".equals(line.itemType()))) {
            throw new BusinessException(2741, "现金流量表缺少可关联凭证或人工补录的稳定项目", HttpStatus.BAD_REQUEST);
        }
    }

    private String periodLabel(String periodType) {
        return switch (periodType) {
            case "MONTH" -> "\u6708\u62a5";
            case "QUARTER" -> "\u5b63\u62a5";
            case "HALF_YEAR" -> "\u4e2d\u62a5";
            case "YEAR" -> "\u5e74\u62a5";
            default -> throw new BusinessException(2721, "\u62a5\u8868\u671f\u95f4\u7c7b\u578b\u4e0d\u652f\u6301", HttpStatus.BAD_REQUEST);
        };
    }

    private List<String> normalizePeriodTypes(List<String> periodTypes) {
        if (periodTypes == null || periodTypes.isEmpty()) {
            throw new BusinessException(2721, "至少选择一种报表期间类型", HttpStatus.BAD_REQUEST);
        }
        List<String> order = List.of("MONTH", "QUARTER", "HALF_YEAR", "YEAR");
        List<String> normalized = periodTypes.stream().map(this::normalizePeriodType).distinct()
            .sorted(java.util.Comparator.comparingInt(order::indexOf)).toList();
        if (normalized.isEmpty()) throw new BusinessException(2721, "至少选择一种报表期间类型", HttpStatus.BAD_REQUEST);
        return normalized;
    }

    private String periodLabels(List<String> periodTypes) {
        return periodTypes.stream().map(this::periodLabel).collect(java.util.stream.Collectors.joining("、"));
    }

    private String normalizePeriodType(String periodType) {
        if (periodType == null || periodType.isBlank()) {
            throw new BusinessException(2721, "\u62a5\u8868\u671f\u95f4\u7c7b\u578b\u4e0d\u652f\u6301", HttpStatus.BAD_REQUEST);
        }
        String normalized = periodType.trim().toUpperCase();
        periodLabel(normalized);
        return normalized;
    }

    private int periodOrder(String periodType) {
        return switch (periodType) {
            case "MONTH" -> 1;
            case "QUARTER" -> 2;
            case "HALF_YEAR" -> 3;
            case "YEAR" -> 4;
            default -> 99;
        };
    }
}
