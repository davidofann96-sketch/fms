package com.fms.auxiliary;

import com.fms.employee.EmployeeReadService;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.AuditEvent;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.voucher.VoucherXlsxSupport;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantQueryModels.InitializationComponent;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.ExternalVoucherWriteScope;
import com.fms.tenant.TenantTableRouteService.InitializationWriteScope;
import com.fms.tenant.TenantTransactionWriteLock;
import com.fms.external.ExternalAuxiliaryReferenceReader;
import com.fms.external.ExternalDocumentCommandService.AuxiliaryLookupTarget;
import com.fms.subject.AccountingSubjectMapper;
import com.fms.subject.AccountingSubjectResponse;
import com.fms.subject.AuxiliaryRuleSubjectScope;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.time.Instant;
import java.time.DateTimeException;
import java.time.temporal.ChronoUnit;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuxiliaryService {
    private static final ObjectMapper RULE_JSON = new ObjectMapper();
    static final String APPLY_RULE_ACTION = "应用辅助核算规则模板";
    private static final String PLATFORM_TEMPLATE_RULE_SOURCE = "系统预置模板生成";
    static final String CREATE_RULE_ACTION = "新增辅助核算规则";
    static final String EDIT_RULE_ACTION = "编辑辅助核算规则";
    static final String COPY_RULE_ACTION = "复制辅助核算规则";
    private static final String ANNUAL_RULE_COPY_SOURCE = "从上一年度复制";
    private static final String FROZEN_RULE_SOURCE = "sourceSnapshot";
    private static final String RULE_DEFINITION_VERSION = "V1_1_33__auxiliary_rule_definition.sql";
    private static final String RULE_DEFINITION_SHA256 = "FD011BE96FA35052459CFC9CC945779BFC93EFFAF182E847A01ABEB87B04A014";
    private static final String RULE_DEFINITION_TEMPLATE = "auxiliary_rule_definition_v1.sql";
    private static final String RULE_DEFINITION_TEMPLATE_SHA256 = "1C64EB48FEF185A9CA1A301A9671F7CD7A12564FFD98F713D2D5A1BAC0D729D0";
    static final String ENABLE_RULE_ACTION = "启用辅助核算规则";
    static final String DISABLE_RULE_ACTION = "停用辅助核算规则";
    static final String DELETE_RULE_ACTION = "删除辅助核算规则";
    private static final String STATUS_ENABLED = "启用";
    private static final String STATUS_DISABLED = "停用";
    private static final Set<String> RULE_WRITE_STATUSES = Set.of(STATUS_ENABLED, STATUS_DISABLED);
    private static final String REQUIRED = "必填";
    private static final String BUSINESS_INITIAL_BALANCE = "期初";
    private static final String BUSINESS_VOUCHER = "凭证";

    private static final List<AuxiliaryRuleTemplateResponse> TEMPLATES = List.of(
        new AuxiliaryRuleTemplateResponse(
            "STD_EXPENSE",
            "标准费用核算规则",
            "管理费用",
            List.of("DEPARTMENT", "PROJECT"),
            REQUIRED,
            List.of(BUSINESS_INITIAL_BALANCE, BUSINESS_VOUCHER),
            STATUS_ENABLED,
            "提供部门费用和项目费用数据源"
        ),
        new AuxiliaryRuleTemplateResponse(
            "STD_SALES",
            "标准销售核算规则",
            "销售费用",
            List.of("DEPARTMENT", "BRAND", "REGION"),
            REQUIRED,
            List.of(BUSINESS_INITIAL_BALANCE, BUSINESS_VOUCHER),
            STATUS_ENABLED,
            "提供销售组织、品牌和区域数据源"
        ),
        new AuxiliaryRuleTemplateResponse(
            "FA_DEPRECIATION_DEPARTMENT",
            "固定资产折旧部门核算规则",
            "折旧费用",
            List.of("DEPARTMENT"),
            REQUIRED,
            List.of(BUSINESS_VOUCHER),
            STATUS_ENABLED,
            "固定资产折旧凭证按部门维度生成辅助核算明细"
        )
    );

    /** 仅显式手工构造的隔离夹具可使用旧内存仓储。 */
    private final AuxiliaryRepository fixtureRepository;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTransactionWriteLock transactionWriteLock;
    private final AuxiliaryNameResolutionMapper nameResolutionMapper;
    private final AuxiliaryTypeMapper auxiliaryTypeMapper;
    private final AuxiliaryTypeWriteMapper auxiliaryTypeWriteMapper;
    private final AuxiliaryTypeWriteAccessService typeWriteAccessService;
    private final AuxiliaryManagementAccessService managementAccessService;
    private final AuxiliaryMapper auxiliaryMapper;
    private final TenantTableRouteService tableRouteService;
    private final ExternalAuxiliaryReferenceReader externalAuxiliaryReferenceReader;
    private TenantBusinessAuditWriter businessAudit;
    private EmployeeReadService employeeReads;
    private AuxiliaryRuleOperationResultService ruleOperations;
    private AuxiliaryRuleTemplateService ruleTemplates;
    private AuxiliaryRuleTemplateSubjectScope templateSubjectScope;
    private AuxiliaryOpeningImpactCoverageMapper openingImpactCoverage;
    private AuxiliaryVoucherImpactCoverageMapper voucherImpactCoverage;
    private AuxiliaryVoucherTemplateImpactMapper voucherTemplateImpact;
    private AuxiliaryValueImportBatches valueImportBatches;
    private AuxiliaryPresetVersionService auxiliaryPresets;
    private TransactionTemplate valueExportTransaction;

    public AuxiliaryService(
        AuxiliaryRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTransactionWriteLock transactionWriteLock
    ) {
        this(repository, lifecycleWriteGuard, transactionWriteLock, null);
    }

    public AuxiliaryService(
        AuxiliaryRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTransactionWriteLock transactionWriteLock,
        AuxiliaryNameResolutionMapper nameResolutionMapper
    ) {
        this.fixtureRepository = repository;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.transactionWriteLock = transactionWriteLock;
        this.nameResolutionMapper = nameResolutionMapper;
        this.auxiliaryTypeMapper = null;
        this.auxiliaryTypeWriteMapper = null;
        this.typeWriteAccessService = null;
        this.managementAccessService = null;
        this.auxiliaryMapper = null;
        this.tableRouteService = null;
        this.externalAuxiliaryReferenceReader = null;
    }

    @Autowired
    public AuxiliaryService(
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTransactionWriteLock transactionWriteLock,
        AuxiliaryNameResolutionMapper nameResolutionMapper,
        AuxiliaryTypeMapper auxiliaryTypeMapper,
        AuxiliaryTypeWriteMapper auxiliaryTypeWriteMapper,
        AuxiliaryTypeWriteAccessService typeWriteAccessService,
        AuxiliaryManagementAccessService managementAccessService,
        AuxiliaryMapper auxiliaryMapper,
        TenantTableRouteService tableRouteService,
        ExternalAuxiliaryReferenceReader externalAuxiliaryReferenceReader
    ) {
        this.fixtureRepository = null;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.transactionWriteLock = transactionWriteLock;
        this.nameResolutionMapper = nameResolutionMapper;
        this.auxiliaryTypeMapper = auxiliaryTypeMapper;
        this.auxiliaryTypeWriteMapper = auxiliaryTypeWriteMapper;
        this.typeWriteAccessService = typeWriteAccessService;
        this.managementAccessService = managementAccessService;
        this.auxiliaryMapper = auxiliaryMapper;
        this.tableRouteService = tableRouteService;
        this.externalAuxiliaryReferenceReader = externalAuxiliaryReferenceReader;
    }

    @Autowired
    void setBusinessAudit(TenantBusinessAuditWriter businessAudit) {
        this.businessAudit = businessAudit;
    }

    @Autowired
    void setEmployeeReads(EmployeeReadService employeeReads) {
        this.employeeReads = employeeReads;
    }

    @Autowired
    void setRuleOperations(AuxiliaryRuleOperationResultService ruleOperations) {
        this.ruleOperations = ruleOperations;
    }

    @Autowired
    void setRuleTemplateSources(AuxiliaryRuleTemplateService ruleTemplates, AuxiliaryRuleTemplateSubjectScope templateSubjectScope) {
        this.ruleTemplates = ruleTemplates;
        this.templateSubjectScope = templateSubjectScope;
    }

    @Autowired
    void setRuleImpactCoverage(AuxiliaryOpeningImpactCoverageMapper openingImpactCoverage,
        AuxiliaryVoucherImpactCoverageMapper voucherImpactCoverage, AuxiliaryVoucherTemplateImpactMapper voucherTemplateImpact) {
        this.openingImpactCoverage = openingImpactCoverage;
        this.voucherImpactCoverage = voucherImpactCoverage;
        this.voucherTemplateImpact = voucherTemplateImpact;
    }

    @Autowired
    void setValueImportBatches(AuxiliaryValueImportBatches valueImportBatches) {
        this.valueImportBatches = valueImportBatches;
    }

    @Autowired
    void setAuxiliaryPresets(AuxiliaryPresetVersionService auxiliaryPresets) {
        this.auxiliaryPresets = auxiliaryPresets;
    }

    @Autowired
    void setValueExportTransaction(PlatformTransactionManager manager) {
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        valueExportTransaction = transaction;
    }

    private boolean legacyFixture() { return managementAccessService == null; }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliaryTypeResponse> initializeTenant(String tenantCode) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forManualInitialization(tenantCode)) {
                List<AuxiliaryTypeWriteRow> rows = insertMissingFixedTypes(access, AuxiliaryTypeRecord.defaults(tenantCode));
                return fixedInitializationResponses(access, rows);
            }
        }
        lockForEnabledTenant(tenantCode);
        return initializeTenantContents(tenantCode);
    }

    /** 01首次受理时冻结公共默认版，供本次缺失类型使用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public AuxiliaryPresetVersionService.Version captureManualInitializationVersion(InitializationWriteScope scope) {
        requireInitializationDependencies(scope);
        scope.requireManualComponentAccess(InitializationComponent.AUXILIARY_TYPES);
        return auxiliaryPresets.currentForInitialization();
    }

    /** 补初始化和重试均使用该组件的原冻结版，只补缺失类型以保全已有设置和引用。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<AuxiliaryTypeRecord> initializeForManual(InitializationWriteScope scope,
        AuxiliaryPresetVersionService.Version frozen) {
        requireInitializationDependencies(scope);
        scope.requireInitializationComponentAccess(InitializationComponent.AUXILIARY_TYPES);
        String tenantCode = scope.getTenantCode();
        var original = frozen == null ? null : auxiliaryPresets.readFrozenVersion(frozen.version());
        if (frozen == null || !frozen.equals(original)) {
            if (original != null) scope.rejectChangedRetrySource();
            throw new TenantLifecycleFenceException("企业辅助类型来源与原补初始化受理不一致");
        }
        var presets = frozenInitializationTypes(tenantCode, frozen);
        try (var access = scope.isRetry() ? managementAccessService.forRetryInitialization(scope)
            : managementAccessService.forManualInitialization(tenantCode)) {
            var existing = validatedTypes(tenantCode, auxiliaryTypeMapper.listForManagement(access));
            var actual = validatedTypes(tenantCode, insertMissingFixedTypes(access, presets, existing));
            // 固定编码必须仍对应原预置类型，已有显示名、启停和分组设置保留企业实际值。
            return presets.stream().map(preset -> {
                var row = actual.get(preset.dimCode());
                var type = typeRecord(tenantCode, row);
                var before = existing.get(preset.dimCode());
                if (!preset.dimName().equals(type.dimName()) || !preset.category().equals(type.category())
                    || !type.preset() || preset.groupSupported() != type.groupSupported()
                    || preset.sortOrder() != type.sortOrder() || type.groupEnabled() && !type.groupSupported()
                    || (before == null ? !preset.equals(type) : !before.equals(row))) {
                    throw new TenantLifecycleFenceException("企业辅助类型读回与原固定类型或受理来源不一致");
                }
                return type;
            }).toList();
        }
    }

    private void requireInitializationDependencies(InitializationWriteScope scope) {
        if (scope == null || legacyFixture() || auxiliaryPresets == null) {
            throw new TenantLifecycleFenceException("企业辅助类型补初始化能力缺失");
        }
    }

    /** 仅供已绑定企业创建能力的创建事务初始化辅助核算预置数据。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<AuxiliaryTypeResponse> initializeTenantForProvisioning(
        TenantService.ProvisioningContext provisioningContext
    ) {
        if (provisioningContext == null) {
            throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("企业创建事务不存在，拒绝初始化辅助核算");
        }
        String tenantCode = provisioningContext.tenantCode();
        provisioningContext.requireTenantCode(tenantCode);
        if (legacyFixture()) throw new TenantLifecycleFenceException("企业辅助类型创建能力未装配");
        List<AuxiliaryTypeRecord> presets = frozenInitializationTypes(tenantCode, provisioningContext.getFrozenAuxiliaryTypePreset());
        transactionWriteLock.lock(tenantCode);
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forProvisioning(provisioningContext)) {
            var existing = validatedTypes(tenantCode, auxiliaryTypeMapper.listForManagement(access));
            List<AuxiliaryTypeWriteRow> rows = insertMissingFixedTypes(access, presets, existing);
            Map<String, AuxiliaryTypeWriteRow> actual = validatedTypes(tenantCode, rows);
            if (actual.size() != presets.size()) {
                throw new TenantLifecycleFenceException("企业辅助类型初始化对象集合不一致");
            }
            for (var preset : presets) {
                AuxiliaryTypeWriteRow row = actual.get(preset.dimCode());
                var before = existing.get(preset.dimCode());
                if (row == null || !preset.dimName().equals(row.dimName())
                    || !Objects.equals(preset.displayName(), row.displayName()) || !preset.category().equals(row.category())
                    || preset.preset() != (row.preset() == 1) || preset.enabled() != (row.enabled() == 1)
                    || preset.groupSupported() != (row.groupSupported() == 1)
                    || preset.groupEnabled() != (row.groupEnabled() == 1) || preset.sortOrder() != row.sortOrder()
                    || (before == null ? !preset.updatedAt().toString().equals(row.originalUpdatedAtIso()) : !before.equals(row))) {
                    throw new TenantLifecycleFenceException("企业辅助类型初始化读回与冻结来源不一致");
                }
            }
            return fixedInitializationResponses(access, rows);
        }
    }

    private List<AuxiliaryTypeRecord> frozenInitializationTypes(String tenantCode, AuxiliaryPresetVersionService.Version source) {
        List<AuxiliaryTypeRecord> fixedTypes = AuxiliaryTypeRecord.defaults(tenantCode);
        if (source == null || source.items() == null || source.items().size() != fixedTypes.size()) {
            throw new TenantLifecycleFenceException("企业辅助类型冻结来源不完整");
        }
        List<AuxiliaryTypeRecord> presets = new ArrayList<>(fixedTypes.size());
        for (int position = 0; position < fixedTypes.size(); position++) {
            var preset = fixedTypes.get(position);
            var item = source.items().get(position);
            if (item == null || !preset.dimCode().equals(item.dimCode()) || !preset.dimName().equals(item.dimName())
                || preset.groupSupported() != item.groupSupported() || preset.groupEnabled() != item.groupEnabledByDefault()) {
                throw new TenantLifecycleFenceException("企业辅助类型冻结来源与固定定义不一致");
            }
            presets.add(preset.withSettings(null, item.enabledByDefault(), null));
        }
        return presets;
    }

    private List<AuxiliaryTypeWriteRow> insertMissingFixedTypes(AuxiliaryManagementAccessService.Access access,
        List<AuxiliaryTypeRecord> presets) {
        String tenantCode = access.getTenantCode();
        var existing = validatedTypes(tenantCode, auxiliaryTypeMapper.listForManagement(access));
        return insertMissingFixedTypes(access, presets, existing);
    }

    private List<AuxiliaryTypeWriteRow> insertMissingFixedTypes(AuxiliaryManagementAccessService.Access access,
        List<AuxiliaryTypeRecord> presets, Map<String, AuxiliaryTypeWriteRow> existing) {
        for (AuxiliaryTypeRecord preset : presets) {
            if (existing.containsKey(preset.dimCode())) continue;
            int inserted = auxiliaryTypeMapper.insertProvisionedType(access, preset);
            if (inserted != 1) throw new IllegalStateException("辅助类型预置插入未影响唯一目标行");
        }
        return auxiliaryTypeMapper.listForManagement(access);
    }

    private List<AuxiliaryTypeResponse> fixedInitializationResponses(
        AuxiliaryManagementAccessService.Access access, List<AuxiliaryTypeWriteRow> rows) {
        String tenantCode = access.getTenantCode();
        Map<String, AuxiliaryTypeWriteRow> types = validatedTypes(tenantCode, rows);
        List<AuxiliaryMapper.AuxiliaryValueRow> values = auxiliaryMapper.findAllValuesForTypeList(access);
        Map<String, List<AuxiliaryMapper.AuxiliaryValueRow>> byDimension = values.stream()
            .map(this::requireValidValueRow)
            .collect(Collectors.groupingBy(AuxiliaryMapper.AuxiliaryValueRow::dimCode));
        if (byDimension.keySet().stream().anyMatch(dimCode -> !types.containsKey(dimCode))) {
            throw new TenantLifecycleFenceException("辅助值引用了不存在的辅助维度");
        }
        return rows.stream().map(row -> {
            AuxiliaryTypeRecord type = typeRecord(tenantCode, row);
            List<AuxiliaryMapper.AuxiliaryValueRow> dimensionValues = byDimension.getOrDefault(type.dimCode(), List.of());
            boolean used = dimensionValues.stream().anyMatch(value -> !parseStringArray(value.usedByJson()).isEmpty());
            return type.toResponse(dimensionValues.size(), used, typeExpectedState(tenantCode, row));
        }).toList();
    }

    private List<AuxiliaryTypeResponse> initializeTenantContents(String tenantCode) {
        var existingCodes = fixtureRepository.findTypes(tenantCode).stream()
            .map(AuxiliaryTypeRecord::dimCode)
            .collect(Collectors.toSet());
        AuxiliaryTypeRecord.defaults(tenantCode).stream()
            .filter(type -> !existingCodes.contains(type.dimCode()))
            .forEach(fixtureRepository::saveType);
        return listTypes(tenantCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliaryTypeResponse> listTypes(String tenantCode) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forTypeList()) {
                requireSameTenant(access, tenantCode);
                return fixedTypeResponses(access, auxiliaryTypeMapper.listForManagement(access));
            }
        }
        return fixtureRepository.findTypes(tenantCode).stream()
            .map(type -> type.toResponse(fixtureRepository.findValues(tenantCode, type.dimCode()).size(),
                isTypeUsed(tenantCode, type.dimCode()), fixtureTypeExpectedState(type)))
            .toList();
    }

    private List<AuxiliaryTypeResponse> fixedTypeResponses(AuxiliaryManagementAccessService.Access access,
        List<AuxiliaryTypeWriteRow> rows) {
        String tenantCode = access.getTenantCode();
        Map<String, AuxiliaryTypeWriteRow> types = validatedTypes(tenantCode, rows);
        List<AuxiliaryMapper.AuxiliaryValueRow> values = auxiliaryMapper.findAllValuesForTypeList(access);
        Map<String, List<AuxiliaryMapper.AuxiliaryValueRow>> byDimension = values.stream()
            .map(this::requireValidValueRow)
            .collect(Collectors.groupingBy(AuxiliaryMapper.AuxiliaryValueRow::dimCode));
        if (byDimension.keySet().stream().anyMatch(dimCode -> !types.containsKey(dimCode))) {
            throw new TenantLifecycleFenceException("辅助值引用了不存在的辅助维度");
        }
        return rows.stream().map(row -> {
            AuxiliaryTypeRecord type = typeRecord(tenantCode, row);
            List<AuxiliaryMapper.AuxiliaryValueRow> dimensionValues = byDimension.getOrDefault(type.dimCode(), List.of());
            boolean used = isTypeReferenced(access, type.dimCode(), dimensionValues);
            return type.toResponse(dimensionValues.size(), used, typeExpectedState(tenantCode, row));
        }).toList();
    }

    private Map<String, AuxiliaryTypeWriteRow> validatedTypes(String tenantCode, List<AuxiliaryTypeWriteRow> rows) {
        if (rows == null) throw new TenantLifecycleFenceException("辅助类型持久化结果缺失");
        Map<String, AuxiliaryTypeWriteRow> result = new LinkedHashMap<>();
        for (AuxiliaryTypeWriteRow row : rows) {
            typeRecord(tenantCode, row);
            if (result.putIfAbsent(row.dimCode(), row) != null) {
                throw new TenantLifecycleFenceException("辅助类型固定表包含重复维度编码");
            }
        }
        return result;
    }

    private AuxiliaryTypeRecord typeRecord(String tenantCode, AuxiliaryTypeWriteRow row) {
        if (row == null || row.dimCode() == null || row.dimCode().isBlank() || row.dimName() == null
            || row.category() == null || row.sortOrder() == null || !validFlag(row.preset())
            || !validFlag(row.enabled()) || !validFlag(row.groupEnabled()) || !validFlag(row.groupSupported())
            || row.originalUpdatedAtIso() == null) {
            throw new TenantLifecycleFenceException("辅助类型固定表事实无效");
        }
        try {
            return new AuxiliaryTypeRecord(tenantCode, row.dimCode(), row.dimName(), row.displayName(), row.category(),
                row.preset() == 1, row.enabled() == 1, row.groupEnabled() == 1, row.groupSupported() == 1,
                row.sortOrder(), Instant.parse(row.originalUpdatedAtIso()));
        } catch (DateTimeException invalid) {
            throw new TenantLifecycleFenceException("辅助类型原更新时间无效");
        }
    }

    private static boolean validFlag(Integer value) { return value != null && (value == 0 || value == 1); }

    private AuxiliaryMapper.AuxiliaryValueRow requireValidValueRow(AuxiliaryMapper.AuxiliaryValueRow row) {
        if (row == null || row.valueId() == null || row.valueId() <= 0 || row.dimCode() == null
            || row.dimCode().isBlank() || row.valueCode() == null || row.valueCode().isBlank()
            || row.valueName() == null || !validFlag(row.enabled()) || row.remark() == null
            || row.usedByJson() == null || row.originalUpdatedAtIso() == null) {
            throw new TenantLifecycleFenceException("辅助值固定表事实无效");
        }
        try { Instant.parse(row.originalUpdatedAtIso()); }
        catch (DateTimeException invalid) { throw new TenantLifecycleFenceException("辅助值原更新时间无效"); }
        parseStringArray(row.usedByJson());
        return row;
    }

    private List<String> parseStringArray(String json) {
        try {
            JsonNode root = RULE_JSON.readTree(json);
            if (root == null || !root.isArray()) {
                throw new TenantLifecycleFenceException("辅助值历史引用数组无法核实");
            }
            List<String> values = new ArrayList<>(root.size());
            for (JsonNode value : root) {
                if (!value.isTextual()) throw new TenantLifecycleFenceException("辅助值历史引用数组无法核实");
                values.add(value.textValue());
            }
            return List.copyOf(values);
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("辅助值历史引用数组无法核实");
        }
    }

    private static void requireSameTenant(AuxiliaryManagementAccessService.Access access, String requestedTenantCode) {
        if (requestedTenantCode == null || !access.getTenantCode().equals(requestedTenantCode)) {
            throw new TenantLifecycleFenceException("辅助请求企业与当前可信企业不一致");
        }
    }

    private AuxiliaryTypeRecord fixedType(AuxiliaryManagementAccessService.Access access, String tenantCode,
        String dimCode) {
        if (dimCode == null || dimCode.isBlank()) throw new IllegalArgumentException("辅助维度编码不能为空");
        return typeRecord(tenantCode, onlyType(auxiliaryTypeMapper.findForManagement(access, dimCode), dimCode));
    }

    private AuxiliaryMapper.AuxiliaryGroupRow fixedGroupByName(AuxiliaryManagementAccessService.Access access,
        String dimCode, String groupName) {
        List<AuxiliaryMapper.AuxiliaryGroupRow> rows = auxiliaryMapper.findGroupsByName(access, dimCode, groupName);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助分组固定表事实不唯一");
        if (rows.isEmpty()) throw new BusinessException(2107, "分组 " + groupName + " 不存在", HttpStatus.BAD_REQUEST);
        AuxiliaryMapper.AuxiliaryGroupRow row = rows.getFirst();
        if (!dimCode.equals(row.dimCode()) || !groupName.equals(row.groupName())) {
            throw new TenantLifecycleFenceException("辅助分组查询结果与稳定键不一致");
        }
        groupRecord(access.getTenantCode(), row);
        return row;
    }

    private AuxiliaryMapper.AuxiliaryGroupRow requireGroup(AuxiliaryManagementAccessService.Access access,
        String dimCode, long groupId) {
        List<AuxiliaryMapper.AuxiliaryGroupRow> rows = auxiliaryMapper.findGroupById(access, groupId);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助分组固定表事实不唯一");
        if (rows.isEmpty()) throw new BusinessException(2107, "分组不存在", HttpStatus.BAD_REQUEST);
        AuxiliaryMapper.AuxiliaryGroupRow row = rows.getFirst();
        if (!dimCode.equals(row.dimCode()) || row.groupId() == null || row.groupId() != groupId) {
            throw new BusinessException(2107, "分组不属于当前维度", HttpStatus.BAD_REQUEST);
        }
        groupRecord(access.getTenantCode(), row);
        return row;
    }

    private Long valueParentGroup(AuxiliaryManagementAccessService.Access access, AuxiliaryTypeRecord type,
        String groupName, AuxiliaryValueParentGroup parentGroup, Long currentGroupId) {
        if (parentGroup == null && groupName == null) return currentGroupId;
        if (parentGroup == null ? groupName.isBlank() : parentGroup.id() == null) return null;
        var group = parentGroup == null ? fixedGroupByName(access, type.dimCode(), groupName)
            : requireGroup(access, type.dimCode(), parentGroup.id());
        if (Objects.equals(group.groupId(), currentGroupId)) return currentGroupId;
        if (!type.groupSupported() || !type.groupEnabled()) {
            throw new BusinessException(2114, "该维度未启用维度值分组/层级，不能选择分组", HttpStatus.BAD_REQUEST);
        }
        var seen = new HashSet<Long>();
        var ancestor = group;
        while (true) {
            if (!seen.add(ancestor.groupId())) throw new TenantLifecycleFenceException("辅助值目标分组祖先链成环");
            Long parentId = ancestor.parentGroupId();
            if (parentId == null) return group.groupId();
            ancestor = requireGroup(access, type.dimCode(), parentId);
        }
    }

    private static void requireSingleParentGroupInput(String groupName, AuxiliaryValueParentGroup parentGroup) {
        if (groupName != null && parentGroup != null) {
            throw new BusinessException(400101, "上级分组ID和分组名称不能同时提交", HttpStatus.BAD_REQUEST);
        }
    }

    private Long fixtureValueParentGroup(String tenantCode, String dimCode, String groupName,
        AuxiliaryValueParentGroup parentGroup, Long currentGroupId, boolean editing) {
        if (parentGroup == null && groupName == null) return currentGroupId;
        if (parentGroup == null ? groupName.isBlank() : parentGroup.id() == null) return null;
        if (parentGroup == null) {
            if (editing && !findType(tenantCode, dimCode).groupEnabled()) {
                throw new BusinessException(2114, "该维度未启用维度值分组/层级，不能选择分组", HttpStatus.BAD_REQUEST);
            }
            return fixtureRepository.findGroupByName(tenantCode, dimCode, groupName)
                .orElseThrow(() -> new BusinessException(2107, "分组 " + groupName + " 不存在", HttpStatus.BAD_REQUEST)).id();
        }
        Long target = parentGroup.id();
        if (!Objects.equals(currentGroupId, target)) {
            AuxiliaryTypeRecord type = findType(tenantCode, dimCode);
            if (!type.groupSupported() || !type.groupEnabled()) {
                throw new BusinessException(2114, "该维度未启用维度值分组/层级，不能选择分组", HttpStatus.BAD_REQUEST);
            }
        }
        return fixtureRepository.findGroups(tenantCode, dimCode).stream().filter(group -> target.equals(group.id()))
            .findFirst().orElseThrow(() -> new BusinessException(2107, "分组不属于当前维度", HttpStatus.BAD_REQUEST)).id();
    }

    private static void requireStandaloneValueCreation(AuxiliaryTypeRecord type) {
        if ("EMPLOYEE".equals(type.dimCode())) {
            throw new BusinessException(400101, "员工维度值须通过员工主档建立关联", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireStorableValueCode(String code) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(code)) {
            throw new BusinessException(400101, "维度值编码含无效的 Unicode 字符", HttpStatus.BAD_REQUEST);
        }
        if (code.codePointCount(0, code.length()) > 64) {
            throw new BusinessException(400101, "维度值编码最多允许 64 个 Unicode 码点", HttpStatus.BAD_REQUEST);
        }
    }

    private AuxiliaryGroupRecord groupRecord(String tenantCode, AuxiliaryMapper.AuxiliaryGroupRow row) {
        if (row == null || row.groupId() == null || row.groupId() <= 0 || row.dimCode() == null
            || row.dimCode().isBlank() || row.groupName() == null || row.groupName().isBlank()
            || row.sortOrder() == null || row.originalUpdatedAtIso() == null) {
            throw new TenantLifecycleFenceException("辅助分组固定表事实无效");
        }
        try {
            return new AuxiliaryGroupRecord(row.groupId(), tenantCode, row.dimCode(), row.groupName(),
                row.parentGroupId(), row.sortOrder(), Instant.parse(row.originalUpdatedAtIso()));
        } catch (DateTimeException invalid) {
            throw new TenantLifecycleFenceException("辅助分组原更新时间无效");
        }
    }

    private AuxiliaryValueRecord valueRecord(String tenantCode, AuxiliaryMapper.AuxiliaryValueRow row) {
        requireValidValueRow(row);
        try {
            return new AuxiliaryValueRecord(row.valueId(), tenantCode, row.dimCode(), row.valueCode(), row.valueName(),
                row.parentGroupId(), row.enabled() == 1, row.remark(), parseStringArray(row.usedByJson()),
                Instant.parse(row.originalUpdatedAtIso()));
        } catch (DateTimeException invalid) {
            throw new TenantLifecycleFenceException("辅助值原更新时间无效");
        }
    }

    private AuxiliaryMapper.AuxiliaryValueRow requireSingleValue(List<AuxiliaryMapper.AuxiliaryValueRow> rows,
        long valueId) {
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助值固定表事实不唯一");
        if (rows.isEmpty()) throw new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND);
        AuxiliaryMapper.AuxiliaryValueRow row = rows.getFirst();
        if (row.valueId() == null || row.valueId() != valueId) {
            throw new TenantLifecycleFenceException("辅助值固定表事实与查询键不一致");
        }
        return requireValidValueRow(row);
    }

    private AuxiliaryMapper.AuxiliaryValueRow requireInsertedValue(List<AuxiliaryMapper.AuxiliaryValueRow> rows,
        long valueId) {
        if (rows == null || rows.size() != 1) {
            throw new TenantLifecycleFenceException("辅助值写入后读回结果不是唯一行");
        }
        AuxiliaryMapper.AuxiliaryValueRow row = rows.getFirst();
        if (!Long.valueOf(valueId).equals(row.valueId())) {
            throw new TenantLifecycleFenceException("辅助值写入后读回稳定键不一致");
        }
        return requireValidValueRow(row);
    }

    private AuxiliaryMapper.AuxiliaryValueRow verifyValueWrite(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryValueRow expected) {
        var written = requireInsertedValue(auxiliaryMapper.findValueById(access, expected.valueId(), false), expected.valueId());
        if (!expected.equals(written)) throw new TenantLifecycleFenceException("辅助值写入与实际读回不一致");
        return written;
    }

    private AuxiliaryValueResponse fixedValueResponse(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryValueRow row) {
        return fixedValueResponse(access, row, false, null);
    }

    private AuxiliaryValueResponse fixedValueResponse(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryValueRow row, boolean verifyExpectedParent, Long expectedParent) {
        AuxiliaryValueRecord record = valueRecord(access.getTenantCode(), row);
        Map<Long, String> names = fixedGroupNameById(access, record.dimCode());
        var response = record.toResponse(parentGroupName(names, record.parentGroupId()));
        if (!"PROJECT".equals(row.dimCode())) return response;
        Long parent = projectParents(access, List.of(row.valueId())).get(row.valueId());
        if (verifyExpectedParent && !Objects.equals(parent, expectedParent)) {
            throw new TenantLifecycleFenceException("项目父值写入与实际读回不一致");
        }
        return response.withProjectParent(parent, parent == null || access.mayReadProjectParents());
    }

    private Map<Long, Long> projectParents(AuxiliaryManagementAccessService.Access access, List<Long> ids) {
        auxiliaryMapper.requireProjectParentSchema(access);
        Map<Long, Long> parents = new LinkedHashMap<>();
        for (int offset = 0; offset < ids.size(); offset += 500) {
            var batch = ids.subList(offset, Math.min(ids.size(), offset + 500));
            var links = access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
                () -> auxiliaryMapper.queryProjectLinks(access, batch));
            for (var link : links) {
                if (link.id() <= 0 || parents.containsKey(link.id()) || !Objects.equals(link.parentId(), link.actualParentId())
                    || (link.parentId() != null && (link.parentId() <= 0 || link.parentId() == link.id()))) {
                    throw new TenantLifecycleFenceException("项目父值读取事实无效");
                }
                parents.put(link.id(), link.parentId());
            }
        }
        if (parents.size() != ids.size() || !parents.keySet().containsAll(ids)) {
            throw new TenantLifecycleFenceException("项目父值读取范围不一致");
        }
        return parents;
    }

    private void validateProjectPlacement(AuxiliaryManagementAccessService.Access access, Long movingId, Long parentId) {
        auxiliaryMapper.requireProjectParentSchema(access);
        var nodes = access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> auxiliaryMapper.queryProjectTree(access));
        new AuxiliaryProjectTree(nodes).requirePlacement(movingId, parentId);
    }

    private static void requireProjectType(String dimCode, AuxiliaryProjectParent parent) {
        if (parent != null && parent.id() != null && !"PROJECT".equals(dimCode)) {
            throw new BusinessException(400101, "只有项目维度可指定上级项目", HttpStatus.BAD_REQUEST);
        }
    }

    private String parentGroupName(Map<Long, String> groupNames, Long parentGroupId) {
        if (parentGroupId == null) return null;
        String groupName = groupNames.get(parentGroupId);
        if (groupName == null) throw new TenantLifecycleFenceException("辅助值父分组事实不存在");
        return groupName;
    }

    private Map<Long, String> fixedGroupNameById(AuxiliaryManagementAccessService.Access access, String dimCode) {
        return groupNamesById(auxiliaryMapper.findGroups(access, dimCode).stream()
            .map(row -> groupRecord(access.getTenantCode(), row)).toList());
    }

    private static Map<Long, String> groupNamesById(List<AuxiliaryGroupRecord> groups) {
        Map<Long, String> names = new LinkedHashMap<>();
        for (AuxiliaryGroupRecord group : groups) {
            if (names.putIfAbsent(group.id(), group.groupName()) != null) {
                throw new TenantLifecycleFenceException("辅助分组固定表包含重复主键");
            }
        }
        return names;
    }

    private String nextValueCode(AuxiliaryManagementAccessService.Access access, String dimCode) {
        String prefix = valuePrefix(dimCode);
        Set<String> existing = auxiliaryMapper.findValues(access, dimCode).stream()
            .map(this::requireValidValueRow).map(AuxiliaryMapper.AuxiliaryValueRow::valueCode)
            .collect(Collectors.toSet());
        for (int index = 1; index <= 999; index++) {
            String candidate = prefix + String.format(Locale.ROOT, "%03d", index);
            if (!existing.contains(candidate)) return candidate;
        }
        throw new BusinessException(2113, "维度值编码已达到上限", HttpStatus.BAD_REQUEST);
    }

    private static String valuePrefix(String dimCode) {
        return switch (dimCode) {
            case "BRAND" -> "BRA";
            case "DEPARTMENT" -> "DEP";
            case "SUPPLIER" -> "SUP";
            case "CUSTOMER" -> "CUS";
            case "REGION" -> "REG";
            case "PROJECT" -> "PRO";
            case "CUSTOM1" -> "C01";
            case "CUSTOM2" -> "C02";
            case "CUSTOM3" -> "C03";
            default -> dimCode.substring(0, Math.min(3, dimCode.length()));
        };
    }

    private boolean hasActualValueReference(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryValueRow value) {
        return hasReference(auxiliaryMapper.findVoucherValueReferences(access, value.dimCode(), value.valueCode()), value)
            || hasReference(auxiliaryMapper.findInitialValueReferences(access, value.dimCode(), value.valueCode()), value)
            || auxiliaryMapper.hasStableAssetValueReference(access, value.dimCode(), value.valueId())
            || hasReference(auxiliaryMapper.findAssetValueReferences(access, value.dimCode(), value.valueCode()), value)
            || hasReference(auxiliaryMapper.findFundValueReferences(access, value.dimCode(), value.valueCode()), value)
            || hasReference(auxiliaryMapper.findEmployeeValueReferences(access, value.dimCode(), value.valueCode()), value)
            || hasReference(auxiliaryMapper.findVoucherTemplateValueReferences(access, value.dimCode(), value.valueCode()), value);
    }

    private ValueUsageStatus readValueUsage(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryValueRow value) {
        auxiliaryMapper.requireProjectParentSchema(access);
        boolean hasChildren = access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_SELECT,
            () -> auxiliaryMapper.queryIncomingProjectLink(access, value.valueId()));
        if (hasChildren || hasActualValueReference(access, value)
            || auxiliaryMapper.hasStableCombinationValueReference(access, value.valueId())) {
            return ValueUsageStatus.USED;
        }
        if (externalAuxiliaryReferenceReader == null) {
            throw new TenantLifecycleFenceException("外部映射持久引用读取依赖缺失");
        }
        try (AuxiliaryManagementAccessService.ReferenceAccess reference =
            managementAccessService.forExternalMappingReference(access, value.valueId(), value.dimCode())) {
            if (!externalAuxiliaryReferenceReader.findRetainedTargets(reference).isEmpty()) return ValueUsageStatus.USED;
        }
        boolean unverifiedReference = !parseStringArray(value.usedByJson()).isEmpty()
            || ("EMPLOYEE".equals(value.dimCode()) && auxiliaryMapper.hasUnverifiedEmployeeAssociations(access));
        return unverifiedReference ? ValueUsageStatus.UNKNOWN : ValueUsageStatus.UNUSED;
    }

    private boolean hasReference(List<AuxiliaryMapper.ValueReferenceRow> rows,
        AuxiliaryMapper.AuxiliaryValueRow value) {
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助值引用事实无法核实");
        if (rows.isEmpty()) return false;
        AuxiliaryMapper.ValueReferenceRow row = rows.getFirst();
        if (row.sourceId() == null || row.sourceId() <= 0 || !value.dimCode().equals(row.dimCode())
            || !value.valueCode().equals(row.valueCode())) {
            throw new TenantLifecycleFenceException("辅助值引用稳定键或来源身份无效");
        }
        return true;
    }

    private boolean isTypeReferenced(AuxiliaryManagementAccessService.Access access, String dimCode,
        List<AuxiliaryMapper.AuxiliaryValueRow> values) {
        if (hasRuleReference(access, dimCode)
            || hasDimensionReference(auxiliaryMapper.findVoucherDimensionReferences(access, dimCode), dimCode)
            || hasDimensionReference(auxiliaryMapper.findInitialDimensionReferences(access, dimCode), dimCode)
            || hasDimensionReference(auxiliaryMapper.findAssetDimensionReferences(access, dimCode), dimCode)
            || hasDimensionReference(auxiliaryMapper.findFundDimensionReferences(access, dimCode), dimCode)
            || ("EMPLOYEE".equals(dimCode)
                && hasDimensionReference(auxiliaryMapper.findEmployeeDimensionReferences(access), dimCode))
            || hasTypeConfigurationReference(access, dimCode)) {
            return true;
        }
        for (AuxiliaryMapper.AuxiliaryValueRow value : values) {
            if (!parseStringArray(value.usedByJson()).isEmpty() || hasActualValueReference(access, value)) return true;
        }
        return false;
    }

    private boolean hasTypeConfigurationReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        if (hasDimensionReference(auxiliaryMapper.findVoucherTemplateDimensionReferences(access, dimCode), dimCode)) {
            return true;
        }
        List<AuxiliaryMapper.AssetDimensionConfigRow> configs = auxiliaryMapper.readAssetDimensionConfig(access);
        if (configs == null || configs.size() > 1) throw new TenantLifecycleFenceException("固定资产维度配置来源不唯一");
        if (configs.isEmpty()) return "DEPARTMENT".equals(dimCode);
        AuxiliaryMapper.AssetDimensionConfigRow config = configs.getFirst();
        if (config == null || config.configId() == null || config.configId() != 1 || config.dimensionCodesJson() == null) {
            throw new TenantLifecycleFenceException("固定资产维度配置事实无效");
        }
        return parseStringArray(config.dimensionCodesJson()).contains(dimCode);
    }

    private boolean hasDimensionReference(List<AuxiliaryMapper.ValueReferenceRow> rows, String dimCode) {
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助维度引用事实无法核实");
        if (rows.isEmpty()) return false;
        AuxiliaryMapper.ValueReferenceRow row = rows.getFirst();
        if (row.sourceId() == null || row.sourceId() <= 0 || !dimCode.equals(row.dimCode())) {
            throw new TenantLifecycleFenceException("辅助维度引用稳定键或来源身份无效");
        }
        return true;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryTypeResponse updateType(
        String tenantCode,
        String dimCode,
        String displayName,
        Boolean enabled,
        Boolean groupEnabled,
        String expectedState
    ) {
        if (expectedState == null || !expectedState.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("辅助维度前序无效");
        }
        boolean changeName = displayName != null && !displayName.isBlank();
        boolean changeStatus = enabled != null;
        boolean changeGroup = groupEnabled != null;
        if (!changeName && !changeStatus && !changeGroup) {
            throw new IllegalArgumentException("至少指定一项辅助维度设置");
        }
        if (!legacyFixture()) {
            try (AuxiliaryTypeWriteAccessService.TypeUpdateAccess parent =
                typeWriteAccessService.forUpdate(changeStatus, changeName, changeGroup)) {
                if (tenantCode == null || !parent.getTenantCode().equals(tenantCode)) {
                    throw new TenantLifecycleFenceException("辅助请求企业与当前可信企业不一致");
                }
                return updateFixedType(parent, dimCode, changeName ? displayName : null, enabled, groupEnabled,
                    expectedState);
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryTypeRecord current = findType(tenantCode, dimCode);
        requireTypeExpectedState(expectedState, fixtureTypeExpectedState(current));
        if (groupEnabled != null && groupEnabled && !current.groupSupported()) {
            throw new BusinessException(2101, "该维度不支持维度值分组/层级", HttpStatus.BAD_REQUEST);
        }
        if (changeName && !Set.of("CUSTOM1", "CUSTOM2", "CUSTOM3").contains(current.dimCode())) {
            throw new BusinessException(2102, "系统预置维度不允许修改名称", HttpStatus.BAD_REQUEST);
        }
        boolean changed = (changeName && !Objects.equals(current.displayName(), displayName))
            || (changeStatus && current.enabled() != enabled) || (changeGroup && current.groupEnabled() != groupEnabled);
        AuxiliaryTypeRecord next = changed ? current.withSettings(displayName, enabled, groupEnabled) : current;
        if (changed) fixtureRepository.saveType(next);
        return next.toResponse(fixtureRepository.findValues(tenantCode, dimCode).size(), isTypeUsed(tenantCode, dimCode),
            fixtureTypeExpectedState(next));
    }

    private AuxiliaryTypeResponse updateFixedType(AuxiliaryTypeWriteAccessService.TypeUpdateAccess parent,
        String dimCode, String displayName, Boolean enabled, Boolean groupEnabled, String expectedState) {
        try (var statusAccess = enabled == null ? null : typeWriteAccessService.forStatus(parent);
             var nameAccess = displayName == null ? null : typeWriteAccessService.forCustomNameEdit(parent);
             var groupAccess = groupEnabled == null ? null : typeWriteAccessService.forGroupSetting(parent)) {
            var lockAccess = statusAccess != null ? statusAccess : nameAccess != null ? nameAccess : groupAccess;
            var before = auxiliaryTypeWriteMapper.requireLockedRow(lockAccess, dimCode);
            String tenantCode = parent.getTenantCode();
            requireTypeExpectedState(expectedState, typeExpectedState(tenantCode, before));
            if (Boolean.FALSE.equals(enabled) && before.enabled() == 1) {
                try (var references = managementAccessService.forTypeStatusResponse()) {
                    requireSameTenant(references, tenantCode);
                    if (hasRuleReference(references, dimCode) || hasTypeConfigurationReference(references, dimCode)) {
                        throw new BusinessException(52034, "该维度仍被规则或配置引用，请先处理引用再停用", HttpStatus.CONFLICT);
                    }
                } catch (TenantLifecycleFenceException | DataAccessException unavailable) {
                    throw new BusinessException(52035, "辅助维度引用暂不可核，请重新查询", HttpStatus.SERVICE_UNAVAILABLE);
                }
            }

            boolean changed = (enabled != null && before.enabled() != (enabled ? 1 : 0))
                || (displayName != null && !Objects.equals(before.displayName(), displayName))
                || (groupEnabled != null && before.groupEnabled() != (groupEnabled ? 1 : 0));
            var audit = beginTypeAudit(parent, dimCode, displayName, enabled, groupEnabled, changed);

            Instant now = Instant.now();
            AuxiliaryTypeWriteRow after = before;
            if (statusAccess != null) after = auxiliaryTypeWriteMapper.setEnabled(statusAccess, dimCode, enabled, now).after();
            if (nameAccess != null) after = auxiliaryTypeWriteMapper.changeCustomDisplayName(nameAccess, dimCode, displayName, now).after();
            if (groupAccess != null) after = auxiliaryTypeWriteMapper.setGroupEnabled(groupAccess, dimCode, groupEnabled, now).after();
            boolean persistedChange = !before.equals(after);
            if (changed != persistedChange) throw new TenantLifecycleFenceException("辅助维度审计与实际变更不一致");
            try (var responseAccess = statusAccess != null ? managementAccessService.forTypeStatusResponse()
                : nameAccess != null ? managementAccessService.forTypeCustomNameResponse()
                : managementAccessService.forTypeGroupSettingResponse()) {
                requireSameTenant(responseAccess, tenantCode);
                AuxiliaryTypeResponse response = fixedTypeResponse(responseAccess, after);
                audit.appendSuccess(typeAuditSnapshot(before), typeAuditSnapshot(after));
                return response;
            }
        }
    }

    private boolean hasRuleReference(AuxiliaryManagementAccessService.Access access, String dimCode) {
        List<AuxiliaryMapper.AuxiliaryRuleRow> rules = auxiliaryMapper.findRules(access);
        if (rules == null) throw new TenantLifecycleFenceException("辅助维度规则引用无法核实");
        return rules.stream().anyMatch(rule -> ruleRecord(access.getTenantCode(), rule).dimTypes().contains(dimCode));
    }

    private TenantBusinessAuditWriter.Context beginTypeAudit(AuxiliaryTypeWriteAccessService.TypeUpdateAccess parent,
        String dimCode, String displayName, Boolean enabled, Boolean groupEnabled, boolean changed) {
        List<String> actions = new ArrayList<>(3);
        if (enabled != null) actions.add(enabled ? "启用辅助维度" : "停用辅助维度");
        if (displayName != null) actions.add("修改自定义维度显示名称");
        if (groupEnabled != null) actions.add(groupEnabled ? "启用维度值分组" : "停用维度值分组");
        String action = enabled != null && actions.size() == 1 ? actions.getFirst() : "编辑辅助维度";
        String summary = String.join("、", actions);
        if (!changed) summary += "。请求值与当前值一致，未发生变更";
        return requireBusinessAudit().begin(parent.auditScope(tableRouteService),
            new TenantBusinessAuditWriter.ActionFacts("05", action, "辅助维度", dimCode, summary));
    }

    private TenantBusinessAuditWriter requireBusinessAudit() {
        if (businessAudit == null) throw new TenantLifecycleFenceException("辅助核算审计依赖不可用");
        return businessAudit;
    }

    private static String typeAuditSnapshot(AuxiliaryTypeWriteRow row) {
        return RULE_JSON.createObjectNode().put("dimCode", row.dimCode()).put("dimName", row.dimName())
            .put("displayName", row.displayName()).put("category", row.category()).put("preset", row.preset() == 1)
            .put("enabled", row.enabled() == 1).put("groupEnabled", row.groupEnabled() == 1)
            .put("groupSupported", row.groupSupported() == 1).put("sortOrder", row.sortOrder())
            .put("originalUpdatedAtIso", row.originalUpdatedAtIso()).toString();
    }

    static String typeExpectedState(String tenantCode, AuxiliaryTypeWriteRow row) {
        var facts = RULE_JSON.createArrayNode().add(tenantCode).add(row.dimCode()).add(row.dimName())
            .add(row.displayName()).add(row.category()).add(row.preset()).add(row.enabled()).add(row.groupEnabled())
            .add(row.groupSupported()).add(row.sortOrder()).add(row.originalUpdatedAtIso());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(facts.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK未提供SHA-256", impossible);
        }
    }

    private static String fixtureTypeExpectedState(AuxiliaryTypeRecord type) {
        return typeExpectedState(type.tenantCode(), new AuxiliaryTypeWriteRow(type.dimCode(), type.dimName(),
            type.displayName(), type.category(), type.preset() ? 1 : 0, type.enabled() ? 1 : 0,
            type.groupEnabled() ? 1 : 0, type.groupSupported() ? 1 : 0, type.sortOrder(), type.updatedAt().toString()));
    }

    private static void requireTypeExpectedState(String expectedState, String currentState) {
        if (!expectedState.equals(currentState)) {
            throw new BusinessException(52033, "辅助维度设置已变化，请重新读取后确认", HttpStatus.CONFLICT);
        }
    }

    private AuxiliaryTypeResponse fixedTypeResponse(AuxiliaryManagementAccessService.Access access, AuxiliaryTypeWriteRow row) {
        String tenantCode = access.getTenantCode();
        AuxiliaryTypeRecord type = typeRecord(tenantCode, row);
        List<AuxiliaryMapper.AuxiliaryValueRow> values = auxiliaryMapper.findValues(access, row.dimCode()).stream()
            .map(this::requireValidValueRow).toList();
        boolean used = isTypeReferenced(access, type.dimCode(), values);
        return type.toResponse(values.size(), used, typeExpectedState(tenantCode, row));
    }

    private AuxiliaryTypeWriteRow onlyType(List<AuxiliaryTypeWriteRow> rows, String dimCode) {
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助类型固定表事实不唯一");
        if (rows.isEmpty()) throw new BusinessException(2112, "辅助核算维度不存在", HttpStatus.NOT_FOUND);
        if (rows.getFirst() == null || !dimCode.equals(rows.getFirst().dimCode())) {
            throw new TenantLifecycleFenceException("辅助类型固定表事实与查询键不一致");
        }
        return rows.getFirst();
    }

    AuxiliaryRuleOperationReceipt.Outcome createGroup(String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        var required = Set.of("tenantCode", "dimCode", "groupName", "operationId");
        if (required.stream().anyMatch(field -> !request.path(field).isTextual() || request.path(field).textValue().isBlank())
            || request.size() != required.size() + (request.has("parentGroupId") ? 1 : 0)) {
            throw new IllegalArgumentException("新增分组须提供企业、维度、名称和原操作编号");
        }
        var action = AuxiliaryRuleOperationReceipts.Action.GROUP_CREATE;
        String operationId = request.path("operationId").textValue();
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(action, request);
        var payload = request.deepCopy();
        payload.remove("operationId");
        AuxiliaryGroupCreateRequest fields;
        try { fields = RULE_JSON.treeToValue(payload, AuxiliaryGroupCreateRequest.class); }
        catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("新增分组的上级分组ID无效");
        }
        return ruleOperations.executeRuleMutation(action, operationId, digest, fields.tenantCode(), managementAccessService,
            (access, receipt) -> insertGroupWithReceipt(access, receipt, fields, operationId, digest));
    }

    private AuxiliaryRuleOperationReceipt.Outcome insertGroupWithReceipt(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleOperationReceipts.Locked receipt, AuxiliaryGroupCreateRequest fields, String operationId, String digest) {
        String tenantCode = fields.tenantCode(), dimCode = fields.dimCode(), groupName = fields.groupName();
        Long parentGroupId = fields.parentGroupId();
        requireSameTenant(access, tenantCode);
        AuxiliaryTypeRecord type = fixedType(access, tenantCode, dimCode);
        if (!type.groupSupported() || !type.groupEnabled()) {
            throw new BusinessException(2103, "该维度未启用维度值分组/层级", HttpStatus.BAD_REQUEST);
        }
        requireGroupNameAndParent(access, dimCode, groupName, parentGroupId, null);
        Instant now = Instant.now();
        var pending = reserveCreationAudit();
        long id = auxiliaryMapper.insertGroup(access, new AuxiliaryMapper.GroupInsert(dimCode, groupName, parentGroupId,
            0, now.toString()));
        AuxiliaryGroupRecord written = groupRecord(tenantCode, requireGroup(access, dimCode, id));
        if (!new AuxiliaryGroupRecord(id, tenantCode, dimCode, groupName, parentGroupId, 0, now).equals(written)) {
            throw new TenantLifecycleFenceException("辅助分组写入与实际读回不一致");
        }
        String groupId = Long.toString(id);
        var facts = RULE_JSON.createObjectNode().put("groupId", groupId).put("dimCode", written.dimCode())
            .put("groupName", written.groupName()).put("sortOrder", written.sortOrder());
        if (written.parentGroupId() == null) facts.putNull("parentGroupId");
        else facts.put("parentGroupId", Long.toString(written.parentGroupId()));
        long auditId = appendRecordAudit(new RecordAuditProof(access, RecordAuditAction.GROUP_CREATE, id,
            access.getOperatorUserId(), facts.toString(), written.updatedAt()));
        var outcome = completeGroupOperation(access, receipt, AuxiliaryRuleOperationReceipts.Action.GROUP_CREATE,
            operationId, digest, null, written, List.of(auditId));
        pending.appended = true;
        return outcome;
    }

    AuxiliaryRuleOperationReceipt.Outcome renameGroup(long groupId, String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        var fields = Set.of("tenantCode", "dimCode", "expectedGroupName", "groupName", "operationId");
        if (groupId <= 0 || request.size() != fields.size()
            || fields.stream().anyMatch(field -> !request.path(field).isTextual() || request.path(field).textValue().isBlank())) {
            throw new IllegalArgumentException("分组改名须提供原分组、原名称、新名称和原操作编号");
        }
        String tenantCode = request.path("tenantCode").textValue(), dimCode = request.path("dimCode").textValue();
        String expectedName = request.path("expectedGroupName").textValue(), name = request.path("groupName").textValue();
        String operationId = request.path("operationId").textValue();
        var action = AuxiliaryRuleOperationReceipts.Action.GROUP_RENAME;
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(action, request.deepCopy().put("groupId", Long.toString(groupId)));
        return ruleOperations.executeRuleMutation(action, operationId, digest, tenantCode, managementAccessService,
            (access, receipt) -> renameGroupWithReceipt(access, receipt, groupId, dimCode, expectedName, name, operationId, digest));
    }

    private AuxiliaryRuleOperationReceipt.Outcome renameGroupWithReceipt(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleOperationReceipts.Locked receipt, long groupId, String dimCode, String expectedName, String name,
        String operationId, String digest) {
        var action = AuxiliaryRuleOperationReceipts.Action.GROUP_RENAME;
        String tenantCode = access.getTenantCode();
        var type = fixedType(access, tenantCode, dimCode);
        if (!type.groupSupported() || !type.groupEnabled()) {
            throw new BusinessException(2103, "该维度未启用维度值分组/层级", HttpStatus.BAD_REQUEST);
        }
        var before = groupRecord(tenantCode, requireGroup(access, dimCode, groupId));
        if (!expectedName.equals(before.groupName())) {
            throw new BusinessException(52033, "原分组名称已变化，请刷新后重新确认", HttpStatus.CONFLICT);
        }
        if (name.equals(before.groupName())) {
            return completeGroupOperation(access, receipt, action, operationId, digest, before, before, List.of());
        }
        requireGroupNameAndParent(access, dimCode, name, before.parentGroupId(), groupId);
        var now = Instant.now();
        int updated = auxiliaryMapper.renameGroup(access, groupId, dimCode, expectedName, name, now.toString());
        if (updated != 1) throw new TenantLifecycleFenceException("辅助分组改名未确认写入唯一目标");
        var after = groupRecord(tenantCode, requireGroup(access, dimCode, groupId));
        if (!new AuxiliaryGroupRecord(groupId, tenantCode, dimCode, name, before.parentGroupId(), before.sortOrder(), now).equals(after)) {
            throw new TenantLifecycleFenceException("辅助分组改名与实际读回不一致");
        }
        long auditId = appendRecordAudit(new RecordAuditProof(access, RecordAuditAction.GROUP_RENAME, groupId,
            access.getOperatorUserId(), groupSnapshot(before).toString(), groupSnapshot(after).toString(), operationId, now));
        return completeGroupOperation(access, receipt, action, operationId, digest, before, after, List.of(auditId));
    }

    private AuxiliaryRuleOperationReceipt.Outcome completeGroupOperation(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleOperationReceipts.Locked receipt, AuxiliaryRuleOperationReceipts.Action action, String operationId,
        String digest, AuxiliaryGroupRecord before, AuxiliaryGroupRecord after, List<Long> auditIds) {
        var targets = RULE_JSON.createArrayNode();
        targets.addObject().put("kind", "GROUP").put("id", Long.toString(after.id()));
        var result = groupSnapshot(after);
        boolean changed = !auditIds.isEmpty();
        var append = receipt.prepareAppend(digest, changed, targets, before == null ? null : groupSnapshot(before), result, auditIds, List.of());
        appendRuleOperationReceipt(access, action, append);
        return new AuxiliaryRuleOperationReceipt.Outcome(operationId, changed ? "COMMITTED" : "NO_CHANGE", result);
    }

    private static ObjectNode groupSnapshot(AuxiliaryGroupRecord group) {
        var result = RULE_JSON.createObjectNode().put("id", Long.toString(group.id())).put("tenantCode", group.tenantCode())
            .put("dimCode", group.dimCode()).put("groupName", group.groupName()).put("sortOrder", group.sortOrder())
            .put("updatedAt", group.updatedAt().toString());
        if (group.parentGroupId() == null) result.putNull("parentGroupId");
        else result.put("parentGroupId", Long.toString(group.parentGroupId()));
        return result;
    }

    public record GroupDeletionBlock(String status, Long childGroups, Long assignedValues) { }

    /** 原删除入口的前置检查。生效配置来源尚未确认，当前未签发删除能力。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GroupDeletionBlock checkGroupDeletion(long groupId, String rawJson) {
        var request = AuxiliaryRuleCreateDraft.readRequest(rawJson);
        var fields = Set.of("tenantCode", "dimCode", "expectedGroupName", "operationId");
        if (groupId <= 0 || request.size() != fields.size()
            || fields.stream().anyMatch(field -> !request.path(field).isTextual() || request.path(field).textValue().isBlank())) {
            throw new IllegalArgumentException("删除分组须提供原分组、原名称和原操作编号");
        }
        String tenantCode = request.path("tenantCode").textValue(), dimCode = request.path("dimCode").textValue();
        try (var access = managementAccessService.forGroupDelete()) {
            requireSameTenant(access, tenantCode);
            var type = fixedType(access, tenantCode, dimCode);
            if (!type.groupSupported() || !type.groupEnabled()) {
                throw new BusinessException(2103, "该维度未启用维度值分组/层级", HttpStatus.BAD_REQUEST);
            }
            var target = requireGroup(access, dimCode, groupId);
            if (!request.path("expectedGroupName").textValue().equals(target.groupName())) {
                throw new BusinessException(52033, "原分组名称已变化，请刷新后重新确认", HttpStatus.CONFLICT);
            }
            var counts = auxiliaryMapper.findGroupDirectReferences(access, groupId);
            if (counts == null || counts.childGroups() == null || counts.assignedValues() == null
                || counts.childGroups() < 0 || counts.assignedValues() < 0) {
                throw new TenantLifecycleFenceException("辅助分组直接引用无法核实");
            }
            boolean referenced = counts.childGroups() > 0 || counts.assignedValues() > 0;
            boolean visible = referenced && access.canSeeGroupReferenceCounts();
            return new GroupDeletionBlock(referenced ? "DIRECT_REFERENCE" : "CONFIGURATION_UNKNOWN",
                visible ? counts.childGroups() : null, visible ? counts.assignedValues() : null);
        }
    }

    private void requireGroupNameAndParent(AuxiliaryManagementAccessService.Access access, String dimCode,
        String groupName, Long parentGroupId, Long excludeGroupId) {
        String nameKey = AuxiliaryNameKey.forNewGroupName(groupName);
        var existing = auxiliaryMapper.findGroups(access, dimCode);
        if (existing == null) throw new TenantLifecycleFenceException("辅助分组名称范围无法核实");
        Map<Long, AuxiliaryMapper.AuxiliaryGroupRow> byId = new LinkedHashMap<>();
        for (var group : existing) {
            if (group == null || group.groupId() == null || group.groupId() <= 0 || !dimCode.equals(group.dimCode())
                || group.groupName() == null || byId.putIfAbsent(group.groupId(), group) != null) {
                throw new TenantLifecycleFenceException("辅助分组身份或名称无法核实");
            }
            if (!group.groupId().equals(excludeGroupId) && nameKey.equals(AuxiliaryNameKey.forLookup(group.groupName()))) {
                throw new BusinessException(2104, "分组名称已存在", HttpStatus.BAD_REQUEST);
            }
        }
        if (parentGroupId == null) return;
        // 先复用精确父组检查，再从同次读出的维度树核到根，避免将断链或环当作合法父级。
        requireGroup(access, dimCode, parentGroupId);
        Set<Long> ancestors = new HashSet<>();
        for (Long id = parentGroupId; id != null;) {
            var row = byId.get(id);
            if (row == null || !ancestors.add(id)) throw new TenantLifecycleFenceException("辅助分组的上级关系无法核实");
            id = row.parentGroupId();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse createValue(
        String tenantCode,
        String dimCode,
        String valueCode,
        String valueName,
        String groupName,
        String remark
    ) {
        return createValue(tenantCode, dimCode, valueCode, valueName, groupName, null, remark);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse createValue(String tenantCode, String dimCode, String valueCode, String valueName,
        String groupName, AuxiliaryValueParentGroup parentGroup, String remark) {
        return createValue(tenantCode, dimCode, valueCode, valueName, groupName, parentGroup, null, remark);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse createValue(String tenantCode, String dimCode, String valueCode, String valueName,
        String groupName, AuxiliaryValueParentGroup parentGroup, AuxiliaryProjectParent projectParent, String remark) {
        requireProjectType(dimCode, projectParent);
        Long projectParentId = projectParent == null ? null : projectParent.id();
        requireSingleParentGroupInput(groupName, parentGroup);
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueCreate()) {
                requireSameTenant(access, tenantCode);
                AuxiliaryTypeRecord type = fixedType(access, tenantCode, dimCode);
                requireStandaloneValueCreation(type);
                if (!type.enabled()) {
                    throw new BusinessException(2105, "维度已停用，不能新增维度值", HttpStatus.BAD_REQUEST);
                }
                String nextCode = valueCode == null || valueCode.isBlank()
                    ? nextValueCode(access, dimCode) : valueCode.trim();
                requireStorableValueCode(nextCode);
                if (!auxiliaryMapper.findValueByCode(access, dimCode, nextCode).isEmpty()) {
                    throw new BusinessException(2106, "维度值编码 " + nextCode + " 已存在", HttpStatus.BAD_REQUEST);
                }
                Long groupId = valueParentGroup(access, type, groupName, parentGroup, null);
                String updatedAt = Instant.now().toString();
                String normalizedRemark = remark == null ? "" : remark;
                if ("PROJECT".equals(dimCode)) {
                    if (projectParentId != null) access.requireProjectPlacementPermission(true);
                    validateProjectPlacement(access, null, projectParentId);
                }
                var pending = reserveCreationAudit();
                long operatorUserId = access.getOperatorUserId();
                long id = auxiliaryMapper.insertValue(access, new AuxiliaryMapper.ValueInsert(
                    dimCode, nextCode, valueName, groupId, 1, normalizedRemark, "[]", updatedAt, projectParentId));
                var expected = new AuxiliaryMapper.AuxiliaryValueRow(id, dimCode, nextCode, valueName,
                    groupId, 1, normalizedRemark, "[]", updatedAt);
                var written = verifyValueWrite(access, expected);
                var response = fixedValueResponse(access, written, true, projectParentId);
                appendRecordAudit(new RecordAuditProof(access, RecordAuditAction.VALUE_CREATE, written.valueId(),
                    operatorUserId, valueAuditSnapshot(written, false, projectParentId, "PROJECT".equals(dimCode)), Instant.parse(written.originalUpdatedAtIso())));
                pending.appended = true;
                return response;
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryTypeRecord type = findType(tenantCode, dimCode);
        requireStandaloneValueCreation(type);
        if (projectParentId != null) throw new TenantLifecycleFenceException("项目层级需要企业固定表事实");
        AuxiliaryNameKey.forNewName(valueName);
        if (!type.enabled()) {
            throw new BusinessException(2105, "维度已停用，不能新增维度值", HttpStatus.BAD_REQUEST);
        }
        String nextCode = valueCode == null || valueCode.isBlank() ? nextValueCode(tenantCode, dimCode) : valueCode.trim();
        if (fixtureRepository.findValueByEnterpriseCode(tenantCode, nextCode).isPresent()) {
            throw new BusinessException(2106, "维度值编码 " + nextCode + " 已存在", HttpStatus.BAD_REQUEST);
        }
        Long groupId = fixtureValueParentGroup(tenantCode, dimCode, groupName, parentGroup, null, false);
        AuxiliaryValueRecord stored = fixtureRepository.saveValue(new AuxiliaryValueRecord(
            tenantCode,
            dimCode,
            nextCode,
            valueName,
            groupId,
            true,
            remark == null ? "" : remark,
            List.of()
        ));
        return stored.toResponse(groupNameById(tenantCode, dimCode).get(stored.parentGroupId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueListResponse listValues(String tenantCode, String dimCode) {
        return listValues(tenantCode, dimCode, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueListResponse listValues(String tenantCode, String dimCode, String nameKeyword) {
        return listValues(tenantCode, dimCode, nameKeyword, null, null, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueListResponse listValues(String tenantCode, String dimCode, String nameKeyword,
        String codeKeyword, String status, Integer page, Integer pageSize) {
        return listValues(tenantCode, dimCode, nameKeyword, codeKeyword, status, null, page, pageSize);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueListResponse listValues(String tenantCode, String dimCode, String nameKeyword,
        String codeKeyword, String status, Long parentGroupId, Integer page, Integer pageSize) {
        var filter = ValueListFilter.of(nameKeyword, codeKeyword, status);
        var pageRequest = new ValuePageRequest(page, pageSize);
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueList()) {
                requireSameTenant(access, tenantCode);
                AuxiliaryTypeRecord type = fixedType(access, tenantCode, dimCode);
                List<AuxiliaryGroupRecord> groups = auxiliaryMapper.findGroups(access, dimCode).stream()
                    .map(row -> groupRecord(tenantCode, row)).toList();
                Map<Long, String> groupNames = groupNamesById(groups);
                var selection = listValueRows(access, dimCode, parentGroupId, groupNames, filter, pageRequest);
                var pageRows = selection.rows();
                var names = "EMPLOYEE".equals(dimCode) && employeeReads != null
                    ? employeeReads.auxiliaryRealNames(access, pageRows.stream()
                        .map(AuxiliaryMapper.AuxiliaryValueRow::valueCode).collect(java.util.stream.Collectors.toSet()))
                    : Map.<String, String>of();
                boolean projects = "PROJECT".equals(dimCode);
                Map<Long, Long> parents = projects
                    ? projectParents(access, pageRows.stream().map(AuxiliaryMapper.AuxiliaryValueRow::valueId).toList())
                    : Map.of();
                boolean parentVisible = projects && parents.values().stream().anyMatch(Objects::nonNull)
                    && access.mayReadProjectParents();
                List<AuxiliaryValueResponse> values = pageRows.stream().map(row -> {
                    var response = valueRecord(tenantCode, row).toResponse(parentGroupName(groupNames, row.parentGroupId()))
                        .withEmployeeRealName(names.get(row.valueCode()));
                    return projects ? response.withProjectParent(parents.get(row.valueId()), parentVisible) : response;
                }).toList();
                return new AuxiliaryValueListResponse(tenantCode, dimCode, type.displayName(), type.groupEnabled(),
                    groups.stream().map(AuxiliaryGroupRecord::toResponse).toList(), values,
                    page, pageSize, selection.total());
            }
        }
        AuxiliaryTypeRecord type = findType(tenantCode, dimCode);
        List<AuxiliaryGroupRecord> groups = fixtureRepository.findGroups(tenantCode, dimCode);
        Map<Long, String> groupNames = groupNamesById(groups);
        var matched = fixtureRepository.findValues(tenantCode, dimCode).stream()
            .filter(value -> parentGroupId == null || (groupNames.containsKey(parentGroupId)
                && parentGroupId.equals(value.parentGroupId())))
            .filter(value -> filter.matches(value.valueCode(), value.valueName(), value.enabled()))
            .toList();
        return new AuxiliaryValueListResponse(
            tenantCode,
            dimCode,
            type.displayName(),
            type.groupEnabled(),
            groups.stream().map(AuxiliaryGroupRecord::toResponse).toList(),
            pageRequest.slice(matched).stream()
                .map(value -> value.toResponse(groupNames.get(value.parentGroupId())))
                .toList(),
            page, pageSize, page == null ? null : matched.size()
        );
    }

    private ValueListRows listValueRows(AuxiliaryManagementAccessService.Access access, String dimCode,
        Long parentGroupId, Map<Long, String> groupNames, ValueListFilter filter, ValuePageRequest pageRequest) {
        boolean paged = pageRequest.page() != null;
        if (parentGroupId != null && !groupNames.containsKey(parentGroupId)) {
            return new ValueListRows(List.of(), paged ? 0 : null);
        }
        if (paged && !filter.hasText()) {
            int total = Math.toIntExact(auxiliaryMapper.countValues(access, dimCode, parentGroupId, filter.enabled()));
            long offset = pageRequest.offset();
            if (offset >= total) return new ValueListRows(List.of(), total);
            var rows = auxiliaryMapper.findValuePage(access, dimCode, parentGroupId, filter.enabled(), offset,
                pageRequest.pageSize()).stream().map(this::requireValidValueRow).toList();
            if (rows.size() != Math.min(pageRequest.pageSize(), total - offset)) {
                throw new TenantLifecycleFenceException("辅助值分页读取与总数不一致");
            }
            return new ValueListRows(rows, total);
        }
        var rows = parentGroupId == null ? auxiliaryMapper.findValues(access, dimCode)
            : auxiliaryMapper.findValues(access, dimCode, parentGroupId);
        var matched = rows.stream().map(this::requireValidValueRow)
            .filter(row -> filter.matches(row.valueCode(), row.valueName(), row.enabled() == 1)).toList();
        return new ValueListRows(pageRequest.slice(matched), paged ? matched.size() : null);
    }

    private record ValueListRows(List<AuxiliaryMapper.AuxiliaryValueRow> rows, Integer total) { }

    private record ValuePageRequest(Integer page, Integer pageSize) {
        private ValuePageRequest {
            if ((page == null) != (pageSize == null)
                || (page != null && (page < 1 || pageSize < 1 || pageSize > 100))) {
                throw new BusinessException(400101, "维度值分页参数无效", HttpStatus.BAD_REQUEST);
            }
        }

        private <T> List<T> slice(List<T> rows) {
            if (page == null) return rows;
            long start = offset();
            if (start >= rows.size()) return List.of();
            return rows.subList((int) start, (int) Math.min(start + pageSize, rows.size()));
        }

        private long offset() {
            return (page - 1L) * pageSize;
        }
    }

    private record ValueListFilter(String nameKey, String codeKey, Boolean enabled) {
        private boolean hasText() {
            return !nameKey.isEmpty() || !codeKey.isEmpty();
        }

        private static ValueListFilter of(String nameKeyword, String codeKeyword, String status) {
            Boolean enabled = switch (status == null ? "" : status) {
                case "", "all" -> null;
                case "enabled" -> true;
                case "disabled" -> false;
                default -> throw new BusinessException(400101, "维度值状态筛选无效", HttpStatus.BAD_REQUEST);
            };
            return new ValueListFilter(nameKeyword == null ? "" : AuxiliaryNameKey.forLookup(nameKeyword),
                codeKeyword == null ? "" : codeKeyword.trim().toUpperCase(java.util.Locale.ROOT), enabled);
        }

        private boolean matches(String code, String name, boolean rowEnabled) {
            return (enabled == null || enabled == rowEnabled)
                && (codeKey.isEmpty() || code.toUpperCase(java.util.Locale.ROOT).contains(codeKey))
                && (nameKey.isEmpty() || AuxiliaryNameKey.forLookup(name).contains(nameKey));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse getValue(String tenantCode, String dimCode, long id) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueList()) {
            requireSameTenant(access, tenantCode);
            var value = requireSingleValue(auxiliaryMapper.findValueById(access, id, false), id);
            if (!value.dimCode().equals(dimCode)) {
                throw new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND);
            }
            var response = fixedValueResponse(access, value);
            if (!"EMPLOYEE".equals(dimCode) || employeeReads == null) return response;
            return response.withEmployeeRealName(employeeReads.auxiliaryRealNames(access,
                Set.of(value.valueCode())).get(value.valueCode()));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ValueUsage getValueUsage(String tenantCode, String dimCode, long id) {
        try (var access = managementAccessService.forValueUsage()) {
            requireSameTenant(access, tenantCode);
            var value = requireSingleValue(auxiliaryMapper.findValueById(access, id, false), id);
            if (!value.dimCode().equals(dimCode)) {
                throw new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND);
            }
            return new ValueUsage(Long.toString(value.valueId()), tenantCode, dimCode, readValueUsage(access, value));
        }
    }

    public enum ValueUsageStatus { USED, UNUSED, UNKNOWN }
    public record ValueUsage(String id, String tenantCode, String dimCode, ValueUsageStatus status) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse updateValue(
        String tenantCode,
        long id,
        String valueName,
        String expectedValueName,
        String groupName,
        String remark
    ) {
        return updateValue(tenantCode, id, valueName, expectedValueName, groupName,
            groupName == null ? new AuxiliaryValueParentGroup(null) : null, remark);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse updateValue(String tenantCode, long id, String valueName, String expectedValueName,
        String groupName, AuxiliaryValueParentGroup parentGroup, String remark) {
        return updateValue(tenantCode, id, valueName, expectedValueName, groupName, parentGroup, null, remark);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueResponse updateValue(String tenantCode, long id, String valueName, String expectedValueName,
        String groupName, AuxiliaryValueParentGroup parentGroup, AuxiliaryProjectParent projectParent, String remark) {
        requireSingleParentGroupInput(groupName, parentGroup);
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueEdit()) {
                requireSameTenant(access, tenantCode);
                AuxiliaryMapper.AuxiliaryValueRow current = requireSingleValue(
                    auxiliaryMapper.findValueById(access, id, true), id);
                requireValueNamePrecondition(expectedValueName, current.valueName());
                AuxiliaryTypeRecord type = fixedType(access, tenantCode, current.dimCode());
                Long groupId = valueParentGroup(access, type, groupName, parentGroup, current.parentGroupId());
                requireProjectType(current.dimCode(), projectParent);
                boolean project = "PROJECT".equals(current.dimCode());
                Long oldParent = project ? projectParents(access, List.of(id)).get(id) : null;
                Long nextParent = projectParent == null ? oldParent : projectParent.id();
                boolean parentChanged = !Objects.equals(oldParent, nextParent);
                if (project && projectParent != null) {
                    access.requireProjectPlacementPermission(nextParent != null || oldParent != null);
                    validateProjectPlacement(access, id, nextParent);
                }
                boolean nameChanged = !Objects.equals(valueName, current.valueName());
                String normalizedRemark = remark == null ? "" : remark;
                boolean remarkChanged = !normalizedRemark.equals(current.remark());
                if (!nameChanged && Objects.equals(groupId, current.parentGroupId())
                    && !remarkChanged && !parentChanged) return fixedValueResponse(access, current);
                var audit = beginValueAudit(access, "编辑辅助值", id);
                String updatedAt = Instant.now().toString();
                int changed = auxiliaryMapper.updateValueDetails(access, current, valueName, groupId, normalizedRemark, updatedAt);
                if (changed != 1) throw new IllegalStateException("辅助值更新未影响唯一目标行");
                if (parentChanged && access.execute(AuxiliaryManagementAccessService.SqlOperation.VALUE_UPDATE,
                    () -> auxiliaryMapper.updateProjectParent(access, id, nextParent)) != 1) {
                    throw new TenantLifecycleFenceException("项目父值更新未影响唯一目标行");
                }
                var expected = new AuxiliaryMapper.AuxiliaryValueRow(id, current.dimCode(), current.valueCode(), valueName,
                    groupId, current.enabled(), normalizedRemark, current.usedByJson(), updatedAt);
                var written = verifyValueWrite(access, expected);
                var response = fixedValueResponse(access, written, true, nextParent);
                audit.appendSuccess(valueAuditSnapshot(current, false, oldParent, project),
                    valueAuditSnapshot(written, remarkChanged, nextParent, project));
                return response;
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryValueRecord current = fixtureRepository.findValue(tenantCode, id)
            .orElseThrow(() -> new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND));
        requireValueNamePrecondition(expectedValueName, current.valueName());
        requireProjectType(current.dimCode(), projectParent);
        if (projectParent != null && projectParent.id() != null) {
            throw new TenantLifecycleFenceException("项目层级需要企业固定表事实");
        }
        if (!Objects.equals(valueName, current.valueName())) AuxiliaryNameKey.forNewName(valueName);
        Long groupId = fixtureValueParentGroup(tenantCode, current.dimCode(), groupName, parentGroup,
            current.parentGroupId(), true);
        AuxiliaryValueRecord stored = fixtureRepository.saveValue(current.withDetails(
            valueName,
            groupId,
            remark == null ? "" : remark
        ));
        return stored.toResponse(groupNameById(tenantCode, stored.dimCode()).get(stored.parentGroupId()));
    }

    private static void requireValueNamePrecondition(String expected, String current) {
        if (expected == null) {
            throw new BusinessException(400101, "须提交读取时的维度值原名称", HttpStatus.BAD_REQUEST);
        }
        if (!expected.equals(current)) {
            throw new BusinessException(52033, "维度值名称已变化，请重新读取后确认", HttpStatus.CONFLICT);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliaryValueResponse> updateValueStatus(String tenantCode, List<Long> ids, boolean enabled) {
        if (ids == null || ids.isEmpty() || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new BusinessException(400101, "维度值ID无效", HttpStatus.BAD_REQUEST);
        }
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueStatus()) {
                requireSameTenant(access, tenantCode);
                var targets = ids.stream().distinct().sorted()
                    .map(id -> requireSingleValue(auxiliaryMapper.findValueById(access, id, true), id))
                    .toList();
                Map<Long, AuxiliaryValueResponse> result = new LinkedHashMap<>();
                List<AuxiliaryValueStatusAudit> audits = new ArrayList<>();
                int targetStatus = enabled ? 1 : 0;
                for (AuxiliaryMapper.AuxiliaryValueRow current : targets) {
                    long id = current.valueId();
                    if (current.enabled() == targetStatus) {
                        result.put(id, fixedValueResponse(access, current));
                        continue;
                    }
                    var audit = beginValueAudit(access, enabled ? "启用辅助值" : "停用辅助值", id);
                    String updatedAt = Instant.now().toString();
                    int changed = auxiliaryMapper.updateValueEnabled(access, current, enabled, updatedAt);
                    if (changed != 1) {
                        throw new BusinessException(52033, "辅助值已变化，请刷新后重试", HttpStatus.CONFLICT);
                    }
                    var expected = new AuxiliaryMapper.AuxiliaryValueRow(id, current.dimCode(), current.valueCode(),
                        current.valueName(), current.parentGroupId(), targetStatus, current.remark(), current.usedByJson(), updatedAt);
                    var written = verifyValueWrite(access, expected);
                    result.put(id, fixedValueResponse(access, written));
                    audits.add(new AuxiliaryValueStatusAudit(audit, current, written));
                }
                audits.forEach(AuxiliaryValueStatusAudit::append);
                return ids.stream().map(result::get).toList();
            }
        }
        lockForEnabledTenant(tenantCode);
        return ids.stream()
            .map(id -> updateSingleValueStatus(tenantCode, id, enabled))
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void checkValueDeletion(String tenantCode, long id) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueDelete()) {
            requireValueForDeletion(access, tenantCode, id);
        }
    }

    private AuxiliaryMapper.AuxiliaryValueRow requireValueForDeletion(
        AuxiliaryManagementAccessService.Access access, String tenantCode, long id) {
        requireSameTenant(access, tenantCode);
        if (id <= 0) throw new BusinessException(400101, "维度值ID无效", HttpStatus.BAD_REQUEST);
        var value = requireSingleValue(auxiliaryMapper.findValueById(access, id, true), id);
        ValueUsageStatus usage = readValueUsage(access, value);
        if (usage == ValueUsageStatus.UNKNOWN) {
            throw new TenantLifecycleFenceException("维度值仍有未核实的引用，不能删除");
        }
        if (usage == ValueUsageStatus.USED) {
            throw new BusinessException(2109, "维度值已被业务数据使用，不能删除", HttpStatus.BAD_REQUEST);
        }
        return value;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteValue(String tenantCode, long id) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forValueDelete()) {
                var value = requireValueForDeletion(access, tenantCode, id);
                var action = RecordAuditAction.VALUE_DELETE;
                var audit = beginValueAudit(access, action.label, id);
                long operatorUserId = access.getOperatorUserId();
                Instant occurredAt = Instant.now();
                boolean project = "PROJECT".equals(value.dimCode());
                Long parent = project ? projectParents(access, List.of(id)).get(id) : null;
                int affected = auxiliaryMapper.deleteValue(access, id);
                if (affected != 1) throw new IllegalStateException("辅助值删除未影响唯一目标行");
                var remaining = auxiliaryMapper.findValueById(access, id, false);
                if (remaining == null || !remaining.isEmpty()) throw new TenantLifecycleFenceException("辅助值删除后仍有目标行");
                audit.appendAuxiliaryRecord(new RecordAuditProof(access, action, value.valueId(),
                    operatorUserId, valueAuditSnapshot(value, false, parent, project), occurredAt));
                return;
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryValueRecord value = fixtureRepository.findValue(tenantCode, id)
            .orElseThrow(() -> new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND));
        if (value.usedBy() != null && !value.usedBy().isEmpty()) {
            throw new BusinessException(2109, "维度值已被 " + value.usedBy().get(0) + " 使用，不能删除", HttpStatus.BAD_REQUEST);
        }
        fixtureRepository.deleteValue(tenantCode, id);
    }

    private TenantBusinessAuditWriter.Context beginValueAudit(AuxiliaryManagementAccessService.Access access,
        String action, long valueId) {
        return beginAuxiliaryAudit(access, action, "辅助值", valueId);
    }

    private TenantBusinessAuditWriter.Context beginAuxiliaryAudit(AuxiliaryManagementAccessService.Access access,
        String action, String targetType, long targetId) {
        return requireBusinessAudit().begin(access.mutationAuditScope(tableRouteService),
            new TenantBusinessAuditWriter.ActionFacts("05", action, targetType, Long.toString(targetId), action));
    }

    private long appendRecordAudit(RecordAuditProof proof) {
        return beginAuxiliaryAudit(proof.access, proof.action.label, proof.action.targetType, proof.recordId)
            .appendAuxiliaryRecord(proof);
    }

    enum RecordAuditAction {
        GROUP_CREATE("新增辅助分组", "辅助分组", "auxiliary.group-created.v1"),
        GROUP_RENAME("改名辅助分组", "辅助分组", "auxiliary.group-renamed.v1"),
        VALUE_CREATE("新增辅助值", "辅助值", "auxiliary.value-created.v1"),
        VALUE_IMPORT("导入辅助值", "辅助值", "auxiliary.value-imported.v1"),
        VALUE_DELETE("删除辅助值", "辅助值", "auxiliary.value-deleted.v1");

        private final String label;
        private final String targetType;
        private final String namespace;

        RecordAuditAction(String label, String targetType, String namespace) {
            this.label = label;
            this.targetType = targetType;
            this.namespace = namespace;
        }
    }

    /** 在原事务确认写入结果后签发，使用已核实的记录编号。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RecordAuditProof {
        private final AuxiliaryManagementAccessService.Access access;
        private final RecordAuditAction action;
        private final long recordId;
        private final long operatorUserId;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final String operationId;
        private final String occurredAtIso;
        private boolean claimed;

        private RecordAuditProof(AuxiliaryManagementAccessService.Access access, RecordAuditAction action,
            long recordId, long operatorUserId, String snapshot, Instant occurredAt) {
            this(access, action, recordId, operatorUserId, action == RecordAuditAction.VALUE_DELETE ? snapshot : "{}",
                action == RecordAuditAction.VALUE_DELETE ? "{}" : snapshot, null, occurredAt);
        }

        private RecordAuditProof(AuxiliaryManagementAccessService.Access access, RecordAuditAction action,
            long recordId, long operatorUserId, String beforeSnapshot, String afterSnapshot, String operationId, Instant occurredAt) {
            if (recordId <= 0) throw new TenantLifecycleFenceException("辅助核算审计缺少有效记录ID");
            this.access = access;
            this.action = action;
            this.recordId = recordId;
            this.operatorUserId = operatorUserId;
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.operationId = operationId;
            this.occurredAtIso = occurredAt.truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public boolean matches(String action, String targetType, String targetCode, Long operatorUserId) {
            return this.action.label.equals(action) && this.action.targetType.equals(targetType)
                && Long.toString(recordId).equals(targetCode) && Long.valueOf(this.operatorUserId).equals(operatorUserId);
        }

        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public String occurredAtIso() { return occurredAtIso; }

        public AuditEventIdentity claimAuditSource(TenantTableRouteService.BusinessWriteRoute expected) {
            access.requireRecordAuditSource(expected, action);
            if (claimed || !Long.valueOf(operatorUserId).equals(access.getOperatorUserId())) {
                throw new TenantLifecycleFenceException("辅助核算审计来源已失效");
            }
            claimed = true;
            String source = operationId == null ? Long.toString(recordId) : recordId + "/" + operatorUserId;
            return new AuditEventIdentity(action.namespace, source, operationId);
        }
    }

    private static String valueAuditSnapshot(AuxiliaryMapper.AuxiliaryValueRow row, boolean remarkChanged) {
        return valueAuditSnapshot(row, remarkChanged, null, false);
    }

    private static String valueAuditSnapshot(AuxiliaryMapper.AuxiliaryValueRow row, boolean remarkChanged,
        Long projectParentId, boolean project) {
        return valueAuditFacts(row, remarkChanged, projectParentId, project).toString();
    }

    private static ObjectNode valueAuditFacts(AuxiliaryMapper.AuxiliaryValueRow row, boolean remarkChanged,
        Long projectParentId, boolean project) {
        var facts = RULE_JSON.createObjectNode().put("valueId", Long.toString(row.valueId()))
            .put("dimCode", row.dimCode()).put("valueCode", row.valueCode()).put("valueName", row.valueName())
            .put("enabled", row.enabled() == 1);
        if (row.parentGroupId() == null) facts.putNull("parentGroupId");
        else facts.put("parentGroupId", Long.toString(row.parentGroupId()));
        if (project) {
            if (projectParentId == null) facts.putNull("projectParentValueId");
            else facts.put("projectParentValueId", projectParentId.toString());
        }
        if (remarkChanged) facts.put("remarkChanged", true);
        return facts;
    }

    private AuxiliaryCreationAudit reserveCreationAudit() {
        requireBusinessAudit();
        var pending = new AuxiliaryCreationAudit();
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    private static final class AuxiliaryCreationAudit implements TransactionSynchronization {
        private boolean appended;

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || !appended) throw new TenantLifecycleFenceException("辅助核算新增未完成成功审计");
        }
    }

    private record AuxiliaryValueStatusAudit(TenantBusinessAuditWriter.Context audit,
        AuxiliaryMapper.AuxiliaryValueRow before, AuxiliaryMapper.AuxiliaryValueRow after) {
        private void append() {
            audit.appendSuccess(valueAuditSnapshot(before, false), valueAuditSnapshot(after, false));
        }
    }

    public AuxiliaryValueExportResponse valueTemplate(String dimCode, String format) {
        String normalizedDimCode = dimCode == null || dimCode.isBlank() ? "SUPPLIER" : dimCode.trim();
        if (!isExcel(format) && !"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(2116, "导出格式只支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
        var original = legacyFixture() ? null : captureValueTemplate(normalizedDimCode);
        List<String> headers = valueHeaders();
        List<String> sample = valueTemplateSample(normalizedDimCode);
        AuxiliaryValueExportResponse file;
        if (isExcel(format)) {
            var instructions = List.of(
                List.of("项目", "填写说明"),
                List.of("维度", original == null ? normalizedDimCode : original.type().displayName()),
                List.of("示例", "数据页第二行为示例。新增业务记录时，请另起一行填写。"),
                List.of("分组", "仅在当前维度启用分组时填写已有分组名称。"),
                List.of("编码", "以文本填写，保留前导零。留空则由系统分配。"),
                List.of("维度值名称", "填写原文。员工维度使用辅助核算名称。新增名称至多128个字符。"),
                List.of("状态", "启用或停用。留空时默认启用。"),
                List.of("备注", "可留空。"));
            file = new AuxiliaryValueExportResponse(
                normalizedDimCode + "-auxiliary-value-template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                AuxiliaryValueXlsxSupport.toBase64Template(List.of(headers, sample), instructions)
            );
        } else {
            file = new AuxiliaryValueExportResponse(normalizedDimCode + "-auxiliary-value-template.csv", "text/csv;charset=UTF-8",
                String.join(",", headers) + "\n" + String.join(",", sample) + "\n");
        }
        if (original != null && !original.equals(captureValueTemplate(normalizedDimCode))) {
            throw new BusinessException(409101, "辅助值模板维度或权限已变化，请重新下载", HttpStatus.CONFLICT);
        }
        return file;
    }

    private ValueExportSnapshot captureValueTemplate(String dimCode) {
        return valueExportTransaction.execute(status -> {
            if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("辅助值模板须独立核对当前维度");
            try (var access = managementAccessService.forValueExport()) {
                var authority = access.valueExportAuthority();
                var type = fixedType(access, access.getTenantCode(), dimCode);
                if (!authority.equals(access.valueExportAuthority())) throw valueExportMissing();
                return new ValueExportSnapshot(authority, type, List.of());
            }
        });
    }

    public AuxiliaryValueExportResponse exportValues(String tenantCode, String dimCode, String format) {
        if (!legacyFixture()) {
            return exportValues(new AuxiliaryValueExportRequest(tenantCode, dimCode, format, null, null, null, null, null));
        }
        AuxiliaryTypeRecord type = findType(tenantCode, dimCode);
        Map<Long, String> groupNames = groupNameById(tenantCode, dimCode);
        return exportResponse(tenantCode, type, groupNames, fixtureRepository.findValues(tenantCode, dimCode), format);
    }

    private static final int VALUE_EXPORT_ROW_LIMIT = 5_000;
    private static final int VALUE_EXPORT_BYTE_LIMIT = 8 * 1024 * 1024;
    private static final int VALUE_EXPORT_PAGE_SIZE = 100;

    private record ValueExportLine(long valueId, String version, Long groupId, List<String> cells) { }

    private record ValueExportSnapshot(AuxiliaryManagementAccessService.Access.ValueExportAuthority authority,
        AuxiliaryTypeRecord type, List<ValueExportLine> lines) { }

    public AuxiliaryValueExportResponse exportValues(AuxiliaryValueExportRequest request) {
        if (request == null || request.tenantCode() == null || request.tenantCode().isBlank()
            || request.dimCode() == null || request.dimCode().isBlank()) throw new IllegalArgumentException("辅助值导出企业及维度不能为空");
        if (!isExcel(request.format()) && !"csv".equalsIgnoreCase(request.format())) {
            throw new BusinessException(2117, "导出格式只支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
        var selected = valueExportIds(request);
        Long parentId = request.parentGroupId() == null ? null : AuxiliaryValueParentGroup.parseId(request.parentGroupId());
        var filter = ValueListFilter.of(request.nameKeyword(), request.codeKeyword(), request.status());
        var snapshot = captureValueExport(request, filter, parentId, selected);
        var rows = new ArrayList<List<String>>();
        rows.add(valueHeaders());
        for (var line : snapshot.lines()) rows.add(line.cells());
        var file = renderValueExport(request.tenantCode(), request.dimCode(), rows, request.format());
        int size = isExcel(request.format()) ? java.util.Base64.getDecoder().decode(file.content()).length
            : file.content().getBytes(StandardCharsets.UTF_8).length;
        if (size > VALUE_EXPORT_BYTE_LIMIT) throw valueExportOverLimit();
        if (!snapshot.equals(captureValueExport(request, filter, parentId, selected))) {
            throw new BusinessException(409101, "辅助值导出范围或数据已变化，请重新查询后导出", HttpStatus.CONFLICT);
        }
        return file;
    }

    private static List<Long> valueExportIds(AuxiliaryValueExportRequest request) {
        if (request.selectedIds() == null) return List.of();
        if (request.selectedIds().isEmpty() || request.nameKeyword() != null || request.codeKeyword() != null
            || request.status() != null || request.parentGroupId() != null) throw new IllegalArgumentException("请选择勾选导出或筛选导出");
        if (request.selectedIds().size() > VALUE_EXPORT_ROW_LIMIT) throw valueExportOverLimit();
        var seen = new HashSet<Long>();
        var ids = new ArrayList<Long>();
        for (String original : request.selectedIds()) {
            Long id = positiveSubjectId(original);
            if (id == null || !seen.add(id)) throw new IllegalArgumentException("导出选择包含无效或重复的稳定编号");
            ids.add(id);
        }
        return List.copyOf(ids);
    }

    private ValueExportSnapshot captureValueExport(AuxiliaryValueExportRequest request, ValueListFilter filter,
        Long parentId, List<Long> selected) {
        return valueExportTransaction.execute(status -> {
            if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("辅助值导出须独立核对当前数据");
            try (var access = managementAccessService.forValueExport()) {
                requireSameTenant(access, request.tenantCode());
                var authority = access.valueExportAuthority();
                var type = fixedType(access, request.tenantCode(), request.dimCode());
                Map<Long, String> groups = fixedGroupNameById(access, request.dimCode());
                if (parentId != null && !groups.containsKey(parentId)) throw valueExportMissing();
                var lines = new ArrayList<ValueExportLine>();
                long dataBytes = 0;
                if (selected.isEmpty()) {
                    long offset = 0;
                    var seen = new HashSet<Long>();
                    for (;;) {
                        var page = auxiliaryMapper.findValuePage(access, request.dimCode(), parentId, filter.enabled(), offset, VALUE_EXPORT_PAGE_SIZE);
                        if (page == null || page.size() > VALUE_EXPORT_PAGE_SIZE) throw valueExportMissing();
                        for (var candidate : page) {
                            var value = requireValidValueRow(candidate);
                            if (!request.dimCode().equals(value.dimCode()) || !seen.add(value.valueId())
                                || parentId != null && !parentId.equals(value.parentGroupId())) throw valueExportMissing();
                            if (filter.matches(value.valueCode(), value.valueName(), value.enabled() == 1)) {
                                dataBytes = appendValueExportLine(lines, groups, value, dataBytes);
                            }
                        }
                        if (page.size() < VALUE_EXPORT_PAGE_SIZE) break;
                        offset = Math.addExact(offset, page.size());
                    }
                } else {
                    for (long id : selected) {
                        var matches = auxiliaryMapper.findValueById(access, id, false);
                        if (matches == null || matches.size() != 1) throw valueExportMissing();
                        var value = requireValidValueRow(matches.getFirst());
                        if (value.valueId() != id || !request.dimCode().equals(value.dimCode())) throw valueExportMissing();
                        dataBytes = appendValueExportLine(lines, groups, value, dataBytes);
                    }
                }
                if (!authority.equals(access.valueExportAuthority())) throw valueExportMissing();
                return new ValueExportSnapshot(authority, type, List.copyOf(lines));
            }
        });
    }

    private static long appendValueExportLine(List<ValueExportLine> lines, Map<Long, String> groups,
        AuxiliaryMapper.AuxiliaryValueRow value, long dataBytes) {
        String group = value.parentGroupId() == null ? "" : groups.get(value.parentGroupId());
        if (group == null) throw valueExportMissing();
        var cells = List.of(group, value.valueCode(), value.valueName(), value.enabled() == 1 ? STATUS_ENABLED : STATUS_DISABLED,
            Objects.requireNonNullElse(value.remark(), ""));
        for (String cell : cells) dataBytes += cell.getBytes(StandardCharsets.UTF_8).length;
        if (lines.size() >= VALUE_EXPORT_ROW_LIMIT || dataBytes > VALUE_EXPORT_BYTE_LIMIT) throw valueExportOverLimit();
        lines.add(new ValueExportLine(value.valueId(), value.originalUpdatedAtIso(), value.parentGroupId(), cells));
        return dataBytes;
    }

    private static BusinessException valueExportMissing() {
        return new BusinessException(3001, "无法核实完整的辅助值导出范围", HttpStatus.FORBIDDEN);
    }

    private static BusinessException valueExportOverLimit() {
        return new BusinessException(2117, "导出超出同步范围，请缩小选择或筛选范围", HttpStatus.BAD_REQUEST);
    }

    private AuxiliaryValueExportResponse exportResponse(String tenantCode, AuxiliaryTypeRecord type,
        Map<Long, String> groupNames, List<AuxiliaryValueRecord> values, String format) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(valueHeaders());
        values.forEach(value -> rows.add(List.of(
            Objects.requireNonNullElse(parentGroupName(groupNames, value.parentGroupId()), ""),
            value.valueCode(), value.valueName(),
            value.enabled() ? STATUS_ENABLED : STATUS_DISABLED, value.remark()
        )));
        return renderValueExport(tenantCode, type.dimCode(), rows, format);
    }

    private AuxiliaryValueExportResponse renderValueExport(String tenantCode, String dimCode, List<List<String>> rows, String format) {
        if (isExcel(format)) {
            return new AuxiliaryValueExportResponse(
                tenantCode + "-" + dimCode + "-auxiliary-values.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                AuxiliaryValueXlsxSupport.toBase64Workbook(rows)
            );
        }
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(2117, "导出格式只支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
        if (rows.stream().flatMap(List::stream).anyMatch(AuxiliaryService::hasUnsafeCsvPrefix)) {
            throw new BusinessException(2117, "所选数据无法安全导出为 CSV，请选择 Excel", HttpStatus.BAD_REQUEST);
        }
        StringBuilder content = new StringBuilder();
        rows.forEach(row -> content.append(row.stream().map(this::csv)
            .collect(Collectors.joining(","))).append('\n'));
        return new AuxiliaryValueExportResponse(
            tenantCode + "-" + dimCode + "-auxiliary-values.csv",
            "text/csv;charset=UTF-8",
            content.toString()
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryValueImportResult importValues(String tenantCode, String dimCode, byte[] contentBytes, boolean excel) {
        if (!legacyFixture()) throw new IllegalArgumentException("辅助值导入须提供原操作标识");
        List<ValueImportRow> rows = valueImportRows(dimCode, contentBytes, excel);
        lockForEnabledTenant(tenantCode);
        return importValueRows(rows, columns -> importValueRow(tenantCode, dimCode, columns));
    }

    public AuxiliaryValueImportResult importValues(String tenantCode, String dimCode, byte[] contentBytes,
        String format, String operationId) {
        return valueImportBatches.submit(tenantCode, dimCode, operationId, contentBytes, format, () -> {
            if (!("XLSX".equals(format) || "CSV".equals(format)) || contentBytes.length == 0) {
                throw new BusinessException(400101, "请选择非空的 XLSX 或 UTF-8 CSV 文件", HttpStatus.BAD_REQUEST);
            }
            return valueImportRows(dimCode, contentBytes, "XLSX".equals(format));
        }, access -> {
                requireValueImportDimension(access, dimCode);
                if ("PROJECT".equals(dimCode)) validateProjectPlacement(access, null, null);
            }, (access, batchId, row) -> importValueRow(access, dimCode, batchId, row));
    }

    public AuxiliaryValueImportResult valueImportResult(String tenantCode, String dimCode, String operationId) {
        if (dimCode == null || dimCode.isBlank()) throw new IllegalArgumentException("辅助维度编码不能为空");
        return valueImportBatches.result(tenantCode, dimCode, operationId);
    }

    private AuxiliaryTypeRecord requireValueImportDimension(AuxiliaryManagementAccessService.Access access, String dimCode) {
        var type = fixedType(access, access.getTenantCode(), dimCode);
        requireStandaloneValueCreation(type);
        if (!type.enabled()) throw new BusinessException(2105, "维度已停用，不能新增维度值", HttpStatus.BAD_REQUEST);
        return type;
    }

    private AuxiliaryValueImportResult importValueRows(List<ValueImportRow> rows,
        java.util.function.Function<List<String>, AuxiliaryValueResponse> write) {
        List<AuxiliaryValueImportError> errors = new ArrayList<>();
        List<AuxiliaryValueResponse> importedValues = new ArrayList<>();
        for (var row : rows) {
            if (row.extraColumns()) {
                errors.add(new AuxiliaryValueImportError(row.number(), "数据列数超出模板"));
                continue;
            }
            try {
                importedValues.add(write.apply(row.columns()));
            } catch (BusinessException | IllegalArgumentException exception) {
                errors.add(new AuxiliaryValueImportError(row.number(), exception.getMessage()));
            }
        }
        return new AuxiliaryValueImportResult(importedValues.size(), errors.size(), errors, importedValues);
    }

    public List<AuxiliaryRuleTemplateResponse> templates() {
        if (!legacyFixture()) throw new IllegalStateException("正式入口须读取当前辅助规则模板");
        return TEMPLATES;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<ObjectNode> currentRuleTemplates(String tenantCode) {
        try (var access = managementAccessService.forRuleTemplateList()) {
            if (tenantCode != null) requireSameTenant(access, tenantCode);
            return ruleTemplates.listEnabled();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliaryRuleResponse> rules(String tenantCode) {
        if (!legacyFixture()) return readRuleList(tenantCode, AuxiliaryRuleListQuery.DEFAULT);
        return fixtureRepository.findRules(tenantCode).stream()
            .map(AuxiliaryRuleRecord::toResponse)
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AuxiliaryRuleResponse> rules(String tenantCode, AuxiliaryRuleListQuery query) {
        if (legacyFixture()) throw new TenantLifecycleFenceException("辅助规则缺少可核实的年度来源");
        return readRuleList(tenantCode, query);
    }

    private List<AuxiliaryRuleResponse> readRuleList(String tenantCode, AuxiliaryRuleListQuery query) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forRuleList()) {
            if (!access.getTenantCode().equals(tenantCode)) {
                throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
            }
            Integer year = query.requestedYear();
            query.validateFilters();
            String keywordKey = query.keywordKey();
            var versions = auxiliaryMapper.findRuleListVersions(access, year, query.versionCode());
            if (versions == null) throw new TenantLifecycleFenceException("辅助规则年度来源读取结果缺失");
            if (versions.isEmpty()) {
                throw new BusinessException(2026, "未找到可用的年度科目版本", HttpStatus.NOT_FOUND);
            }
            if (versions.size() > 1) {
                if (year == null) throw new IllegalArgumentException("请指定会计年度");
                throw new BusinessException(2026, "科目版本数据不唯一", HttpStatus.CONFLICT);
            }
            var version = versions.getFirst();
            if (version == null || version.year() == null || version.year() < 1000 || version.year() > 9999
                || (year != null && !year.equals(version.year())) || version.versionCode() == null
                || version.versionCode().isBlank()
                || (query.versionCode() != null && !query.versionCode().equals(version.versionCode()))) {
                throw new TenantLifecycleFenceException("辅助规则年度科目版本与查询不一致");
            }
            var rows = auxiliaryMapper.findRulesByVersion(access, version.versionCode());
            if (rows == null) throw new TenantLifecycleFenceException("辅助规则固定表读取结果缺失");
            List<AccountingSubjectMapper.AuxiliarySubjectFact> scopeSubjects =
                rows.stream().anyMatch(row -> row != null && row.ruleDefinitionJson() != null)
                    ? managementAccessService.findRuleListScopeSubjects(access, version.versionCode()) : List.of();
            var result = new ArrayList<AuxiliaryRuleResponse>();
            AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding historyBinding = null;
            boolean checkedHistoryBinding = false;
            for (var row : rows) {
                var rule = ruleListResponse(tenantCode, row, version.year(), scopeSubjects);
                if (!version.versionCode().equals(rule.versionCode())) {
                    throw new TenantLifecycleFenceException("辅助规则不属于已核年度科目版本");
                }
                if (!query.matches(rule, keywordKey)) continue;
                if (Boolean.TRUE.equals(rule.scopeKnown()) && "N1-U15.1".equals(row.ruleNameN1Version())) {
                    try {
                        if (!checkedHistoryBinding) {
                            checkedHistoryBinding = true;
                            historyBinding = managementAccessService.resolveAuxiliaryRuleBinding(access, version.versionCode());
                        }
                        if (historyBinding != null) {
                            var history = findCurrentCompleteRuleHistory(access, row, historyBinding);
                            rule = rule.withVerifiedRevision(null, history.changeId());
                        }
                    } catch (TenantLifecycleFenceException unprovedHistory) {
                        // 规则仍可读取，未经证明的业务修订留空。
                    }
                }
                result.add(rule);
            }
            var currentVersions = auxiliaryMapper.findRuleListVersions(access, year, query.versionCode());
            if (currentVersions == null) throw new TenantLifecycleFenceException("辅助规则年度来源读取结果缺失");
            if (!versions.equals(currentVersions)) {
                throw new BusinessException(2026, "年度科目版本已变化，请重新查询", HttpStatus.CONFLICT);
            }
            if (checkedHistoryBinding && !rows.equals(auxiliaryMapper.findRulesByVersion(access, version.versionCode()))) {
                throw new BusinessException(2026, "辅助规则已变化，请重新查询", HttpStatus.CONFLICT);
            }
            access.recheckRuleList();
            return List.copyOf(result);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryRuleResponse ruleDetail(String tenantCode, long ruleId) {
        try (var access = managementAccessService.forRuleList()) {
            requireSameTenant(access, tenantCode);
            var row = fixedRuleRow(access, ruleId, false);
            var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, row.versionCode());
            var year = binding.uniqueBoundYear(access);
            var response = ruleListResponse(tenantCode, row, year == null ? 0 : year, binding.subjects(access));
            if (response.ruleDefinition() != null && "N1-U15.1".equals(row.ruleNameN1Version())) {
                try {
                    var history = findCurrentCompleteRuleHistory(access, row, binding);
                    var snapshot = completeRuleSnapshot(access, row, history.year());
                    response = response.withVerifiedRevision(completeRuleExpectedState(snapshot, history.changeId()), history.changeId());
                } catch (TenantLifecycleFenceException unprovedHistory) {
                    // 保留规则的当前读取。缺少完整历史时不签发编辑前序。
                }
            }
            if (!row.equals(fixedRuleRow(access, ruleId, false))) {
                throw new TenantLifecycleFenceException("辅助规则详情读取期间已经变化");
            }
            access.recheckRuleList();
            return response;
        }
    }

    private AuxiliaryRuleResponse ruleListResponse(String tenantCode, AuxiliaryMapper.AuxiliaryRuleRow row, int year,
        List<AccountingSubjectMapper.AuxiliarySubjectFact> scopeSubjects) {
        validateRuleRowHeader(row, AuxiliaryRuleListQuery.STATUSES);
        var definition = AuxiliaryRuleDefinition.read(row.ruleDefinitionJson());
        if (definition == null && row.ruleNameN1Version() == null) {
            return ruleRecord(tenantCode, row, AuxiliaryRuleListQuery.STATUSES).toResponse();
        }
        try {
            var members = definition == null ? Optional.<Set<Long>>empty() : AuxiliaryRuleSubjectScope.resolve(year,
                row.versionCode(), scopeSubjects, definition.scopeKind().name(), definition.scopeRefs());
            List<AuxiliaryRuleResponse.ScopeMember> scopeMembers = members.isPresent()
                && definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.GROUP
                ? groupScopeDisplay(definition.scopeRefs(), year, members.get(), scopeSubjects) : null;
            return new AuxiliaryRuleResponse(row.ruleId(), tenantCode, row.versionCode(), row.ruleName(),
                null, List.of(), null, null, parseRuleCodes(row.applicableBusinessesJson()),
                row.status(), row.sourceType(), row.sourceTemplateCode(), Instant.parse(row.originalUpdatedAtIso()),
                definition, members.isPresent(), null, scopeMembers);
        } catch (DateTimeException invalid) {
            throw new TenantLifecycleFenceException("辅助规则原时刻无效");
        }
    }

    /** 为已核实的显式成员补显示信息，保留规则中的选择顺序和稳定身份。 */
    private static List<AuxiliaryRuleResponse.ScopeMember> groupScopeDisplay(List<String> refs, int year,
        Set<Long> members, List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects) {
        var labels = new LinkedHashMap<String, AuxiliaryRuleResponse.ScopeMember>();
        for (var subject : subjects) {
            Long stableId = subject.stableSubjectId();
            if (subject.year() != year || stableId == null || !members.contains(stableId)) continue;
            if (subject.subjectName() == null || subject.subjectName().isBlank()) return null;
            String id = stableId.toString();
            var label = new AuxiliaryRuleResponse.ScopeMember(id, subject.subjectCode(), subject.subjectName());
            if (labels.putIfAbsent(id, label) != null) return null;
        }
        return labels.keySet().containsAll(refs) ? refs.stream().map(labels::get).toList() : null;
    }

    private AuxiliaryRuleRecord ruleRecord(String tenantCode, AuxiliaryMapper.AuxiliaryRuleRow row) {
        return ruleRecord(tenantCode, row, RULE_WRITE_STATUSES);
    }

    private AuxiliaryRuleRecord ruleRecord(String tenantCode, AuxiliaryMapper.AuxiliaryRuleRow row,
        Set<String> acceptedStatuses) {
        validateRuleRowHeader(row, acceptedStatuses);
        if (row.ruleDefinitionJson() != null || row.ruleNameN1Version() != null) {
            throw new TenantLifecycleFenceException("当前辅助规则操作须按完整规则定义处理");
        }
        if (row.subjectScope() == null || row.subjectScope().isBlank() || row.requiredCode() == null
            || row.requiredCode().isBlank() || !validFlag(row.allowMulti())) {
            throw new TenantLifecycleFenceException("辅助规则固定表事实无效");
        }
        try {
            Instant updatedAt = Instant.parse(row.originalUpdatedAtIso());
            Instant generatedAt = row.generatedAtUtc() == null ? null : row.generatedAtUtc().toInstant();
            return new AuxiliaryRuleRecord(row.ruleId(), tenantCode, row.versionCode(), row.ruleName(),
                row.subjectScope(), parseRuleCodes(row.dimTypesJson()), row.requiredCode(), row.allowMulti() == 1,
                parseRuleCodes(row.applicableBusinessesJson()), row.status(), row.sourceType(),
                row.sourceTemplateCode(), row.sourceTemplateVersion(), generatedAt, row.generatedByUserId(), updatedAt);
        } catch (DateTimeException invalid) {
            throw new TenantLifecycleFenceException("辅助规则原时刻无效");
        }
    }

    private static void validateRuleRowHeader(AuxiliaryMapper.AuxiliaryRuleRow row, Set<String> acceptedStatuses) {
        if (row == null || row.ruleId() == null || row.ruleId() <= 0 || row.versionCode() == null
            || row.versionCode().isBlank() || row.ruleName() == null || row.ruleName().isBlank()
            || row.status() == null || !acceptedStatuses.contains(row.status())
            || row.sourceType() == null || row.sourceType().isBlank() || row.originalUpdatedAtIso() == null
            || (row.generatedByUserId() != null && row.generatedByUserId() <= 0)) {
            throw new TenantLifecycleFenceException("辅助规则固定表事实无效");
        }
    }

    /** Version-scoped rule facts for balance validation and source compatibility. */
    public List<BusinessRule> rules(AccountingBusinessReadScope scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则年度读取范围无效");
        }
        return ruleFacts(versionCode, nameResolutionMapper.findBusinessRules(scope, versionCode));
    }

    public List<BusinessRule> rules(ReportReadScope scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则年度读取范围无效");
        }
        return ruleFacts(versionCode, nameResolutionMapper.findReportRules(scope, versionCode));
    }

    public List<BusinessRule> rules(ReportWriteScope scope, String versionCode) {
        if (scope == null || versionCode == null || versionCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则年度读取范围无效");
        }
        return ruleFacts(versionCode, nameResolutionMapper.findReportRules(scope, versionCode));
    }

    private List<BusinessRule> ruleFacts(String versionCode, List<AuxiliaryRuleBusinessCandidate> rows) {
        if (rows == null) throw new TenantLifecycleFenceException("辅助规则读取结果无效");
        List<BusinessRule> facts = new ArrayList<>();
        for (var row : rows) {
            if (row == null || !versionCode.equals(row.versionCode())) {
                throw new TenantLifecycleFenceException("辅助规则事实无法核实");
            }
            if (row.ruleDefinitionJson() != null || row.ruleNameN1Version() != null) {
                if (row.status() != null && AuxiliaryRuleListQuery.STATUSES.contains(row.status())
                    && !STATUS_ENABLED.equals(row.status())) continue;
                if (!STATUS_ENABLED.equals(row.status())) throw new TenantLifecycleFenceException("辅助规则状态无法核实");
                var businesses = parseRuleCodes(row.applicableBusinessesJson());
                if (businesses.isEmpty() || businesses.stream().anyMatch(business ->
                    !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
                    throw new TenantLifecycleFenceException("完整辅助规则缺少可信的适用业务");
                }
                facts.add(new BusinessRule(row.versionCode(), null, List.of(), null, false,
                    businesses, row.status(), row.ruleDefinitionJson(), true));
                continue;
            }
            if (row.subjectScope() == null || row.subjectScope().isBlank()
                || !(STATUS_ENABLED.equals(row.status()) || STATUS_DISABLED.equals(row.status()))
                || row.allowMulti() == null || (row.allowMulti() != 0 && row.allowMulti() != 1)) {
                throw new TenantLifecycleFenceException("辅助规则事实无法核实");
            }
            facts.add(new BusinessRule(row.versionCode(), row.subjectScope(), parseRuleCodes(row.dimTypesJson()),
                row.requiredCode(), row.allowMulti() == 1,
                parseRuleCodes(row.applicableBusinessesJson()), row.status()));
        }
        return List.copyOf(facts);
    }

    private List<String> parseRuleCodes(String json) {
        try {
            JsonNode root = RULE_JSON.readTree(json);
            if (root == null || !root.isArray()) {
                throw new TenantLifecycleFenceException("辅助规则编码数组无法核实");
            }
            List<String> values = new ArrayList<>(root.size());
            for (JsonNode value : root) {
                if (!value.isTextual() || value.textValue().isBlank()) {
                    throw new TenantLifecycleFenceException("辅助规则编码数组无法核实");
                }
                values.add(value.textValue());
            }
            if (new HashSet<>(values).size() != values.size()) {
                throw new TenantLifecycleFenceException("辅助规则编码数组无法核实");
            }
            return List.copyOf(values);
        } catch (JsonProcessingException | IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("辅助规则编码数组无法核实");
        }
    }

    public record BusinessRule(String versionCode, String subjectScope, List<String> dimTypes,
        String required, boolean allowMulti, List<String> applicableBusinesses, String status, String ruleDefinitionJson,
        boolean completeDefinitionRequired) {
        public BusinessRule(String versionCode, String subjectScope, List<String> dimTypes, String required,
            boolean allowMulti, List<String> applicableBusinesses, String status) {
            this(versionCode, subjectScope, dimTypes, required, allowMulti, applicableBusinesses, status, null, false);
        }

        public BusinessRule {
            dimTypes = List.copyOf(dimTypes);
            applicableBusinesses = List.copyOf(applicableBusinesses);
        }
    }

    /** 空 Optional 表示本业务仍使用原规则。非空结果只取同年同版已核实的逐维度定义。 */
    public static Optional<Map<String, AuxiliaryRuleDefinition.Dimension>> resolveCompleteRequirements(
        String business, AccountingSubjectResponse target, Collection<AccountingSubjectResponse> versionSubjects,
        List<BusinessRule> rules) {
        if (!BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business)) {
            throw new IllegalArgumentException("辅助规则适用业务无效");
        }
        List<BusinessRule> active = rules.stream()
            .filter(rule -> STATUS_ENABLED.equals(rule.status()) && rule.applicableBusinesses().contains(business))
            .toList();
        if (active.stream().noneMatch(BusinessRule::completeDefinitionRequired)) return Optional.empty();
        if (active.stream().anyMatch(rule -> rule.ruleDefinitionJson() == null)) {
            throw new TenantLifecycleFenceException("当前业务存在科目范围尚未核实的旧辅助规则");
        }
        if (target == null) throw new TenantLifecycleFenceException("辅助规则缺少目标科目");

        Long targetId = positiveSubjectId(target.stableSubjectId());
        Long targetRowId = positiveSubjectId(target.subjectId());
        if (targetId == null || targetRowId == null || !target.enabled() || !target.leaf()
            || target.tenantCode() == null || target.tenantCode().isBlank() || target.year() <= 0
            || target.versionCode() == null || target.versionCode().isBlank() || versionSubjects == null) {
            throw new TenantLifecycleFenceException("辅助规则的目标科目身份无法核实");
        }

        List<AccountingSubjectMapper.AuxiliarySubjectFact> facts = new ArrayList<>();
        int targetMatches = 0;
        for (var row : versionSubjects) {
            if (row == null || !target.tenantCode().equals(row.tenantCode()) || target.year() != row.year()
                || !target.versionCode().equals(row.versionCode())) {
                throw new TenantLifecycleFenceException("辅助规则科目集合不属于同一企业年度版本");
            }
            Long stableId = positiveSubjectId(row.stableSubjectId());
            if (Objects.equals(target.subjectCode(), row.subjectCode()) && targetId.equals(stableId)
                && targetRowId.equals(positiveSubjectId(row.subjectId())) && row.enabled() && row.leaf()) {
                targetMatches++;
            }
            facts.add(new AccountingSubjectMapper.AuxiliarySubjectFact(row.year(), row.versionCode(), row.subjectCode(),
                row.subjectName(), row.category(), stableId, row.parentCode(), row.level(),
                row.enabled() ? 1 : 0, row.leaf() ? 1 : 0));
        }
        if (targetMatches != 1) throw new TenantLifecycleFenceException("辅助规则的目标科目不在已核集合中");

        Map<String, AuxiliaryRuleDefinition.Dimension> broad = new LinkedHashMap<>();
        Map<String, AuxiliaryRuleDefinition.Dimension> exact = new LinkedHashMap<>();
        for (var rule : active) {
            if (!target.versionCode().equals(rule.versionCode())) {
                throw new TenantLifecycleFenceException("辅助规则与目标科目版本不一致");
            }
            var definition = AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson());
            var members = AuxiliaryRuleSubjectScope.resolve(target.year(), target.versionCode(), facts,
                definition.scopeKind().name(), definition.scopeRefs()).orElseThrow(
                    () -> new TenantLifecycleFenceException("辅助规则科目范围无法完整核实"));
            if (!members.contains(targetId)) continue;
            var dimensions = definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT ? exact : broad;
            for (var dimension : definition.dimensions()) {
                if (dimensions.putIfAbsent(dimension.dimTypeId(), dimension) != null) {
                    throw new TenantLifecycleFenceException("同一维度存在重复或不能确定覆盖关系的辅助规则");
                }
            }
        }
        // 04已证明的单科目范围只覆盖该规则明确声明的维度。
        broad.putAll(exact);
        return Optional.of(java.util.Collections.unmodifiableMap(broad));
    }

    /** 由06/07的同一个业务主事务读取所选规则，只计算这一笔补录的规则要求。 */
    public Map<String, AuxiliaryRuleDefinition.Dimension> supplementRequirements(AccountingBusinessReadScope scope,
        long ruleId, String business, AccountingSubjectResponse target, Collection<AccountingSubjectResponse> subjects) {
        scope.checkCurrentAction();
        managementAccessService.requireCurrentSupplementValidation(scope.getTenantCode());
        if (target == null || !scope.getTenantCode().equals(target.tenantCode()) || scope.getYear() != target.year()
            || !scope.getVersionCode().equals(target.versionCode())) {
            throw new TenantLifecycleFenceException("辅助维度补录的目标科目与当前业务事务不一致");
        }
        var selected = nameResolutionMapper.findSupplementRule(scope, ruleId);
        var applicable = selected == null ? null : knownRuleBusinesses(selected.applicableBusinessesJson());
        if (selected == null || selected.status() == null || !AuxiliaryRuleListQuery.STATUSES.contains(selected.status())
            || selected.ruleDefinitionJson() == null || applicable == null || !applicable.contains(business)) {
            throw new BusinessException(52033, "原规则、科目版本或适用业务已变化，请重新确认补录范围", HttpStatus.CONFLICT);
        }
        var candidate = new BusinessRule(selected.versionCode(), null, List.of(), null, false,
            applicable, STATUS_ENABLED, selected.ruleDefinitionJson(), true);
        var selectedRequirements = resolveCompleteRequirements(business, target, subjects, List.of(candidate)).orElseThrow();
        if (selectedRequirements.isEmpty()) {
            throw new BusinessException(52033, "原目标科目不在所选规则范围，请重新确认补录范围", HttpStatus.CONFLICT);
        }
        var prospective = new ArrayList<>(rules(scope, scope.getVersionCode()));
        if (!STATUS_ENABLED.equals(selected.status())) prospective.add(candidate);
        var requirements = resolveCompleteRequirements(business, target, subjects, prospective).orElseThrow();
        scope.checkCurrentAction();
        return requirements;
    }

    private static Long positiveSubjectId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) return null;
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    public record BusinessDimension(String dimCode, String displayName, boolean enabled) { }

    public record BusinessValue(String dimCode, String valueCode, String valueName, boolean enabled, String valueId) { }

    public record LedgerGroupNode(long groupId, Long parentGroupId, String groupName) { }

    public record LedgerGroupSelection(long groupId, List<LedgerGroupNode> groups, Map<String, Long> valueGroups) {
        public LedgerGroupSelection {
            groups = List.copyOf(groups);
            valueGroups = Map.copyOf(valueGroups);
        }
    }

    /** 同企同维度的实际组层级及稳定成员；已停用的值仍可用于解释历史发生。 */
    public LedgerGroupSelection groupSelectionForLedger(AccountingBusinessReadScope scope, String dimCode, long groupId) {
        var groups = ledgerGroups(scope, dimCode);
        if (!groups.containsKey(groupId)) throw invalidLedgerGroup();

        Map<Long, List<Long>> children = new LinkedHashMap<>();
        for (var node : groups.values()) {
            if (node.parentGroupId() != null) {
                children.computeIfAbsent(node.parentGroupId(), ignored -> new ArrayList<>()).add(node.groupId());
            }
        }
        Set<Long> descendants = new HashSet<>();
        var pending = new java.util.ArrayDeque<Long>();
        pending.add(groupId);
        while (!pending.isEmpty()) {
            Long next = pending.remove();
            descendants.add(next);
            pending.addAll(children.getOrDefault(next, List.of()));
        }
        long after = 0;
        Map<String, Long> members = new LinkedHashMap<>();
        for (;;) {
            var batch = nameResolutionMapper.groupValuesForLedger(scope, dimCode, after);
            if (batch == null || batch.size() > 200) throw invalidLedgerGroup();
            if (batch.isEmpty()) break;
            for (var row : batch) {
                if (row == null || row.valueId() == null || row.valueId() <= after
                    || row.parentGroupId() == null || !groups.containsKey(row.parentGroupId())) throw invalidLedgerGroup();
                after = row.valueId();
                if (descendants.contains(row.parentGroupId())) members.put(Long.toString(after), row.parentGroupId());
            }
        }
        return new LedgerGroupSelection(groupId, List.copyOf(groups.values()), members);
    }

    public List<LedgerGroupNode> ledgerGroupOptions(AccountingBusinessReadScope scope, String dimCode) {
        if (findBusinessDimension(scope, dimCode).isEmpty()) throw invalidLedgerGroup();
        return List.copyOf(ledgerGroups(scope, dimCode).values());
    }

    private Map<Long, LedgerGroupNode> ledgerGroups(AccountingBusinessReadScope scope, String dimCode) {
        if (scope == null || dimCode == null || dimCode.isBlank()) throw invalidLedgerGroup();
        var groups = new LinkedHashMap<Long, LedgerGroupNode>();
        long after = 0;
        for (;;) {
            var batch = nameResolutionMapper.groupFactsForLedger(scope, dimCode, after);
            if (batch == null || batch.size() > 200) throw invalidLedgerGroup();
            if (batch.isEmpty()) break;
            for (var row : batch) {
                if (row == null || row.groupId() == null || row.groupId() <= after || row.groupName() == null) {
                    throw invalidLedgerGroup();
                }
                groups.put(row.groupId(), new LedgerGroupNode(row.groupId(), row.parentGroupId(), row.groupName()));
                after = row.groupId();
            }
        }
        Set<Long> checked = new HashSet<>();
        for (var node : groups.values()) {
            var path = new HashSet<Long>();
            Long cursor = node.groupId();
            while (cursor != null && !checked.contains(cursor)) {
                var fact = groups.get(cursor);
                if (fact == null || !path.add(cursor)) throw invalidLedgerGroup();
                cursor = fact.parentGroupId();
            }
            checked.addAll(path);
        }
        return groups;
    }

    private static BusinessException invalidLedgerGroup() {
        return new BusinessException(409104, "所选辅助分组或其稳定成员无法核实", HttpStatus.CONFLICT);
    }

    public record VoucherDimensionRequirement(BusinessDimension dimension, boolean required, boolean allowMultiple) { }

    public record VoucherCombination(BigDecimal debit, BigDecimal credit, List<BusinessValue> values) {
        public VoucherCombination {
            values = List.copyOf(values);
        }
    }

    /** 核对普通凭证的显式分配，借贷金额按原精度分别比较。 */
    public void validateVoucherCombinations(Map<String, VoucherDimensionRequirement> requirements,
        BigDecimal debit, BigDecimal credit, List<VoucherCombination> combinations) {
        if (!validVoucherAllocationAmount(debit) || !validVoucherAllocationAmount(credit)
            || debit.signum() != 0 && credit.signum() != 0) {
            throw invalidVoucherAllocation("原分录借贷金额无效");
        }
        if (combinations.isEmpty()) throw invalidVoucherAllocation("凭证分录缺少明确的辅助组合");
        Map<String, Map<String, String>> combinationsSeen = new LinkedHashMap<>();
        Map<String, String> firstValues = new LinkedHashMap<>();
        BigDecimal debitTotal = BigDecimal.ZERO;
        BigDecimal creditTotal = BigDecimal.ZERO;
        for (VoucherCombination combination : combinations) {
            if (!validVoucherAllocationAmount(combination.debit()) || !validVoucherAllocationAmount(combination.credit())
                || combination.debit().signum() != 0 && combination.credit().signum() != 0) {
                throw invalidVoucherAllocation("普通凭证辅助组合金额必须为同一借贷方向的非负金额");
            }
            Map<String, String> combinationValues = new LinkedHashMap<>();
            for (BusinessValue value : combination.values()) {
                var rule = requirements.get(value.dimCode());
                if (rule == null || !value.enabled() || value.valueId() == null) {
                    throw new BusinessException(2419, "辅助组合含不适用或停用的值", HttpStatus.BAD_REQUEST);
                }
                if (combinationValues.putIfAbsent(value.dimCode(), value.valueId()) != null) {
                    throw new BusinessException(2418, "同一辅助组合不能重复选择维度", HttpStatus.BAD_REQUEST);
                }
                String existing = firstValues.putIfAbsent(value.dimCode(), value.valueId());
                if (existing != null && !existing.equals(value.valueId()) && !rule.allowMultiple()) {
                    throw new BusinessException(2418, "当前规则不允许该辅助维度选择多个值："
                        + rule.dimension().displayName(), HttpStatus.BAD_REQUEST);
                }
            }
            for (var rule : requirements.values()) {
                if (rule.required() && !combinationValues.containsKey(rule.dimension().dimCode())) {
                    throw new BusinessException(2417, "每个组合必须填写辅助核算：" + rule.dimension().displayName(),
                        HttpStatus.BAD_REQUEST);
                }
            }
            var previous = combinationsSeen.putIfAbsent(voucherCombinationKey(combinationValues), Map.copyOf(combinationValues));
            if (previous != null && !previous.equals(combinationValues)) {
                throw new IllegalStateException("辅助组合摘要冲突，原稳定身份不同");
            }
            if (previous != null) {
                throw new BusinessException(2418, "同一凭证分录不能重复分配相同辅助组合", HttpStatus.BAD_REQUEST);
            }
            debitTotal = debitTotal.add(combination.debit());
            creditTotal = creditTotal.add(combination.credit());
        }
        if (debitTotal.compareTo(debit) != 0 || creditTotal.compareTo(credit) != 0) {
            throw invalidVoucherAllocation("辅助组合借贷合计必须分别等于原分录金额");
        }
    }

    /** 对稳定维度和值排序编码，金额、显示名称和录入顺序不参与组合身份。 */
    public static String voucherCombinationKey(Map<String, String> stableValues) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var number = ByteBuffer.allocate(Long.BYTES);
            for (var value : new java.util.TreeMap<>(stableValues).entrySet()) {
                byte[] dimension = value.getKey().getBytes(StandardCharsets.UTF_8);
                digest.update(number.putLong(0, dimension.length).array());
                digest.update(dimension);
                digest.update(number.putLong(0, Long.parseLong(value.getValue())).array());
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK未提供SHA-256", impossible);
        }
    }

    private static boolean validVoucherAllocationAmount(BigDecimal amount) {
        return amount != null && amount.signum() >= 0 && amount.stripTrailingZeros().scale() <= 6
            && (amount.signum() == 0 || (long) amount.precision() - amount.scale() <= 12);
    }

    private static BusinessException invalidVoucherAllocation(String message) {
        return new BusinessException(2405, message, HttpStatus.BAD_REQUEST);
    }

    /** 账簿筛选只读原业务范围内的编码、名称和状态，不返回维护字段或金额。 */
    public List<BusinessDimension> businessDimensionOptions(AccountingBusinessReadScope scope) {
        List<BusinessDimension> result = new java.util.ArrayList<>();
        String after = null;
        while (true) {
            var batch = nameResolutionMapper.findBusinessTypeOptions(scope, after);
            if (batch == null || batch.size() > 200) throw new TenantLifecycleFenceException("辅助维度选项枚举无效");
            if (batch.isEmpty()) return List.copyOf(result);
            for (var row : batch) {
                if (row == null || !optionCodeAfter(row.dimCode(), after) || row.dimName() == null
                    || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)) {
                    throw new TenantLifecycleFenceException("辅助维度选项来源无效");
                }
                result.add(new BusinessDimension(row.dimCode(), row.displayName() == null || row.displayName().isBlank()
                    ? row.dimName() : row.displayName(), row.enabled() == 1));
                after = row.dimCode();
            }
        }
    }

    public List<BusinessValue> businessValueOptions(AccountingBusinessReadScope scope, String dimCode) {
        if (findBusinessDimension(scope, dimCode).isEmpty()) {
            throw new BusinessException(400101, "所选辅助维度不存在", HttpStatus.BAD_REQUEST);
        }
        List<BusinessValue> result = new java.util.ArrayList<>();
        String after = null;
        while (true) {
            var batch = nameResolutionMapper.findBusinessValueOptions(scope, dimCode, after);
            if (batch == null || batch.size() > 200) throw new TenantLifecycleFenceException("辅助值选项枚举无效");
            if (batch.isEmpty()) return List.copyOf(result);
            for (var row : batch) {
                if (row == null || !optionCodeAfter(row.valueCode(), after)) {
                    throw new TenantLifecycleFenceException("辅助值选项来源无效");
                }
                result.add(businessValue(dimCode, row.valueCode(), row));
                after = row.valueCode();
            }
        }
    }

    public List<AuxiliarySupplementEditorState.Dimension> supplementEditorOptions(AccountingBusinessReadScope scope,
        Map<String, Boolean> requirements) {
        List<AuxiliarySupplementEditorState.Dimension> result = new ArrayList<>();
        for (var entry : requirements.entrySet()) {
            var dimension = findBusinessDimension(scope, entry.getKey()).filter(BusinessDimension::enabled)
                .orElseThrow(() -> new BusinessException(2420, "辅助核算维度不可用", HttpStatus.CONFLICT));
            var values = businessValueOptions(scope, dimension.dimCode()).stream().filter(BusinessValue::enabled)
                .filter(value -> positiveSubjectId(value.valueId()) != null).toList();
            result.add(new AuxiliarySupplementEditorState.Dimension(dimension.dimCode(), dimension.displayName(), entry.getValue(), values));
        }
        return List.copyOf(result);
    }

    private static boolean optionCodeAfter(String code, String after) {
        return code != null && !code.isBlank() && (after == null || java.util.Arrays.compareUnsigned(
            code.getBytes(java.nio.charset.StandardCharsets.UTF_8), after.getBytes(java.nio.charset.StandardCharsets.UTF_8)) > 0);
    }

    public Optional<BusinessDimension> findBusinessDimension(AccountingBusinessReadScope scope, String dimCode) {
        if (scope == null || dimCode == null || dimCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助维度读取范围无效");
        }
        List<AuxiliaryTypeNameCandidate> rows = nameResolutionMapper.findBusinessTypesByCode(scope, dimCode);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助维度事实无法核实");
        if (rows.isEmpty()) return Optional.empty();
        AuxiliaryTypeNameCandidate row = rows.getFirst();
        if (!dimCode.equals(row.dimCode()) || row.dimName() == null
            || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)) {
            throw new TenantLifecycleFenceException("辅助维度事实无法核实");
        }
        String displayName = row.displayName() == null || row.displayName().isBlank()
            ? row.dimName() : row.displayName();
        return Optional.of(new BusinessDimension(row.dimCode(), displayName, row.enabled() == 1));
    }

    public Optional<BusinessValue> findBusinessValue(AccountingBusinessReadScope scope, String dimCode,
        String valueCode) {
        if (scope == null || dimCode == null || dimCode.isBlank() || valueCode == null || valueCode.isBlank()) {
            throw new TenantLifecycleFenceException("辅助值读取范围无效");
        }
        List<AuxiliaryValueNameCandidate> rows = nameResolutionMapper.findBusinessValuesByCode(
            scope, dimCode, valueCode);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助值事实无法核实");
        return rows.isEmpty() ? Optional.empty() : Optional.of(businessValue(dimCode, valueCode, rows.getFirst()));
    }

    private static BusinessValue businessValue(String dimCode, String valueCode, AuxiliaryValueNameCandidate row) {
        if (row == null || !dimCode.equals(row.dimCode()) || !valueCode.equals(row.valueCode()) || row.valueName() == null
            || row.valueId() == null || row.valueId() <= 0 || row.enabled() == null || (row.enabled() != 0 && row.enabled() != 1)) {
            throw new TenantLifecycleFenceException("辅助值事实无法核实");
        }
        return new BusinessValue(row.dimCode(), row.valueCode(), row.valueName(), row.enabled() == 1, row.valueId().toString());
    }

    public Optional<BusinessValue> findBusinessValueById(AccountingBusinessReadScope scope, String dimCode, long valueId) {
        return verifiedBusinessValueById(dimCode, valueId, nameResolutionMapper.findBusinessValueById(scope, dimCode, valueId));
    }

    public Optional<BusinessValue> findSelectableBusinessValueById(AccountingBusinessReadScope scope, String dimCode,
        long valueId) {
        return verifiedBusinessValueById(dimCode, valueId,
            nameResolutionMapper.findSelectableBusinessValueById(scope, dimCode, valueId)).filter(BusinessValue::enabled);
    }

    private static Optional<BusinessValue> verifiedBusinessValueById(String dimCode, long valueId,
        List<AuxiliaryValueNameCandidate> rows) {
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助值稳定身份无法核实");
        if (rows.isEmpty()) return Optional.empty();
        var row = rows.getFirst();
        if (row == null || !Long.valueOf(valueId).equals(row.valueId()) || row.valueCode() == null || row.valueCode().isBlank()) {
            throw new TenantLifecycleFenceException("辅助值稳定身份无法核实");
        }
        return Optional.of(businessValue(dimCode, row.valueCode(), row));
    }

    public int markBusinessValueUsed(AccountingBusinessWriteScope scope, String dimCode, String valueCode,
        String moduleName) {
        if (scope == null) throw new TenantLifecycleFenceException("辅助值使用引用范围无效");
        return nameResolutionMapper.markBusinessValueUsed(scope, dimCode, valueCode, moduleName);
    }

    public int markBusinessValueUsed(AccountingBusinessWriteScope scope, String dimCode, String valueCode,
        Long valueId, String moduleName) {
        if (valueId == null) return markBusinessValueUsed(scope, dimCode, valueCode, moduleName);
        if (scope == null) throw new TenantLifecycleFenceException("辅助值使用引用范围无效");
        return nameResolutionMapper.markBusinessValueUsed(scope, dimCode, valueCode, valueId, moduleName);
    }

    /** 外部映射管理只能用其原有管理权限读取固定辅助值目标。 */
    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public Optional<TargetValue> findExternalTargetById(long valueId) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalMappingLookup()) {
            return findExternalTargetById(access, valueId);
        }
    }

    public Optional<TargetValue> findExternalTargetById(ExternalVoucherWriteScope parent, long valueId) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalDocumentLookup(parent)) {
            return findExternalTargetById(access, valueId);
        }
    }

    private Optional<TargetValue> findExternalTargetById(AuxiliaryManagementAccessService.Access access,
        long valueId) {
        if (valueId <= 0) throw new IllegalArgumentException("外部映射目标值ID无效");
        List<AuxiliaryMapper.AuxiliaryValueRow> rows = auxiliaryMapper.findValueById(access, valueId, false);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("外部映射目标事实不唯一");
        return rows.isEmpty() ? Optional.empty() : Optional.of(targetValue(rows.getFirst(), null, valueId, null));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public Optional<TargetValue> findExternalTargetByCode(String dimCode, String valueCode) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalMappingLookup()) {
            return findExternalTargetByCode(access, dimCode, valueCode);
        }
    }

    public Optional<TargetValue> findExternalTargetByCode(ExternalVoucherWriteScope parent,
        String dimCode, String valueCode) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalDocumentLookup(parent)) {
            return findExternalTargetByCode(access, dimCode, valueCode);
        }
    }

    private Optional<TargetValue> findExternalTargetByCode(AuxiliaryManagementAccessService.Access access,
        String dimCode, String valueCode) {
        if (dimCode == null || dimCode.isBlank() || valueCode == null || valueCode.isBlank()) {
            throw new IllegalArgumentException("外部映射目标稳定键无效");
        }
        List<AuxiliaryMapper.AuxiliaryValueRow> rows = auxiliaryMapper.findValueByCode(access, dimCode, valueCode);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("外部映射目标事实不唯一");
        if (rows.isEmpty()) return Optional.empty();
        return Optional.of(targetValue(rows.getFirst(), dimCode, null, valueCode));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public List<TargetValue> listExternalTargets(String dimCode) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalMappingLookup()) {
            return listExternalTargets(access, dimCode);
        }
    }

    public List<TargetValue> listExternalTargets(ExternalVoucherWriteScope parent, String dimCode) {
        try (AuxiliaryManagementAccessService.Access access = managementAccessService.forExternalDocumentLookup(parent)) {
            return listExternalTargets(access, dimCode);
        }
    }

    /** 在失败建议独立事务中锁定并重核原命令候选，不接受裸租户或调用方目标参数。 */
    public TargetValue requireCurrentExternalSuggestionTarget(AuxiliaryLookupTarget target) {
        if (target == null) throw new TenantLifecycleFenceException("外部建议目标证明缺失");
        target.requireCurrent();
        try (AuxiliaryManagementAccessService.Access access =
            managementAccessService.forExternalSuggestionRecheck(target)) {
            List<AuxiliaryMapper.AuxiliaryValueRow> rows = auxiliaryMapper.findExternalSuggestionTarget(access);
            if (rows == null || rows.size() != 1) {
                throw new TenantLifecycleFenceException("外部建议辅助目标已不存在或不唯一");
            }
            TargetValue current = targetValue(rows.getFirst(), target.dimensionType(),
                target.targetValueId(), target.targetValueCode());
            if (!current.enabled()) throw new TenantLifecycleFenceException("外部建议辅助目标已停用");
            target.requireCurrent();
            return current;
        }
    }

    private List<TargetValue> listExternalTargets(AuxiliaryManagementAccessService.Access access, String dimCode) {
        if (dimCode == null || dimCode.isBlank()) throw new IllegalArgumentException("外部映射维度编码无效");
        List<AuxiliaryMapper.AuxiliaryValueRow> rows = auxiliaryMapper.findValues(access, dimCode);
        if (rows == null) throw new TenantLifecycleFenceException("外部映射目标列表缺失");
        Set<Long> ids = new HashSet<>();
        Set<String> codes = new HashSet<>();
        List<TargetValue> result = new ArrayList<>();
        for (AuxiliaryMapper.AuxiliaryValueRow row : rows) {
            TargetValue target = targetValue(row, dimCode, null, null);
            if (!ids.add(target.valueId()) || !codes.add(target.valueCode())) {
                throw new TenantLifecycleFenceException("外部映射目标列表存在重复稳定键");
            }
            result.add(target);
        }
        return List.copyOf(result);
    }

    private TargetValue targetValue(AuxiliaryMapper.AuxiliaryValueRow row, String expectedDimCode,
        Long expectedId, String expectedValueCode) {
        requireValidValueRow(row);
        if ((expectedDimCode != null && !expectedDimCode.equals(row.dimCode()))
            || (expectedId != null && !expectedId.equals(row.valueId()))
            || (expectedValueCode != null && !expectedValueCode.equals(row.valueCode()))) {
            throw new TenantLifecycleFenceException("外部映射目标与固定表查询键不一致");
        }
        return new TargetValue(row.valueId(), row.dimCode(), row.valueCode(), row.valueName(), row.enabled() == 1);
    }

    public record TargetValue(long valueId, String dimCode, String valueCode, String valueName, boolean enabled) { }

    public Optional<AuxiliaryValueIdentity> resolveEnabledValueByExactNames(
        AccountingBusinessReadScope scope, String dimensionName, String valueName) {
        if (scope == null || dimensionName == null || dimensionName.isBlank()
            || valueName == null || valueName.isBlank()) {
            return Optional.empty();
        }
        List<AuxiliaryTypeNameCandidate> dimensions = nameResolutionMapper.findTypeNameCandidates(scope, dimensionName);
        if (dimensions == null || dimensions.size() != 1) {
            return Optional.empty();
        }
        AuxiliaryTypeNameCandidate dimension = dimensions.get(0);
        if (dimension == null || !Integer.valueOf(1).equals(dimension.enabled())
            || dimension.dimCode() == null || dimension.dimCode().isBlank()) {
            return Optional.empty();
        }
        String effectiveName = dimension.displayName() == null || dimension.displayName().isBlank()
            ? dimension.dimName()
            : dimension.displayName();
        if (!dimensionName.equals(effectiveName)) {
            return Optional.empty();
        }
        List<AuxiliaryValueNameCandidate> values = nameResolutionMapper.findValueNameCandidates(
            scope, dimension.dimCode(), valueName);
        if (values == null || values.size() != 1) {
            return Optional.empty();
        }
        AuxiliaryValueNameCandidate value = values.get(0);
        if (value == null || !Integer.valueOf(1).equals(value.enabled())
            || !Objects.equals(value.dimCode(), dimension.dimCode()) || value.valueName() == null
            || !AuxiliaryNameKey.forLookup(valueName).equals(AuxiliaryNameKey.forLookup(value.valueName()))
            || value.valueCode() == null || value.valueCode().isBlank()) {
            return Optional.empty();
        }
        return Optional.of(new AuxiliaryValueIdentity(dimension.dimCode(), value.valueCode()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryRuleResponse applyTemplate(
        String tenantCode,
        String versionCode,
        String templateCode,
        String subjectScope
    ) {
        if (!legacyFixture()) throw new IllegalStateException("正式入口须按真实模板修订应用");
        lockForEnabledTenant(tenantCode);
        AuxiliaryRuleTemplateResponse template = requireTemplate(templateCode);
        List<AuxiliaryRuleRecord> existingRules = fixtureRepository.findRules(tenantCode);
        boolean duplicated = existingRules.stream()
            .filter(rule -> subjectScope.equals(rule.subjectScope()))
            .filter(rule -> versionCode.equals(rule.versionCode()))
            .anyMatch(rule -> template.dimTypes().equals(rule.dimTypes()));
        if (duplicated) {
            throw new BusinessException(2111, "当前科目版本下已存在相同辅助核算规则", HttpStatus.BAD_REQUEST);
        }
        String ruleName = template.templateName();
        requireAvailableRuleName(ruleName, existingRules.stream().map(AuxiliaryRuleRecord::ruleName));
        return fixtureRepository.saveRule(new AuxiliaryRuleRecord(
            0,
            tenantCode,
            versionCode,
            ruleName,
            subjectScope,
            template.dimTypes(),
            template.required(),
            false,
            template.applicableBusinesses(),
            STATUS_DISABLED,
            "系统预置模板生成",
            template.templateCode(),
            Instant.now()
        )).toResponse();
    }

    private static void requireAvailableRuleName(String original, Stream<String> existingNames) {
        requireUnoccupiedRuleName(AuxiliaryNameKey.forNewRuleName(original), existingNames);
    }

    private static void requireUnoccupiedRuleName(String key, Stream<String> existingNames) {
        boolean occupied = existingNames.anyMatch(existingName -> {
            if (existingName == null) throw new TenantLifecycleFenceException("辅助规则原名称缺失");
            String existingKey = AuxiliaryNameKey.forLookup(existingName);
            if (existingKey.isEmpty()) throw new TenantLifecycleFenceException("辅助规则原名称比较键为空");
            return key.equals(existingKey);
        });
        if (occupied) {
            throw new BusinessException(400101, "辅助核算规则名称不可用", HttpStatus.BAD_REQUEST);
        }
    }

    AuxiliaryRuleOperationReceipt.Outcome createRule(String rawJson) {
        var draft = AuxiliaryRuleCreateDraft.parse(rawJson);
        return ruleOperations.executeRuleMutation(AuxiliaryRuleOperationReceipts.Action.RULE_CREATE,
            draft.operationId(), draft.requestSha256(), managementAccessService,
            (access, receipt) -> insertRuleDraft(access, draft, receipt));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ObjectNode previewRuleTemplates(AuxiliaryRuleTemplateApplication request) {
        try (var access = managementAccessService.forRuleTemplatePreview()) {
            if (request.tenantCode() != null) requireSameTenant(access, request.tenantCode());
            var binding = templateTarget(access, request);
            var current = templateExistingRules(access);
            Map<String, List<AuditEvent>> archived = request.items().stream().anyMatch(AuxiliaryRuleTemplateApplication.Item::selected)
                ? templateSubjectScope.readArchivedCopies(access) : Map.of();
            var names = new ArrayList<>(current.stream().map(AuxiliaryMapper.AuxiliaryRuleRow::ruleName).toList());
            var prepared = new ArrayList<TemplateRulePlan>();
            var result = RULE_JSON.createObjectNode();
            var items = result.putArray("items");
            for (var item : request.items()) {
                var row = items.addObject().put("rowNumber", item.rowNumber())
                    .put("templateId", Long.toString(item.templateId())).put("selected", item.selected());
                if (!item.selected()) {
                    row.put("status", "SKIPPED");
                    continue;
                }
                try {
                    var plan = planTemplateRule(access, request, item, binding, current, names, prepared, archived, false);
                    prepared.add(plan);
                    names.add(plan.name());
                    row.put("status", "READY").put("targetName", plan.name());
                    row.set("ruleDefinition", RULE_JSON.valueToTree(plan.definition()));
                } catch (BusinessException conflict) {
                    row.put("status", "CONFLICT").put("code", conflict.code()).put("message", conflict.getMessage());
                }
            }
            return result;
        }
    }

    AuxiliaryRuleOperationReceipt.Outcome applyRuleTemplates(AuxiliaryRuleTemplateApplication request) {
        return ruleOperations.executeRuleMutation(AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY,
            request.operationId(), request.requestSha256(), request.tenantCode(), managementAccessService,
            (access, receipt) -> persistRuleTemplates(access, request, receipt));
    }

    private AuxiliaryRuleOperationReceipt.Outcome persistRuleTemplates(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleTemplateApplication request, AuxiliaryRuleOperationReceipts.Locked receipt) {
        var binding = templateTarget(access, request);
        var current = templateExistingRules(access);
        var archived = templateSubjectScope.readArchivedCopies(access);
        var names = new ArrayList<>(current.stream().map(AuxiliaryMapper.AuxiliaryRuleRow::ruleName).toList());
        var plans = new ArrayList<TemplateRulePlan>();
        // 多个企业可同时引用模板，公共当前行始终按其稳定编号顺序上锁。
        var selected = request.items().stream().filter(AuxiliaryRuleTemplateApplication.Item::selected)
            .sorted(Comparator.comparingLong(AuxiliaryRuleTemplateApplication.Item::templateId)).toList();
        for (var item : selected) {
            var plan = planTemplateRule(access, request, item, binding, current, names, plans, archived, true);
            plans.add(plan);
            names.add(plan.name());
        }
        plans.sort(Comparator.comparingInt(TemplateRulePlan::rowNumber));
        var pending = reserveCreationAudit();
        var targets = RULE_JSON.createArrayNode();
        var result = RULE_JSON.createObjectNode().put("inputCount", plans.size()).put("successCount", plans.size())
            .put("failedCount", 0).put("unknownCount", 0);
        var items = result.putArray("items");
        var auditIds = new ArrayList<Long>();
        var changeIds = new ArrayList<Long>();
        for (var plan : plans) {
            var saved = persistTemplateRule(access, request, plan);
            String id = Long.toString(saved.rule().ruleId());
            targets.addObject().put("kind", "RULE").put("id", id);
            var row = items.addObject().put("rowNumber", items.size()).put("id", id)
                .put("templateId", plan.source().path("templateId").textValue())
                .put("templateCode", plan.source().path("templateCode").textValue())
                .put("version", plan.source().path("version").textValue())
                .put("revision", plan.source().path("revision").textValue())
                .put("changed", true).put("status", "草稿").put("expectedState", saved.expectedState());
            row.set(FROZEN_RULE_SOURCE, saved.frozen());
            auditIds.add(saved.change().auditId());
            changeIds.add(saved.change().changeId());
        }
        var append = receipt.prepareAppend(request.requestSha256(), true, targets, null, result, auditIds, changeIds);
        appendRuleOperationReceipt(access, AuxiliaryRuleOperationReceipts.Action.RULE_TEMPLATE_APPLY, append);
        pending.appended = true;
        return new AuxiliaryRuleOperationReceipt.Outcome(request.operationId(), "COMMITTED", result);
    }

    private AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding templateTarget(
        AuxiliaryManagementAccessService.Access access, AuxiliaryRuleTemplateApplication request) {
        requireCompleteRuleSchema(access);
        var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, request.versionCode());
        requireRuleYearBinding(access, binding, request.year());
        return binding;
    }

    private List<AuxiliaryMapper.AuxiliaryRuleRow> templateExistingRules(AuxiliaryManagementAccessService.Access access) {
        var rows = auxiliaryMapper.findRules(access);
        if (rows == null || rows.stream().anyMatch(Objects::isNull)) {
            throw new TenantLifecycleFenceException("辅助规则目标名称和范围无法核实");
        }
        return rows;
    }

    private record TemplateRulePlan(int rowNumber, String name, String nameKey, AuxiliaryRuleDefinition definition,
        List<String> businesses, Set<Long> members, ObjectNode source) {}

    private TemplateRulePlan planTemplateRule(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleTemplateApplication request, AuxiliaryRuleTemplateApplication.Item item,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding,
        List<AuxiliaryMapper.AuxiliaryRuleRow> current, List<String> names, List<TemplateRulePlan> prepared,
        Map<String, List<AuditEvent>> archived, boolean write) {
        var source = ruleTemplates.currentEnabled(item, write);
        String name = item.targetName() == null ? source.path("name").textValue() : item.targetName();
        String nameKey = AuxiliaryNameKey.forNewRuleName(name);
        requireUnoccupiedRuleName(nameKey, names.stream());
        var subjectRef = source.path("subjectRef");
        var scope = templateSubjectScope.resolve(access, request.year(), request.versionCode(), binding.subjects(access),
            subjectRef.path("sourceYear").intValue(), subjectRef.path("sourceVersionCode").textValue(),
            subjectRef.path("scopeKind").textValue(), subjectRef.path("scopeRef").textValue(), archived).orElseThrow(() ->
                new BusinessException(2120, "目标科目版本缺少可核实的模板来源或适用范围", HttpStatus.CONFLICT));
        var dimensions = new ArrayList<AuxiliaryRuleDefinition.Dimension>();
        for (var dimension : source.path("dimensions")) {
            dimensions.add(new AuxiliaryRuleDefinition.Dimension(dimension.path("dimCode").textValue(),
                dimension.path("required").booleanValue(), dimension.path("multiValue").booleanValue()));
        }
        var unavailable = unavailableRuleDimensions(access, dimensions.stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId).toList());
        if (!unavailable.isEmpty()) {
            throw new BusinessException(2120, "模板所需辅助维度未启用或不存在：" + String.join("、", unavailable), HttpStatus.CONFLICT);
        }
        var businesses = new ArrayList<String>();
        source.path("applicableBusinesses").forEach(value -> businesses.add(value.textValue()));
        var definition = new AuxiliaryRuleDefinition(1, scope.kind(), scope.refs(), dimensions, null);
        var members = requireRuleCopyMembers(access, binding, request.year(), definition);
        for (var other : prepared) {
            if (!java.util.Collections.disjoint(businesses, other.businesses())
                && sameRuleTierOverlaps(definition, members, other.definition(), other.members())) throw templateConflict();
        }
        for (var row : current) {
            if (!request.versionCode().equals(row.versionCode())) continue;
            var existingBusinesses = parseRuleCodes(row.applicableBusinessesJson());
            if (java.util.Collections.disjoint(businesses, existingBusinesses)) continue;
            boolean enabled = STATUS_ENABLED.equals(row.status());
            var existing = AuxiliaryRuleDefinition.read(row.ruleDefinitionJson());
            if (existing == null) {
                if (enabled) throw new TenantLifecycleFenceException("目标版本已有范围不明的启用规则");
                continue;
            }
            boolean sameTerms = definition.scopeKind() == existing.scopeKind()
                && new HashSet<>(dimensions).equals(new HashSet<>(existing.dimensions()))
                && new HashSet<>(businesses).equals(new HashSet<>(existingBusinesses));
            if (!enabled && !sameTerms) continue;
            var existingMembers = requireRuleCopyMembers(access, binding, request.year(), existing);
            if (sameTerms && members.equals(existingMembers)) {
                throw new BusinessException(2111, "目标版本已存在相同的辅助核算规则，可跳过此模板", HttpStatus.CONFLICT);
            }
            if (enabled && sameRuleTierOverlaps(definition, members, existing, existingMembers)) {
                throw templateConflict();
            }
        }
        return new TemplateRulePlan(item.rowNumber(), name, nameKey, definition, businesses, members, source);
    }

    private static BusinessException templateConflict() {
        return new BusinessException(2120, "应用目标存在同一科目范围和维度的规则冲突", HttpStatus.CONFLICT);
    }

    private record SavedTemplateRule(AuxiliaryMapper.AuxiliaryRuleRow rule, String expectedState,
        ObjectNode frozen, CompleteRuleChange change) {}

    private SavedTemplateRule persistTemplateRule(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleTemplateApplication request, TemplateRulePlan plan) {
        var time = Instant.now();
        long operator = access.getOperatorUserId();
        var frozen = plan.source().deepCopy().put("referencedByUserId", Long.toString(operator))
            .put("referencedAt", time.toString());
        var proposed = plan.definition();
        var definition = new AuxiliaryRuleDefinition(1, proposed.scopeKind(), proposed.scopeRefs(), proposed.dimensions(),
            frozenRuleSourceRef(frozen));
        var generatedAt = Timestamp.from(time.truncatedTo(ChronoUnit.MICROS));
        var nameKey = plan.nameKey().getBytes(StandardCharsets.UTF_8);
        var insert = new AuxiliaryMapper.CompleteRuleInsert(request.versionCode(), plan.name(), nameKey,
            RULE_JSON.valueToTree(definition).toString(), writeRuleCodes(plan.businesses()), time.toString(),
            PLATFORM_TEMPLATE_RULE_SOURCE, frozen.path("templateCode").textValue(), frozen.path("version").textValue(),
            generatedAt, operator);
        long id = auxiliaryMapper.insertCompleteRule(access, insert);
        var saved = fixedRuleRow(access, id, false);
        validateRuleRowHeader(saved, Set.of("草稿"));
        if (!request.versionCode().equals(saved.versionCode()) || !plan.name().equals(saved.ruleName())
            || !time.toString().equals(saved.originalUpdatedAtIso()) || !PLATFORM_TEMPLATE_RULE_SOURCE.equals(saved.sourceType())
            || !insert.getSourceTemplateCode().equals(saved.sourceTemplateCode())
            || !insert.getSourceTemplateVersion().equals(saved.sourceTemplateVersion())
            || !generatedAt.equals(saved.generatedAtUtc()) || !Long.valueOf(operator).equals(saved.generatedByUserId())
            || saved.subjectScope() != null || saved.dimTypesJson() != null || saved.requiredCode() != null || saved.allowMulti() != null
            || !definition.equals(AuxiliaryRuleDefinition.read(saved.ruleDefinitionJson()))
            || !plan.businesses().equals(parseRuleCodes(saved.applicableBusinessesJson()))
            || !auxiliaryMapper.matchesCompleteRuleNameKey(access, id, nameKey)) {
            throw new TenantLifecycleFenceException("应用模板读回与企业规则及冻结来源不一致");
        }
        var snapshot = completeRuleSnapshot(access, saved, request.year());
        var history = snapshot.deepCopy();
        history.set(FROZEN_RULE_SOURCE, frozen);
        var change = appendCompleteRuleAudit(access, saved, request.year(), null, history, APPLY_RULE_ACTION, APPLY_RULE_ACTION);
        return new SavedTemplateRule(saved, completeRuleExpectedState(snapshot, change.changeId()), frozen, change);
    }

    AuxiliaryRuleOperationReceipt.Outcome editRule(long ruleId, String rawJson) {
        var draft = AuxiliaryRuleEditDraft.parse(ruleId, rawJson);
        return ruleOperations.executeRuleMutation(AuxiliaryRuleOperationReceipts.Action.RULE_EDIT,
            draft.operationId(), draft.requestSha256(), managementAccessService,
            (access, receipt) -> updateRuleDraft(access, ruleId, draft, receipt));
    }

    AuxiliaryRuleOperationReceipt.Outcome copyRules(String rawJson) {
        var draft = AuxiliaryRuleCopyDraft.parse(rawJson);
        return ruleOperations.executeRuleMutation(AuxiliaryRuleOperationReceipts.Action.RULE_COPY,
            draft.operationId(), draft.requestSha256(), managementAccessService,
            (access, receipt) -> copyRuleDrafts(access, draft, receipt));
    }

    private AuxiliaryRuleOperationReceipt.Outcome copyRuleDrafts(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleCopyDraft draft, AuxiliaryRuleOperationReceipts.Locked receipt) {
        requireCompleteRuleSchema(access);
        int sourceYear = draft.targetYear() - 1;
        var target = managementAccessService.resolveAuxiliaryRuleBinding(access, draft.targetSubjectVersionId());
        requireRuleYearBinding(access, target, draft.targetYear());
        String reason = draft.reason() == null ? COPY_RULE_ACTION : draft.reason();
        if (reason.codePointCount(0, reason.length()) > 1024) {
            throw new IllegalArgumentException("辅助规则变更原因最多允许 1024 个字符");
        }

        var existing = auxiliaryMapper.findRules(access);
        if (existing == null || existing.stream().anyMatch(Objects::isNull)) {
            throw new TenantLifecycleFenceException("辅助规则名称及目标版本规则无法核实");
        }
        var names = new ArrayList<>(existing.stream().map(AuxiliaryMapper.AuxiliaryRuleRow::ruleName).toList());
        var plans = new ArrayList<RuleCopyPlan>();
        for (var item : draft.items()) {
            var plan = planRuleCopy(access, target, draft.targetYear(), sourceYear, item);
            requireUnoccupiedRuleName(plan.nameKey(), names.stream());
            requireNoCopyConflicts(access, target, draft.targetYear(), plan, existing, plans);
            names.add(plan.name());
            plans.add(plan);
        }

        var pending = reserveCreationAudit();
        var targets = RULE_JSON.createArrayNode();
        var result = RULE_JSON.createObjectNode().put("inputCount", plans.size()).put("successCount", plans.size())
            .put("failedCount", 0).put("unknownCount", 0);
        var items = result.putArray("items");
        var auditIds = new ArrayList<Long>();
        var changeIds = new ArrayList<Long>();
        for (var plan : plans) {
            var copied = persistCopiedRule(access, draft.targetYear(), draft.targetSubjectVersionId(), plan, reason);
            String sourceId = Long.toString(plan.source().ruleId());
            String targetId = Long.toString(copied.id());
            targets.addObject().put("kind", "RULE").put("id", sourceId);
            targets.addObject().put("kind", "RULE").put("id", targetId);
            int rowNumber = items.size() + 1;
            items.addObject().put("rowNumber", rowNumber).put("sourceRuleId", sourceId).put("id", targetId)
                .put("changed", true).put("status", "草稿").put("expectedState", copied.expectedState());
            auditIds.add(copied.change().auditId());
            changeIds.add(copied.change().changeId());
        }
        var append = receipt.prepareAppend(draft.requestSha256(), true, targets, null, result, auditIds, changeIds);
        appendRuleOperationReceipt(access, AuxiliaryRuleOperationReceipts.Action.RULE_COPY, append);
        pending.appended = true;
        return new AuxiliaryRuleOperationReceipt.Outcome(draft.operationId(), "COMMITTED", result);
    }

    private record RuleCopyPlan(AuxiliaryMapper.AuxiliaryRuleRow source, String name, String nameKey,
        AuxiliaryRuleDefinition definition, List<String> businesses, Set<Long> members, ObjectNode frozenSource) { }

    private RuleCopyPlan planRuleCopy(AuxiliaryManagementAccessService.Access access,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding target, int targetYear, int sourceYear,
        AuxiliaryRuleCopyDraft.Item item) {
        var source = fixedRuleRow(access, item.sourceRuleId(), true);
        validateRuleRowHeader(source, AuxiliaryRuleListQuery.STATUSES);
        if (target.versionCode(access).equals(source.versionCode())) {
            throw new BusinessException(2120, "辅助规则须复制到不同的目标年度科目版本", HttpStatus.BAD_REQUEST);
        }
        var sourceBinding = managementAccessService.resolveAuxiliaryRuleBinding(access, source.versionCode());
        requireRuleYearBinding(access, sourceBinding, sourceYear);
        var definition = AuxiliaryRuleDefinition.read(source.ruleDefinitionJson());
        if (definition == null || !"N1-U15.1".equals(source.ruleNameN1Version())) {
            throw new TenantLifecycleFenceException("复制来源规则的完整定义无法核实");
        }
        var history = findCurrentCompleteRuleHistory(access, source, sourceBinding);
        var snapshot = completeRuleSnapshot(access, source, history.year());
        String expectedState = completeRuleExpectedState(snapshot, history.changeId());
        if (!expectedState.equals(item.sourceState())) {
            throw new BusinessException(52033, "复制来源规则已变化，请刷新后重新确认", HttpStatus.CONFLICT);
        }
        var sourceMembers = requireRuleCopyMembers(access, sourceBinding, sourceYear, definition);
        var members = requireRuleCopyMembers(access, target, targetYear, definition);
        if (definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.GROUP
            && (!sourceMembers.equals(members) || !managementAccessService.verifiesGroupCopy(access, sourceYear,
                source.versionCode(), targetYear, target.versionCode(access), members))) {
            throw new BusinessException(2120, "科目组成员未能在目标科目版本逐项核实承接", HttpStatus.CONFLICT);
        }
        var dims = definition.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId).toList();
        if (!unavailableRuleDimensions(access, dims).isEmpty()) {
            throw new BusinessException(2120, "复制规则所需辅助维度未启用或不存在", HttpStatus.BAD_REQUEST);
        }
        var businesses = parseRuleCodes(source.applicableBusinessesJson());
        if (businesses.isEmpty() || businesses.stream().anyMatch(business ->
            !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
            throw new TenantLifecycleFenceException("复制来源规则适用业务无法核实");
        }
        var frozen = RULE_JSON.createObjectNode().put("sourceYear", sourceYear).put("sourceState", expectedState)
            .put("sourceChangeId", Long.toString(history.changeId()));
        frozen.set("rule", snapshot);
        String ref = frozenRuleSourceRef(frozen);
        var proposed = new AuxiliaryRuleDefinition(1, definition.scopeKind(), definition.scopeRefs(), definition.dimensions(), ref);
        return new RuleCopyPlan(source, item.targetName(), AuxiliaryNameKey.forNewRuleName(item.targetName()),
            proposed, businesses, members, frozen);
    }

    private static void requireRuleYearBinding(AuxiliaryManagementAccessService.Access access,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding, int year) {
        if (year <= 0 || binding.yearVersions(access).stream().noneMatch(relation -> relation.year() == year)) {
            throw new BusinessException(2120, "辅助规则所属科目版本未绑定所选年度", HttpStatus.BAD_REQUEST);
        }
    }

    private static Set<Long> requireRuleCopyMembers(AuxiliaryManagementAccessService.Access access,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding, int year, AuxiliaryRuleDefinition definition) {
        return AuxiliaryRuleSubjectScope.resolve(year, binding.versionCode(access), binding.subjects(access),
            definition.scopeKind().name(), definition.scopeRefs()).orElseThrow(() ->
                new BusinessException(2120, "辅助规则科目范围不能在来源和目标版本中核实", HttpStatus.BAD_REQUEST));
    }

    private void requireNoCopyConflicts(AuxiliaryManagementAccessService.Access access,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding target, int targetYear, RuleCopyPlan plan,
        List<AuxiliaryMapper.AuxiliaryRuleRow> existing, List<RuleCopyPlan> prepared) {
        for (var other : prepared) {
            if (!java.util.Collections.disjoint(plan.businesses(), other.businesses())
                && sameRuleTierOverlaps(plan, other.definition(), other.members())) throw copyConflict();
        }
        for (var row : existing) {
            if (!target.versionCode(access).equals(row.versionCode()) || !STATUS_ENABLED.equals(row.status())
                || java.util.Collections.disjoint(plan.businesses(), parseRuleCodes(row.applicableBusinessesJson()))) continue;
            var definition = AuxiliaryRuleDefinition.read(row.ruleDefinitionJson());
            if (definition == null) throw new TenantLifecycleFenceException("目标版本存在范围未核实的启用规则");
            var members = requireRuleCopyMembers(access, target, targetYear, definition);
            if (sameRuleTierOverlaps(plan, definition, members)) throw copyConflict();
        }
    }

    private static boolean sameRuleTierOverlaps(RuleCopyPlan plan, AuxiliaryRuleDefinition other, Set<Long> otherMembers) {
        return sameRuleTierOverlaps(plan.definition(), plan.members(), other, otherMembers);
    }

    private static boolean sameRuleTierOverlaps(AuxiliaryRuleDefinition definition, Set<Long> members,
        AuxiliaryRuleDefinition other, Set<Long> otherMembers) {
        boolean exact = definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT;
        if (exact != (other.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT)
            || java.util.Collections.disjoint(members, otherMembers)) return false;
        var types = other.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId).collect(Collectors.toSet());
        return definition.dimensions().stream().anyMatch(dimension -> types.contains(dimension.dimTypeId()));
    }

    private static BusinessException copyConflict() {
        return new BusinessException(2120, "复制目标存在同一科目范围和维度的规则冲突", HttpStatus.CONFLICT);
    }

    private record CopiedRule(long id, String expectedState, CompleteRuleChange change) { }

    private CopiedRule persistCopiedRule(AuxiliaryManagementAccessService.Access access,
        int targetYear, String versionCode, RuleCopyPlan plan, String reason) {
        var now = Instant.now();
        var generatedAt = Timestamp.from(now.truncatedTo(ChronoUnit.MICROS));
        long operator = access.getOperatorUserId();
        byte[] nameKey = plan.nameKey().getBytes(StandardCharsets.UTF_8);
        var insert = new AuxiliaryMapper.CompleteRuleInsert(versionCode, plan.name(), nameKey,
            RULE_JSON.valueToTree(plan.definition()).toString(), writeRuleCodes(plan.businesses()), now.toString(),
            ANNUAL_RULE_COPY_SOURCE, plan.source().sourceTemplateCode(), plan.source().sourceTemplateVersion(), generatedAt, operator);
        long ruleId = auxiliaryMapper.insertCompleteRule(access, insert);
        var stored = fixedRuleRow(access, ruleId, false);
        validateRuleRowHeader(stored, Set.of("草稿"));
        if (!versionCode.equals(stored.versionCode()) || !plan.name().equals(stored.ruleName())
            || !now.toString().equals(stored.originalUpdatedAtIso()) || !ANNUAL_RULE_COPY_SOURCE.equals(stored.sourceType())
            || !Objects.equals(insert.getSourceTemplateCode(), stored.sourceTemplateCode())
            || !Objects.equals(insert.getSourceTemplateVersion(), stored.sourceTemplateVersion())
            || !generatedAt.equals(stored.generatedAtUtc()) || !Long.valueOf(operator).equals(stored.generatedByUserId())
            || stored.subjectScope() != null || stored.dimTypesJson() != null || stored.requiredCode() != null
            || stored.allowMulti() != null || !plan.definition().equals(AuxiliaryRuleDefinition.read(stored.ruleDefinitionJson()))
            || !plan.businesses().equals(parseRuleCodes(stored.applicableBusinessesJson()))
            || !auxiliaryMapper.matchesCompleteRuleNameKey(access, ruleId, nameKey)) {
            throw new TenantLifecycleFenceException("复制规则读回与目标定义及冻结来源不一致");
        }
        var snapshot = completeRuleSnapshot(access, stored, targetYear);
        var history = snapshot.deepCopy();
        history.set(FROZEN_RULE_SOURCE, plan.frozenSource());
        var change = appendCompleteRuleAudit(access, stored, targetYear, null, history, reason, COPY_RULE_ACTION);
        return new CopiedRule(ruleId, completeRuleExpectedState(snapshot, change.changeId()), change);
    }

    private AuxiliaryRuleOperationReceipt.Outcome insertRuleDraft(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleCreateDraft draft, AuxiliaryRuleOperationReceipts.Locked receipt) {
        requireCompleteRuleSchema(access);
        var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, draft.subjectVersionId());
        int year = requireUniqueBoundYear(binding, access);
        var definition = draft.definition();
        if (AuxiliaryRuleSubjectScope.resolve(year, draft.subjectVersionId(), binding.subjects(access),
            definition.scopeKind().name(), definition.scopeRefs()).isEmpty()) {
            throw new BusinessException(2120, "辅助规则科目范围无法完整核实", HttpStatus.BAD_REQUEST);
        }
        var dimensions = definition.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId).toList();
        if (!unavailableRuleDimensions(access, dimensions).isEmpty()) {
            throw new BusinessException(2120, "规则引用的辅助维度未启用或不存在", HttpStatus.BAD_REQUEST);
        }
        String nameKey = draft.nameKey();
        var current = auxiliaryMapper.findRules(access);
        if (current == null || current.stream().anyMatch(Objects::isNull)) {
            throw new TenantLifecycleFenceException("辅助规则名称空间不可核实");
        }
        requireUnoccupiedRuleName(nameKey, current.stream().map(AuxiliaryMapper.AuxiliaryRuleRow::ruleName));

        String reason = draft.changeReason() == null || draft.changeReason().isBlank() ? CREATE_RULE_ACTION : draft.changeReason();
        if (reason.codePointCount(0, reason.length()) > 1024) {
            throw new IllegalArgumentException("辅助规则变更原因最多允许 1024 个字符");
        }
        String occurredAt = Instant.now().toString();
        byte[] keyBytes = nameKey.getBytes(StandardCharsets.UTF_8);
        var insert = new AuxiliaryMapper.CompleteRuleInsert(draft.subjectVersionId(), draft.name(), keyBytes,
            RULE_JSON.valueToTree(definition).toString(), writeRuleCodes(draft.businesses()), occurredAt);
        var pending = reserveCreationAudit();
        long id = auxiliaryMapper.insertCompleteRule(access, insert);
        var persisted = fixedRuleRow(access, id, false);
        validateRuleRowHeader(persisted, Set.of("草稿"));
        if (!draft.subjectVersionId().equals(persisted.versionCode()) || !draft.name().equals(persisted.ruleName())
            || !occurredAt.equals(persisted.originalUpdatedAtIso()) || !"企业自建".equals(persisted.sourceType())
            || persisted.subjectScope() != null || persisted.dimTypesJson() != null || persisted.requiredCode() != null
            || persisted.allowMulti() != null || persisted.sourceTemplateCode() != null || persisted.sourceTemplateVersion() != null
            || persisted.generatedByUserId() != null || persisted.generatedAtUtc() != null
            || !definition.equals(AuxiliaryRuleDefinition.read(persisted.ruleDefinitionJson()))
            || !draft.businesses().equals(parseRuleCodes(persisted.applicableBusinessesJson()))
            || !auxiliaryMapper.matchesCompleteRuleNameKey(access, id, keyBytes)) {
            throw new TenantLifecycleFenceException("辅助规则写入读回与完整草稿不一致");
        }

        var snapshot = completeRuleSnapshot(access, persisted, year);
        var change = appendCompleteRuleAudit(access, persisted, year, null, snapshot, reason, CREATE_RULE_ACTION);
        var result = completeRuleMutationResult(access, receipt, AuxiliaryRuleOperationReceipts.Action.RULE_CREATE,
            draft.operationId(), draft.requestSha256(), persisted, null, completeRuleExpectedState(snapshot, change.changeId()), change);
        pending.appended = true;
        return result;
    }

    private void requireCompleteRuleSchema(AuxiliaryManagementAccessService.Access access) {
        String digest = auxiliaryMapper.findRuleDefinitionSchemaDigest(access, RULE_DEFINITION_VERSION);
        if (!RULE_DEFINITION_SHA256.equals(digest) || !RULE_DEFINITION_TEMPLATE_SHA256.equals(
            auxiliaryMapper.findRuleDefinitionSchemaDigest(access, RULE_DEFINITION_TEMPLATE))) {
            throw new TenantLifecycleFenceException("企业辅助规则尚未完成同版切换");
        }
    }

    private AuxiliaryRuleOperationReceipt.Outcome updateRuleDraft(AuxiliaryManagementAccessService.Access access,
        long ruleId, AuxiliaryRuleEditDraft draft, AuxiliaryRuleOperationReceipts.Locked receipt) {
        requireCompleteRuleSchema(access);
        var current = fixedRuleRow(access, ruleId, true);
        validateRuleRowHeader(current, AuxiliaryRuleListQuery.STATUSES);
        if (!current.versionCode().equals(draft.subjectVersionId())) {
            throw new BusinessException(52033, "调整规则的科目版本须使用原年度版本流程", HttpStatus.CONFLICT);
        }
        var definition = AuxiliaryRuleDefinition.read(current.ruleDefinitionJson());
        if (definition == null || !"N1-U15.1".equals(current.ruleNameN1Version())) {
            throw new TenantLifecycleFenceException("辅助规则原定义尚无法核实");
        }
        var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, current.versionCode());
        var history = findCurrentCompleteRuleHistory(access, current, binding);
        int year = history.year();
        var before = completeRuleSnapshot(access, current, year);
        String currentState = completeRuleExpectedState(before, history.changeId());
        if (!currentState.equals(draft.expectedState())) {
            throw new BusinessException(52033, "辅助规则已变化，请刷新后重新确认", HttpStatus.CONFLICT);
        }
        int reasonLength = draft.changeReason().codePointCount(0, draft.changeReason().length());
        if (reasonLength > 1024) throw new IllegalArgumentException("辅助规则变更原因最多允许 1024 个字符");

        var originalKey = AuxiliaryNameKey.forLookup(current.ruleName()).getBytes(StandardCharsets.UTF_8);
        if (originalKey.length == 0 || !auxiliaryMapper.matchesCompleteRuleNameKey(access, ruleId, originalKey)) {
            throw new TenantLifecycleFenceException("辅助规则原名称比较键无法核实");
        }
        var proposed = new AuxiliaryRuleDefinition(1, draft.definition().scopeKind(), draft.definition().scopeRefs(),
            draft.definition().dimensions(), definition.sourceSnapshotRef());
        boolean changedName = !current.ruleName().equals(draft.name());
        boolean changedDefinition = !definition.equals(proposed);
        boolean changedBusinesses = !parseRuleCodes(current.applicableBusinessesJson()).equals(draft.businesses());
        boolean changedCriteria = changedDefinition || changedBusinesses;
        if (!changedName && !changedCriteria) {
            return completeRuleMutationResult(access, receipt, AuxiliaryRuleOperationReceipts.Action.RULE_EDIT,
                draft.operationId(), draft.requestSha256(), current, before, currentState, null);
        }

        byte[] nameKey = changedName ? checkCompleteRuleRename(access, ruleId, draft.name()) : originalKey;
        var replacement = new AuxiliaryMapper.AuxiliaryRuleRow(ruleId, current.versionCode(), draft.name(),
            current.subjectScope(), current.dimTypesJson(), current.requiredCode(), current.allowMulti(),
            changedBusinesses ? writeRuleCodes(draft.businesses()) : current.applicableBusinessesJson(),
            current.status(), current.sourceType(), current.sourceTemplateCode(),
            current.sourceTemplateVersion(), current.generatedAtUtc(), current.generatedByUserId(), Instant.now().toString(),
            changedDefinition ? RULE_JSON.valueToTree(proposed).toString() : current.ruleDefinitionJson(), current.ruleNameN1Version());
        if (changedCriteria) requireCompatibleRuleCriteriaEdit(access, current, replacement, definition, proposed);

        auxiliaryMapper.updateCompleteRule(access, ruleId, replacement.ruleName(), nameKey, replacement.ruleDefinitionJson(),
            replacement.applicableBusinessesJson(), replacement.originalUpdatedAtIso());
        var persisted = fixedRuleRow(access, ruleId, false);
        var after = completeRuleSnapshot(access, persisted, year);
        if (!after.equals(completeRuleSnapshot(access, replacement, year))
            || !Objects.equals(current.subjectScope(), persisted.subjectScope())
            || !Objects.equals(current.dimTypesJson(), persisted.dimTypesJson())
            || !Objects.equals(current.requiredCode(), persisted.requiredCode())
            || !Objects.equals(current.allowMulti(), persisted.allowMulti())
            || !auxiliaryMapper.matchesCompleteRuleNameKey(access, ruleId, nameKey)) {
            throw new TenantLifecycleFenceException("编辑后规则读回与原版本及变更事实不一致");
        }
        var change = appendCompleteRuleAudit(access, persisted, year, before, after, draft.changeReason(), EDIT_RULE_ACTION);
        return completeRuleMutationResult(access, receipt, AuxiliaryRuleOperationReceipts.Action.RULE_EDIT,
            draft.operationId(), draft.requestSha256(), persisted, before, completeRuleExpectedState(after, change.changeId()), change);
    }

    private AuxiliaryMapper.AuxiliaryRuleChangeRow findCurrentCompleteRuleHistory(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow rule, AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding) {
        var changes = auxiliaryMapper.findLatestRuleChange(access, rule.ruleId(), rule.versionCode());
        if (changes == null || changes.size() != 1) throw new TenantLifecycleFenceException("辅助规则前序历史无法核实");
        var change = changes.getFirst();
        if (change == null || change.changeId() == null || change.changeId() <= 0 || change.year() == null
            || !rule.ruleId().equals(change.ruleId()) || !rule.versionCode().equals(change.versionCode())
            || !rule.originalUpdatedAtIso().equals(change.effectiveAtIso()) || change.afterRuleJson() == null
            || binding.yearVersions(access).stream().noneMatch(relation -> relation.year() == change.year())
            || !completeRuleSnapshot(access, rule, change.year()).equals(currentRuleHistoryFacts(access, rule, change))) {
            throw new TenantLifecycleFenceException("辅助规则前序历史与当前原事实不一致");
        }
        return change;
    }

    private JsonNode currentRuleHistoryFacts(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow rule, AuxiliaryMapper.AuxiliaryRuleChangeRow latest) {
        var current = (ObjectNode) parseRuleHistory(latest.afterRuleJson());
        boolean annualCopy = ANNUAL_RULE_COPY_SOURCE.equals(rule.sourceType());
        boolean platformTemplate = PLATFORM_TEMPLATE_RULE_SOURCE.equals(rule.sourceType());
        if (!annualCopy && !platformTemplate) return current;
        var definition = AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson());
        String reference = definition == null ? null : definition.sourceSnapshotRef();
        // 旧模板缺完整来源，继续保留既有事实。
        if (platformTemplate && reference == null && rule.sourceTemplateVersion() == null) return current;

        var firstRows = auxiliaryMapper.findFirstRuleChange(access, rule.ruleId(), rule.versionCode());
        if (firstRows == null || firstRows.size() != 1) throw invalidFrozenRuleSource();
        var first = firstRows.getFirst();
        if (first == null || first.changeId() == null || first.changeId() <= 0 || first.changeId() > latest.changeId()
            || !rule.ruleId().equals(first.ruleId()) || !rule.versionCode().equals(first.versionCode())
            || first.beforeRuleJson() != null || first.afterRuleJson() == null) throw invalidFrozenRuleSource();

        var original = parseRuleHistory(first.afterRuleJson());
        var frozen = original.path(FROZEN_RULE_SOURCE);
        if (reference == null || !frozen.isObject() || !reference.equals(frozenRuleSourceRef(frozen))
            || !reference.equals(original.path("ruleDefinition").path("sourceSnapshotRef").textValue())) {
            throw invalidFrozenRuleSource();
        }
        if (annualCopy) {
            Long sourceChangeId = positiveSubjectId(frozen.path("sourceChangeId").textValue());
            var frozenRule = frozen.path("rule");
            if (sourceChangeId == null || !frozenRule.isObject() || first.year() == null
                || !frozen.path("sourceYear").isIntegralNumber()
                || frozen.path("sourceYear").intValue() != first.year() - 1
                || !access.getTenantCode().equals(frozenRule.path("tenantCode").textValue())
                || !completeRuleExpectedState(frozenRule, sourceChangeId).equals(frozen.path("sourceState").textValue())) {
                throw invalidFrozenRuleSource();
            }
        } else if (!frozen.path("enabled").isBoolean() || !frozen.path("enabled").booleanValue()
            || !Objects.equals(rule.sourceTemplateCode(), frozen.path("templateCode").textValue())
            || !Objects.equals(rule.sourceTemplateVersion(), frozen.path("version").textValue())
            || rule.generatedByUserId() == null || !rule.generatedByUserId().toString().equals(frozen.path("referencedByUserId").textValue())
            || !Objects.equals(first.effectiveAtIso(), frozen.path("referencedAt").textValue())) {
            throw invalidFrozenRuleSource();
        }
        if (latest.changeId().equals(first.changeId())) current.remove(FROZEN_RULE_SOURCE);
        return current;
    }

    private static TenantLifecycleFenceException invalidFrozenRuleSource() {
        return new TenantLifecycleFenceException("辅助规则首次冻结来源无法核实");
    }

    private byte[] checkCompleteRuleRename(AuxiliaryManagementAccessService.Access access, long ruleId, String name) {
        String key = AuxiliaryNameKey.forNewRuleName(name);
        var rules = auxiliaryMapper.findRules(access);
        if (rules == null || rules.stream().anyMatch(row -> row == null || row.ruleId() == null)) {
            throw new TenantLifecycleFenceException("辅助规则名称空间不可核实");
        }
        requireUnoccupiedRuleName(key, rules.stream().filter(row -> row.ruleId() != ruleId)
            .map(AuxiliaryMapper.AuxiliaryRuleRow::ruleName));
        return key.getBytes(StandardCharsets.UTF_8);
    }

    private void requireCompatibleRuleCriteriaEdit(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow current, AuxiliaryMapper.AuxiliaryRuleRow replacement,
        AuxiliaryRuleDefinition before, AuxiliaryRuleDefinition after) {
        var proposedRequired = after.dimensions().stream().filter(AuxiliaryRuleDefinition.Dimension::required)
            .map(AuxiliaryRuleDefinition.Dimension::dimTypeId).collect(Collectors.toSet());
        if (!"草稿".equals(current.status()) && before.dimensions().stream().anyMatch(dimension -> dimension.required()
            && !proposedRequired.contains(dimension.dimTypeId()))) {
            throw new BusinessException(52033, "取消原必填维度须使用下一合法年度科目版本", HttpStatus.CONFLICT);
        }
        var proposedImpact = completeRuleImpact(access, replacement);
        if (proposedImpact.hasBlockingImpact()) {
            throw new BusinessException(2120, proposedImpact.conclusion(), HttpStatus.CONFLICT);
        }
        var currentImpact = completeRuleImpact(access, current);
        if (!"COMPLETE".equals(proposedImpact.coverage()) || !"COMPLETE".equals(currentImpact.coverage())) {
            throw new BusinessException(2120, "辅助规则影响尚未核全，当前不能改动规则条件", HttpStatus.CONFLICT);
        }
        if (!"草稿".equals(current.status()) && currentImpact.impacts().stream().anyMatch(item -> item.source() != null)) {
            throw new BusinessException(52033, "原规则已有受保护业务记录，请按下一合法年度版本调整", HttpStatus.CONFLICT);
        }
    }

    private ObjectNode completeRuleSnapshot(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow rule, int year) {
        var snapshot = RULE_JSON.createObjectNode().put("ruleId", Long.toString(rule.ruleId()))
            .put("tenantCode", access.getTenantCode()).put("year", year).put("versionCode", rule.versionCode())
            .put("ruleName", rule.ruleName()).put("status", rule.status()).put("sourceType", rule.sourceType())
            .put("updatedAt", rule.originalUpdatedAtIso());
        snapshot.set("ruleDefinition", RULE_JSON.valueToTree(AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson())));
        snapshot.set("applicableBusinesses", RULE_JSON.valueToTree(parseRuleCodes(rule.applicableBusinessesJson())));
        if (rule.sourceTemplateCode() != null) snapshot.put("sourceTemplateCode", rule.sourceTemplateCode());
        if (rule.sourceTemplateVersion() != null) snapshot.put("sourceTemplateVersion", rule.sourceTemplateVersion());
        if (rule.generatedAtUtc() != null) snapshot.put("generatedAt", rule.generatedAtUtc().toInstant().toString());
        if (rule.generatedByUserId() != null) snapshot.put("generatedByUserId", Long.toString(rule.generatedByUserId()));
        return snapshot;
    }

    private record CompleteRuleChange(long changeId, long auditId) { }

    private CompleteRuleChange appendCompleteRuleAudit(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow rule, int year, ObjectNode before, ObjectNode after, String reason, String action) {
        long operator = access.getOperatorUserId();
        var change = appendVerifiedRuleChange(access, new AuxiliaryMapper.RuleChangeInsert(year, rule.versionCode(),
            rule.ruleId(), before == null ? null : before.toString(), after.toString(), rule.originalUpdatedAtIso(),
            Long.toString(operator), reason));
        var audit = beginAuxiliaryAudit(access, action, "辅助核算规则", rule.ruleId());
        long auditId = audit.appendAuxiliaryRuleChange(new RuleChangeAuditProof(access, change, action, operator,
            before == null ? "{}" : before.toString(), after.deepCopy().put("ruleChangeId", Long.toString(change.changeId())).toString()));
        return new CompleteRuleChange(change.changeId(), auditId);
    }

    private AuxiliaryRuleOperationReceipt.Outcome completeRuleMutationResult(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleOperationReceipts.Locked receipt, AuxiliaryRuleOperationReceipts.Action action,
        String operationId, String requestSha256, AuxiliaryMapper.AuxiliaryRuleRow rule, ObjectNode originalState,
        String currentState, CompleteRuleChange change) {
        boolean changed = change != null;
        var result = RULE_JSON.createObjectNode().put("id", Long.toString(rule.ruleId())).put("changed", changed)
            .put("status", rule.status()).put("expectedState", currentState);
        var targets = RULE_JSON.createArrayNode();
        targets.addObject().put("kind", "RULE").put("id", Long.toString(rule.ruleId()));
        var append = receipt.prepareAppend(requestSha256, changed, targets, originalState, result,
            changed ? List.of(change.auditId()) : List.of(), changed ? List.of(change.changeId()) : List.of());
        appendRuleOperationReceipt(access, action, append);
        return new AuxiliaryRuleOperationReceipt.Outcome(operationId, changed ? "COMMITTED" : "NO_CHANGE", result);
    }

    private void appendRuleOperationReceipt(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleOperationReceipts.Action action, AuxiliaryRuleOperationReceipts.Append append) {
        var audit = requireBusinessAudit().begin(access.mutationAuditScope(tableRouteService),
            new TenantBusinessAuditWriter.ActionFacts("05", AuxiliaryRuleOperationReceipts.AUDIT_ACTION,
                action.targetType(), action.name(), AuxiliaryRuleOperationReceipts.AUDIT_ACTION));
        audit.appendAuxiliaryRuleOperation(append);
    }

    private static String completeRuleExpectedState(JsonNode snapshot, long changeId) {
        var facts = RULE_JSON.createArrayNode().add("auxiliary.rule-state.v1").add(Long.toString(changeId))
            .add(AuxiliaryRuleOperationReceipt.canonicalJson(snapshot));
        return digestRuleFacts(facts);
    }

    private static String frozenRuleSourceRef(JsonNode snapshot) {
        var facts = RULE_JSON.createArrayNode().add("auxiliary.rule-source.v1")
            .add(AuxiliaryRuleOperationReceipt.canonicalJson(snapshot));
        return "sha256:" + digestRuleFacts(facts);
    }

    private static String digestRuleFacts(JsonNode facts) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(facts.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("JDK未提供SHA-256", impossible);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryRuleImpactResponse validateRuleImpact(String tenantCode, long ruleId) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forRuleValidation()) {
                requireSameTenant(access, tenantCode);
                var row = fixedRuleRow(access, ruleId, false);
                if (row.ruleDefinitionJson() != null || row.ruleNameN1Version() != null) {
                    var response = completeRuleImpact(access, row);
                    if (!row.equals(fixedRuleRow(access, ruleId, false))) {
                        throw new TenantLifecycleFenceException("辅助规则在影响查询期间已经变化");
                    }
                    access.recheckRuleValidation();
                    return response;
                }
                AuxiliaryRuleRecord rule = ruleRecord(access.getTenantCode(), row);
                List<AuxiliaryRuleImpactItemResponse> sources = new ArrayList<>();
                for (String business : rule.applicableBusinesses()) {
                    if (BUSINESS_INITIAL_BALANCE.equals(business) || BUSINESS_VOUCHER.equals(business)) {
                        appendProtectedRuleSources(access, rule, business, sources);
                    } else {
                        throw new TenantLifecycleFenceException("辅助规则适用业务无法核实");
                    }
                }
                var response = impactResponse(access, rule, sources);
                if (!row.equals(fixedRuleRow(access, ruleId, false))) {
                    throw new TenantLifecycleFenceException("辅助规则在影响查询期间已经变化");
                }
                access.recheckRuleValidation();
                return response;
            }
        }
        AuxiliaryRuleRecord rule = findRule(tenantCode, ruleId);
        List<AuxiliaryRuleImpactItemResponse> impacts = new ArrayList<>();
        if (hasConflict(rule)) {
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "辅助核算规则",
                "规则冲突",
                "阻止启用",
                "同一科目版本、科目范围和适用业务下存在维度重叠或必填/选填冲突。",
                "请保留现有规则、停用冲突规则，或调整规则范围后重新校验。"
            ));
        }
        List<String> disabledDims = rule.dimTypes().stream()
            .filter(dimName -> !dimensionEnabled(tenantCode, dimName))
            .toList();
        if (!disabledDims.isEmpty()) {
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "辅助核算维度",
                "维度停用",
                "阻止启用",
                "规则引用的维度未启用：" + String.join("、", disabledDims),
                "请先启用对应维度，或调整规则后重新校验。"
            ));
        }
        return summarizeRuleImpact(rule, impacts);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireRuleForAuxiliarySupplement(String tenantCode, long ruleId,
        AuxiliarySupplementCommand.OwnerType owner) {
        try (var access = managementAccessService.forRuleValidation()) {
            requireSameTenant(access, tenantCode);
            var rule = fixedRuleRow(access, ruleId, false);
            String business = switch (owner) {
                case VOUCHER -> BUSINESS_VOUCHER;
                case INITIAL_BALANCE -> BUSINESS_INITIAL_BALANCE;
            };
            var applicable = knownRuleBusinesses(rule.applicableBusinessesJson());
            if (applicable == null || !applicable.contains(business)) {
                throw new IllegalArgumentException("当前辅助规则不适用于所选补录业务");
            }
            access.recheckRuleValidation();
        }
    }

    record SupplementSubject(String stableId, List<AuxiliaryRuleDefinition.Dimension> dimensions) { }

    record SupplementScope(String versionCode, Map<String, SupplementSubject> subjects, boolean known) { }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SupplementScope auxiliarySupplementScope(String tenantCode, long ruleId, int year,
        AuxiliarySupplementCommand.OwnerType owner) {
        try (var access = managementAccessService.forRuleValidation()) {
            requireSameTenant(access, tenantCode);
            var rule = fixedRuleRow(access, ruleId, false);
            String business = owner == AuxiliarySupplementCommand.OwnerType.VOUCHER ? BUSINESS_VOUCHER : BUSINESS_INITIAL_BALANCE;
            var applicable = knownRuleBusinesses(rule.applicableBusinessesJson());
            if (applicable == null || rule.status() == null || !AuxiliaryRuleListQuery.STATUSES.contains(rule.status())) {
                access.recheckRuleValidation();
                return new SupplementScope(rule.versionCode(), Map.of(), false);
            }
            if (!applicable.contains(business)) {
                throw new IllegalArgumentException("当前辅助规则不适用于所选补录业务");
            }
            var definition = AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson());
            if (definition == null) {
                access.recheckRuleValidation();
                return new SupplementScope(rule.versionCode(), Map.of(), false);
            }
            var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, rule.versionCode());
            if (binding.yearVersions(access).stream().noneMatch(relation -> relation.year() == year)) {
                access.recheckRuleValidation();
                return new SupplementScope(rule.versionCode(), Map.of(), true);
            }
            var subjects = binding.subjects(access);
            var members = AuxiliaryRuleSubjectScope.resolve(year, rule.versionCode(), subjects,
                definition.scopeKind().name(), definition.scopeRefs());
            var siblings = impactSiblingScopes(rule, year, subjects, business, auxiliaryMapper.findRules(access));
            Map<String, SupplementSubject> matched = new LinkedHashMap<>();
            if (members.isPresent()) {
                for (var subject : subjects) {
                    if (subject.year() != year || !rule.versionCode().equals(subject.versionCode())
                        || !Integer.valueOf(1).equals(subject.enabled()) || !Integer.valueOf(1).equals(subject.leaf())
                        || !members.get().contains(subject.stableSubjectId())) continue;
                    var dimensions = siblings == null ? null : effectiveImpactRequirements(definition, siblings, subject.stableSubjectId());
                    if (matched.putIfAbsent(subject.subjectCode(), new SupplementSubject(subject.stableSubjectId().toString(), dimensions)) != null) {
                        throw new TenantLifecycleFenceException("补录规则科目范围存在重复编码");
                    }
                }
            }
            if (!rule.equals(fixedRuleRow(access, ruleId, false))) {
                throw new TenantLifecycleFenceException("辅助规则在补录范围读取期间已经变化");
            }
            access.recheckRuleValidation();
            return new SupplementScope(rule.versionCode(), Map.copyOf(matched), members.isPresent() && siblings != null);
        }
    }

    private void appendProtectedRuleSources(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleRecord rule, String business, List<AuxiliaryRuleImpactItemResponse> impacts) {
        boolean initial = BUSINESS_INITIAL_BALANCE.equals(business);
        var sources = readRuleImpactRows(() -> initial ? auxiliaryMapper.findSealedRuleSources(access, rule)
            : auxiliaryMapper.findPostedRuleSources(access, rule));
        appendProtectedRuleSources(initial, impacts, sources,
            source -> rule.versionCode().equals(source.versionCode()) && rule.subjectScope().equals(source.subjectCode()),
            source -> null);
    }

    private boolean appendProtectedRuleSources(boolean initial, List<AuxiliaryRuleImpactItemResponse> impacts,
        List<AuxiliaryRuleImpactItemResponse.Source> sources,
        Predicate<AuxiliaryRuleImpactItemResponse.Source> belongsToScope,
        Function<AuxiliaryRuleImpactItemResponse.Source, AuxiliaryRuleImpactCombinations.Assessment> assessCombinations) {
        boolean assessedAll = true;
        for (var source : sources) {
            if (source == null || source.periodId() == null || source.periodId().isBlank()
                || !(initial ? "SEALED" : "POSTED").equals(source.state()) || !belongsToScope.test(source)) {
                throw new TenantLifecycleFenceException("辅助规则影响来源与规则范围不一致");
            }
            String identity = initial ? "期间 " + source.periodId() + "，科目 " + source.subjectCode()
                : "凭证 ID " + source.voucherId() + "，分录 ID " + source.entryId();
            var assessment = assessCombinations.apply(source);
            if (assessment == null) assessedAll = false;
            String handling = assessment == null ? "该记录的完整组合或适用要求尚无法核实。"
                : "已核对保存的完整组合与本规则适用的维度要求。";
            String module = initial ? "期初余额" : "凭证管理";
            String scope = source.year() + " 年，" + identity;
            impacts.add(new AuxiliaryRuleImpactItemResponse(module,
                initial ? "期初影响" : "凭证影响", initial ? "已封存" : "已记账",
                scope, handling, source));
            if (assessment != null && !assessment.missingByCombination().isEmpty()) {
                var missing = assessment.missingByCombination().stream().flatMap(group -> group.dimTypeIds().stream())
                    .distinct().toList();
                impacts.add(new AuxiliaryRuleImpactItemResponse(module, "缺少必填维度", "阻止启用", scope,
                    "至少一个保存的组合缺少维度：" + String.join("、", missing), source,
                    assessment.missingByCombination(), List.of()));
            }
            if (assessment != null && !assessment.tooMany().isEmpty()) {
                impacts.add(new AuxiliaryRuleImpactItemResponse(module, "维度值超出允许数量", "阻止启用", scope,
                    "同一凭证分录包含多个不同值的维度：" + String.join("、", assessment.tooMany()), source,
                    List.of(), assessment.tooMany()));
            }
        }
        return assessedAll;
    }

    private static <T> List<T> readRuleImpactRows(Supplier<List<T>> query) {
        List<T> rows = readRuleImpactRowsOrUnknown(query);
        return rows == null ? List.of() : rows;
    }

    private static <T> List<T> readRuleImpactRowsOrUnknown(Supplier<List<T>> query) {
        try {
            List<T> rows = query.get();
            if (rows == null) throw new TenantLifecycleFenceException("辅助规则影响来源读取缺少结果");
            return rows;
        } catch (org.springframework.jdbc.BadSqlGrammarException unavailable) {
            // 旧企业尚无该来源表或列时保留未知。权限、连接和其他 SQL 错误原样拒绝。
            if (!missingRuleImpactStorage(unavailable)) throw unavailable;
            return null;
        }
    }

    private static boolean missingRuleImpactStorage(org.springframework.jdbc.BadSqlGrammarException unavailable) {
        var cause = unavailable.getSQLException();
        return cause != null && unavailable.getSuppressed().length == 0
            && (cause.getErrorCode() == 1146 && "42S02".equals(cause.getSQLState())
                || cause.getErrorCode() == 1054 && "42S22".equals(cause.getSQLState()));
    }

    private AuxiliaryRuleImpactResponse completeRuleImpact(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow row) {
        return completeRuleImpact(access, row, auxiliaryMapper.findRules(access));
    }

    private AuxiliaryRuleImpactResponse completeRuleImpact(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow row, List<AuxiliaryMapper.AuxiliaryRuleRow> candidates) {
        validateRuleRowHeader(row, AuxiliaryRuleListQuery.STATUSES);
        List<String> businesses = parseRuleCodes(row.applicableBusinessesJson());
        if (businesses.isEmpty() || businesses.stream().anyMatch(business ->
            !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
            throw new TenantLifecycleFenceException("辅助规则适用业务无法核实");
        }
        var definition = AuxiliaryRuleDefinition.read(row.ruleDefinitionJson());
        List<AuxiliaryRuleImpactItemResponse> impacts = new ArrayList<>();
        Set<String> inspectedInventories = new HashSet<>();
        boolean checkVoucherTemplates = businesses.contains(BUSINESS_VOUCHER);
        long matchedTemplates = 0;
        boolean templatesKnown = false;
        if (definition != null) {
            var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, row.versionCode());
            if (candidates == null) throw new TenantLifecycleFenceException("辅助规则冲突读取结果缺失");
            var dimIds = definition.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId).toList();
            var subjects = binding.subjects(access);
            var relations = binding.yearVersions(access);
            if (!relations.isEmpty()) inspectedInventories.addAll(businesses);
            templatesKnown = checkVoucherTemplates && !relations.isEmpty();
            boolean conflict = false;
            for (var relation : relations) {
                int year = relation.year();
                var members = AuxiliaryRuleSubjectScope.resolve(year, row.versionCode(), subjects,
                    definition.scopeKind().name(), definition.scopeRefs()).orElse(Set.of());
                if (members.isEmpty()) {
                    inspectedInventories.clear();
                    templatesKnown = false;
                    continue;
                }
                conflict = conflict || hasCompleteRuleConflict(row, businesses, definition, year, subjects, members, candidates);
                if (checkVoucherTemplates) {
                    var inventory = readVoucherTemplateImpact(access, year, row.versionCode(), members);
                    matchedTemplates = Math.addExact(matchedTemplates, inventory.matchedTemplates());
                    templatesKnown &= inventory.complete();
                }
                for (String business : businesses) {
                    boolean initial = BUSINESS_INITIAL_BALANCE.equals(business);
                    var others = impactSiblingScopes(row, year, subjects, business, candidates);
                    var sources = readRuleImpactRowsOrUnknown(() -> auxiliaryMapper.findCompleteRuleSources(
                        access, year, row.versionCode(), members, initial));
                    var combinations = new AuxiliaryRuleImpactCombinations(others == null || sources == null || sources.isEmpty() ? List.of()
                        : readRuleImpactRows(() -> auxiliaryMapper.findRuleImpactCombinations(
                            access, year, row.versionCode(), members, initial)));
                    boolean assessed = appendProtectedRuleSources(initial, impacts, sources == null ? List.of() : sources,
                        source -> {
                            Long id = positiveSubjectId(source.stableSubjectId());
                            return source.year() == year && row.versionCode().equals(source.versionCode())
                                && id != null && members.contains(id);
                        }, source -> {
                            if (others == null) return null;
                            var requirements = effectiveImpactRequirements(definition, others,
                                positiveSubjectId(source.stableSubjectId()));
                            return requirements == null ? null : combinations.assess(source, requirements, initial);
                        });
                    if (inspectedInventories.contains(business)
                        && (sources == null || others == null || !assessed
                            || !coversRuleInventory(access, year, row.versionCode(), members, sources, initial))) {
                        inspectedInventories.remove(business);
                    }
                }
            }
            if (conflict) {
                impacts.add(new AuxiliaryRuleImpactItemResponse("辅助核算规则", "规则冲突", "阻止启用",
                    "已核实的科目范围内，同一维度存在重复规则或无法确定覆盖顺序。", "调整规则范围或维度后重新校验。"));
            }
            appendUnavailableRuleDimensions(access, dimIds, impacts);
        }
        if (checkVoucherTemplates) appendVoucherTemplateImpact(impacts, matchedTemplates, templatesKnown);
        return summarizeRuleImpact(row.ruleId(), row.ruleName(), row.subjectScope(), row.versionCode(), businesses,
            impacts, inspectedInventories);
    }

    private AuxiliaryVoucherTemplateImpactMapper.Inventory readVoucherTemplateImpact(
        AuxiliaryManagementAccessService.Access access, int year, String versionCode, Set<Long> members) {
        try {
            return voucherTemplateImpact.inspect(access, year, versionCode, members);
        } catch (org.springframework.jdbc.BadSqlGrammarException unavailable) {
            if (!missingRuleImpactStorage(unavailable)) throw unavailable;
            return new AuxiliaryVoucherTemplateImpactMapper.Inventory(0, false);
        }
    }

    private static void appendVoucherTemplateImpact(List<AuxiliaryRuleImpactItemResponse> impacts, long matched, boolean complete) {
        if (matched > 0) {
            impacts.add(new AuxiliaryRuleImpactItemResponse("凭证管理", "手工分录模板", "存在关联",
                "已确认 " + matched + " 个模板使用规则范围内的科目。",
                "变更规则前，请按模板维护权限核对相关模板的辅助核算要求。"));
        }
        if (!complete) {
            impacts.add(new AuxiliaryRuleImpactItemResponse("凭证管理", "手工分录模板覆盖", "未知",
                "尚不能核实全部相关手工分录模板的科目来源。", "请核实模板的年度、科目版本和分录。"));
        }
    }

    private boolean coversRuleInventory(AuxiliaryManagementAccessService.Access access, int year, String versionCode,
        Set<Long> members, List<AuxiliaryRuleImpactItemResponse.Source> sources, boolean initial) {
        try {
            return initial ? openingImpactCoverage.covers(access, year, versionCode, members, sources)
                : voucherImpactCoverage.covers(access, year, versionCode, members, sources);
        } catch (org.springframework.jdbc.BadSqlGrammarException unavailable) {
            if (!missingRuleImpactStorage(unavailable)) throw unavailable;
            return false;
        }
    }

    private record ImpactSiblingScope(AuxiliaryRuleDefinition definition, Set<Long> members) { }

    private List<String> knownRuleBusinesses(String json) {
        if (json == null) return null;
        try {
            var businesses = parseRuleCodes(json);
            if (businesses.isEmpty() || new HashSet<>(businesses).size() != businesses.size()
                || businesses.stream().anyMatch(business -> !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
                return null;
            }
            return businesses;
        } catch (TenantLifecycleFenceException unproved) {
            return null;
        }
    }

    private List<ImpactSiblingScope> impactSiblingScopes(AuxiliaryMapper.AuxiliaryRuleRow rule, int year,
        List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects, String business,
        List<AuxiliaryMapper.AuxiliaryRuleRow> candidates) {
        var siblings = new ArrayList<ImpactSiblingScope>();
        for (var candidate : candidates) {
            if (candidate == null) throw new TenantLifecycleFenceException("辅助规则冲突事实无效");
            if (rule.ruleId().equals(candidate.ruleId()) || !rule.versionCode().equals(candidate.versionCode())) continue;
            if (candidate.status() == null || !AuxiliaryRuleListQuery.STATUSES.contains(candidate.status())) return null;
            if (!STATUS_ENABLED.equals(candidate.status())) continue;
            var applicable = knownRuleBusinesses(candidate.applicableBusinessesJson());
            if (applicable == null) return null;
            if (!applicable.contains(business)) continue;
            var other = AuxiliaryRuleDefinition.read(candidate.ruleDefinitionJson());
            if (other == null) return null;
            var members = AuxiliaryRuleSubjectScope.resolve(year, rule.versionCode(), subjects,
                other.scopeKind().name(), other.scopeRefs());
            if (members.isEmpty()) return null;
            siblings.add(new ImpactSiblingScope(other, members.get()));
        }
        return siblings;
    }

    private static List<AuxiliaryRuleDefinition.Dimension> effectiveImpactRequirements(AuxiliaryRuleDefinition definition,
        List<ImpactSiblingScope> siblings, Long subjectId) {
        boolean exact = definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT;
        var dimIds = definition.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId)
            .collect(Collectors.toSet());
        var overridden = new HashSet<String>();
        for (var sibling : siblings) {
            if (!sibling.members().contains(subjectId)) continue;
            boolean otherExact = sibling.definition().scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT;
            for (var dimension : sibling.definition().dimensions()) {
                if (!dimIds.contains(dimension.dimTypeId())) continue;
                if (exact == otherExact || otherExact && !overridden.add(dimension.dimTypeId())) return null;
            }
        }
        return definition.dimensions().stream().filter(dim -> !overridden.contains(dim.dimTypeId())).toList();
    }

    private boolean hasCompleteRuleConflict(AuxiliaryMapper.AuxiliaryRuleRow rule, List<String> businesses,
        AuxiliaryRuleDefinition definition, int year,
        List<AccountingSubjectMapper.AuxiliarySubjectFact> subjects, Set<Long> members,
        List<AuxiliaryMapper.AuxiliaryRuleRow> candidates) {
        boolean exact = definition.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT;
        var dimIds = definition.dimensions().stream().map(AuxiliaryRuleDefinition.Dimension::dimTypeId)
            .collect(Collectors.toSet());
        for (var candidate : candidates) {
            if (candidate == null) throw new TenantLifecycleFenceException("辅助规则冲突事实无效");
            if (rule.ruleId().equals(candidate.ruleId()) || !STATUS_ENABLED.equals(candidate.status())
                || !rule.versionCode().equals(candidate.versionCode()) || candidate.ruleDefinitionJson() == null
                || parseRuleCodes(candidate.applicableBusinessesJson()).stream().noneMatch(businesses::contains)) continue;
            var other = AuxiliaryRuleDefinition.read(candidate.ruleDefinitionJson());
            if (exact != (other.scopeKind() == AuxiliaryRuleDefinition.ScopeKind.SUBJECT)
                || other.dimensions().stream().noneMatch(dim -> dimIds.contains(dim.dimTypeId()))) continue;
            var otherMembers = AuxiliaryRuleSubjectScope.resolve(year, rule.versionCode(), subjects,
                other.scopeKind().name(), other.scopeRefs());
            if (otherMembers.isPresent() && otherMembers.get().stream().anyMatch(members::contains)) return true;
        }
        return false;
    }

    private AuxiliaryRuleImpactResponse impactResponse(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleRecord rule, List<AuxiliaryRuleImpactItemResponse> sources) {
        List<AuxiliaryRuleImpactItemResponse> impacts = new ArrayList<>();
        if (hasConflict(access, rule)) {
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "辅助核算规则", "规则冲突", "阻止启用",
                "同一科目版本、科目范围和适用业务下存在维度重叠或必填/选填冲突。",
                "请保留现有规则、停用冲突规则，或调整规则范围后重新校验。"));
        }
        appendUnavailableRuleDimensions(access, rule.dimTypes(), impacts);
        impacts.addAll(sources);
        return summarizeRuleImpact(rule, impacts);
    }

    private void appendUnavailableRuleDimensions(AuxiliaryManagementAccessService.Access access, List<String> dimIds,
        List<AuxiliaryRuleImpactItemResponse> impacts) {
        List<String> disabledDims = unavailableRuleDimensions(access, dimIds);
        if (!disabledDims.isEmpty()) {
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "辅助核算维度", "维度停用", "阻止启用", "规则引用的维度未启用：" + String.join("、", disabledDims),
                "请先启用对应维度，或调整规则后重新校验。"));
        }
    }

    private AuxiliaryRuleImpactResponse summarizeRuleImpact(AuxiliaryRuleRecord rule,
        List<AuxiliaryRuleImpactItemResponse> impacts) {
        return summarizeRuleImpact(rule.id(), rule.ruleName(), rule.subjectScope(), rule.versionCode(),
            rule.applicableBusinesses(), impacts, Set.of());
    }

    private AuxiliaryRuleImpactResponse summarizeRuleImpact(long ruleId, String ruleName, String subjectScope,
        String versionCode, List<String> businesses, List<AuxiliaryRuleImpactItemResponse> impacts,
        Set<String> inspectedInventories) {
        boolean appliesToInitial = businesses.contains(BUSINESS_INITIAL_BALANCE);
        boolean appliesToVoucher = businesses.contains(BUSINESS_VOUCHER);
        if (appliesToInitial) {
            // 年度期初核齐后，仍需06正式迁移来源证明。当前没有将手工期初当成全06范围。
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "期初余额", "期初影响覆盖", "未知", inspectedInventories.contains(BUSINESS_INITIAL_BALANCE)
                    ? "已核对当前年度期初记录，迁移来源仍待核实。"
                    : "期初记录的完整影响范围及缺失维度尚未核全。",
                "按规则完整科目范围、封存或迁移来源及逐项组合复核。"));
        }
        if (appliesToVoucher) {
            // 主档和分录核齐后，生成规则与辅助映射仍需各自的正式来源证明。
            impacts.add(new AuxiliaryRuleImpactItemResponse(
                "凭证管理", "凭证影响覆盖", "未知", inspectedInventories.contains(BUSINESS_VOUCHER)
                    ? "已核对当前凭证主档和分录，生成规则及辅助映射来源仍待核实。"
                    : "凭证分录的完整影响范围及缺失维度尚未核全。",
                "按规则完整科目范围、凭证历史版本及逐项组合复核。"));
        }
        boolean blocking = impacts.stream().anyMatch(item -> "阻止启用".equals(item.status()));
        String conclusion = blocking ? "当前规则存在阻断项，不能启用。" : "业务影响尚未核全。";
        return new AuxiliaryRuleImpactResponse(ruleId, ruleName, subjectScope, versionCode,
            conclusion, blocking, impacts, "UNKNOWN");
    }

    private boolean hasConflict(AuxiliaryManagementAccessService.Access access, AuxiliaryRuleRecord rule) {
        List<AuxiliaryMapper.AuxiliaryRuleRow> rows = auxiliaryMapper.findRules(access);
        if (rows == null) throw new TenantLifecycleFenceException("辅助规则冲突读取结果缺失");
        return rows.stream().filter(row -> row == null
                || row.ruleDefinitionJson() == null && row.ruleNameN1Version() == null)
            .map(row -> ruleRecord(access.getTenantCode(), row))
            .anyMatch(candidate -> conflictsWithEnabledRule(rule, candidate));
    }

    private static boolean conflictsWithEnabledRule(AuxiliaryRuleRecord rule, AuxiliaryRuleRecord candidate) {
        return candidate.id() != rule.id() && STATUS_ENABLED.equals(candidate.status())
            && candidate.versionCode().equals(rule.versionCode()) && candidate.subjectScope().equals(rule.subjectScope())
            && candidate.applicableBusinesses().stream().anyMatch(rule.applicableBusinesses()::contains)
            && candidate.dimTypes().stream().anyMatch(rule.dimTypes()::contains);
    }

    private List<String> unavailableRuleDimensions(AuxiliaryManagementAccessService.Access access, List<String> dimCodes) {
        var types = validatedTypes(access.getTenantCode(), auxiliaryTypeMapper.listForManagement(access));
        return dimCodes.stream().filter(code -> {
            var type = types.get(code);
            return type == null || type.enabled() != 1;
        }).toList();
    }

    private AuxiliaryRuleRecord fixedRule(AuxiliaryManagementAccessService.Access access, long ruleId,
        boolean forUpdate) {
        return ruleRecord(access.getTenantCode(), fixedRuleRow(access, ruleId, forUpdate));
    }

    private AuxiliaryMapper.AuxiliaryRuleRow fixedRuleRow(AuxiliaryManagementAccessService.Access access, long ruleId,
        boolean forUpdate) {
        if (ruleId <= 0) throw new IllegalArgumentException("辅助核算规则ID无效");
        List<AuxiliaryMapper.AuxiliaryRuleRow> rows = auxiliaryMapper.findRuleById(access, ruleId, forUpdate);
        if (rows == null || rows.size() > 1) throw new TenantLifecycleFenceException("辅助规则固定表事实不唯一");
        if (rows.isEmpty()) throw new BusinessException(2123, "辅助核算规则不存在", HttpStatus.NOT_FOUND);
        var row = rows.getFirst();
        if (row == null || !Long.valueOf(ruleId).equals(row.ruleId())) {
            throw new TenantLifecycleFenceException("辅助规则固定表稳定键不一致");
        }
        return row;
    }

    private int requireUniqueBoundYear(AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding,
        AuxiliaryManagementAccessService.Access access) {
        Integer year = binding.uniqueBoundYear(access);
        if (year == null || year <= 0) {
            throw new TenantLifecycleFenceException("辅助规则没有可唯一核实的实际年度绑定");
        }
        return year;
    }

    private boolean hasRuleBusinessReferences(AuxiliaryManagementAccessService.Access access,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding, AuxiliaryRuleRecord rule) {
        int year = requireUniqueBoundYear(binding, access);
        if (!Objects.equals(binding.versionCode(access), rule.versionCode())) {
            throw new TenantLifecycleFenceException("辅助规则与已核版本身份不一致");
        }
        String scope = rule.subjectScope() == null ? "" : rule.subjectScope().trim();
        if (scope.isEmpty() || rule.dimTypes() == null || rule.dimTypes().isEmpty()) {
            throw new TenantLifecycleFenceException("辅助规则范围或维度集合无法核实");
        }
        List<String> businesses = rule.applicableBusinesses();
        if (businesses == null || businesses.stream().anyMatch(business ->
            !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
            throw new TenantLifecycleFenceException("辅助规则适用业务集合包含未知事实");
        }
        if (businesses.isEmpty()) return false;

        Set<String> initialSubjectCodes = new HashSet<>();
        Set<String> voucherSubjectCodes = new HashSet<>();
        Set<String> allSubjectCodes = new HashSet<>();
        for (AccountingSubjectMapper.AuxiliarySubjectFact subject : binding.subjectsForBoundYear(access)) {
            if (subject == null || subject.year() != year || !rule.versionCode().equals(subject.versionCode())
                || subject.subjectCode() == null || subject.subjectCode().isBlank()
                || subject.subjectName() == null || subject.category() == null) {
                throw new TenantLifecycleFenceException("辅助规则科目年度事实无法核实");
            }
            if (!allSubjectCodes.add(subject.subjectCode())) {
                throw new TenantLifecycleFenceException("辅助规则科目稳定键重复");
            }
            boolean initialMatch = scope.equals(subject.subjectCode()) || scope.equals(subject.subjectName())
                || scope.equals(subject.category());
            boolean voucherMatch = subject.subjectCode().equals(scope) || subject.subjectCode().startsWith(scope);
            if (businesses.contains(BUSINESS_INITIAL_BALANCE) && initialMatch) {
                initialSubjectCodes.add(subject.subjectCode());
            }
            if (businesses.contains(BUSINESS_VOUCHER) && voucherMatch) {
                voucherSubjectCodes.add(subject.subjectCode());
            }
        }
        List<String> dimTypes = rule.dimTypes();
        if (!initialSubjectCodes.isEmpty()) {
            if (hasValidRuleReference(auxiliaryMapper.findInitialRuleReferences(access, year,
                rule.versionCode(), List.copyOf(initialSubjectCodes), dimTypes), year, rule.versionCode(),
                initialSubjectCodes)) {
                return true;
            }
        }
        if (!voucherSubjectCodes.isEmpty()) {
            if (hasValidRuleReference(auxiliaryMapper.findVoucherRuleReferences(access, year,
                rule.versionCode(), List.copyOf(voucherSubjectCodes), dimTypes), year, rule.versionCode(),
                voucherSubjectCodes)
                || hasValidRuleReference(auxiliaryMapper.findVoucherTemplateRuleReferences(access, year,
                    rule.versionCode(), List.copyOf(voucherSubjectCodes), dimTypes), year, rule.versionCode(),
                    voucherSubjectCodes)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasValidRuleReference(List<AuxiliaryMapper.RuleBusinessReferenceRow> rows, int year,
        String versionCode, Set<String> matchingSubjectCodes) {
        if (rows == null) throw new TenantLifecycleFenceException("辅助规则业务引用查询结果缺失");
        for (AuxiliaryMapper.RuleBusinessReferenceRow row : rows) {
            if (row == null || row.year() == null || row.year() != year || row.versionCode() == null
                || row.versionCode().isBlank() || !versionCode.equals(row.versionCode())
                || row.subjectCode() == null || row.subjectCode().isBlank()
                || !matchingSubjectCodes.contains(row.subjectCode()) || row.sourceId() == null
                || row.sourceId() <= 0) {
                throw new TenantLifecycleFenceException("辅助规则业务引用存在孤儿或未知身份");
            }
            return true;
        }
        return false;
    }

    private JsonNode requireLatestRuleHistory(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleRecord current, int year) {
        List<AuxiliaryMapper.AuxiliaryRuleChangeRow> rows = auxiliaryMapper.findLatestRuleChange(
            access, current.id(), current.versionCode());
        if (rows == null || rows.size() != 1) {
            throw new TenantLifecycleFenceException("辅助规则最新变更历史缺失或不唯一");
        }
        AuxiliaryMapper.AuxiliaryRuleChangeRow change = rows.getFirst();
        if (change.changeId() == null || change.changeId() <= 0 || !Integer.valueOf(year).equals(change.year())
            || !current.versionCode().equals(change.versionCode()) || !Long.valueOf(current.id()).equals(change.ruleId())
            || change.afterRuleJson() == null || change.afterRuleJson().isBlank()) {
            throw new TenantLifecycleFenceException("辅助规则最新变更历史身份或快照无法核实");
        }
        JsonNode stored = parseRuleHistory(change.afterRuleJson());
        if (!stored.has("sourceTemplateSnapshot")) {
            throw new TenantLifecycleFenceException("辅助规则原模板快照缺失");
        }
        JsonNode sourceSnapshot = stored.get("sourceTemplateSnapshot");
        requireValidSourceTemplateSnapshot(current, sourceSnapshot);
        JsonNode expected = parseRuleHistory(ruleHistoryJson(current, sourceSnapshot));
        if (!expected.equals(stored)) {
            throw new TenantLifecycleFenceException("辅助规则最新快照与锁定规则事实不一致");
        }
        return sourceSnapshot;
    }

    private void requireValidSourceTemplateSnapshot(AuxiliaryRuleRecord rule, JsonNode sourceSnapshot) {
        if (rule.sourceTemplateCode() == null) {
            if (sourceSnapshot == null || !sourceSnapshot.isNull()) {
                throw new TenantLifecycleFenceException("辅助规则不存在可核模板来源却保留了模板快照");
            }
            return;
        }
        if (sourceSnapshot == null || !sourceSnapshot.isObject()
            || !rule.sourceTemplateCode().equals(sourceSnapshot.path("templateCode").asText(null))
            || sourceSnapshot.path("templateName").asText(null) == null
            || sourceSnapshot.path("templateName").asText().isBlank()
            || sourceSnapshot.path("subjectScope").asText(null) == null
            || sourceSnapshot.path("subjectScope").asText().isBlank()
            || !sourceSnapshot.path("dimTypes").isArray()
            || sourceSnapshot.path("dimTypes").isEmpty()
            || sourceSnapshot.path("required").asText(null) == null
            || !sourceSnapshot.path("applicableBusinesses").isArray()
            || sourceSnapshot.path("status").asText(null) == null
            || sourceSnapshot.path("description").asText(null) == null) {
            throw new TenantLifecycleFenceException("辅助规则来源模板快照事实不完整");
        }
    }

    private JsonNode parseRuleHistory(String json) {
        try {
            JsonNode node = RULE_JSON.readTree(json);
            if (node == null || !node.isObject()) throw new TenantLifecycleFenceException("辅助规则历史JSON无效");
            return node;
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("辅助规则历史JSON无法解析");
        }
    }

    private String ruleHistoryJson(AuxiliaryRuleRecord rule, Object sourceTemplateSnapshot) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("ruleId", rule.id());
        facts.put("tenantCode", rule.tenantCode());
        facts.put("versionCode", rule.versionCode());
        facts.put("ruleName", rule.ruleName());
        facts.put("subjectScope", rule.subjectScope());
        facts.put("dimTypes", rule.dimTypes());
        facts.put("required", rule.required());
        facts.put("allowMulti", rule.allowMulti());
        facts.put("applicableBusinesses", rule.applicableBusinesses());
        facts.put("status", rule.status());
        facts.put("sourceType", rule.sourceType());
        facts.put("sourceTemplateCode", rule.sourceTemplateCode());
        facts.put("sourceTemplateVersion", rule.sourceTemplateVersion());
        facts.put("generatedAtUtc", rule.generatedAtUtc() == null ? null : rule.generatedAtUtc().toString());
        facts.put("generatedByUserId", rule.generatedByUserId());
        facts.put("originalUpdatedAtIso", rule.updatedAt() == null ? null : rule.updatedAt().toString());
        facts.put("sourceTemplateSnapshot", sourceTemplateSnapshot);
        try {
            return RULE_JSON.writeValueAsString(facts);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("辅助规则历史JSON无法生成");
        }
    }

    private String writeRuleCodes(List<String> codes) {
        try {
            return RULE_JSON.writeValueAsString(codes);
        } catch (JsonProcessingException invalid) {
            throw new TenantLifecycleFenceException("辅助规则编码数组无法写入");
        }
    }

    private AuxiliaryRuleTemplateResponse requireTemplate(String templateCode) {
        return TEMPLATES.stream().filter(candidate -> Objects.equals(templateCode, candidate.templateCode()))
            .findFirst().orElseThrow(() -> new BusinessException(2110, "规则模板不存在", HttpStatus.NOT_FOUND));
    }

    private boolean sameRuleFact(AuxiliaryRuleRecord expected, AuxiliaryRuleRecord actual) {
        return expected.equals(actual);
    }

    private static String ruleAuditSnapshot(AuxiliaryRuleRecord rule, int year, Long changeId) {
        var snapshot = RULE_JSON.createObjectNode().put("ruleId", Long.toString(rule.id()))
            .put("year", year).put("versionCode", rule.versionCode()).put("ruleName", rule.ruleName())
            .put("subjectScope", rule.subjectScope()).put("required", rule.required()).put("allowMulti", rule.allowMulti())
            .put("status", rule.status()).put("sourceType", rule.sourceType())
            .put("sourceTemplateCode", rule.sourceTemplateCode()).put("sourceTemplateVersion", rule.sourceTemplateVersion());
        snapshot.set("dimTypes", RULE_JSON.valueToTree(rule.dimTypes()));
        snapshot.set("applicableBusinesses", RULE_JSON.valueToTree(rule.applicableBusinesses()));
        if (changeId != null) snapshot.put("ruleChangeId", Long.toString(changeId));
        return snapshot.toString();
    }

    private void appendRuleChangeAudit(AuxiliaryManagementAccessService.Access access, TenantBusinessAuditWriter.Context audit,
        AuxiliaryMapper.RuleChangeInsert insert, String action, AuxiliaryRuleRecord before, AuxiliaryRuleRecord after) {
        var stored = appendVerifiedRuleChange(access, insert);
        long changeId = stored.changeId();
        int year = stored.year();
        audit.appendAuxiliaryRuleChange(new RuleChangeAuditProof(access, stored, action, access.getOperatorUserId(),
            before == null ? "{}" : ruleAuditSnapshot(before, year, after == null ? changeId : null),
            after == null ? "{}" : ruleAuditSnapshot(after, year, changeId)));
    }

    private AuxiliaryMapper.AuxiliaryRuleChangeRow appendVerifiedRuleChange(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.RuleChangeInsert insert) {
        long changeId = auxiliaryMapper.appendRuleChange(access, insert);
        var rows = auxiliaryMapper.findRuleChangeById(access, changeId);
        if (rows == null || rows.size() != 1) throw new TenantLifecycleFenceException("辅助规则变更历史读回缺失或不唯一");
        var stored = rows.getFirst();
        long operatorUserId = access.getOperatorUserId();
        if (stored == null || !Long.valueOf(changeId).equals(stored.changeId()) || !Long.valueOf(insert.getRuleId()).equals(stored.ruleId())
            || !Integer.valueOf(insert.getYear()).equals(stored.year()) || !insert.getVersionCode().equals(stored.versionCode())
            || !insert.getEffectiveAtIso().equals(stored.effectiveAtIso()) || !insert.getOperatorIdentifier().equals(stored.operatorIdentifier())
            || !Long.toString(operatorUserId).equals(stored.operatorIdentifier())
            || !insert.getChangeReason().equals(stored.changeReason())
            || !sameRuleHistory(insert.getBeforeRuleJson(), stored.beforeRuleJson())
            || !sameRuleHistory(insert.getAfterRuleJson(), stored.afterRuleJson())) {
            throw new TenantLifecycleFenceException("辅助规则变更历史读回与实际写入不一致");
        }
        return stored;
    }

    private boolean sameRuleHistory(String expected, String stored) {
        return expected == null ? stored == null : stored != null && parseRuleHistory(expected).equals(parseRuleHistory(stored));
    }

    /** 仅由本事务实际插入并完整读回的辅助规则历史签发。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class RuleChangeAuditProof {
        private final AuxiliaryManagementAccessService.Access access;
        private final long changeId;
        private final long ruleId;
        private final String action;
        private final long operatorUserId;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final String occurredAtIso;
        private boolean claimed;

        private RuleChangeAuditProof(AuxiliaryManagementAccessService.Access access, AuxiliaryMapper.AuxiliaryRuleChangeRow row,
            String action, long operatorUserId, String beforeSnapshot, String afterSnapshot) {
            this.access = access;
            this.changeId = row.changeId();
            this.ruleId = row.ruleId();
            this.action = action;
            this.operatorUserId = operatorUserId;
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.occurredAtIso = Instant.parse(row.effectiveAtIso()).truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public boolean matches(String action, String targetType, String targetCode, Long operatorUserId) {
            return this.action.equals(action) && "辅助核算规则".equals(targetType) && Long.toString(ruleId).equals(targetCode)
                && Long.valueOf(this.operatorUserId).equals(operatorUserId);
        }

        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public String occurredAtIso() { return occurredAtIso; }

        public AuditEventIdentity claimAuditSource(TenantTableRouteService.BusinessWriteRoute route) {
            access.requireRuleChangeAuditSource(route, action);
            if (claimed || !Long.valueOf(operatorUserId).equals(access.getOperatorUserId())) {
                throw new TenantLifecycleFenceException("辅助规则变更审计来源已失效");
            }
            claimed = true;
            return new AuditEventIdentity("auxiliary.rule-change.v1", Long.toString(changeId), null);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AuxiliaryRuleResponse updateRuleStatus(String tenantCode, long ruleId, boolean enabled, boolean confirmedImpact) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forRuleStatus()) {
                requireSameTenant(access, tenantCode);
                AuxiliaryRuleRecord rule = fixedRule(access, ruleId, true);
                AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding =
                    managementAccessService.resolveAuxiliaryRuleBinding(access, rule.versionCode());
                int year = requireUniqueBoundYear(binding, access);
                JsonNode sourceSnapshot = requireLatestRuleHistory(access, rule, year);
                AuxiliaryRuleImpactResponse impact = impactResponse(access, rule, List.of());
                if (enabled && impact.hasBlockingImpact()) {
                    throw new BusinessException(2120, impact.conclusion(), HttpStatus.BAD_REQUEST);
                }
                if (!enabled && STATUS_ENABLED.equals(rule.status()) && !confirmedImpact) {
                    throw new BusinessException(2121,
                        "停用辅助核算规则会影响后续期初和凭证录入，请先确认影响。", HttpStatus.BAD_REQUEST);
                }
                if (hasRuleBusinessReferences(access, binding, rule)) {
                    throw new BusinessException(2120, "辅助核算规则存在当前年度真实业务引用，不能修改", HttpStatus.BAD_REQUEST);
                }
                String status = enabled ? STATUS_ENABLED : STATUS_DISABLED;
                if (status.equals(rule.status())) return rule.toResponse();
                String action = enabled ? ENABLE_RULE_ACTION : DISABLE_RULE_ACTION;
                var audit = beginAuxiliaryAudit(access, action, "辅助核算规则", ruleId);
                Instant effectiveAt = Instant.now();
                int changed = auxiliaryMapper.updateRuleStatus(access, ruleId, status, effectiveAt.toString());
                if (changed != 1) throw new IllegalStateException("辅助规则状态更新未影响唯一目标行");
                AuxiliaryRuleRecord persisted = fixedRule(access, ruleId, false);
                if (!sameRuleFact(rule.withStatus(status, effectiveAt), persisted)) {
                    throw new TenantLifecycleFenceException("辅助规则状态更新读回与写入事实不一致");
                }
                appendRuleChangeAudit(access, audit, new AuxiliaryMapper.RuleChangeInsert(year,
                    persisted.versionCode(), persisted.id(), ruleHistoryJson(rule, sourceSnapshot),
                    ruleHistoryJson(persisted, sourceSnapshot), effectiveAt.toString(),
                    Long.toString(access.getOperatorUserId()), action), action, rule, persisted);
                return persisted.toResponse();
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryRuleRecord rule = findRule(tenantCode, ruleId);
        AuxiliaryRuleImpactResponse impact = validateRuleImpact(tenantCode, ruleId);
        if (enabled && impact.hasBlockingImpact()) {
            throw new BusinessException(2120, impact.conclusion(), HttpStatus.BAD_REQUEST);
        }
        if (!enabled && STATUS_ENABLED.equals(rule.status()) && !confirmedImpact) {
            throw new BusinessException(2121, "停用辅助核算规则会影响后续期初和凭证录入，请先确认影响。", HttpStatus.BAD_REQUEST);
        }
        return fixtureRepository.saveRule(rule.withStatus(enabled ? STATUS_ENABLED : STATUS_DISABLED)).toResponse();
    }

    record RuleStatusMutation(long ruleId, String originalStatus, String originalState, String status,
        String expectedState, boolean changed, Long changeId, Long auditId) { }

    private record RuleStatusPlan(AuxiliaryMapper.AuxiliaryRuleRow current, int year, ObjectNode snapshot,
        String expectedState) { }

    AuxiliaryRuleOperationReceipt.Outcome changeRuleStatus(long ruleId, String rawJson) {
        return changeCompleteRuleStatuses(AuxiliaryRuleStatusDraft.parseSingle(ruleId, rawJson), false);
    }

    AuxiliaryRuleOperationReceipt.Outcome changeRuleStatuses(String rawJson) {
        return changeCompleteRuleStatuses(AuxiliaryRuleStatusDraft.parseBatch(rawJson), true);
    }

    private AuxiliaryRuleOperationReceipt.Outcome changeCompleteRuleStatuses(AuxiliaryRuleStatusDraft draft,
        boolean batch) {
        var action = AuxiliaryRuleOperationReceipts.Action.RULE_STATUS;
        String digest = AuxiliaryRuleOperationReceipt.requestDigest(action, draft.digestInput());
        return ruleOperations.executeRuleMutation(action, draft.operationId(), digest, managementAccessService,
            (access, receipt) -> {
                var results = applyCompleteRuleStatuses(access, draft);
                var targets = RULE_JSON.createArrayNode();
                var original = RULE_JSON.createArrayNode();
                var items = RULE_JSON.createArrayNode();
                var auditIds = new ArrayList<Long>();
                var changeIds = new ArrayList<Long>();
                for (var item : results) {
                    String id = Long.toString(item.ruleId());
                    targets.addObject().put("kind", "RULE").put("id", id);
                    original.addObject().put("id", id).put("status", item.originalStatus())
                        .put("expectedState", item.originalState());
                    var row = statusMutationResult(item);
                    if (batch) row.put("rowNumber", items.size() + 1);
                    items.add(row);
                    if (item.changed()) {
                        auditIds.add(item.auditId());
                        changeIds.add(item.changeId());
                    }
                }
                ObjectNode result;
                if (batch) {
                    result = RULE_JSON.createObjectNode().put("inputCount", results.size())
                        .put("successCount", results.size()).put("failedCount", 0).put("unknownCount", 0);
                    result.set("items", items);
                } else {
                    result = statusMutationResult(results.getFirst());
                }
                boolean changed = !changeIds.isEmpty();
                var append = receipt.prepareAppend(digest, changed, targets, original, result, auditIds, changeIds);
                appendRuleOperationReceipt(access, action, append);
                return new AuxiliaryRuleOperationReceipt.Outcome(draft.operationId(), changed ? "COMMITTED" : "NO_CHANGE", result);
            });
    }

    private static ObjectNode statusMutationResult(RuleStatusMutation item) {
        return RULE_JSON.createObjectNode().put("id", Long.toString(item.ruleId())).put("changed", item.changed())
            .put("status", item.status()).put("expectedState", item.expectedState());
    }

    private List<RuleStatusMutation> applyCompleteRuleStatuses(AuxiliaryManagementAccessService.Access access,
        AuxiliaryRuleStatusDraft draft) {
        access.requireCompleteRuleStatus();
        requireCompleteRuleSchema(access);
        if (draft.targets().isEmpty()) throw new IllegalArgumentException("辅助规则启停目标不能为空");
        String desired = draft.enabled() ? STATUS_ENABLED : STATUS_DISABLED;
        String action = draft.enabled() ? ENABLE_RULE_ACTION : DISABLE_RULE_ACTION;
        String reason = draft.reason() == null ? action : draft.reason();
        if (reason.codePointCount(0, reason.length()) > 1024) {
            throw new IllegalArgumentException("辅助规则变更原因最多允许 1024 个字符");
        }

        var plans = new LinkedHashMap<Long, RuleStatusPlan>();
        var lockOrder = draft.targets().stream()
            .sorted(java.util.Comparator.comparingLong(AuxiliaryRuleStatusDraft.Target::ruleId)).toList();
        for (var request : lockOrder) {
            var plan = planRuleStatus(access, request);
            if (plans.putIfAbsent(request.ruleId(), plan) != null) {
                throw new IllegalArgumentException("辅助规则启停目标不能重复");
            }
        }
        if (plans.values().stream().anyMatch(plan -> !desired.equals(plan.current().status()))) {
            var current = auxiliaryMapper.findRules(access);
            var proposed = ruleStatusView(current, plans, desired);
            for (var request : draft.targets()) {
                var plan = plans.get(request.ruleId());
                if (!desired.equals(plan.current().status())) {
                    validateCompleteRuleStatusImpact(access, plan.current(), desired, draft.confirmedImpact(), current, proposed);
                }
            }
        }

        var results = new ArrayList<RuleStatusMutation>();
        for (var request : draft.targets()) {
            results.add(writeCompleteRuleStatus(access, plans.get(request.ruleId()), desired, action, reason));
        }
        access.requireCompleteRuleStatus();
        return List.copyOf(results);
    }

    private RuleStatusPlan planRuleStatus(AuxiliaryManagementAccessService.Access access, AuxiliaryRuleStatusDraft.Target request) {
        var rule = fixedRuleRow(access, request.ruleId(), true);
        validateRuleRowHeader(rule, AuxiliaryRuleListQuery.STATUSES);
        if (AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson()) == null || !"N1-U15.1".equals(rule.ruleNameN1Version())) {
            throw new TenantLifecycleFenceException("辅助规则启停缺少完整定义");
        }
        var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, rule.versionCode());
        var history = findCurrentCompleteRuleHistory(access, rule, binding);
        var snapshot = completeRuleSnapshot(access, rule, history.year());
        var state = completeRuleExpectedState(snapshot, history.changeId());
        if (!state.equals(request.expectedState())) {
            throw new BusinessException(52033, "辅助规则已变化，请刷新后重新确认启停范围", HttpStatus.CONFLICT);
        }
        return new RuleStatusPlan(rule, history.year(), snapshot, state);
    }

    private static List<AuxiliaryMapper.AuxiliaryRuleRow> ruleStatusView(List<AuxiliaryMapper.AuxiliaryRuleRow> existing,
        Map<Long, RuleStatusPlan> plans, String desired) {
        if (existing == null) throw new TenantLifecycleFenceException("辅助规则启停缺少当前规则集合");
        var projected = new ArrayList<AuxiliaryMapper.AuxiliaryRuleRow>();
        var seen = new HashSet<Long>();
        for (var row : existing) {
            if (row == null || row.ruleId() == null || !seen.add(row.ruleId())) {
                throw new TenantLifecycleFenceException("辅助规则启停当前规则事实不唯一");
            }
            var plan = plans.get(row.ruleId());
            if (plan != null && !row.equals(plan.current())) {
                throw new TenantLifecycleFenceException("辅助规则启停目标与当前集合不一致");
            }
            projected.add(plan == null ? row : withRuleStatus(row, desired, row.originalUpdatedAtIso()));
        }
        if (!seen.containsAll(plans.keySet())) throw new TenantLifecycleFenceException("辅助规则启停目标未完整覆盖");
        return List.copyOf(projected);
    }

    private void validateCompleteRuleStatusImpact(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow current, String desired, boolean confirmedImpact,
        List<AuxiliaryMapper.AuxiliaryRuleRow> before, List<AuxiliaryMapper.AuxiliaryRuleRow> after) {
        boolean enabling = STATUS_ENABLED.equals(desired);
        if (!enabling && STATUS_ENABLED.equals(current.status()) && !confirmedImpact) {
            throw new BusinessException(2121, "停用辅助规则前请先确认业务影响", HttpStatus.BAD_REQUEST);
        }
        var rule = enabling ? withRuleStatus(current, desired, current.originalUpdatedAtIso()) : current;
        var impact = completeRuleImpact(access, rule, enabling ? after : before);
        if (enabling && impact.hasBlockingImpact()) {
            throw new BusinessException(2120, impact.conclusion(), HttpStatus.CONFLICT);
        }
        if (!"COMPLETE".equals(impact.coverage())) {
            throw new BusinessException(2120, "辅助规则的正式业务影响尚未核全", HttpStatus.CONFLICT);
        }
        if (!enabling && STATUS_ENABLED.equals(current.status())
            && impact.impacts().stream().anyMatch(item -> item.source() != null)) {
            throw new BusinessException(2120, "辅助规则已影响受保护业务记录，请按年度版本流程调整", HttpStatus.CONFLICT);
        }
    }

    private RuleStatusMutation writeCompleteRuleStatus(AuxiliaryManagementAccessService.Access access, RuleStatusPlan plan,
        String desired, String action, String reason) {
        var current = plan.current();
        long id = current.ruleId();
        if (desired.equals(current.status())) {
            return new RuleStatusMutation(id, current.status(), plan.expectedState(), desired, plan.expectedState(), false, null, null);
        }
        String updatedAt = Instant.now().toString();
        if (auxiliaryMapper.updateRuleStatus(access, id, desired, updatedAt) != 1) {
            throw new TenantLifecycleFenceException("辅助规则启停未写入唯一目标");
        }
        var persisted = fixedRuleRow(access, id, false);
        if (!persisted.equals(withRuleStatus(current, desired, updatedAt))) {
            throw new TenantLifecycleFenceException("辅助规则启停读回与实际状态变更不一致");
        }
        var snapshot = completeRuleSnapshot(access, persisted, plan.year());
        var change = appendCompleteRuleAudit(access, persisted, plan.year(), plan.snapshot(), snapshot, reason, action);
        var state = completeRuleExpectedState(snapshot, change.changeId());
        return new RuleStatusMutation(id, current.status(), plan.expectedState(), desired, state, true, change.changeId(), change.auditId());
    }

    private static AuxiliaryMapper.AuxiliaryRuleRow withRuleStatus(AuxiliaryMapper.AuxiliaryRuleRow rule, String status,
        String updatedAt) {
        return new AuxiliaryMapper.AuxiliaryRuleRow(rule.ruleId(), rule.versionCode(), rule.ruleName(), rule.subjectScope(),
            rule.dimTypesJson(), rule.requiredCode(), rule.allowMulti(), rule.applicableBusinessesJson(), status,
            rule.sourceType(), rule.sourceTemplateCode(), rule.sourceTemplateVersion(), rule.generatedAtUtc(),
            rule.generatedByUserId(), updatedAt, rule.ruleDefinitionJson(), rule.ruleNameN1Version());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteRule(String tenantCode, long ruleId) {
        if (!legacyFixture()) {
            try (AuxiliaryManagementAccessService.Access access = managementAccessService.forRuleDelete()) {
                requireSameTenant(access, tenantCode);
                AuxiliaryRuleRecord rule = fixedRule(access, ruleId, true);
                if (STATUS_ENABLED.equals(rule.status())) {
                    throw new BusinessException(2122, "启用中的辅助核算规则不能删除，请先停用。", HttpStatus.BAD_REQUEST);
                }
                AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding =
                    managementAccessService.resolveAuxiliaryRuleBinding(access, rule.versionCode());
                int year = requireUniqueBoundYear(binding, access);
                JsonNode sourceSnapshot = requireLatestRuleHistory(access, rule, year);
                if (hasRuleBusinessReferences(access, binding, rule)) {
                    throw new BusinessException(2122, "辅助核算规则存在当前年度真实业务引用，不能删除", HttpStatus.BAD_REQUEST);
                }
                var audit = beginAuxiliaryAudit(access, DELETE_RULE_ACTION, "辅助核算规则", ruleId);
                Instant effectiveAt = Instant.now();
                int changed = auxiliaryMapper.deleteRule(access, ruleId);
                if (changed != 1) throw new IllegalStateException("辅助规则删除未影响唯一目标行");
                List<AuxiliaryMapper.AuxiliaryRuleRow> remaining = auxiliaryMapper.findRuleById(access, ruleId, false);
                if (remaining == null || !remaining.isEmpty()) {
                    throw new TenantLifecycleFenceException("辅助规则删除后仍能读取到目标行");
                }
                appendRuleChangeAudit(access, audit, new AuxiliaryMapper.RuleChangeInsert(year,
                    rule.versionCode(), rule.id(), ruleHistoryJson(rule, sourceSnapshot), null,
                    effectiveAt.toString(), Long.toString(access.getOperatorUserId()), DELETE_RULE_ACTION), DELETE_RULE_ACTION, rule, null);
                return;
            }
        }
        lockForEnabledTenant(tenantCode);
        AuxiliaryRuleRecord rule = findRule(tenantCode, ruleId);
        if (STATUS_ENABLED.equals(rule.status())) {
            throw new BusinessException(2122, "启用中的辅助核算规则不能删除，请先停用。", HttpStatus.BAD_REQUEST);
        }
        fixtureRepository.deleteRule(tenantCode, ruleId);
    }

    private record RuleDeletionMutation(long ruleId, ObjectNode original, long changeId, long auditId) { }

    AuxiliaryRuleOperationReceipt.Outcome deleteCompleteRule(String tenantCode, long ruleId, String rawJson) {
        if (tenantCode == null || tenantCode.isBlank()) throw new IllegalArgumentException("辅助规则删除企业缺失");
        var draft = AuxiliaryRuleDeleteDraft.parse(ruleId, rawJson);
        var action = AuxiliaryRuleOperationReceipts.Action.RULE_DELETE;
        return ruleOperations.executeRuleMutation(action, draft.operationId(), draft.requestSha256(), tenantCode,
            managementAccessService, (access, receipt) -> {
                var removed = applyCompleteRuleDeletion(access, ruleId, draft.expectedState(), draft.reason());
                var targets = RULE_JSON.createArrayNode();
                String id = Long.toString(removed.ruleId());
                targets.addObject().put("kind", "RULE").put("id", id);
                var result = RULE_JSON.createObjectNode().put("id", id);
                var append = receipt.prepareAppend(draft.requestSha256(), true, targets, removed.original(), result,
                    List.of(removed.auditId()), List.of(removed.changeId()));
                appendRuleOperationReceipt(access, action, append);
                return new AuxiliaryRuleOperationReceipt.Outcome(draft.operationId(), "COMMITTED", result);
            });
    }

    private RuleDeletionMutation applyCompleteRuleDeletion(AuxiliaryManagementAccessService.Access access,
        long ruleId, String expectedState, String requestedReason) {
        access.requireCompleteRuleDeletion();
        requireCompleteRuleSchema(access);
        var rule = fixedRuleRow(access, ruleId, true);
        validateRuleRowHeader(rule, AuxiliaryRuleListQuery.STATUSES);
        if (STATUS_ENABLED.equals(rule.status())) {
            throw new BusinessException(2122, "启用中的辅助核算规则不能删除，请先停用。", HttpStatus.CONFLICT);
        }
        var definition = AuxiliaryRuleDefinition.read(rule.ruleDefinitionJson());
        if (definition == null || !"N1-U15.1".equals(rule.ruleNameN1Version())) {
            throw new TenantLifecycleFenceException("辅助规则删除缺少完整定义");
        }
        var binding = managementAccessService.resolveAuxiliaryRuleBinding(access, rule.versionCode());
        var latest = findCurrentCompleteRuleHistory(access, rule, binding);
        var before = completeRuleSnapshot(access, rule, latest.year());
        String state = completeRuleExpectedState(before, latest.changeId());
        if (!state.equals(expectedState)) {
            throw new BusinessException(52033, "辅助规则已变化，请刷新后重新确认删除", HttpStatus.CONFLICT);
        }
        requireNoCompleteRuleInfluence(access, rule, definition, binding, latest.changeId(), before);
        String reason = requestedReason == null ? DELETE_RULE_ACTION : requestedReason;
        if (reason.codePointCount(0, reason.length()) > 1024) {
            throw new IllegalArgumentException("辅助规则变更原因最多允许 1024 个字符");
        }

        var audit = beginAuxiliaryAudit(access, DELETE_RULE_ACTION, "辅助核算规则", ruleId);
        String effectiveAt = Instant.now().toString();
        if (auxiliaryMapper.deleteRule(access, ruleId) != 1) {
            throw new TenantLifecycleFenceException("辅助规则删除未影响唯一目标");
        }
        var remaining = auxiliaryMapper.findRuleById(access, ruleId, false);
        if (remaining == null || !remaining.isEmpty()) {
            throw new TenantLifecycleFenceException("辅助规则删除后仍能读取到目标行");
        }
        long operator = access.getOperatorUserId();
        var change = appendVerifiedRuleChange(access, new AuxiliaryMapper.RuleChangeInsert(latest.year(),
            rule.versionCode(), ruleId, before.toString(), null, effectiveAt, Long.toString(operator), reason));
        long auditId = audit.appendAuxiliaryRuleChange(new RuleChangeAuditProof(access, change, DELETE_RULE_ACTION, operator,
            before.deepCopy().put("ruleChangeId", Long.toString(change.changeId())).toString(), "{}"));
        access.requireCompleteRuleDeletion();
        return new RuleDeletionMutation(ruleId, before.deepCopy().put("expectedState", state), change.changeId(), auditId);
    }

    private void requireNoCompleteRuleInfluence(AuxiliaryManagementAccessService.Access access,
        AuxiliaryMapper.AuxiliaryRuleRow rule, AuxiliaryRuleDefinition definition,
        AuxiliaryManagementAccessService.TrustedAuxiliaryRuleBinding binding, long latestChangeId, ObjectNode before) {
        var businesses = parseRuleCodes(rule.applicableBusinessesJson());
        if (businesses.isEmpty() || businesses.stream().anyMatch(business ->
            !BUSINESS_INITIAL_BALANCE.equals(business) && !BUSINESS_VOUCHER.equals(business))) {
            throw new TenantLifecycleFenceException("辅助规则删除无法核实适用业务");
        }
        for (var year : binding.yearVersions(access)) {
            if (AuxiliaryRuleSubjectScope.resolve(year.year(), rule.versionCode(), binding.subjects(access),
                definition.scopeKind().name(), definition.scopeRefs()).isEmpty()) {
                throw new BusinessException(2122, "辅助规则科目范围无法核实，不能删除", HttpStatus.CONFLICT);
            }
        }
        var rows = auxiliaryMapper.findRuleChangeHistory(access, rule.ruleId());
        boolean wasEnabled = AuxiliaryRuleDeletionHistory.wasEverEnabled(rows, rule.ruleId(), access.getTenantCode(),
            rule.versionCode(), latestChangeId, before);
        // 业务只消费启用规则。经完整历史证明从未生效的规则，不因同科目已有业务被误判为已影响数据。
        if (!wasEnabled) return;
        var impact = completeRuleImpact(access, rule);
        if (!"COMPLETE".equals(impact.coverage()) || impact.impacts().stream().anyMatch(item -> item.source() != null)) {
            throw new BusinessException(2122, "辅助规则已有业务影响或历史覆盖尚未核全，不能删除", HttpStatus.CONFLICT);
        }
    }

    private AuxiliaryValueResponse updateSingleValueStatus(String tenantCode, long id, boolean enabled) {
        AuxiliaryValueRecord current = fixtureRepository.findValue(tenantCode, id)
            .orElseThrow(() -> new BusinessException(2108, "维度值不存在", HttpStatus.NOT_FOUND));
        AuxiliaryValueRecord stored = fixtureRepository.saveValue(current.withEnabled(enabled));
        return stored.toResponse(groupNameById(tenantCode, stored.dimCode()).get(stored.parentGroupId()));
    }

    private AuxiliaryValueResponse importValueRow(String tenantCode, String dimCode, List<String> columns) {
        Map<String, String> row = valueRow(columns);
        String valueName = row.getOrDefault("valueName", "").trim();
        if (valueName.isBlank()) {
            throw new BusinessException(2118, "维度值名称不能为空", HttpStatus.BAD_REQUEST);
        }
        String status = row.getOrDefault("status", STATUS_ENABLED).trim();
        if (!status.isBlank() && !STATUS_ENABLED.equals(status) && !STATUS_DISABLED.equals(status)) {
            throw new BusinessException(2119, "状态只能填写启用或停用", HttpStatus.BAD_REQUEST);
        }
        AuxiliaryValueResponse created = createValue(
            tenantCode,
            dimCode,
            row.getOrDefault("valueCode", "").trim(),
            valueName,
            row.getOrDefault("groupName", "").trim(),
            row.getOrDefault("remark", "")
        );
        if (STATUS_DISABLED.equals(status)) {
            return updateSingleValueStatus(tenantCode, created.id(), false);
        }
        return created;
    }

    private AuxiliaryValueResponse importValueRow(AuxiliaryManagementAccessService.Access access,
        String dimCode, long batchId, ValueImportRow source) {
        Map<String, String> row = valueRow(source.columns());
        String valueName = row.getOrDefault("valueName", "");
        if (valueName.isBlank()) throw new BusinessException(2118, "维度值名称不能为空", HttpStatus.BAD_REQUEST);
        String status = row.getOrDefault("status", STATUS_ENABLED).trim();
        if (!status.isBlank() && !STATUS_ENABLED.equals(status) && !STATUS_DISABLED.equals(status)) {
            throw new BusinessException(2119, "状态只能填写启用或停用", HttpStatus.BAD_REQUEST);
        }
        AuxiliaryTypeRecord type = requireValueImportDimension(access, dimCode);
        if ("PROJECT".equals(dimCode)) validateProjectPlacement(access, null, null);
        String requestedCode = row.getOrDefault("valueCode", "").trim();
        String valueCode = requestedCode.isEmpty() ? nextValueCode(access, dimCode) : requestedCode;
        requireStorableValueCode(valueCode);
        if (!auxiliaryMapper.findValueByCode(access, dimCode, valueCode).isEmpty()) {
            throw new BusinessException(2106, "维度值编码 " + valueCode + " 已存在", HttpStatus.BAD_REQUEST);
        }
        Long groupId = valueParentGroup(access, type, row.getOrDefault("groupName", "").trim(), null, null);
        Instant now = Instant.now();
        var pending = reserveCreationAudit();
        long valueId = auxiliaryMapper.insertValue(access, new AuxiliaryMapper.ValueInsert(dimCode, valueCode,
            valueName, groupId, 1, row.getOrDefault("remark", ""), "[]", now.toString()));
        AuxiliaryMapper.AuxiliaryValueRow stored = requireInsertedValue(
            auxiliaryMapper.findValueById(access, valueId, false), valueId);
        if (STATUS_DISABLED.equals(status)) {
            int updated = auxiliaryMapper.updateValueEnabled(access, stored, false, Instant.now().toString());
            if (updated != 1) throw new IllegalStateException("导入停用维度值未影响唯一目标行");
            stored = requireInsertedValue(auxiliaryMapper.findValueById(access, valueId, false), valueId);
        }
        if (!dimCode.equals(stored.dimCode()) || !valueCode.equals(stored.valueCode()) || !valueName.equals(stored.valueName())
            || !Objects.equals(groupId, stored.parentGroupId()) || !Integer.valueOf(STATUS_DISABLED.equals(status) ? 0 : 1).equals(stored.enabled())) {
            throw new TenantLifecycleFenceException("导入辅助值与主库写入结果不一致");
        }
        var facts = valueAuditFacts(stored, false, null, "PROJECT".equals(dimCode))
            .put("importBatchId", Long.toString(batchId)).put("sourceRowNumber", source.number());
        appendRecordAudit(new RecordAuditProof(access, RecordAuditAction.VALUE_IMPORT, valueId, access.getOperatorUserId(),
            facts.toString(), Instant.parse(stored.originalUpdatedAtIso())));
        pending.appended = true;
        return fixedValueResponse(access, stored, true, null);
    }

    private AuxiliaryTypeRecord findType(String tenantCode, String dimCode) {
        return fixtureRepository.findType(tenantCode, dimCode)
            .orElseThrow(() -> new BusinessException(2112, "辅助核算维度不存在", HttpStatus.NOT_FOUND));
    }

    private AuxiliaryRuleRecord findRule(String tenantCode, long ruleId) {
        return fixtureRepository.findRule(tenantCode, ruleId)
            .orElseThrow(() -> new BusinessException(2123, "辅助核算规则不存在", HttpStatus.NOT_FOUND));
    }

    private boolean hasConflict(AuxiliaryRuleRecord rule) {
        return fixtureRepository.findRules(rule.tenantCode()).stream()
            .anyMatch(candidate -> conflictsWithEnabledRule(rule, candidate));
    }

    private boolean dimensionEnabled(String tenantCode, String dimName) {
        return fixtureRepository.findTypes(tenantCode).stream()
            .filter(type -> type.displayName().equals(dimName) || type.dimName().equals(dimName) || type.dimCode().equals(dimName))
            .findFirst()
            .map(AuxiliaryTypeRecord::enabled)
            .orElse(false);
    }

    private boolean isTypeUsed(String tenantCode, String dimCode) {
        return fixtureRepository.findValues(tenantCode, dimCode).stream()
            .anyMatch(value -> value.usedBy() != null && !value.usedBy().isEmpty());
    }

    private String nextValueCode(String tenantCode, String dimCode) {
        String prefix = switch (dimCode) {
            case "BRAND" -> "BRA";
            case "DEPARTMENT" -> "DEP";
            case "SUPPLIER" -> "SUP";
            case "CUSTOMER" -> "CUS";
            case "REGION" -> "REG";
            case "PROJECT" -> "PRO";
            case "CUSTOM1" -> "C01";
            case "CUSTOM2" -> "C02";
            case "CUSTOM3" -> "C03";
            default -> dimCode.substring(0, Math.min(3, dimCode.length()));
        };
        List<String> existing = fixtureRepository.findValues(tenantCode, dimCode).stream()
            .map(AuxiliaryValueRecord::valueCode)
            .toList();
        for (int index = 1; index <= 999; index++) {
            String candidate = prefix + String.format(Locale.ROOT, "%03d", index);
            if (!existing.contains(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(2113, "维度值编码已达到上限", HttpStatus.BAD_REQUEST);
    }

    private Map<Long, String> groupNameById(String tenantCode, String dimCode) {
        return fixtureRepository.findGroups(tenantCode, dimCode).stream()
            .collect(Collectors.toMap(AuxiliaryGroupRecord::id, AuxiliaryGroupRecord::groupName));
    }

    private void lockForEnabledTenant(String tenantCode) {
        lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }

    private List<String> valueHeaders() {
        return List.of("分组", "编码", "维度值名称", "状态", "备注");
    }

    private Map<String, String> valueRow(List<String> columns) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("groupName", valueAt(columns, 0));
        row.put("valueCode", valueAt(columns, 1));
        row.put("valueName", valueAt(columns, 2));
        row.put("status", valueAt(columns, 3));
        row.put("remark", valueAt(columns, 4));
        return row;
    }

    private String valueAt(List<String> columns, int index) {
        return index >= columns.size() ? "" : columns.get(index);
    }

    record ValueImportRow(int number, List<String> columns, boolean extraColumns) { }

    private List<ValueImportRow> valueImportRows(String dimCode, byte[] contentBytes, boolean excel) {
        if (dimCode == null || dimCode.isBlank()) throw new IllegalArgumentException("辅助维度编码不能为空");
        if (contentBytes == null || contentBytes.length == 0) throw new IllegalArgumentException("导入文件不能为空");
        var expected = valueHeaders();
        var source = excel ? VoucherXlsxSupport.readPlainNumberedRows(contentBytes, expected.size(), AuxiliarySupplementFile.MAX_BYTES)
            .stream().map(row -> new CsvRecords.NumberedRow(row.rowNumber(), row.cells())).toList()
            : csvRows(contentBytes);
        if (source.isEmpty() || source.getFirst().rowNumber() != 1) {
            throw new BusinessException(400101, "导入文件第 1 行必须填写辅助值模板表头", HttpStatus.BAD_REQUEST);
        }
        var header = source.getFirst().cells().stream().map(title -> switch (title) {
            case "分组名称" -> "分组";
            case "名称" -> "维度值名称";
            default -> title;
        }).toList();
        if (header.size() != expected.size() || !new HashSet<>(header).equals(new HashSet<>(expected))) {
            throw new BusinessException(400101, "导入列与辅助值模板不一致，请核对分组、编码、维度值名称、状态、备注", HttpStatus.BAD_REQUEST);
        }
        var indexes = expected.stream().map(header::indexOf).toList();
        var sample = valueTemplateSample(dimCode);
        var rows = new ArrayList<ValueImportRow>();
        for (var sourceRow : source.subList(1, source.size())) {
            var cells = sourceRow.cells();
            if (cells.stream().allMatch(String::isBlank)) continue;
            if (cells.size() > header.size()) {
                rows.add(new ValueImportRow(sourceRow.rowNumber(), List.of(), true));
                continue;
            }
            var columns = indexes.stream().map(index -> valueAt(cells, index)).toList();
            if (!sample.equals(columns)) rows.add(new ValueImportRow(sourceRow.rowNumber(), columns, false));
        }
        return List.copyOf(rows);
    }

    private List<CsvRecords.NumberedRow> csvRows(byte[] contentBytes) {
        try {
            String content = StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(contentBytes)).toString();
            return CsvRecords.parseNumbered(content, 400101);
        } catch (java.nio.charset.CharacterCodingException invalid) {
            throw new BusinessException(400101, "CSV 文件必须使用 UTF-8 编码", HttpStatus.BAD_REQUEST);
        }
    }

    private List<String> valueTemplateSample(String dimCode) {
        return List.of("上级分组", "", sampleName(dimCode), STATUS_ENABLED, "编码留空时由系统自动生成");
    }

    private static boolean hasUnsafeCsvPrefix(String value) {
        if (value == null) return false;
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if ("=+-@＝＋－＠\t\r\n".indexOf(current) >= 0) return true;
            if (!Character.isWhitespace(current) && !Character.isSpaceChar(current) && current != '\uFEFF') {
                return false;
            }
        }
        return false;
    }

    private String csv(String value) {
        return "\"" + Objects.requireNonNullElse(value, "").replace("\"", "\"\"") + "\"";
    }

    private boolean isExcel(String format) {
        return "excel".equalsIgnoreCase(format) || "xlsx".equalsIgnoreCase(format);
    }

    private String sampleName(String dimCode) {
        return switch (dimCode) {
            case "BRAND" -> "品牌示例";
            case "DEPARTMENT" -> "部门示例";
            case "SUPPLIER" -> "供应商示例";
            case "CUSTOMER" -> "客户示例";
            case "REGION" -> "区域示例";
            case "PROJECT" -> "项目示例";
            default -> "维度值示例";
        };
    }
}
