package com.fms.subject;

import static com.fms.subject.AccountingSubjectVersionConfig.ACTIVE;
import static com.fms.subject.AccountingSubjectVersionConfig.ARCHIVED;
import static com.fms.subject.AccountingSubjectVersionConfig.DRAFT;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.util.RawValue;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantBusinessAuditWriter;
import com.fms.auth.AuthUser;
import com.fms.auth.AuthUserRepository;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.common.file.CsvRecords;
import com.fms.importing.BusinessImportBatchStore;
import com.fms.importing.BusinessImportBatchStore.Batch;
import com.fms.importing.BusinessImportBatchStore.RowResult;
import com.fms.importing.BusinessImportBatchStore.Status;
import com.fms.period.SubjectYearPeriodFactsReader;
import com.fms.period.AccountingPeriodService.YearCreation;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import com.fms.subject.AccountingSubjectEnablePrecheckResponse.Blocker;
import com.fms.subject.AccountingSubjectEnablePrecheckResponse.Completeness;
import com.fms.subject.AccountingSubjectDeletePrecheckResponse.Reason;
import com.fms.subject.AccountingSubjectEnablePrecheckResponse.Provider;
import com.fms.subject.AccountingSubjectRepository.EnableVersionSnapshot;
import com.fms.tenant.AccountingStandard;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.TenantAccessPolicy;
import com.fms.tenant.TenantLifecycleWriteGuard;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTransactionWriteLock;
import com.fms.tenant.TenantTableRouteService.SubjectViewAction;
import com.fms.tenant.TenantTableRouteService.BusinessWriteRoute;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.AccountingBusinessWriteScope;
import com.fms.tenant.TenantTableRouteService.AssetBusinessScope;
import com.fms.tenant.TenantTableRouteService.FundBusinessScope;
import com.fms.tenant.TenantTableRouteService.ExternalAccountingBusinessReadScope;
import com.fms.tenant.TenantTableRouteService.ReportReadScope;
import com.fms.tenant.TenantTableRouteService.ReportWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectInitializationScope;
import com.fms.tenant.TenantTableRouteService.SubjectContentWriteScope;
import com.fms.tenant.TenantTableRouteService.SubjectReferenceReadScope;
import com.fms.tenant.TenantTableRouteService.SubjectViewScope;
import com.fms.tenant.TenantTableRouteService.SubjectVersionManageScope;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Function;
import javax.sql.DataSource;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.ResourceTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AccountingSubjectService {
    private static final ObjectMapper AUDIT_JSON = new ObjectMapper();
    private static final String SUBJECT_IMPORT_TEMPLATE = "subject-import-v1";
    private static final String SYSTEM_TENANT_CODE = "SYSTEM";
    private static final String VERSION_ENABLED = "启用";
    private static final String VERSION_DISABLED = "停用";
    private static final String SYSTEM_PRESET_DRAFT = "草稿";
    private static final String SYSTEM_PRESET_PUBLISHED = "已发布";
    private static final String SYSTEM_PRESET_CANCELED = "已取消发布";

    private final AccountingSubjectRepository repository;
    private final TenantLifecycleWriteGuard lifecycleWriteGuard;
    private final TenantTransactionWriteLock transactionWriteLock;
    private final PermissionService permissions;
    private final AuthUserRepository users;
    private final TenantAccessPolicy tenantAccessPolicy;
    private final AuditService auditService;
    private final TenantTableRouteService tableRoutes;
    private TenantBusinessAuditWriter businessAuditWriter;
    private TransactionTemplate subjectWriteTransaction;
    private BusinessImportBatchStore subjectImportBatches;
    private ObjectMapper subjectJson;
    private PlatformIdentityAuthorizationReader creationAuthorization;
    private SqlSessionTemplate initializationSessions;
    private SubjectYearPeriodFactsReader yearPeriodFacts;
    private DataSource primaryDataSource;

    @Autowired
    public AccountingSubjectService(
        AccountingSubjectRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard,
        TenantTransactionWriteLock transactionWriteLock,
        PermissionService permissions,
        AuthUserRepository users,
        TenantAccessPolicy tenantAccessPolicy,
        AuditService auditService,
        TenantTableRouteService tableRoutes
    ) {
        this.repository = repository;
        this.lifecycleWriteGuard = lifecycleWriteGuard;
        this.transactionWriteLock = transactionWriteLock;
        this.permissions = permissions;
        this.users = users;
        this.tenantAccessPolicy = tenantAccessPolicy;
        this.auditService = auditService;
        this.tableRoutes = tableRoutes;
    }

    /** 仅供既有直接构造的单元夹具；需路由的写入入口会因缺失路由而关闭。 */
    public AccountingSubjectService(AccountingSubjectRepository repository,
        TenantLifecycleWriteGuard lifecycleWriteGuard, TenantTransactionWriteLock transactionWriteLock,
        PermissionService permissions, AuthUserRepository users, TenantAccessPolicy tenantAccessPolicy,
        AuditService auditService) {
        this(repository, lifecycleWriteGuard, transactionWriteLock, permissions, users, tenantAccessPolicy,
            auditService, null);
    }

    @Autowired
    void setBusinessAuditWriter(TenantBusinessAuditWriter writer) {
        this.businessAuditWriter = writer;
    }

    @Autowired
    void setSubjectYearPeriodFactsReader(SubjectYearPeriodFactsReader reader) {
        this.yearPeriodFacts = reader;
    }

    @Autowired
    void setSubjectWriteTransactionManager(PlatformTransactionManager transactionManager) {
        var transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        subjectWriteTransaction = transaction;
    }

    @Autowired
    void setSubjectImportBatchStore(BusinessImportBatchStore store, ObjectMapper json) {
        subjectImportBatches = store;
        subjectJson = json;
    }

    @Autowired
    void setInitializationSources(PlatformIdentityAuthorizationReader authorization, SqlSessionTemplate sessions,
        DataSource dataSource) {
        creationAuthorization = authorization;
        initializationSessions = sessions;
        primaryDataSource = dataSource;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse initializeTenant(String tenantCode, int year) {
        return initializeTenant(tenantCode, year, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse initializeTenant(String tenantCode, int year, String presetVersionCode) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("科目初始化固定路由未接线");
        BusinessWriteRoute route = tableRoutes.currentExclusiveWrite();
        if (tenantCode == null || !route.getTenantCode().equalsIgnoreCase(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的科目", HttpStatus.FORBIDDEN);
        }
        try (SubjectInitializationScope scope = tableRoutes.currentSubjectInitialization(route)) {
            lockSystem();
            return initializeTenantContents(scope, scope.getTenantCode(), year);
        }
    }

    /** 普通建年和十二月结账建年共用已核的父事务。 */
    public AccountingSubjectTreeResponse initializeTenantForFirstPeriodCreation(YearCreation creation) {
        if (tableRoutes == null || creation == null) {
            throw new TenantLifecycleFenceException("首期期间科目初始化父作用域无效");
        }
        try (SubjectInitializationScope scope = tableRoutes.currentSubjectInitializationForPeriod(creation)) {
            String tenantCode = scope.getTenantCode();
            int year = creation.year();
            if (year < 1 || year > 9999) {
                throw new TenantLifecycleFenceException("首期期间科目初始化年度不合法");
            }
            transactionWriteLock.lock(tenantCode);
            var currentVersions = repository.findVersions(scope, year);
            var currentSubjects = repository.findByTenantAndYear(scope, year);
            requireInitializationRelations(tenantCode, year, currentVersions, currentSubjects);
            if (currentVersions.stream().anyMatch(config -> VERSION_ENABLED.equals(config.status()))) {
                return initializationTree(tenantCode, year, currentVersions, currentSubjects);
            }
            if (!currentVersions.isEmpty() || year == 1) {
                return new AccountingSubjectTreeResponse(tenantCode, year, "", List.of());
            }
            return reusePreviousYearVersion(scope, tenantCode, year, repository.findByTenantAndYear(scope, year - 1));
        }
    }

    /** 在01预留事务内冻结当前真实发布版。锁读的投影与最终创建时的来源相同。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public SubjectInitializationPlan captureInitializationPlan(int year, String presetVersionCode) {
        var actor = creationAuthorization.requireCurrentTenantCreationActor(true);
        String code = validateSystemPresetVersionCode(presetVersionCode);
        var source = lockPublishedSystemPreset(year, code);
        if (!actor.userId().equals(creationAuthorization.requireCurrentTenantCreationActor(true).userId())) {
            throw new TenantLifecycleFenceException("系统预置科目受理主体已变化");
        }
        return source.plan();
    }

    /** 在01补初始化受理事务按本企准则和建账财政年度冻结04已发布原版。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public SubjectInitializationPlan captureManualInitializationPlan(SubjectInitializationScope scope,
        AccountingStandard standard, int fiscalYear) {
        if (standard == null) throw new TenantLifecycleFenceException("本企建账准则不可核");
        requireEmptyManualInitializationTarget(scope, fiscalYear);
        String versionCode = initializationPresetCode(standard, fiscalYear, null);
        return lockManualInitializationPreset(scope, fiscalYear, versionCode).plan();
    }

    /** 与01手工初始化结果同事务提交，只采用受理时见到的正式发布内容。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse initializeTenantForManual(SubjectInitializationScope scope,
        SubjectInitializationPlan plan) {
        if (plan == null) throw new TenantLifecycleFenceException("补初始化科目冻结来源缺失");
        requireEmptyManualInitializationTarget(scope, plan.year());
        var current = lockManualInitializationPreset(scope, plan.year(), plan.versionCode());
        if (!plan.equals(current.plan())) {
            throw new BusinessException(409104, "系统预置科目来源与补初始化受理时不一致", HttpStatus.CONFLICT);
        }
        return writeInitializedPreset(scope, scope.getTenantCode(), current);
    }

    /** 在01的排他事务内读取报表可复用的本企启用科目树。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse readManualInitializationTree(SubjectInitializationScope scope, int fiscalYear) {
        if (scope == null) throw new TenantLifecycleFenceException("补初始化科目父作用域无效");
        scope.requireManualInitializationYear(fiscalYear);
        String tenantCode = scope.getTenantCode();
        List<AccountingSubjectVersionConfig> versions;
        try {
            versions = repository.findVersions(scope, fiscalYear);
        } catch (IllegalStateException invalid) {
            throw new TenantLifecycleFenceException("建账年度科目版本关系不可核", invalid);
        }
        var subjects = repository.findByTenantAndYear(scope, fiscalYear);
        if (versions.isEmpty() && subjects.isEmpty()) {
            return new AccountingSubjectTreeResponse(tenantCode, fiscalYear, "", List.of());
        }
        // 已有树可供后续组件读取。现有对象不能凭查到记录就补记成此次初始化成果。
        var active = versions.stream().filter(version -> VERSION_ENABLED.equals(version.status())).toList();
        var knownCodes = versions.stream().map(AccountingSubjectVersionConfig::versionCode)
            .collect(java.util.stream.Collectors.toSet());
        if (active.size() != 1 || !ACTIVE.equals(active.getFirst().lifecycleStatus())
            || subjects.stream().anyMatch(subject -> !knownCodes.contains(subject.versionCode()))) {
            throw new TenantLifecycleFenceException("建账年度科目与唯一启用版本关系不可核");
        }
        var version = active.getFirst();
        var selected = subjects.stream().filter(subject -> version.versionCode().equals(subject.versionCode())).toList();
        if (selected.isEmpty()) throw new TenantLifecycleFenceException("建账年度启用科目版本缺少科目");
        try {
            requireEnterpriseVersionTree(tenantCode, version, selected, "建账年度启用科目版本缺少科目");
        } catch (BusinessException invalid) {
            throw new TenantLifecycleFenceException("建账年度启用科目身份不可核", invalid);
        }
        return new AccountingSubjectTreeResponse(tenantCode, fiscalYear, version.versionCode(),
            selected.stream().map(AccountingSubjectRecord::toResponse).toList());
    }

    private void requireEmptyManualInitializationTarget(SubjectInitializationScope scope, int fiscalYear) {
        if (!readManualInitializationTree(scope, fiscalYear).subjects().isEmpty()) {
            throw new BusinessException(409104, "建账年度已有科目及启用版本，不能重复初始化", HttpStatus.CONFLICT);
        }
    }

    private LockedSystemPreset lockManualInitializationPreset(SubjectInitializationScope scope, int year,
        String versionCode) {
        // 01已取得本企生命周期锁。按原锁序锁读发布版本及正文，避免受理和写入之间偷换来源。
        lockSystem();
        var preset = requirePublishedInitializationPreset(repository.lockSystemPresetCandidates(scope, year), versionCode);
        var subjects = repository.findSystemPresetSubjects(scope, year, versionCode);
        return new LockedSystemPreset(initializationPlan(preset, subjects), subjects);
    }

    public record PlatformTrialSubject(String subjectCode, String category, String direction) {}

    public record PlatformTrialSubjectSource(SubjectInitializationPlan version, List<PlatformTrialSubject> subjects,
        Map<String, String> parentBySubjectCode) {}

    /** 首批平台结转规则只读本准则已经发布的公共科目，不使用企业科目及其内部数值身份。 */
    @Transactional(propagation = Propagation.MANDATORY, isolation = Isolation.READ_COMMITTED)
    public PlatformTrialSubjectSource readForPlatformRuleTrial(AccountingStandard standard, int year, String versionCode) {
        var actor = creationAuthorization.requireCurrentVoucherPresetActor();
        if (standard == null || year < 1 || year > 9999 || versionCode == null || versionCode.isBlank()) {
            throw new IllegalArgumentException("平台规则试算须指定公共科目准则、年度和确切版本");
        }
        // 复用04给01首版方案确定的准则选版。版本码还须命中已发布原行和完整目录。
        String code = initializationPresetCode(standard, year, versionCode);
        if (!versionCode.equals(code)) throw new IllegalArgumentException("平台规则试算的科目版本码须原样提交");
        var source = lockPublishedSystemPreset(year, code);
        if (!actor.userId().equals(creationAuthorization.requireCurrentVoucherPresetActor().userId())) {
            throw new TenantLifecycleFenceException("平台试算的科目读取主体已变化");
        }
        var visible = source.subjects().stream().filter(subject -> subject.enabled() && subject.leaf())
            .map(subject -> new PlatformTrialSubject(subject.subjectCode(), subject.category(), subject.direction()))
            .toList();
        var parentBySubjectCode = source.subjects().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
            AccountingSubjectRecord::subjectCode, AccountingSubjectRecord::parentCode));
        return new PlatformTrialSubjectSource(source.plan(), visible, parentBySubjectCode);
    }

    private record LockedSystemPreset(SubjectInitializationPlan plan, List<AccountingSubjectRecord> subjects) {}

    private LockedSystemPreset lockPublishedSystemPreset(int year, String code) {
        var environment = initializationSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment.getDataSource() != primaryDataSource
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || !(TransactionSynchronizationManager.getResource(primaryDataSource) instanceof ConnectionHolder holder)
            || holder.getConnection() != initializationSessions.getConnection()) {
            throw new TenantLifecycleFenceException("系统预置科目读取未绑定当前主事务连接");
        }
        // 发布状态和科目正文在同一连接锁读，来源摘要才能对应本次事务实际使用的目录。
        var mapper = initializationSessions.getMapper(SubjectInitializationSourceMapper.class);
        var versions = mapper.lockVersion(year, code).stream()
            .map(row -> row.toConfig(SYSTEM_TENANT_CODE, year)).toList();
        var preset = requirePublishedInitializationPreset(versions, code);
        var subjects = mapper.lockSubjects(year, code).stream()
            .map(row -> JdbcAccountingSubjectRepository.record(SYSTEM_TENANT_CODE, row, subjectJson)).toList();
        return new LockedSystemPreset(initializationPlan(preset, subjects), subjects);
    }

    /**
     * 企业创建事务的受控初始化入口。创建事务尚未落生命周期围栏，不能走普通
     * {@link #initializeTenant(String, int, String)} 的企业状态守卫，但仍须在已绑定
     * 的创建能力和真实事务内取得同编码 JVM 锁，再按 tenant -> system 顺序初始化。
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public AccountingSubjectTreeResponse initializeTenantForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        int year,
        String presetVersionCode
    ) {
        TenantService.ProvisioningContext.requireForMapper(provisioningContext);
        String frozenPreset = provisioningContext.getFrozenSubjectPresetVersionCode();
        if (year != provisioningContext.getFrozenBusinessYear()
            || (presetVersionCode != null && !presetVersionCode.isBlank() && !presetVersionCode.trim().equals(frozenPreset))) {
            throw new TenantLifecycleFenceException("科目初始化年度或预置版本与企业创建预留不一致");
        }
        String tenantCode = provisioningContext.tenantCode();
        transactionWriteLock.lock(tenantCode);
        lockSystem();
        return initializeTenantForProvisioningContents(provisioningContext, year, validateSystemPresetVersionCode(frozenPreset));
    }

    private AccountingSubjectTreeResponse initializeTenantForProvisioningContents(
        TenantService.ProvisioningContext context, int year, String presetVersionCode) {
        String tenantCode = context.tenantCode();
        if (!repository.findVersions(context, year).isEmpty()
            || !repository.findByTenantAndYear(context, year).isEmpty()) {
            throw new TenantLifecycleFenceException("企业创建初始化目标已有科目数据");
        }

        var frozen = context.getFrozenSubjectInitializationPlan();
        var preset = requirePublishedInitializationPreset(repository.lockSystemPresetCandidates(context, year),
            presetVersionCode);
        List<AccountingSubjectRecord> sourceSubjects = repository.findSystemPresetSubjects(
            context, year, preset.versionCode());
        if (!frozen.equals(initializationPlan(preset, sourceSubjects))) {
            throw new BusinessException(409104, "系统预置科目来源与企业创建预留不一致", HttpStatus.CONFLICT);
        }

        String targetVersionCode = unusedInitializationVersionCode(tenantCode, year,
            repository.findOccupiedVersionCodes(context, year));
        Instant initializedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        AccountingSubjectVersionConfig targetVersion = new AccountingSubjectVersionConfig(
            tenantCode, year, targetVersionCode, VERSION_ENABLED, String.valueOf(year), true, initializedAt, ACTIVE);
        List<AccountingSubjectRecord> subjects = sourceSubjects.stream()
            .map(subject -> subject.copyToTenantVersion(tenantCode, year, targetVersionCode)
                .withTemplateProvenance(subject.subjectCode(), preset.versionCode(), initializedAt,
                    context.getCreatedByUserId()))
            .toList();
        repository.saveVersion(context, targetVersion);
        repository.saveAll(context, subjects);
        var storedVersions = repository.findVersions(context, year);
        var byCode = Comparator.comparing(AccountingSubjectRecord::subjectCode);
        var storedSubjects = repository.findByTenantAndYear(context, year).stream().sorted(byCode).toList();
        if (!storedVersions.equals(List.of(targetVersion)) || !storedSubjects.equals(subjects.stream().sorted(byCode).toList())) {
            throw new TenantLifecycleFenceException("企业创建科目年度关系或来源科目写入读回不一致");
        }
        storedSubjects.forEach(subject -> recordChange(context, subject, "初始化",
            "由系统预置科目版本 " + preset.versionCode() + " 生成企业年度科目", "系统初始化"));
        String sourceSnapshot = versionCopySnapshot(targetVersion, preset.year(), preset.versionCode(),
            storedSubjects, frozen.sourceRevision());
        repository.saveYearEvent(context, new AccountingSubjectYearEventRow(0, year, targetVersionCode,
            "启用", initializedAt.toString(), sourceSnapshot, String.valueOf(context.getCreatedByUserId()),
            "企业初始化启用科目版本", null));
        return new AccountingSubjectTreeResponse(tenantCode, year, targetVersionCode,
            storedSubjects.stream().map(subject -> AccountingSubjectResponse.fromView(subject, null)).toList());
    }

    private static AccountingSubjectVersionConfig requirePublishedInitializationPreset(
        List<AccountingSubjectVersionConfig> candidates, String versionCode) {
        var matches = candidates.stream().filter(config -> versionCode.equals(config.versionCode())).toList();
        if (matches.isEmpty()) throw new BusinessException(2026, "系统预置科目版本不存在", HttpStatus.NOT_FOUND);
        if (matches.size() != 1) throw new TenantLifecycleFenceException("系统预置科目版本身份不唯一");
        var preset = matches.getFirst();
        if (!SYSTEM_PRESET_PUBLISHED.equals(preset.status())) {
            throw new BusinessException(2034, "系统预置科目版本未发布，不能用于企业初始化", HttpStatus.BAD_REQUEST);
        }
        return preset;
    }

    private SubjectInitializationPlan initializationPlan(AccountingSubjectVersionConfig preset,
        List<AccountingSubjectRecord> subjects) {
        if (subjects.isEmpty()) throw new BusinessException(2026, "系统预置科目版本没有科目数据", HttpStatus.BAD_REQUEST);
        requirePresetTree(preset.year(), preset.versionCode(), subjects);
        if (SystemSubjectFixedDefinition.isRegistered(preset.year(), preset.versionCode())) {
            if (!Integer.toString(preset.year()).equals(preset.effectiveYears())) throw SystemSubjectFixedDefinition.conflict();
            SystemSubjectFixedDefinition.read(preset.year(), preset.versionCode(), null).requireExactRecords(subjects);
        }
        return new SubjectInitializationPlan(preset.year(), preset.versionCode(), copySourceRevision(preset, subjects));
    }

    private AccountingSubjectTreeResponse initializeTenantContents(SubjectInitializationScope scope,
        String tenantCode, int year) {
        List<AccountingSubjectRecord> currentSubjects = repository.findByTenantAndYear(scope, year);
        List<AccountingSubjectVersionConfig> currentVersions = repository.findVersions(scope, year);
        requireInitializationRelations(tenantCode, year, currentVersions, currentSubjects);
        if (!currentSubjects.isEmpty()) {
            return initializationTree(tenantCode, year, currentVersions, currentSubjects);
        }
        if (!currentVersions.isEmpty()) {
            return currentVersions.stream().anyMatch(config -> VERSION_ENABLED.equals(config.status()))
                ? initializationTree(tenantCode, year, currentVersions, currentSubjects)
                : new AccountingSubjectTreeResponse(tenantCode, year, "", List.of());
        }

        List<AccountingSubjectRecord> previousYearSubjects = year <= 1
            ? List.of() : repository.findByTenantAndYear(scope, year - 1);
        if (!previousYearSubjects.isEmpty()) {
            return reusePreviousYearVersion(scope, tenantCode, year, previousYearSubjects);
        }
        if (repository.hasVersionsBefore(scope, year)) {
            return new AccountingSubjectTreeResponse(tenantCode, year, "", List.of());
        }

        throw new BusinessException(2034, "请从企业管理的补初始化入口完成首次初始化，一并补齐科目等必选项目",
            HttpStatus.CONFLICT);
    }

    private AccountingSubjectTreeResponse writeInitializedPreset(SubjectInitializationScope scope, String tenantCode,
        LockedSystemPreset source) {
        var plan = source.plan();
        int year = plan.year();
        String targetVersionCode = unusedInitializationVersionCode(tenantCode, year,
            repository.findOccupiedVersionCodes(scope, year));
        Instant initializedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var targetVersion = new AccountingSubjectVersionConfig(tenantCode, year, targetVersionCode,
            VERSION_ENABLED, String.valueOf(year), true, initializedAt, ACTIVE);
        repository.saveVersion(scope, targetVersion);
        List<AccountingSubjectRecord> subjects = source.subjects().stream()
            .map(subject -> subject.copyToTenantVersion(tenantCode, year, targetVersionCode)
                .withTemplateProvenance(subject.subjectCode(), plan.versionCode(), initializedAt,
                    scope.getActorUserId()))
            .toList();
        repository.saveAll(scope, subjects);
        var byCode = Comparator.comparing(AccountingSubjectRecord::subjectCode);
        var written = repository.findByTenantAndYear(scope, year).stream().sorted(byCode).toList();
        if (!repository.findVersions(scope, year).contains(targetVersion)
            || !written.equals(subjects.stream().sorted(byCode).toList())) throw invalidVersionWrite();
        written.forEach(subject -> recordChange(scope, subject, "初始化",
            "由系统预置科目版本 " + plan.versionCode() + " 生成企业年度科目", "系统初始化"));
        repository.saveYearEvent(scope, new AccountingSubjectYearEventRow(0, year, targetVersionCode, "启用",
            initializedAt.toString(), versionCopySnapshot(targetVersion, year, plan.versionCode(), written, plan.sourceRevision()),
            Long.toString(scope.getActorUserId()),
            "初始化启用系统预置科目版本", null));
        return new AccountingSubjectTreeResponse(tenantCode, year, targetVersionCode,
            written.stream().map(AccountingSubjectRecord::toResponse).toList());
    }

    private AccountingSubjectTreeResponse reusePreviousYearVersion(SubjectInitializationScope scope,
        String tenantCode, int year, List<AccountingSubjectRecord> previousYearSubjects) {
        List<AccountingSubjectVersionConfig> activePreviousVersions = repository.findVersions(scope, year - 1).stream()
            .filter(config -> VERSION_ENABLED.equals(config.status())).toList();
        if (activePreviousVersions.size() > 1) {
            throw new TenantLifecycleFenceException("上一年度存在多个启用科目版本");
        }
        if (activePreviousVersions.isEmpty() || !activePreviousVersions.getFirst().autoReuse()) {
            return new AccountingSubjectTreeResponse(tenantCode, year, "", List.of());
        }
        AccountingSubjectVersionConfig previous = activePreviousVersions.getFirst();
        if (!ACTIVE.equals(previous.lifecycleStatus())) {
            throw new BusinessException(409104, "上一年度科目版本的全局状态不允许续用", HttpStatus.CONFLICT);
        }
        String reusedVersionCode = previous.versionCode();
        var sourceSubjects = previousYearSubjects.stream()
            .filter(subject -> reusedVersionCode.equals(subject.versionCode())).toList();
        requireEnterpriseVersionTree(tenantCode, previous, sourceSubjects, "上一年度启用科目版本没有可续用科目");
        if (!annualBusinessSourcesConfirmNoReferences()) {
            return new AccountingSubjectTreeResponse(tenantCode, year, "", List.of());
        }
        if (businessAuditWriter == null) throw new TenantLifecycleFenceException("科目年度续用审计依赖不可用");
        var audit = businessAuditWriter.begin(tableRoutes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("04", "科目版本自动续用", "科目年度版本",
                year + "/" + reusedVersionCode, "沿用上一年度科目版本"));
        String sourceRevision = copySourceRevision(previous, sourceSubjects);
        List<AccountingSubjectRecord> reusedSubjects = sourceSubjects.stream()
            .map(subject -> copyForYear(subject, year)).toList();
        Instant linkedAt = Instant.now();
        var expectedVersion = new AccountingSubjectVersionConfig(tenantCode, year, reusedVersionCode,
            VERSION_ENABLED, effectiveYears(tenantCode, year, reusedVersionCode), previous.autoReuse(), linkedAt, ACTIVE);
        repository.saveVersion(scope, expectedVersion);
        repository.saveAll(scope, reusedSubjects);
        var byCode = Comparator.comparing(AccountingSubjectRecord::subjectCode);
        var written = repository.findByTenantAndYear(scope, year).stream().sorted(byCode).toList();
        if (!repository.findVersions(scope, year).equals(List.of(expectedVersion))
            || !written.equals(reusedSubjects.stream().sorted(byCode).toList())) throw invalidVersionWrite();
        written.forEach(subject -> recordChange(scope, subject, "年度续用",
            "新年度自动沿用上一年度科目版本", "自动续用"));
        repository.saveYearEvent(scope, new AccountingSubjectYearEventRow(0, year, reusedVersionCode,
            "启用", linkedAt.toString(), null, Long.toString(scope.getActorUserId()),
            "新年度自动沿用上一年度科目版本", null));
        audit.appendSuccess("{}", versionCopySnapshot(expectedVersion, previous.year(), reusedVersionCode, written, sourceRevision));
        return new AccountingSubjectTreeResponse(tenantCode, year, reusedVersionCode,
            written.stream().map(AccountingSubjectRecord::toResponse).toList());
    }

    private static void requireInitializationRelations(String tenantCode, int year,
        List<AccountingSubjectVersionConfig> versions, List<AccountingSubjectRecord> subjects) {
        var codes = new HashSet<String>();
        for (var version : versions) {
            if (!tenantCode.equals(version.tenantCode()) || year != version.year() || !codes.add(version.versionCode())) {
                throw new TenantLifecycleFenceException("会计年度科目版本关系不一致");
            }
        }
        if (subjects.stream().anyMatch(subject -> !tenantCode.equals(subject.tenantCode())
            || year != subject.year() || !codes.contains(subject.versionCode()))) {
            throw new TenantLifecycleFenceException("会计年度已有科目但缺少可信年度版本关系");
        }
    }

    private AccountingSubjectTreeResponse initializationTree(String tenantCode, int year,
        List<AccountingSubjectVersionConfig> versions, List<AccountingSubjectRecord> subjects) {
        var active = versions.stream().filter(version -> VERSION_ENABLED.equals(version.status())).toList();
        if (active.isEmpty()) {
            throw new BusinessException(2026, "当前年度尚未启用科目版本", HttpStatus.NOT_FOUND);
        }
        if (active.size() != 1 || !ACTIVE.equals(active.getFirst().lifecycleStatus())) {
            throw new BusinessException(409104, "当前年度科目版本的状态或启用关系不一致", HttpStatus.CONFLICT);
        }
        var version = active.getFirst();
        var rows = subjects.stream().filter(subject -> version.versionCode().equals(subject.versionCode())).toList();
        requireEnterpriseVersionTree(tenantCode, version, rows, "当前年度启用科目版本缺少科目");
        return new AccountingSubjectTreeResponse(tenantCode, year, version.versionCode(),
            rows.stream().map(AccountingSubjectRecord::toResponse).toList());
    }

    /** 服务间现有业务调用继续沿用内部解析；控制器使用显式版本重载执行受权读取。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse tree(String tenantCode, int year) {
        return tree(tenantCode, year, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse tree(String tenantCode, int year, String versionCode) {
        AccountingSubjectRepository.SubjectViewRead read = repository.readSubjectView(tenantCode, year, versionCode,
            SubjectViewAction.TREE);
        String selectedVersionCode = resolveSubjectViewVersionCode(read, versionCode, true);
        List<AccountingSubjectResponse> subjects = read.subjects().stream()
            .map(subject -> AccountingSubjectResponse.fromView(subject, read.auxiliaryRules().get(subject.subjectCode())))
            .toList();
        return new AccountingSubjectTreeResponse(tenantCode, year, selectedVersionCode, subjects, read.versionRelation());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse treeForAssetBusiness(AssetBusinessScope scope, int year) {
        if (scope == null) throw new TenantLifecycleFenceException("资产科目读取必须使用当前资产操作范围");
        String tenantCode = scope.getTenantCode();
        lockTenant(tenantCode);
        AccountingSubjectRepository.CurrentBusinessSubjects read = repository.readAssetBusinessSubjects(scope, year);
        String versionCode = read.versionCode() == null ? "" : read.versionCode();
        List<AccountingSubjectResponse> subjects = read.subjects().stream()
            .map(AccountingSubjectRecord::toResponse)
            .toList();
        return new AccountingSubjectTreeResponse(tenantCode, year, versionCode, subjects);
    }

    /**
     * 企业创建事务中的受控只读科目树入口。创建事务尚未落生命周期围栏，
     * 因此只能凭当前事务绑定的创建能力校验，并且不得通过普通 tree() 入口
     * 触发默认版本写入。
     */
    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse treeForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        int year
    ) {
        if (provisioningContext == null) {
            throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
        }
        String tenantCode = provisioningContext.tenantCode();
        transactionWriteLock.lock(tenantCode);
        lockSystem();
        List<AccountingSubjectVersionConfig> versions = repository.findVersions(provisioningContext, year);
        String selectedVersionCode = resolveVersionCodeForRead(tenantCode, year, null, versions);
        List<AccountingSubjectResponse> subjects = repository.findByTenantAndYear(provisioningContext, year)
            .stream()
            .filter(subject -> subject.versionCode().equals(selectedVersionCode))
            .map(AccountingSubjectRecord::toResponse)
            .toList();
        return new AccountingSubjectTreeResponse(tenantCode, year, selectedVersionCode, subjects);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse find(String tenantCode, int year, String subjectCode) {
        return find(tenantCode, year, null, subjectCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse find(String tenantCode, int year, String versionCode, String subjectCode) {
        AccountingSubjectRepository.SubjectViewRead read = repository.readSubjectView(tenantCode, year, versionCode,
            SubjectViewAction.TREE);
        String selectedVersionCode = resolveSubjectViewVersionCode(read, versionCode, false);
        var subject = findSubjectViewRecord(read, selectedVersionCode, subjectCode);
        return AccountingSubjectResponse.fromView(subject, read.auxiliaryRules().get(subject.subjectCode()));
    }

    /** 业务调用必须沿用已验证年度上下文，不重新解析当前启用科目版本。 */
    public AccountingSubjectResponse findBusinessSubject(AccountingBusinessReadScope scope, String subjectCode) {
        return repository.findBusinessSubject(scope, subjectCode)
            .map(AccountingSubjectRecord::toResponse)
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse findForFundBusiness(FundBusinessScope scope, int year, String subjectCode) {
        if (scope == null) throw new TenantLifecycleFenceException("资金科目读取必须使用当前资金操作范围");
        lockTenant(scope.getTenantCode());
        return repository.findFundBusinessSubject(scope, year, subjectCode)
            .map(AccountingSubjectRecord::toResponse)
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse findForFundBusiness(FundBusinessScope scope, int year, long subjectId) {
        if (scope == null) throw new TenantLifecycleFenceException("资金科目读取必须使用当前资金操作范围");
        if (year <= 0 || subjectId <= 0) throw new IllegalArgumentException("科目读取范围无效");
        lockTenant(scope.getTenantCode());
        return repository.findFundBusinessSubjectById(scope, year, subjectId)
            .map(AccountingSubjectRecord::toResponse)
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
    }

    /** 业务调用读取与年度上下文绑定的完整科目版本。 */
    public List<AccountingSubjectResponse> findBusinessSubjects(AccountingBusinessReadScope scope) {
        return repository.findBusinessSubjects(scope).stream()
            .map(AccountingSubjectRecord::toResponse)
            .toList();
    }

    public enum JournalAccountKind { CASH, BANK }

    public record JournalSubjects(List<AccountingSubjectResponse> subjects, Map<String, JournalAccountKind> kinds) { }

    /** 现金、银行资格来自已核初始模板和原版本的真实父链。 */
    public JournalSubjects journalSubjects(AccountingBusinessReadScope scope) {
        var subjects = repository.findBusinessSubjects(scope);
        Map<String, AccountingSubjectRecord> byCode;
        try {
            byCode = requireVersionTree(scope.getTenantCode(), scope.getYear(), scope.getVersionCode(), subjects, false);
        } catch (TenantLifecycleFenceException invalidTree) {
            throw journalSubjectSourceMissing();
        }
        var roots = new EnumMap<JournalAccountKind, String>(JournalAccountKind.class);
        for (var subject : byCode.values()) {
            if (subject.parentCode() != null && !subject.parentCode().isBlank()) continue;
            JournalAccountKind kind = "1001".equals(subject.sourceTemplateCode()) ? JournalAccountKind.CASH
                : "1002".equals(subject.sourceTemplateCode()) ? JournalAccountKind.BANK : null;
            if (kind == null) continue;
            subject.requireIdentityForInheritance();
            if (subject.level() != 1 || subject.sourceTemplateVersion() == null || subject.sourceTemplateVersion().isBlank()
                || subject.generatedAtUtc() == null || subject.generatedByUserId() == null || subject.generatedByUserId() <= 0
                || roots.putIfAbsent(kind, subject.subjectCode()) != null) throw journalSubjectSourceMissing();
        }
        if (roots.size() != JournalAccountKind.values().length) throw journalSubjectSourceMissing();
        var kinds = new LinkedHashMap<String, JournalAccountKind>();
        for (var subject : byCode.values()) {
            var root = subject;
            // 上方已核实每一级的编码和父级。沿原关系定位现金或银行根科目。
            while (root.level() > 1) {
                root = byCode.get(root.parentCode());
            }
            for (var entry : roots.entrySet()) {
                if (!entry.getValue().equals(root.subjectCode())) continue;
                subject.requireIdentityForInheritance();
                kinds.put(subject.subjectCode(), entry.getKey());
            }
        }
        return new JournalSubjects(byCode.values().stream().map(AccountingSubjectRecord::toResponse).toList(), Map.copyOf(kinds));
    }

    private static BusinessException journalSubjectSourceMissing() {
        return new BusinessException(409104, "日记账现金银行科目来源无法核实", HttpStatus.CONFLICT);
    }

    /** Loads a persisted historical version through the same trusted business scope. */
    public List<AccountingSubjectResponse> findBusinessSubjects(AccountingBusinessReadScope scope, String versionCode) {
        return repository.findBusinessSubjects(scope, versionCode).stream()
            .map(AccountingSubjectRecord::toResponse)
            .toList();
    }

    public List<AccountingSubjectResponse> findExternalBusinessSubjects(ExternalAccountingBusinessReadScope scope) {
        return repository.findExternalBusinessSubjects(scope).stream()
            .map(AccountingSubjectRecord::toResponse)
            .toList();
    }

    public List<AccountingSubjectResponse> findReportBusinessSubjects(ReportReadScope scope, int year) {
        return reportBusinessSubjects(scope, year).subjects();
    }

    public List<AccountingSubjectResponse> findReportBusinessSubjects(ReportWriteScope scope, int year) {
        return reportBusinessSubjects(scope, year).subjects();
    }

    public ReportBusinessSubjects reportBusinessSubjects(ReportReadScope scope, int year) {
        AccountingSubjectRepository.CurrentBusinessSubjects current = repository.readReportBusinessSubjects(scope, year);
        return new ReportBusinessSubjects(current.versionCode(), current.subjects().stream()
            .map(AccountingSubjectRecord::toResponse).toList());
    }

    public ReportBusinessSubjects reportBusinessSubjects(ReportWriteScope scope, int year) {
        AccountingSubjectRepository.CurrentBusinessSubjects current = repository.readReportBusinessSubjects(scope, year);
        return new ReportBusinessSubjects(current.versionCode(), current.subjects().stream()
            .map(AccountingSubjectRecord::toResponse).toList());
    }

    public List<AccountingSubjectResponse> findReportSubjects(ReportReadScope scope, int year, String versionCode) {
        return repository.findReportSubjects(scope, year, versionCode).stream()
            .map(AccountingSubjectRecord::toResponse).toList();
    }

    public List<AccountingSubjectResponse> findReportSubjects(ReportWriteScope scope, int year, String versionCode) {
        return repository.findReportSubjects(scope, year, versionCode).stream()
            .map(AccountingSubjectRecord::toResponse).toList();
    }

    public int markBusinessSubjectUsed(AccountingBusinessReadScope readScope,
        AccountingBusinessWriteScope writeScope, String subjectCode, String usage) {
        return repository.markBusinessSubjectUsed(readScope, writeScope, subjectCode, usage);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int markUsedForAssetBusiness(AssetBusinessScope scope, int year, String subjectCode, String usage) {
        if (scope == null) throw new TenantLifecycleFenceException("资产科目引用必须使用当前资产操作范围");
        lockTenant(scope.getTenantCode());
        return repository.markAssetBusinessSubjectUsed(scope, year, subjectCode, usage);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int markUsedForFundBusiness(FundBusinessScope scope, int year, String subjectCode, String usage) {
        if (scope == null) throw new TenantLifecycleFenceException("资金科目引用必须使用当前资金操作范围");
        lockTenant(scope.getTenantCode());
        return repository.markFundBusinessSubjectUsed(scope, year, subjectCode, usage);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectVersionResponse> versions(String tenantCode, int year) {
        // 科目版本列表先复核当前企业查看权限，再进入租户锁和版本查询。
        permissions.requireCurrentHomeAction("subject:version_view", tenantCode);
        lockTenant(tenantCode);
        var summaries = repository.findVersionSummariesWithCounts(tenantCode, year);
        var changes = summaries.isEmpty() ? Map.<String, List<AccountingSubjectChangeRecord>>of()
            : repository.findVersionChanges(tenantCode, year).stream()
                .collect(java.util.stream.Collectors.groupingBy(AccountingSubjectChangeRecord::versionCode));
        var result = summaries.stream().map(summary -> versionResponse(summary.version(), summary.subjectCount(),
            changes.getOrDefault(summary.version().versionCode(), List.of())))
            .toList();
        permissions.requireCurrentHomeAction("subject:version_view", tenantCode);
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse copySource(String tenantCode, int year, String sourceVersionCode) {
        permissions.requireCurrentHomeAction("subject:version_view", tenantCode);
        lockTenant(tenantCode);
        var source = requireCopySource(repository.findVersionSummaries(tenantCode, year), sourceVersionCode);
        var rows = repository.findVersionSubjectsForSummary(tenantCode, year, source.versionCode());
        var response = versionResponse(source, rows.size(), repository.findVersionChanges(tenantCode, year))
            .withCopySourceRevision(copySourceRevision(source, rows));
        permissions.requireCurrentHomeAction("subject:version_view", tenantCode);
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse createVersion(String tenantCode, int year, String versionCode, boolean autoReuse) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.CREATE);
        try (scope) {
            String normalized = validateVersionCode(tenantCode, year, versionCode);
            if (repository.findVersionSummaries(scope, year).stream()
                .anyMatch(config -> config.versionCode().equals(normalized))) {
                throw new BusinessException(2025, "科目版本已存在", HttpStatus.CONFLICT);
            }
            var audit = beginVersionAudit(scope, "新增科目版本", normalized);
            var candidate = new AccountingSubjectVersionConfig(scope.getTenantCode(), year, normalized,
                VERSION_DISABLED, String.valueOf(year), autoReuse, Instant.now(), DRAFT);
            repository.saveVersion(scope, candidate);
            var written = requireWrittenVersion(scope, candidate);
            var response = versionResponse(scope, written);
            appendVersionAuditAtCommit(audit, "{}", versionAuditFacts(written).toString());
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse copyVersion(
        String tenantCode,
        int year,
        String sourceVersionCode,
        String targetVersionCode,
        boolean autoReuse
    ) {
        return copyVersion(tenantCode, year, sourceVersionCode, targetVersionCode, autoReuse, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse copyVersion(
        String tenantCode, int year, String sourceVersionCode, String targetVersionCode, boolean autoReuse,
        String expectedSourceRevision
    ) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.COPY);
        try (scope) {
            List<AccountingSubjectVersionConfig> versions = repository.findVersionSummaries(scope, year);
            var sourceVersion = requireCopySource(versions, sourceVersionCode);
            String source = sourceVersion.versionCode();
            String target = validateVersionCode(tenantCode, year, targetVersionCode);
            if (versions.stream().anyMatch(config -> config.versionCode().equals(target))) {
                throw new BusinessException(2025, "科目版本已存在", HttpStatus.CONFLICT);
            }
            List<AccountingSubjectRecord> sourceSubjects = repository.findVersionSubjects(scope, year, source);
            requireEnterpriseVersionTree(scope, sourceVersion, sourceSubjects, "来源科目版本没有科目数据");
            String sourceRevision = verifyCopySourceRevision(sourceVersion, sourceSubjects, expectedSourceRevision);
            var audit = beginVersionAudit(scope, "复制科目版本", target);
            var candidate = new AccountingSubjectVersionConfig(scope.getTenantCode(), year, target,
                VERSION_DISABLED, "", autoReuse, Instant.now(), DRAFT);
            repository.saveVersion(scope, candidate);
            List<AccountingSubjectRecord> copiedSubjects = sourceSubjects.stream()
                .map(subject -> subject.copyToVersion(target)).toList();
            repository.saveAll(scope, copiedSubjects);
            var written = requireWrittenVersion(scope, candidate);
            var writtenSubjects = requireCopiedSubjects(scope, written, copiedSubjects);
            writtenSubjects.forEach(subject -> recordChange(scope, subject, "复制版本",
                "从 " + source + " 复制形成新科目版本", "复制新建版本"));
            var response = versionResponse(scope, written);
            appendVersionAuditAtCommit(audit, "{}", versionCopySnapshot(written, year, source, writtenSubjects, sourceRevision));
            return response;
        }
    }

    private static AccountingSubjectVersionConfig requireCopySource(List<AccountingSubjectVersionConfig> versions, String code) {
        var matches = versions.stream().filter(config -> config.versionCode().equals(code)).toList();
        if (matches.isEmpty()) throw new BusinessException(2026, "来源科目版本不存在", HttpStatus.NOT_FOUND);
        if (matches.size() != 1) throw new BusinessException(2026, "来源科目年度版本关系不唯一", HttpStatus.CONFLICT);
        var source = matches.getFirst();
        requireMutableLifecycle(source);
        if (!mutableSubjectVersion(source)) {
            throw new BusinessException(409104, "当前来源科目版本状态不允许复制", HttpStatus.CONFLICT);
        }
        return source;
    }

    private static String copySourceRevision(AccountingSubjectVersionConfig source, List<AccountingSubjectRecord> subjects) {
        if (subjects.isEmpty()) throw new BusinessException(409104, "来源科目版本没有科目数据", HttpStatus.CONFLICT);
        return subjectSnapshotRevision(versionContentSnapshot(source, subjects));
    }

    private static ObjectNode versionContentSnapshot(AccountingSubjectVersionConfig source, List<AccountingSubjectRecord> subjects) {
        var snapshot = versionAuditFacts(source).put("tenantCode", source.tenantCode());
        var rows = snapshot.putArray("subjects");
        subjects.stream().sorted(Comparator.comparing(AccountingSubjectRecord::subjectCode)).forEach(subject -> {
            if (!SYSTEM_TENANT_CODE.equals(source.tenantCode())) subject.requireIdentityForInheritance();
            rows.add(subjectAuditFacts(subject).put("remark", subject.remark())
                .put("generatedAtUtc", Objects.toString(subject.generatedAtUtc(), null))
                .put("generatedByUserId", Objects.toString(subject.generatedByUserId(), null)));
        });
        return snapshot;
    }

    private static String subjectSnapshotRevision(ObjectNode snapshot) {
        return java.util.HexFormat.of().formatHex(sha256(snapshot.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private static String verifyCopySourceRevision(AccountingSubjectVersionConfig source,
        List<AccountingSubjectRecord> rows, String expected) {
        String actual = copySourceRevision(source, rows);
        if (expected != null && !expected.equals(actual)) {
            throw new BusinessException(409104, "来源科目版本已变化，请重新读取后确认复制", HttpStatus.CONFLICT);
        }
        return actual;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectVersionResponse> systemPresetVersions(int year) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置固定读取未接线");
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.VIEW)) {
            List<AccountingSubjectChangeRecord> changes = repository.findSystemPresetChanges(scope, year);
            return repository.findSystemPresetVersions(scope, year).stream()
                .map(config -> versionResponse(config,
                    Math.toIntExact(repository.countSystemPresetSubjects(scope, year, config.versionCode())), changes))
                .toList();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse systemPresetCopySource(int year, String sourceVersionCode) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置固定读取未接线");
        String code = validateSystemPresetVersionCode(sourceVersionCode);
        try (var scope = tableRoutes.currentSystemSubjectPreset(TenantTableRouteService.SystemSubjectPresetAction.VIEW)) {
            var source = requireSystemPresetSource(repository.findSystemPresetVersions(scope, year), code);
            if (!SYSTEM_PRESET_PUBLISHED.equals(source.status())
                && !SYSTEM_TENANT_CODE.equalsIgnoreCase(permissions.currentPrincipal().tenantCode())) {
                throw new BusinessException(2026, "系统预置科目版本不存在", HttpStatus.NOT_FOUND);
            }
            var rows = repository.findSystemPresetSubjects(scope, year, code);
            requirePresetTree(year, code, rows);
            return versionResponse(source, rows.size(), repository.findSystemPresetChanges(scope, year))
                .withCopySourceRevision(copySourceRevision(source, rows));
        }
    }

    private static AccountingSubjectVersionConfig requireSystemPresetSource(List<AccountingSubjectVersionConfig> versions,
        String code) {
        var matches = versions.stream().filter(version -> version.versionCode().equals(code)).toList();
        if (matches.isEmpty()) throw new BusinessException(2026, "系统预置科目版本不存在", HttpStatus.NOT_FOUND);
        if (matches.size() != 1) throw new TenantLifecycleFenceException("系统预置科目版本身份不唯一");
        var source = matches.getFirst();
        requireKnownPresetState(source);
        return source;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectTreeResponse systemPresetTree(int year, String versionCode) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置固定读取未接线");
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.VIEW)) {
            List<AccountingSubjectVersionConfig> versions = repository.findSystemPresetVersions(scope, year);
            String selectedVersionCode = resolveSystemPresetVersionCode(year, versionCode, versions);
            var selected = requireSystemPresetSource(versions, selectedVersionCode);
            boolean maintainableDraft = SYSTEM_PRESET_DRAFT.equals(selected.status()) && scope.canMaintainDraft();
            if (maintainableDraft) {
                // 共用发布与草稿写入的版本锁，使树和变更序号来自同一版本状态。
                selected = requireSystemPresetSource(
                    repository.lockSystemPresetVersionForStatusChange(scope, year, selectedVersionCode), selectedVersionCode);
                maintainableDraft = SYSTEM_PRESET_DRAFT.equals(selected.status());
            }
            var rows = repository.findSystemPresetSubjects(scope, year, selectedVersionCode);
            String revision = maintainableDraft && !rows.isEmpty()
                ? systemPresetContentRevision(selected, rows, repository.findSystemPresetChanges(scope, year))
                : null;
            return new AccountingSubjectTreeResponse(SYSTEM_TENANT_CODE, year, selectedVersionCode,
                rows.stream().map(AccountingSubjectRecord::toResponse).toList(), null, revision);
        }
    }

    private static String systemPresetContentRevision(AccountingSubjectVersionConfig version,
        List<AccountingSubjectRecord> rows, List<AccountingSubjectChangeRecord> changes) {
        return copySourceRevision(version, rows) + "." + latestSystemPresetChange(version, changes)
            .map(AccountingSubjectChangeRecord::changeId).orElse(0L);
    }

    private static Optional<AccountingSubjectChangeRecord> latestSystemPresetChange(AccountingSubjectVersionConfig version,
        List<AccountingSubjectChangeRecord> changes) {
        return changes.stream()
            .filter(change -> change.year() == version.year() && version.versionCode().equals(change.versionCode()))
            .max(Comparator.comparingLong(AccountingSubjectChangeRecord::changeId));
    }

    public enum SystemPresetDraftOperation { CREATE, EDIT, DISABLE }

    public record SystemPresetDraftChange(String expectedContentRevision, String changeReason, String subjectName,
        String parentCode, String category, String direction, String remark) {}

    /** 正式发布版只作为来源，维护操作须在同版锁内核对当前草稿及所见修订。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse changeSystemPresetDraft(int year, String versionCode,
        String subjectCode, SystemPresetDraftOperation operation, SystemPresetDraftChange request) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        if (year < 1 || year > 9999 || request.expectedContentRevision() == null
            || !request.expectedContentRevision().matches("[0-9a-f]{64}\\.[0-9]{1,19}")
            || request.changeReason() == null || request.changeReason().isBlank()
            || request.changeReason().codePointCount(0, request.changeReason().length()) > 1024) {
            throw new BusinessException(4002, "请输入有效的草稿修订和变更原因", HttpStatus.BAD_REQUEST);
        }
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置草稿写入未接线");
        String code = validateSystemPresetVersionCode(versionCode);
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.DRAFT_CONTENT)) {
            var version = requireSystemPresetSource(repository.lockSystemPresetVersionForStatusChange(scope, year, code), code);
            scope.checkCurrentAction();
            if (!SYSTEM_PRESET_DRAFT.equals(version.status())) {
                throw new BusinessException(409104, "科目模板草稿已变化，请重新读取", HttpStatus.CONFLICT);
            }
            var rows = repository.findSystemPresetSubjects(scope, year, code);
            requirePresetTree(year, code, rows);
            var changes = repository.findSystemPresetChanges(scope, year);
            String beforeRevision = systemPresetContentRevision(version, rows, changes);
            if (!beforeRevision.equals(request.expectedContentRevision())) {
                throw new BusinessException(409104, "科目模板草稿已变化，请重新读取", HttpStatus.CONFLICT);
            }
            var byCode = new LinkedHashMap<String, AccountingSubjectRecord>();
            for (var row : rows) byCode.put(row.subjectCode(), row);
            var before = byCode.get(subjectCode);
            AccountingSubjectRecord previousParent = null;
            AccountingSubjectRecord updatedParent = null;
            AccountingSubjectRecord after;
            String changeType;
            if (operation == SystemPresetDraftOperation.CREATE) {
                String parentCode = Objects.toString(request.parentCode(), "").trim();
                String category = validateCategory(request.category());
                String direction = validateDirection(request.direction());
                validateSubjectName(request.subjectName());
                previousParent = byCode.get(parentCode);
                if (!parentCode.isEmpty()) {
                    if (previousParent == null || !previousParent.enabled()
                        || previousParent.level() >= 4 || !category.equals(previousParent.category())) {
                        throw new BusinessException(4002, "上级科目须为本草稿内启用科目，且类别和级次须匹配", HttpStatus.BAD_REQUEST);
                    }
                    // 不在已经停用的祖先分支下增加可用科目。
                    for (var ancestor = previousParent; !ancestor.parentCode().isEmpty();) {
                        ancestor = byCode.get(ancestor.parentCode());
                        if (!ancestor.enabled()) {
                            throw new BusinessException(4002, "上级科目链包含已停用科目", HttpStatus.BAD_REQUEST);
                        }
                    }
                    if (previousParent.leaf()) updatedParent = previousParent.withLeaf(false);
                }
                String newCode = previousParent == null ? nextRootCode(byCode.keySet(), category)
                    : firstFreeChildCode(byCode.keySet(), parentCode);
                after = new AccountingSubjectRecord(SYSTEM_TENANT_CODE, year, code, newCode, parentCode,
                    request.subjectName().trim(), category, direction, previousParent == null ? 1 : previousParent.level() + 1,
                    true, "系统预置", true, validateSubjectRemark(request.remark()), Set.of());
                changeType = "新增科目";
            } else {
                if (before == null) throw new BusinessException(2026, "科目不存在", HttpStatus.NOT_FOUND);
                if (operation == SystemPresetDraftOperation.EDIT) {
                    validateSubjectName(request.subjectName());
                    after = before.withEditableFields(request.subjectName().trim(), validateSubjectRemark(request.remark()));
                    changeType = "编辑科目";
                } else {
                    if (before.enabled() && rows.stream().anyMatch(row -> row.enabled()
                        && subjectCode.equals(row.parentCode()))) {
                        throw new BusinessException(4002, "请先停用启用中的下级科目", HttpStatus.BAD_REQUEST);
                    }
                    after = before.withEnabled(false);
                    changeType = "停用科目";
                }
            }
            if (after.equals(before)) return versionResponse(version, rows.size(), changes).withContentRevision(beforeRevision);
            byCode.put(after.subjectCode(), after);
            if (updatedParent != null) byCode.put(updatedParent.subjectCode(), updatedParent);
            requirePresetTree(year, code, new ArrayList<>(byCode.values()));
            String reason = request.changeReason().trim();
            String operator = Long.toString(permissions.currentPrincipal().userId());
            var change = new AccountingSubjectMapper.SystemPresetCopyChange(year, code, after.subjectCode(), after.subjectName(),
                after.category(), after.level(), after.parentCode(), after.leaf(), after.enabled(), after.direction(),
                "未配置", changeType, changeType + " " + after.subjectCode(), operator, reason, Instant.now().toString());
            repository.writeSystemPresetDraftSubject(scope, after, updatedParent, before == null, change);
            var written = repository.findSystemPresetSubjects(scope, year, code);
            if (written.size() != byCode.size() || !Set.copyOf(written).equals(Set.copyOf(byCode.values()))) {
                throw new TenantLifecycleFenceException("系统科目预置草稿更新后读回与原命令不符");
            }
            var writtenChanges = repository.findSystemPresetChanges(scope, year);
            var writtenChange = latestSystemPresetChange(version, writtenChanges)
                .orElseThrow(() -> new TenantLifecycleFenceException("系统科目预置草稿变更历史未读回"));
            if (writtenChange.changeId() <= latestSystemPresetChange(version, changes)
                    .map(AccountingSubjectChangeRecord::changeId).orElse(0L)
                || !after.subjectCode().equals(writtenChange.subjectCode()) || !changeType.equals(writtenChange.changeType())
                || !operator.equals(writtenChange.operator()) || !reason.equals(writtenChange.changeReason())
                || !Instant.parse(change.effectiveAtIso()).equals(writtenChange.effectiveAt())) {
                throw new TenantLifecycleFenceException("系统科目预置草稿变更历史与原命令不符");
            }
            String newRevision = systemPresetContentRevision(version, written, writtenChanges);
            tableRoutes.appendSystemSubjectPresetAudit(scope, new SystemSubjectPresetAuditIntent(scope, version,
                before, after, updatedParent == null ? null : previousParent, updatedParent, reason, beforeRevision, newRevision));
            return versionResponse(version, written.size(), writtenChanges).withContentRevision(newRevision);
        }
    }

    public AccountingSubjectVersionResponse copySystemPresetDraftVersion(
        int year,
        String sourceVersionCode,
        String targetVersionCode
    ) {
        return copySystemPresetDraftVersion(year, sourceVersionCode, targetVersionCode, null);
    }

    public AccountingSubjectVersionResponse copySystemPresetDraftVersion(
        int year, String sourceVersionCode, String targetVersionCode, String expectedSourceRevision
    ) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        if (tableRoutes == null || subjectWriteTransaction == null) {
            throw new TenantLifecycleFenceException("系统科目预置固定写入未接线");
        }
        String source = validateSystemPresetVersionCode(sourceVersionCode);
        String target = validateSystemPresetVersionCode(targetVersionCode);
        for (int attempt = 1; ; attempt++) {
            var archiveSource = new SystemSubjectCopyArchiveSource(year, target);
            var archive = tableRoutes.prefetchSystemSubjectCopyArchive(archiveSource);
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return subjectWriteTransaction.execute(status -> {
                    if (!status.isNewTransaction()) {
                        throw new TenantLifecycleFenceException("系统科目预置复制需要独立写入事务");
                    }
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int status) {
                            completion.set(status);
                        }
                    });
                    return copySystemPresetDraftInTransaction(year, source, target, expectedSourceRevision, archive);
                });
            } catch (ArchiveSnapshotChanged changed) {
                if (attempt == 3 || completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK
                    || TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isSynchronizationActive()
                    || (subjectWriteTransaction.getTransactionManager() instanceof ResourceTransactionManager manager
                        && TransactionSynchronizationManager.hasResource(manager.getResourceFactory()))) {
                    throw changed;
                }
                tenantAccessPolicy.requireSystem("subject:system_template_manage");
            }
        }
    }

    private AccountingSubjectVersionResponse copySystemPresetDraftInTransaction(int year, String source,
        String target, String expectedSourceRevision, TenantTableRouteService.SystemSubjectCopyArchive archive) {
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT)) {
            List<AccountingSubjectVersionConfig> locked = repository.lockSystemPresetVersionForCopy(scope, year, source);
            var sourceConfig = requireSystemPresetSource(locked.stream().filter(config -> config.year() == year).toList(), source);
            if (repository.findSystemPresetVersions(scope, year).stream()
                .anyMatch(config -> config.versionCode().equals(target))) {
                throw new BusinessException(2025, "科目版本已存在", HttpStatus.CONFLICT);
            }
            List<AccountingSubjectRecord> sourceSubjects = repository.findSystemPresetSubjects(scope, year, source);
            if (sourceSubjects.isEmpty()) {
                throw new BusinessException(2026, "来源科目版本没有科目数据", HttpStatus.BAD_REQUEST);
            }
            requirePresetTree(year, source, sourceSubjects);
            String sourceRevision = verifyCopySourceRevision(sourceConfig, sourceSubjects, expectedSourceRevision);
            scope.requireSuccessfulCopyAudit(target);
            Instant createdAt = Instant.now();
            AccountingSubjectVersionConfig saved = repository.insertSystemPresetVersion(scope,
                new AccountingSubjectVersionConfig(SYSTEM_TENANT_CODE, year, target, SYSTEM_PRESET_DRAFT,
                    String.valueOf(year), true, createdAt));
            List<AccountingSubjectRecord> copiedSubjects = sourceSubjects.stream()
                .map(subject -> subject.copyToVersion(target)).toList();
            repository.insertSystemPresetSubjects(scope, copiedSubjects);
            copiedSubjects.forEach(subject -> recordSystemPresetChange(scope, subject, "复制预置版本",
                "从 " + sourceConfig.versionCode() + " 复制形成新的系统预置科目版本", "复制新建"));
            scope.verifyCopyResult();
            var response = versionResponse(saved, copiedSubjects.size(), repository.findSystemPresetChanges(scope, year));
            var intent = new SystemSubjectPresetAuditIntent(scope, sourceConfig, saved, sourceSubjects, copiedSubjects,
                sourceRevision);
            tableRoutes.appendSystemSubjectPresetCopyAudit(scope, intent, archive);
            return response;
        }
    }

    /** 平台预置复制在原业务事务开始前签出的精确目标身份。 */
    public static final class SystemSubjectCopyArchiveSource {
        private final AuditEventIdentity identity;
        private final Thread thread = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security =
            org.springframework.security.core.context.SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();

        private SystemSubjectCopyArchiveSource(int year, String target) {
            identity = new AuditEventIdentity("subject.system-preset.draft-copy.v1", year + "/" + target, null);
            requireCurrent();
        }

        public AuditEventIdentity identity() {
            requireCurrent();
            return identity;
        }

        public void requireCurrent() {
            if (thread != Thread.currentThread()
                || org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
                || !"system".equalsIgnoreCase(principal.tenantCode()) || !"system".equalsIgnoreCase(principal.homeTenantCode())
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("科目预置归档读取来源绑定已失效");
            }
        }
    }

    public List<FixedSystemPresetOption> listFixedSystemPresetDefinitions(int year) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        return SystemSubjectFixedDefinition.registered(year).stream().map(loaded -> {
            var definition = loaded.definition();
            requirePresetTree(year, definition.versionCode(), definition.records());
            return new FixedSystemPresetOption(year, definition.accountingStandard(), definition.versionCode(),
                loaded.sha256());
        }).toList();
    }

    public record FixedSystemPresetOption(int year, AccountingStandard accountingStandard, String versionCode,
        String initialDefinitionSha256) { }

    public AccountingSubjectVersionResponse publishFixedSystemPresetVersion(int year, String versionCode, String digest) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        if (tableRoutes == null || subjectWriteTransaction == null
            || TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new TenantLifecycleFenceException("固定科目树发布需要独立主库事务");
        }
        var definition = SystemSubjectFixedDefinition.forPublication(year, versionCode, digest);
        var subjects = definition.records();
        requirePresetTree(year, versionCode, subjects);
        var enabledCodes = subjects.stream().filter(AccountingSubjectRecord::enabled)
            .map(AccountingSubjectRecord::subjectCode).collect(java.util.stream.Collectors.toSet());
        if (!enabledCodes.containsAll(com.fms.report.SystemReportInitialDefinition.requiredSubjectCodes(
            AUDIT_JSON, definition.accountingStandard(), year))) throw SystemSubjectFixedDefinition.conflict();
        var plan = new FixedSystemPresetWrite(definition, digest, subjects);
        try {
            return publishFixedInTransaction(plan, true);
        } catch (TenantTableRouteService.SystemSubjectPresetScope.FixedTargetOccupied occupied) {
            return publishFixedInTransaction(plan, false);
        }
    }

    private AccountingSubjectVersionResponse publishFixedInTransaction(FixedSystemPresetWrite plan, boolean mayCreate) {
        return subjectWriteTransaction.execute(status -> {
            if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("固定科目树发布必须使用新主库事务");
            try (var scope = tableRoutes.currentSystemSubjectPreset(TenantTableRouteService.SystemSubjectPresetAction.FIXED_PUBLISH)) {
                var result = scope.publishFixed(plan, mayCreate);
                var version = result.version().toConfig(SYSTEM_TENANT_CODE, plan.year());
                var subjects = repository.findSystemPresetSubjects(scope, plan.year(), plan.versionCode());
                requirePresetTree(plan.year(), plan.versionCode(), subjects);
                plan.definition.requireExactRecords(subjects);
                var changes = repository.findSystemPresetChanges(scope, plan.year());
                String revision = copySourceRevision(version, subjects);
                if (result.created()) {
                    plan.requireHistory(changes, currentOperatorUserId());
                    tableRoutes.appendSystemSubjectPresetAudit(scope,
                        new SystemSubjectPresetAuditIntent(scope, plan, version, revision));
                }
                return versionResponse(version, subjects.size(), changes).withCopySourceRevision(revision);
            }
        });
    }

    /** 固定发布写入计划只由服务在核随版资源及正式引用后签出。 */
    public static final class FixedSystemPresetWrite {
        private final SystemSubjectFixedDefinition definition;
        private final String definitionDigest;
        private final List<AccountingSubjectRecord> subjects;
        private final Instant createdAt = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        private FixedSystemPresetWrite(SystemSubjectFixedDefinition definition, String digest,
            List<AccountingSubjectRecord> subjects) {
            this.definition = definition;
            this.definitionDigest = digest.toLowerCase(java.util.Locale.ROOT);
            this.subjects = List.copyOf(subjects);
        }

        public int year() { return definition.fiscalYear(); }
        public String versionCode() { return definition.versionCode(); }
        public int subjectCount() { return subjects.size(); }

        public AccountingSubjectVersionMapper.SystemPresetCopyVersion version() {
            return new AccountingSubjectVersionMapper.SystemPresetCopyVersion(year(), versionCode(),
                SYSTEM_PRESET_PUBLISHED, Integer.toString(year()), true, createdAt.toString());
        }

        public List<AccountingSubjectRow> rows() {
            return subjects.stream().map(subject -> {
                var row = new AccountingSubjectRow();
                row.setYear(year());
                row.setVersionCode(versionCode());
                row.setSubjectCode(subject.subjectCode());
                row.setParentCode(subject.parentCode());
                row.setSubjectName(subject.subjectName());
                row.setCategory(subject.category());
                row.setDirection(subject.direction());
                row.setLevel(subject.level());
                row.setEnabled(subject.enabled() ? 1 : 0);
                row.setSource(subject.source());
                row.setLeaf(subject.leaf() ? 1 : 0);
                row.setRemark(subject.remark());
                row.setUsedByJson("[]");
                return row;
            }).toList();
        }

        public List<AccountingSubjectMapper.SystemPresetCopyChange> changes(String actor) {
            return subjects.stream().map(subject -> new AccountingSubjectMapper.SystemPresetCopyChange(
                year(), versionCode(), subject.subjectCode(), subject.subjectName(), subject.category(), subject.level(),
                subject.parentCode(), subject.leaf(), subject.enabled(), subject.direction(), "未配置", "固定目录发布",
                "发布随版登记的完整平台科目树", actor, "平台固定科目树发布", createdAt.toString())).toList();
        }

        public void verifyReadback(AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow version,
            List<AccountingSubjectRow> rows, boolean created) {
            if (version == null || rows == null || version.year() != year() || !versionCode().equals(version.versionCode())
                || !SYSTEM_PRESET_PUBLISHED.equals(version.status())
                || !Integer.toString(year()).equals(version.effectiveYears()) || version.originalCreatedAtIso() == null
                || created && (!Integer.valueOf(1).equals(version.autoReuse())
                    || !createdAt.toString().equals(version.originalCreatedAtIso()))) {
                throw SystemSubjectFixedDefinition.conflict();
            }
            var actual = rows.stream().map(row -> {
                if (row == null || row.getYear() != year() || !versionCode().equals(row.getVersionCode())
                    || created && (!"系统预置".equals(row.getSource()) || !"[]".equals(row.getUsedByJson()))) {
                    throw SystemSubjectFixedDefinition.conflict();
                }
                return JdbcAccountingSubjectRepository.record(SYSTEM_TENANT_CODE, row, AUDIT_JSON);
            }).toList();
            definition.requireExactRecords(actual);
        }

        public BusinessException conflict() { return SystemSubjectFixedDefinition.conflict(); }

        private void requireHistory(List<AccountingSubjectChangeRecord> actual, String actor) {
            var versionHistory = actual.stream().filter(change -> versionCode().equals(change.versionCode())).toList();
            var expected = changes(actor);
            if (versionHistory.size() != expected.size()) throw SystemSubjectFixedDefinition.conflict();
            for (int index = 0; index < expected.size(); index++) {
                var wanted = expected.get(index);
                var read = versionHistory.get(index);
                if (read.changeId() <= 0 || read.year() != wanted.year() || !wanted.subjectCode().equals(read.subjectCode())
                    || !wanted.subjectName().equals(read.subjectName()) || !wanted.category().equals(read.category())
                    || wanted.level() != read.level() || !wanted.parentCode().equals(read.parentCode())
                    || wanted.leaf() != read.leaf() || wanted.enabled() != read.enabled()
                    || !wanted.direction().equals(read.direction()) || !wanted.auxiliaryRule().equals(read.auxiliaryRule())
                    || !wanted.changeType().equals(read.changeType()) || !wanted.changeSummary().equals(read.changeSummary())
                    || !wanted.operator().equals(read.operator()) || !wanted.changeReason().equals(read.changeReason())
                    || !createdAt.equals(read.effectiveAt())) throw SystemSubjectFixedDefinition.conflict();
            }
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse publishSystemPresetVersion(int year, String versionCode) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置状态更新未接线");
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.PUBLISH)) {
            AccountingSubjectVersionConfig current = repository.lockSystemPresetVersionForStatusChange(
                scope, year, versionCode).stream().findFirst()
                .orElseThrow(() -> new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND));
            requireKnownPresetState(current);
            List<AccountingSubjectRecord> subjects = repository.findSystemPresetSubjects(
                scope, year, current.versionCode());
            if (subjects.isEmpty()) {
                throw new BusinessException(2026, "科目版本没有科目数据，不能发布", HttpStatus.BAD_REQUEST);
            }
            requirePresetTree(year, current.versionCode(), subjects);
            if (SYSTEM_PRESET_PUBLISHED.equals(current.status())) {
                return versionResponse(current, subjects.size(), repository.findSystemPresetChanges(scope, year));
            }
            scope.requireSuccessfulAudit();
            if (repository.updateSystemPresetVersionStatus(scope, year, current.versionCode(), SYSTEM_PRESET_PUBLISHED) != 1) {
                throw new TenantLifecycleFenceException("系统科目预置版本状态未命中唯一记录");
            }
            return finishSystemPresetStatusAudit(scope, current, subjects);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse cancelPublishSystemPresetVersion(int year, String versionCode) {
        tenantAccessPolicy.requireSystem("subject:system_template_manage");
        if (tableRoutes == null) throw new TenantLifecycleFenceException("系统科目预置状态更新未接线");
        try (var scope = tableRoutes.currentSystemSubjectPreset(
                TenantTableRouteService.SystemSubjectPresetAction.CANCEL_PUBLISH)) {
            AccountingSubjectVersionConfig current = repository.lockSystemPresetVersionForStatusChange(
                scope, year, versionCode).stream().findFirst()
                .orElseThrow(() -> new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND));
            if (!SYSTEM_PRESET_PUBLISHED.equals(current.status())) {
                throw new BusinessException(2035, "只有已发布的系统预置科目版本可以取消发布", HttpStatus.BAD_REQUEST);
            }
            List<AccountingSubjectRecord> subjects = repository.findSystemPresetSubjects(
                scope, year, current.versionCode());
            scope.requireSuccessfulAudit();
            if (repository.updateSystemPresetVersionStatus(scope, year, current.versionCode(), SYSTEM_PRESET_CANCELED) != 1) {
                throw new TenantLifecycleFenceException("系统科目预置版本状态未命中唯一记录");
            }
            return finishSystemPresetStatusAudit(scope, current, subjects);
        }
    }

    private AccountingSubjectVersionResponse finishSystemPresetStatusAudit(
        TenantTableRouteService.SystemSubjectPresetScope scope, AccountingSubjectVersionConfig before,
        List<AccountingSubjectRecord> beforeSubjects) {
        int year = before.year();
        var writtenVersion = scope.getWrittenStatusVersion();
        var updated = writtenVersion.toConfig(SYSTEM_TENANT_CODE, year);
        var writtenSubjects = repository.findSystemPresetSubjects(scope, year, updated.versionCode());
        if (!beforeSubjects.equals(writtenSubjects)) {
            throw new TenantLifecycleFenceException("系统科目预置状态更新后的科目事实不一致");
        }
        var intent = new SystemSubjectPresetAuditIntent(scope, before, updated,
            scope.getLockedStatusVersion(), writtenVersion, writtenSubjects.size());
        var response = versionResponse(updated, writtenSubjects.size(), repository.findSystemPresetChanges(scope, year));
        tableRoutes.appendSystemSubjectPresetAudit(scope, intent);
        return response;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse copySystemPresetVersion(
        String tenantCode,
        int year,
        String presetVersionCode,
        String targetVersionCode,
        boolean autoReuse
    ) {
        return copySystemPresetVersion(tenantCode, year, presetVersionCode, targetVersionCode, autoReuse, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse copySystemPresetVersion(
        String tenantCode, int year, String presetVersionCode, String targetVersionCode, boolean autoReuse,
        String expectedSourceRevision
    ) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("企业复制系统科目预置固定路由未接线");
        BusinessWriteRoute route = tableRoutes.currentExclusiveWrite();
        if (tenantCode == null || !route.getTenantCode().equalsIgnoreCase(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的科目版本", HttpStatus.FORBIDDEN);
        }
        try (var scope = tableRoutes.currentSubjectVersionManage(route,
                TenantTableRouteService.SubjectVersionManageAction.COPY)) {
            var preset = requireSystemPresetSource(repository.findSystemPresetVersions(scope, year), presetVersionCode);
            if (!SYSTEM_PRESET_PUBLISHED.equals(preset.status())) {
                if (expectedSourceRevision != null) {
                    throw new BusinessException(409104, "来源预置科目版本已取消发布，请重新选择", HttpStatus.CONFLICT);
                }
                throw new BusinessException(2034, "系统预置科目版本未发布，不能用于企业初始化", HttpStatus.BAD_REQUEST);
            }
            List<AccountingSubjectRecord> sourceSubjects = repository.findSystemPresetSubjectsForCopy(
                scope, year, preset.versionCode());
            if (sourceSubjects.isEmpty()) {
                throw new BusinessException(2026, "来源科目版本没有科目数据", HttpStatus.BAD_REQUEST);
            }
            requirePresetTree(year, preset.versionCode(), sourceSubjects);
            String sourceRevision = verifyCopySourceRevision(preset, sourceSubjects, expectedSourceRevision);
            String target = validateVersionCode(tenantCode, year, targetVersionCode);
            if (repository.findVersionSummaries(scope, year).stream()
                .anyMatch(config -> config.versionCode().equals(target))) {
                throw new BusinessException(2025, "科目版本已存在", HttpStatus.CONFLICT);
            }
            var audit = beginVersionAudit(scope, "复制系统预置科目版本", target);
            Instant generatedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
            long generatedBy = scope.getActorUserId();
            String owner = scope.getTenantCode();
            var candidate = new AccountingSubjectVersionConfig(owner, year, target, VERSION_DISABLED, "", autoReuse, generatedAt, DRAFT);
            repository.saveVersion(scope, candidate);
            List<AccountingSubjectRecord> subjects = sourceSubjects.stream()
                .map(subject -> subject.copyToTenantVersion(owner, year, target)
                    .withTemplateProvenance(subject.subjectCode(), preset.versionCode(), generatedAt, generatedBy))
                .toList();
            repository.saveAll(scope, subjects);
            var written = requireWrittenVersion(scope, candidate);
            var writtenSubjects = requireCopiedSubjects(scope, written, subjects);
            writtenSubjects.forEach(subject -> recordChange(scope, subject, "复制系统预置版本",
                "从系统预置版本 " + preset.versionCode() + " 复制生成企业科目版本", "系统预置复制"));
            var response = versionResponse(scope, written);
            appendVersionAuditAtCommit(audit, "{}", versionCopySnapshot(written, year, preset.versionCode(),
                writtenSubjects, sourceRevision));
            return response;
        }
    }

    private record SupplementPlan(SubjectPresetSupplement.Preview preview, AccountingSubjectRepository.SupplementTarget target,
        Map<String, AccountingSubjectRecord> existing, List<AccountingSubjectRecord> additions) {}

    /** 预检与提交沿同一企业围栏读取两个确切版本，预检只执行查询。 */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubjectPresetSupplement.Preview previewPresetSupplement(String tenant, int year, String code, String source) {
        try (var scope = supplementScope(tenant)) {
            return readSupplementPlan(scope, year, code, source).preview();
        }
    }

    private SubjectVersionManageScope supplementScope(String tenant) {
        permissions.requireCurrentHomeAction("subject:version_manage", tenant);
        if (SYSTEM_TENANT_CODE.equalsIgnoreCase(tenant)) {
            throw new BusinessException(3001, "只有本企业成员可补齐科目版本", HttpStatus.FORBIDDEN);
        }
        return currentVersionManageScope(tenant, TenantTableRouteService.SubjectVersionManageAction.COPY);
    }

    private SupplementPlan readSupplementPlan(SubjectVersionManageScope scope, int year, String code, String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()) throw SubjectPresetSupplement.invalid("请选择平台来源版本");
        var sources = repository.findSystemPresetVersions(scope, year).stream()
            .filter(v -> sourceCode.equals(v.versionCode()) && SYSTEM_PRESET_PUBLISHED.equals(v.status())).toList();
        if (sources.size() != 1) throw SubjectPresetSupplement.conflict("来源版本不可采用，请重新选择已发布版本");
        var source = sources.getFirst();
        var sourceRows = repository.findSystemPresetSubjectsForCopy(scope, year, sourceCode);
        if (sourceRows.isEmpty()) throw SubjectPresetSupplement.conflict("来源版本缺少科目，请重新选择");
        var target = repository.lockSupplementTarget(scope, year, code);
        var version = target.version();
        if (target.subjects().isEmpty() && !DRAFT.equals(version.lifecycleStatus())) {
            throw SubjectPresetSupplement.conflict("已使用版本缺少科目，不能按空草稿补齐");
        }
        try {
            requirePresetTree(year, sourceCode, sourceRows);
            if (!target.subjects().isEmpty()) requireEnterpriseVersionTree(scope, version, target.subjects(), "目标科目树为空");
        } catch (TenantLifecycleFenceException invalidTree) {
            throw SubjectPresetSupplement.conflict("来源或目标科目目录、父级或稳定身份无法核实");
        }

        Map<String, AccountingSubjectRecord> existing = new HashMap<>();
        target.subjects().forEach(row -> existing.put(row.subjectCode(), row));
        List<SubjectPresetSupplement.Item> items = new ArrayList<>();
        List<AccountingSubjectRecord> additions = new ArrayList<>();
        Set<String> blockers = new LinkedHashSet<>();
        if (target.usedInOtherYear()) blockers.add("此版本已跨年度使用，请先复制为可独立维护的版本");
        var projected = new HashMap<>(existing);
        for (var row : sourceRows.stream().filter(AccountingSubjectRecord::enabled)
                .sorted(Comparator.comparing(AccountingSubjectRecord::subjectCode)).toList()) {
            var item = SubjectPresetSupplement.compare(row, existing.get(row.subjectCode()));
            items.add(item);
            if (item.outcome() == SubjectPresetSupplement.Outcome.ADD) {
                additions.add(row);
                projected.put(row.subjectCode(), row);
            }
        }
        var candidates = items.stream().filter(i -> i.outcome() == SubjectPresetSupplement.Outcome.DISABLED_CHOICE)
            .map(SubjectPresetSupplement.Item::subjectCode).collect(java.util.stream.Collectors.toSet());
        var parents = new LinkedHashSet<AccountingSubjectRecord>();
        Set<String> nonLeaves = new HashSet<>();
        projected.values().forEach(row -> nonLeaves.add(row.parentCode()));
        for (var row : additions) {
            if (row.leaf() == nonLeaves.contains(row.subjectCode())) {
                blockers.add(row.subjectCode() + " 的可采用下级与预置末级资格不一致");
            }
            var dependency = enabledParentBlock(row, projected, candidates);
            if (dependency != null) blockers.add(dependency);
            var parent = existing.get(row.parentCode());
            if (parent != null) parents.add(parent);
        }
        if (!parents.isEmpty()) {
            var referenceScope = tableRoutes.currentSubjectReferenceRead(scope);
            try {
                var refs = repository.findSubjectBusinessReferences(referenceScope, year, code, List.copyOf(parents), false);
                checkMaintenanceReferences(refs, MaintenanceAction.ADD_CHILD, true);
            } catch (BusinessException impact) {
                if (impact.code() != 2034) throw impact;
                blockers.add(impact.getMessage());
            } catch (TenantLifecycleFenceException unknown) {
                referenceScope.checkCurrentAction();
                blockers.add("上级科目的业务引用暂无法核实，请稍后重新预检");
            }
        }
        var preview = new SubjectPresetSupplement.Preview(year, code, version.lifecycleStatus(), sourceCode,
            copySourceRevision(source, sourceRows), supplementRevision(target, target.subjects()), List.copyOf(items),
            List.copyOf(blockers));
        scope.checkCurrentAction();
        return new SupplementPlan(preview, target, existing, additions);
    }

    private static String enabledParentBlock(AccountingSubjectRecord child, Map<String, AccountingSubjectRecord> tree,
        Set<String> enabling) {
        var row = child;
        while (row.level() > 1 && row.level() <= 4) {
            var parent = tree.get(row.parentCode());
            if (parent == null || parent.leaf() || parent.level() != row.level() - 1
                    || row.subjectCode().length() != parent.subjectCode().length() + 2
                    || !row.subjectCode().startsWith(parent.subjectCode())
                    || !Objects.equals(row.category(), parent.category())) {
                return child.subjectCode() + " 的上级科目关系无法核实";
            }
            if (!parent.enabled() && !enabling.contains(parent.subjectCode())) {
                return child.subjectCode() + " 依赖启用的上级科目 " + parent.subjectCode();
            }
            row = parent;
        }
        return row.level() == 1 && row.subjectCode().length() == 4 && Objects.toString(row.parentCode(), "").isEmpty()
            ? null : child.subjectCode() + " 的科目级次或一级科目关系无法核实";
    }

    private static String supplementRevision(AccountingSubjectRepository.SupplementTarget target, List<AccountingSubjectRecord> rows) {
        var facts = versionContentSnapshot(target.version(), rows);
        facts.put("activeYear", target.relation().activeYear()).put("usedInOtherYear", target.usedInOtherYear())
            .put("relationCreatedAt", Objects.toString(target.relation().createTime(), null))
            .put("relationUpdatedAt", Objects.toString(target.relation().updateTime(), null));
        var uses = facts.putObject("usedBy");
        rows.stream().sorted(Comparator.comparing(AccountingSubjectRecord::subjectCode)).forEach(row -> {
            if (row.usedBy() != null && !row.usedBy().isEmpty()) {
                var values = uses.putArray(row.subjectCode());
                row.usedBy().stream().sorted().forEach(values::add);
            }
        });
        return subjectSnapshotRevision(facts);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SubjectPresetSupplement.Result applyPresetSupplement(String tenant, int year, String code,
        SubjectPresetSupplement.Command command) {
        if (command == null) throw SubjectPresetSupplement.invalid("缺少补齐请求");
        command.validate();
        String reason = subjectChangeReason(command.changeReason());
        try (var scope = supplementScope(tenant)) {
            var plan = readSupplementPlan(scope, year, code, command.presetVersionCode());
            var preview = plan.preview();
            if (!preview.sourceRevision().equals(command.expectedSourceRevision())
                    || !preview.targetRevision().equals(command.expectedTargetRevision())) {
                throw SubjectPresetSupplement.conflict("来源或目标版本已变化，请重新预检");
            }
            if (!preview.blockers().isEmpty()) throw SubjectPresetSupplement.conflict(preview.blockers().getFirst());
            var choices = command.choicesFor(preview.items());
            if (choices.containsValue(SubjectPresetSupplement.Action.ENABLE)) {
                permissions.requireCurrentHomeAction("subject:status", tenant);
            }
            List<String> skipped = new ArrayList<>();
            List<String> kept = new ArrayList<>();
            List<String> enabled = new ArrayList<>();
            for (var item : preview.items()) {
                switch (item.outcome()) {
                    case CONFLICT -> throw SubjectPresetSupplement.conflict(item.subjectCode() + "：" + item.reason());
                    case SKIP -> skipped.add(item.subjectCode());
                    case DISABLED_CHOICE -> {
                        if (choices.get(item.subjectCode()) == SubjectPresetSupplement.Action.ENABLE) enabled.add(item.subjectCode());
                        else kept.add(item.subjectCode());
                    }
                    case ADD -> { /* 新增使用完整预置行。 */ }
                }
            }
            var expected = new HashMap<>(plan.existing());
            var now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            var added = plan.additions().stream().map(row -> row.copyToTenantVersion(scope.getTenantCode(), year, code)
                .withTemplateProvenance(row.subjectCode(), preview.presetVersionCode(), now, scope.getActorUserId())).toList();
            added.forEach(row -> expected.put(row.subjectCode(), row));
            for (String key : enabled) expected.put(key, expected.get(key).withEnabled(true));
            for (var row : added) requireSupplementParents(row, expected);

            if (!enabled.isEmpty()) {
                // 状态写者在同一事务内独立检查权限、年度、真实引用并记录逐项审计。
                try {
                    batchStatus(tenant, year, code, enabled, true, true, reason);
                } catch (BusinessException impact) {
                    if (impact.code() != 2006) throw impact;
                    throw SubjectPresetSupplement.conflict(impact.getMessage());
                }
            }
            if (!added.isEmpty()) {
                repository.saveAll(scope, added);
                added.forEach(row -> recordChange(scope, row, "预置补齐新增",
                    "从平台预置版本 " + preview.presetVersionCode() + " 补齐科目", reason));
            }
            var written = requireCopiedSubjects(scope, plan.target().version(), List.copyOf(expected.values()));
            String revision = supplementRevision(plan.target(), written);
            if (!added.isEmpty() || !enabled.isEmpty()) {
                var audit = beginVersionAudit(scope, "从平台预置补齐科目", code);
                var after = versionAuditFacts(plan.target().version()).put("sourceYear", year)
                    .put("sourceVersionCode", preview.presetVersionCode()).put("sourceRevision", preview.sourceRevision())
                    .put("targetRevision", revision).put("changeReason", reason);
                var addedCodes = after.putArray("addedCodes");
                added.forEach(row -> addedCodes.add(row.subjectCode()));
                var enabledCodes = after.putArray("enabledCodes");
                enabled.forEach(enabledCodes::add);
                appendVersionAuditAtCommit(audit, AUDIT_JSON.createObjectNode().put("targetRevision", preview.targetRevision())
                    .toString(), after.toString());
            }
            scope.checkCurrentAction();
            return new SubjectPresetSupplement.Result(year, code, preview.presetVersionCode(), preview.sourceRevision(),
                revision, added.stream().map(AccountingSubjectRecord::subjectCode).toList(), skipped, kept, enabled);
        }
    }

    private static void requireSupplementParents(AccountingSubjectRecord row, Map<String, AccountingSubjectRecord> tree) {
        String block = enabledParentBlock(row, tree, Set.of());
        if (block != null) throw SubjectPresetSupplement.conflict(block);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse updateVersion(
        String tenantCode,
        int year,
        String versionCode,
        String effectiveYears,
        boolean autoReuse
    ) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.UPDATE);
        try (scope) {
            AccountingSubjectVersionConfig current = findVersionConfig(scope, year, versionCode);
            ensureVersionEditable(scope, year, current.versionCode());
            if (VERSION_ENABLED.equals(current.status())) {
                throw new BusinessException(2029, "正在使用中的版本不能修改适用年度", HttpStatus.BAD_REQUEST);
            }
            if (hasBusinessReference(scope, year, current.versionCode())) {
                throw new BusinessException(2030, "已有业务引用的版本不能修改适用年度", HttpStatus.BAD_REQUEST);
            }
            var candidate = new AccountingSubjectVersionConfig(
                current.tenantCode(), current.year(), current.versionCode(), current.status(),
                normalizeEffectiveYears(effectiveYears), autoReuse, current.createdAt(), current.lifecycleStatus());
            if (current.equals(candidate)) return versionResponse(scope, current);
            var audit = beginVersionAudit(scope, "编辑科目版本", current.versionCode());
            repository.saveVersion(scope, candidate);
            var written = requireWrittenVersion(scope, candidate);
            var response = versionResponse(scope, written);
            appendVersionAuditAtCommit(audit, versionAuditFacts(current).toString(), versionAuditFacts(written).toString());
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteVersion(String tenantCode, int year, String versionCode) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.DELETE);
        try (scope) {
            AccountingSubjectVersionConfig current = findVersionConfig(scope, year, versionCode);
            requireMutableLifecycle(current);
            if (VERSION_ENABLED.equals(current.status())) {
                throw new BusinessException(2031, "正在使用中的版本不能删除", HttpStatus.BAD_REQUEST);
            }
            if (hasBusinessReference(scope, year, current.versionCode())) {
                throw new BusinessException(2032, "已有业务引用的版本不允许删除", HttpStatus.BAD_REQUEST);
            }
            if (repository.hasVersionHistory(scope, year, current.versionCode())) {
                throw new BusinessException(2032, "存在年度事件或科目变更历史的版本不允许删除", HttpStatus.BAD_REQUEST);
            }
            var before = versionAuditFacts(current);
            before.put("subjectCount", repository.countSubjectsForVersion(scope, year, current.versionCode()));
            var audit = beginVersionAudit(scope, "删除科目版本", current.versionCode());
            repository.deleteVersion(scope, year, current.versionCode());
            if (repository.findVersionSummaries(scope, year).stream()
                .anyMatch(config -> config.versionCode().equals(current.versionCode()))
                || !repository.findVersionSubjects(scope, year, current.versionCode()).isEmpty()) {
                throw invalidVersionWrite();
            }
            appendVersionAuditAtCommit(audit, before.toString(), "{}");
        }
    }

    // 与企业路由的锁后重读一致。预检作用域仅允许查询。
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectEnablePrecheckResponse enablePrecheck(String tenantCode, int year, String versionCode) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("年度版本预检固定路由未接线");
        try (var scope = tableRoutes.currentSubjectView(tenantCode, SubjectViewAction.ENABLE_PRECHECK)) {
            var active = repository.findEnableVersionSnapshots(scope, year, null);
            var target = readExplicitEnableTarget(scope.getTenantCode(), year, versionCode,
                (candidateYear, code) -> repository.findEnableVersionSnapshots(scope, candidateYear, code));
            return assessEnable(year, active, target, tableRoutes.currentSubjectReferenceRead(scope));
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse enableVersion(String tenantCode, int year, String versionCode) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.ENABLE);
        try (scope) {
            List<AccountingSubjectVersionConfig> current = repository.findVersionSummaries(scope, year);
            List<AccountingSubjectVersionConfig> activeVersions = current.stream()
                .filter(config -> VERSION_ENABLED.equals(config.status())).toList();
            var active = activeVersions.stream().map(config -> new EnableVersionSnapshot(config,
                repository.findVersionSubjects(scope, year, config.versionCode()))).toList();
            var candidate = readExplicitEnableTarget(scope.getTenantCode(), year, versionCode,
                (candidateYear, code) -> (candidateYear == year ? current : repository.findVersionSummaries(scope, candidateYear))
                    .stream().filter(config -> code.equals(config.versionCode()))
                    .map(config -> new EnableVersionSnapshot(config, repository.findVersionSubjects(scope, candidateYear, code)))
                    .toList());
            var assessment = assessEnable(year, active, candidate, tableRoutes.currentSubjectReferenceRead(scope));
            if (!assessment.canEnable()) {
                throw new BusinessException(2035, assessment.blockers().getFirst().message() + "。请重新执行启用预检。",
                    HttpStatus.BAD_REQUEST);
            }
            AccountingSubjectVersionConfig target = candidate.version().year() == year ? candidate.version()
                : saveExplicitYearReuse(scope, year, candidate);
            Instant effectiveAt = Instant.now();
            for (AccountingSubjectVersionConfig config : current) {
                if (VERSION_ENABLED.equals(config.status()) && !config.versionCode().equals(target.versionCode())) {
                    writeVersionStatus(scope, config, config.disabled(), "停用", effectiveAt, "手动切换科目版本");
                }
            }
            AccountingSubjectVersionConfig saved = VERSION_ENABLED.equals(target.status()) ? target
                : writeVersionStatus(scope, target, target.enabled(), "启用", effectiveAt, "手动启用科目版本");
            List<AccountingSubjectVersionConfig> savedActive = repository.findVersionSummaries(scope, year).stream()
                .filter(config -> VERSION_ENABLED.equals(config.status())).toList();
            if (savedActive.size() != 1 || !saved.equals(savedActive.getFirst())) throw invalidVersionWrite();
            return versionResponse(scope, saved);
        }
    }

    private EnableVersionSnapshot readExplicitEnableTarget(String tenantCode, int year, String versionCode,
        BiFunction<Integer, String, List<EnableVersionSnapshot>> lookup) {
        var matches = lookup.apply(year, versionCode);
        if (matches.size() > 1) throw new BusinessException(2026, "科目年度版本关系不唯一", HttpStatus.CONFLICT);
        if (!matches.isEmpty()) {
            var target = matches.getFirst();
            requireMutableLifecycle(target.version());
            if (VERSION_ENABLED.equals(target.version().status()) && !ACTIVE.equals(target.version().lifecycleStatus())) {
                throw new BusinessException(409104, "年度启用关系与科目版本全局状态不一致", HttpStatus.CONFLICT);
            }
            if (!VERSION_ENABLED.equals(target.version().status()) && !VERSION_DISABLED.equals(target.version().status())) {
                throw new BusinessException(409104, "当前科目版本状态不允许启用", HttpStatus.CONFLICT);
            }
            requireEnterpriseVersionTree(tenantCode, target.version(), target.subjects(), "目标科目版本没有科目数据，不能启用");
            return target;
        }
        if (year <= 1) throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
        var previousMatches = lookup.apply(year - 1, versionCode).stream()
            .filter(item -> VERSION_ENABLED.equals(item.version().status()))
            .toList();
        if (previousMatches.isEmpty()) throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
        if (previousMatches.size() != 1) throw new BusinessException(2026, "来源科目年度版本关系不唯一", HttpStatus.CONFLICT);
        var previous = previousMatches.getFirst();
        if (!ACTIVE.equals(previous.version().lifecycleStatus())) {
            throw new BusinessException(409104, "上一年度科目版本的全局状态不允许续用", HttpStatus.CONFLICT);
        }
        requireEnterpriseVersionTree(tenantCode, previous.version(), previous.subjects(), "来源科目版本没有科目数据");
        return previous;
    }

    private AccountingSubjectVersionConfig saveExplicitYearReuse(SubjectVersionManageScope scope, int year,
        EnableVersionSnapshot candidate) {
        var previous = candidate.version();
        String versionCode = previous.versionCode();
        var audit = beginVersionAudit(scope, "科目版本手动续用", versionCode);
        AccountingSubjectVersionConfig newYear = new AccountingSubjectVersionConfig(scope.getTenantCode(), year, versionCode,
            VERSION_DISABLED, String.valueOf(year), previous.autoReuse(), Instant.now(), ACTIVE);
        repository.saveVersion(scope, newYear);
        List<AccountingSubjectRecord> copied = candidate.subjects().stream()
            .map(subject -> copyForYear(subject, year))
            .toList();
        repository.saveAll(scope, copied);
        var written = requireWrittenVersion(scope, newYear);
        var writtenSubjects = requireCopiedSubjects(scope, written, copied);
        writtenSubjects.forEach(subject -> recordChange(scope, subject, "年度续用", "有权用户明确启用上一年度科目版本", "手动续用"));
        appendVersionAuditAtCommit(audit, "{}", versionCopySnapshot(written, previous.year(), versionCode, writtenSubjects, null));
        return written;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectArchiveResponse archiveVersion(String tenantCode, String versionCode) {
        try (var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.ARCHIVE)) {
            var original = repository.lockVersionForArchive(scope, versionCode);
            if (original == null) throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
            if (original.years().stream().anyMatch(year -> VERSION_ENABLED.equals(year.status()) || year.activeYear() != null)) {
                throw new BusinessException(409104, "仍有年度在使用该版本，请先合法切换或解除相关年度关系", HttpStatus.CONFLICT);
            }
            if (original.years().isEmpty() || original.years().stream().anyMatch(year -> year.year() < 1 || year.year() > 9999
                || !versionCode.equals(year.versionCode()) || !VERSION_DISABLED.equals(year.status()))) {
                throw new BusinessException(409104, "无法核实该科目版本的全部年度关系", HttpStatus.CONFLICT);
            }
            if (ARCHIVED.equals(original.lifecycleStatus())) return new AccountingSubjectArchiveResponse(versionCode, ARCHIVED);
            if (!ACTIVE.equals(original.lifecycleStatus())) {
                throw new BusinessException(409104, "只有已核实为活动状态的科目版本允许归档", HttpStatus.CONFLICT);
            }

            var referenceScope = tableRoutes.currentSubjectReferenceRead(scope);
            var subjects = original.years().stream()
                .flatMap(year -> repository.findVersionSubjects(scope, year.year(), versionCode).stream()).toList();
            List<AccountingSubjectRepository.SubjectBusinessReference> references;
            try {
                references = repository.findSubjectBusinessReferences(referenceScope, 0, versionCode, subjects, true);
            } catch (TenantLifecycleFenceException incomplete) {
                referenceScope.checkCurrentAction();
                throw new BusinessException(409104, "无法核实科目版本的业务依赖，暂不能归档", HttpStatus.CONFLICT);
            }
            if (references.stream().anyMatch(reference -> reference.maintenanceUse() != AccountingSubjectRepository.ReferenceUse.HISTORY)
                || annualBusinessSources().stream().anyMatch(source -> source.references() == null)) {
                throw new BusinessException(409104, "仍有业务引用或来源证据未核实，请先检查该版本的在用配置", HttpStatus.CONFLICT);
            }
            var audit = beginVersionAudit(scope, "归档科目版本", versionCode);
            repository.archiveVersion(scope, versionCode);
            var written = repository.lockVersionForArchive(scope, versionCode);
            if (written == null || !ARCHIVED.equals(written.lifecycleStatus()) || !original.years().equals(written.years())) {
                throw invalidVersionWrite();
            }
            var before = AUDIT_JSON.createObjectNode().put("versionCode", versionCode).put("lifecycleStatus", ACTIVE);
            var after = before.deepCopy().put("lifecycleStatus", ARCHIVED);
            appendVersionAuditAtCommit(audit, before.toString(), after.toString());
            return new AccountingSubjectArchiveResponse(versionCode, ARCHIVED);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectVersionResponse disableVersion(String tenantCode, int year, String versionCode) {
        var scope = currentVersionManageScope(tenantCode, TenantTableRouteService.SubjectVersionManageAction.DISABLE);
        try (scope) {
            AccountingSubjectVersionConfig target = findVersionConfig(scope, year, versionCode);
            requireMutableLifecycle(target);
            if (VERSION_ENABLED.equals(target.status())) {
                if (!ACTIVE.equals(target.lifecycleStatus())) {
                    throw new BusinessException(409104, "年度启用关系与科目版本全局状态不一致", HttpStatus.CONFLICT);
                }
                var active = repository.findVersionSummaries(scope, year).stream()
                    .filter(config -> VERSION_ENABLED.equals(config.status())).toList();
                if (!active.equals(List.of(target))) {
                    throw new BusinessException(2026, "当前年度启用科目版本不唯一", HttpStatus.CONFLICT);
                }
                if (hasBusinessReference(scope, year, target.versionCode())) {
                    throw new BusinessException(2035, "当前年度已有业务引用，不能解除科目版本使用关系", HttpStatus.BAD_REQUEST);
                }
                if (!annualBusinessSourcesConfirmNoReferences()) {
                    throw new BusinessException(2035, "当前年度的完整零引用证明尚未取得，不能解除科目版本使用关系",
                        HttpStatus.BAD_REQUEST);
                }
                AccountingSubjectVersionConfig saved = writeVersionStatus(scope, target, target.disabled(),
                    "停用", Instant.now(), "手动停用科目版本");
                return versionResponse(scope, saved).withBoundaryNote("本年度使用关系已解除，其他年度及全局版本状态保留。");
            }
            return versionResponse(scope, target);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectChangeRecordResponse> changes(String tenantCode, int year, String subjectCode) {
        lockTenant(tenantCode);
        return repository.findVersionChanges(tenantCode, year).stream()
            .filter(record -> subjectCode == null || subjectCode.isBlank() || record.subjectCode().equals(subjectCode))
            .map(AccountingSubjectChangeRecord::toResponse)
            .toList();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectReferenceResponse references(String tenantCode, int year, String subjectCode) {
        return references(tenantCode, year, null, subjectCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectReferenceResponse references(String tenantCode, int year, String versionCode, String subjectCode) {
        AccountingSubjectRepository.SubjectViewRead read = repository.readSubjectView(tenantCode, year, versionCode,
            SubjectViewAction.REFERENCE);
        String selectedVersionCode = resolveSubjectViewVersionCode(read, versionCode, false);
        AccountingSubjectRecord subject = findSubjectViewRecord(read, selectedVersionCode, subjectCode);
        List<AccountingSubjectReferenceItemResponse> references = new ArrayList<>();
        boolean hasChild = read.subjects().stream()
            .anyMatch(record -> subjectCode.equals(record.parentCode()));
        if (hasChild) {
            references.add(new AccountingSubjectReferenceItemResponse(
                "会计科目",
                "存在下级科目",
                "阻止删除",
                "删除该科目会破坏科目层级和下级科目的归属关系。",
                "请先删除或调整下级科目后，再删除当前科目。"
            ));
        }
        try (SubjectViewScope parent = tableRoutes.currentSubjectView(tenantCode, SubjectViewAction.REFERENCE)) {
            SubjectReferenceReadScope scope = tableRoutes.currentSubjectReferenceRead(parent);
            references.addAll(businessReferenceItems(scope, subject));
        }
        String conclusion = references.isEmpty()
            ? "当前检查范围内未发现下级科目或业务引用，能否删除以删除预检为准。"
            : "当前科目存在引用或下级关系，系统会按引用情况限制修改、删除、停用或新增下级。";
        return new AccountingSubjectReferenceResponse(
            tenantCode,
            year,
            subject.subjectCode(),
            subject.subjectName(),
            !references.isEmpty(),
            references,
            conclusion
        );
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createChild(String tenantCode, int year, String parentCode, String subjectName) {
        return createChild(tenantCode, year, null, parentCode, subjectName);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createChild(String tenantCode, int year, String versionCode, String parentCode, String subjectName) {
        return createChild(tenantCode, year, versionCode, parentCode, subjectName, null, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createChild(String tenantCode, int year, String versionCode, String parentCode,
        String subjectName, String remark, boolean enabled) {
        SubjectContentWriteScope scope = currentContentWriteScope(tenantCode,
            TenantTableRouteService.SubjectContentWriteAction.CREATE);
        try (scope) {
            String selectedVersionCode = resolveVersionCode(scope, year, versionCode);
            ensureVersionEditable(scope, year, selectedVersionCode);
            return createChild(scope, scope.getTenantCode(), year, selectedVersionCode, parentCode, subjectName,
                enabled, "手工新增", remark, null);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createRoot(
        String tenantCode,
        int year,
        String subjectName,
        String category,
        String direction,
        String remark
    ) {
        return createRoot(tenantCode, year, null, subjectName, category, direction, remark);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createRoot(
        String tenantCode,
        int year,
        String versionCode,
        String subjectName,
        String category,
        String direction,
        String remark
    ) {
        return createRoot(tenantCode, year, versionCode, subjectName, category, direction, remark, true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse createRoot(String tenantCode, int year, String versionCode, String subjectName,
        String category, String direction, String remark, boolean enabled) {
        SubjectContentWriteScope scope = currentContentWriteScope(tenantCode,
            TenantTableRouteService.SubjectContentWriteAction.CREATE);
        try (scope) {
            String selectedVersionCode = resolveVersionCode(scope, year, versionCode);
            ensureVersionEditable(scope, year, selectedVersionCode);
            return createRoot(scope, scope.getTenantCode(), year, selectedVersionCode, subjectName, category, direction,
                enabled, "手工新增", remark, "", null);
        }
    }

    private AccountingSubjectResponse createRoot(
        SubjectContentWriteScope scope,
        String tenantCode,
        int year,
        String versionCode,
        String subjectName,
        String category,
        String direction,
        boolean enabled,
        String source,
        String remark,
        String requestedCode,
        SubjectImportRowAudit importRow
    ) {
        validateSubjectName(subjectName);
        String normalizedCategory = validateCategory(category);
        String normalizedDirection = validateDirection(direction);
        String subjectCode = requestedCode == null || requestedCode.isBlank()
            ? nextRootCode(scope, year, versionCode, normalizedCategory)
            : validateRequestedRootCode(scope, year, versionCode, requestedCode.trim(), normalizedCategory);
        AccountingSubjectRecord root = withNewSubjectIdentity(new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            "",
            subjectName.trim(),
            normalizedCategory,
            normalizedDirection,
            1,
            enabled,
            source,
            true,
            validateSubjectRemark(remark),
            new LinkedHashSet<>()
        ));
        String action = importRow == null ? "新增科目" : "导入新增科目";
        var audit = beginSubjectAudit(scope, action, root);
        repository.save(scope, root);
        AccountingSubjectRecord written = requireWrittenSubject(scope, root);
        var history = recordChange(scope, written, source.equals("导入生成") ? "导入新增" : "新增科目",
            "新增一级科目 " + written.subjectCode(), source);
        appendCreatedSubjectAudit(audit, scope, history, action, null, written, importRow);
        return written.toResponse();
    }

    private AccountingSubjectResponse createChild(
        SubjectContentWriteScope scope,
        String tenantCode,
        int year,
        String versionCode,
        String parentCode,
        String subjectName,
        boolean enabled,
        String source,
        String remark,
        SubjectImportRowAudit importRow
    ) {
        AccountingSubjectRecord parent = findRecord(scope, year, versionCode, parentCode);
        parent.requireIdentityForInheritance();
        validateSubjectName(subjectName);
        if (!parent.enabled()) throw new BusinessException(2010, "父级科目已停用", HttpStatus.BAD_REQUEST);
        if (parent.level() >= 4) {
            throw new BusinessException(2001, "科目最多只能设置 4 级", HttpStatus.BAD_REQUEST);
        }
        String childCode = nextChildCode(scope, year, versionCode, parent);
        verifyMaintenanceUse(scope, List.of(parent), MaintenanceAction.ADD_CHILD, true);
        AccountingSubjectRecord child = withNewSubjectIdentity(new AccountingSubjectRecord(
            tenantCode,
            year,
            parent.versionCode(),
            childCode,
            parent.subjectCode(),
            subjectName.trim(),
            parent.category(),
            parent.direction(),
            parent.level() + 1,
            enabled,
            source,
            true,
            validateSubjectRemark(remark),
            new LinkedHashSet<>()
        ));
        AccountingSubjectRecord nextParent = parent.withLeaf(false);
        String childAction = importRow == null ? "新增下级科目" : "导入新增科目";
        String parentAction = "科目末级变化";
        var childAudit = beginSubjectAudit(scope, childAction, child);
        var parentAudit = parent.leaf() ? beginSubjectAudit(scope, parentAction, parent) : null;
        if (parent.leaf()) repository.saveCreatedParentLeaf(scope, nextParent);
        repository.save(scope, child);
        AccountingSubjectRecord written = requireWrittenSubject(scope, child);
        AccountingSubjectRecord writtenParent = parentAudit != null ? requireWrittenSubject(scope, nextParent) : nextParent;
        var parentHistory = parentAudit == null ? null
            : recordChange(scope, writtenParent, "末级变化", "新增下级后，上级科目由末级变为非末级", source);
        var childHistory = recordChange(scope, written, source.equals("导入生成") ? "导入新增" : "新增下级",
            "在 " + parent.subjectCode() + " 下新增下级科目", source);
        if (parentAudit != null) {
            appendCreatedSubjectAudit(parentAudit, scope, parentHistory, parentAction, parent, writtenParent, importRow);
        }
        appendCreatedSubjectAudit(childAudit, scope, childHistory, childAction, null, written, importRow);
        return written.toResponse();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, int year, String subjectCode) {
        delete(tenantCode, year, null, subjectCode);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectDeletePrecheckResponse deletePrecheck(String tenantCode, int year, String versionCode,
        String subjectCode, String expectedSubjectId) {
        if (versionCode == null || versionCode.isBlank()) {
            throw new BusinessException(2024, "版本号不能为空", HttpStatus.BAD_REQUEST);
        }
        if (tableRoutes == null) throw new TenantLifecycleFenceException("科目删除预检固定路由未接线");
        try (var scope = tableRoutes.currentSubjectView(tenantCode, SubjectViewAction.DELETE_PRECHECK)) {
            long selectedSubjectId = parseExpectedSubjectId(expectedSubjectId);
            var snapshots = repository.findEnableVersionSnapshots(scope, year, versionCode.trim());
            if (snapshots.isEmpty()) throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
            if (snapshots.size() != 1) throw new BusinessException(2026, "科目版本数据不唯一", HttpStatus.CONFLICT);
            var snapshot = snapshots.getFirst();
            var subject = snapshot.subjects().stream().filter(row -> subjectCode.equals(row.subjectCode())).findFirst()
                .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
            if (!Long.valueOf(selectedSubjectId).equals(subject.subjectId())) {
                scope.checkCurrentAction();
                return AccountingSubjectDeletePrecheckResponse.from(Reason.TARGET_CHANGED);
            }
            var facts = repository.findDeleteVersionFacts(scope, subject);
            var version = snapshot.version();
            Reason reason = !mutableSubjectVersion(version) || facts.usedInOtherYear()
                ? Reason.VERSION_READ_ONLY
                : subjectDeletionReason(tableRoutes.currentSubjectReferenceRead(scope), snapshot.subjects(), subject, facts.inherited());
            scope.checkCurrentAction();
            return AccountingSubjectDeletePrecheckResponse.from(reason);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, int year, String versionCode, String subjectCode) {
        delete(tenantCode, year, versionCode, subjectCode, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, int year, String versionCode, String subjectCode, String expectedSubjectId) {
        SubjectContentWriteScope scope = currentContentWriteScope(tenantCode,
            TenantTableRouteService.SubjectContentWriteAction.DELETE);
        try (scope) {
            String selectedVersionCode = resolveVersionCode(scope, year, versionCode);
            ensureVersionEditable(scope, year, selectedVersionCode);
            AccountingSubjectRecord subject = findRecord(scope, year, selectedVersionCode, subjectCode);
            if (expectedSubjectId != null && !Long.valueOf(parseExpectedSubjectId(expectedSubjectId)).equals(subject.subjectId())) {
                throw new BusinessException(409104, AccountingSubjectDeletePrecheckResponse.from(Reason.TARGET_CHANGED).message(),
                    HttpStatus.CONFLICT);
            }
            List<AccountingSubjectRecord> versionSubjects = repository.findByTenantYearAndVersion(
                scope, year, selectedVersionCode);
            boolean inherited = repository.hasInheritedSubject(scope, subject);
            Reason reason = subjectDeletionReason(tableRoutes.currentSubjectReferenceRead(scope), versionSubjects, subject,
                inherited);
            if (reason != null) {
                String message = AccountingSubjectDeletePrecheckResponse.from(reason).message();
                if (reason == Reason.REFERENCE_UNKNOWN) throw new TenantLifecycleFenceException(message);
                if (reason == Reason.HAS_REFERENCES && inherited) {
                    throw new BusinessException(409104, "科目已被版本复制或年度续用引用，不能删除", HttpStatus.CONFLICT);
                }
                int code = reason == Reason.HAS_CHILDREN ? 2003 : 2002;
                throw new BusinessException(code, message, HttpStatus.BAD_REQUEST);
            }
            AccountingSubjectRecord parent = lastChildParent(versionSubjects, subject);
            String action = "删除科目";
            String parentAction = "科目末级变化";
            var audit = beginSubjectAudit(scope, action, subject);
            var parentAudit = parent == null ? null : beginSubjectAudit(scope, parentAction, parent);
            var history = recordChange(scope, subject, action, "删除科目 " + subject.subjectCode(), "删除前记录");
            repository.delete(scope, year, selectedVersionCode, subjectCode);
            if (repository.find(scope, year, selectedVersionCode, subjectCode).isPresent()) throw invalidSubjectWrite();
            if (parent != null) {
                AccountingSubjectRecord restored = parent.withLeaf(true);
                repository.restoreParentLeafAfterDeletion(scope, parent, restored);
                AccountingSubjectRecord writtenParent = requireWrittenSubject(scope, restored);
                var parentHistory = recordChange(scope, writtenParent, "末级变化", "删除最后一个下级后，上级科目恢复末级", "删除科目");
                parentAudit.appendSubjectContentChange(new SubjectContentAuditProof(scope, parentHistory, writtenParent,
                    parentAction, subjectAuditSnapshot(parent, false), subjectAuditSnapshot(writtenParent, false)));
            }
            audit.appendSubjectContentChange(new SubjectContentAuditProof(scope, history, subject, action,
                subjectAuditSnapshot(subject, false), "{}"));
        }
    }

    private static long parseExpectedSubjectId(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,18}")) {
            throw new IllegalArgumentException("科目行ID必须是正整数十进制字符串");
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("科目行ID超出有效范围");
        }
    }

    private Reason subjectDeletionReason(SubjectReferenceReadScope scope, List<AccountingSubjectRecord> subjects,
        AccountingSubjectRecord subject, boolean inherited) {
        if (subjects.stream().anyMatch(row -> subject.subjectCode().equals(row.parentCode()))) return Reason.HAS_CHILDREN;
        if (inherited) return Reason.HAS_REFERENCES;
        AccountingSubjectRepository.DeleteReferences references;
        try {
            references = repository.inspectDeleteReferences(scope, subject);
        } catch (TenantLifecycleFenceException unavailable) {
            scope.checkCurrentAction();
            return Reason.REFERENCE_UNKNOWN;
        } catch (org.springframework.jdbc.BadSqlGrammarException unavailable) {
            var failure = unavailable.getSQLException();
            if (failure == null || unavailable.getSuppressed().length != 0
                || !(failure.getErrorCode() == 1146 && "42S02".equals(failure.getSQLState())
                    || failure.getErrorCode() == 1054 && "42S22".equals(failure.getSQLState()))) throw unavailable;
            scope.checkCurrentAction();
            return Reason.REFERENCE_UNKNOWN;
        }
        return switch (references) {
            case EXISTS -> Reason.HAS_REFERENCES;
            case UNKNOWN -> Reason.REFERENCE_UNKNOWN;
            case CLEAR -> null;
        };
    }

    private static AccountingSubjectRecord lastChildParent(List<AccountingSubjectRecord> versionSubjects,
        AccountingSubjectRecord subject) {
        String parentCode = subject.parentCode();
        if (parentCode == null || parentCode.isBlank()) return null;
        AccountingSubjectRecord parent = versionSubjects.stream().filter(record -> parentCode.equals(record.subjectCode()))
            .findFirst().orElseThrow(AccountingSubjectService::invalidSubjectWrite);
        if (parent.level() + 1 != subject.level()) throw invalidSubjectWrite();
        boolean hasSibling = versionSubjects.stream().anyMatch(record -> parentCode.equals(record.parentCode())
            && !subject.subjectCode().equals(record.subjectCode()));
        if (hasSibling || parent.leaf()) return null;
        return parent;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse update(
        String tenantCode,
        int year,
        String subjectCode,
        String subjectName,
        String remark,
        String changeReason
    ) {
        return update(tenantCode, year, null, subjectCode, subjectName, remark, changeReason);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse update(
        String tenantCode,
        int year,
        String versionCode,
        String subjectCode,
        String subjectName,
        String remark,
        String changeReason
    ) {
        return update(tenantCode, year, versionCode, subjectCode, subjectName, remark, changeReason, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectResponse update(String tenantCode, int year, String versionCode, String subjectCode,
        String subjectName, String remark, String changeReason, String expectedContentRevision, String expectedSubjectId) {
        SubjectContentWriteScope scope = currentContentWriteScope(tenantCode,
            TenantTableRouteService.SubjectContentWriteAction.EDIT);
        try (scope) {
            String selectedVersionCode = resolveVersionCode(scope, year, versionCode);
            AccountingSubjectRecord subject = findRecord(scope, year, selectedVersionCode, subjectCode);
            if ((expectedContentRevision != null && !expectedContentRevision.equals(Objects.toString(subject.contentRevision(), null)))
                || (expectedSubjectId != null && !expectedSubjectId.equals(Objects.toString(subject.subjectId(), null)))) {
                throw new BusinessException(409102, "科目或内容修订已变化，请刷新后重新确认", HttpStatus.CONFLICT);
            }
            validateSubjectName(subjectName);
            AccountingSubjectRecord next = subject.withEditableFields(subjectName.trim(),
                validateSubjectRemark(remark).trim());
            boolean nameChanged = !Objects.equals(subject.subjectName(), next.subjectName());
            boolean remarkChanged = !Objects.equals(subject.remark(), next.remark());
            if (!nameChanged && !remarkChanged) return subject.toResponse();
            subject.requireIdentityForInheritance();
            ensureVersionEditable(scope, year, selectedVersionCode);
            verifyEditReferences(scope, subject, next, nameChanged);
            String reason = subjectChangeReason(changeReason);
            String action = "编辑科目";
            var audit = beginSubjectAudit(scope, action, subject);
            repository.save(scope, next);
            AccountingSubjectRecord written = requireWrittenSubject(scope, next);
            var history = nameChanged
                ? recordChange(scope, written, "科目名称变更",
                    "科目名称由“" + subject.subjectName() + "”变更为“" + written.subjectName() + "”", reason)
                : recordChange(scope, written, "备注变更", "科目备注已更新", reason);
            audit.appendSubjectContentChange(new SubjectContentAuditProof(scope, history, written, action,
                subjectAuditSnapshot(subject, remarkChanged), subjectAuditSnapshot(written, remarkChanged)));
            return written.toResponse();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectResponse> batchStatus(
        String tenantCode,
        int year,
        List<String> subjectCodes,
        boolean enabled,
        boolean confirmedImpact
    ) {
        return batchStatus(tenantCode, year, null, subjectCodes, enabled, confirmedImpact);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectResponse> batchStatus(
        String tenantCode,
        int year,
        String versionCode,
        List<String> subjectCodes,
        boolean enabled,
        boolean confirmedImpact
    ) {
        return batchStatus(tenantCode, year, versionCode, subjectCodes, enabled, confirmedImpact, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<AccountingSubjectResponse> batchStatus(String tenantCode, int year, String versionCode,
        List<String> subjectCodes, boolean enabled, boolean confirmedImpact, String changeReason) {
        SubjectContentWriteScope scope = currentContentWriteScope(tenantCode,
            TenantTableRouteService.SubjectContentWriteAction.STATUS);
        try (scope) {
            String selectedVersionCode = resolveVersionCode(scope, year, versionCode);
            ensureVersionEditable(scope, year, selectedVersionCode);
            Map<String, AccountingSubjectRecord> tree = new HashMap<>();
            for (var row : repository.findByTenantYearAndVersion(scope, year, selectedVersionCode)) {
                if (row.year() != year || !scope.getTenantCode().equals(row.tenantCode())
                        || !selectedVersionCode.equals(row.versionCode()) || tree.putIfAbsent(row.subjectCode(), row) != null) {
                    throw new TenantLifecycleFenceException("科目版本内编码或归属不唯一");
                }
            }
            Map<String, AccountingSubjectRecord> selected = new LinkedHashMap<>();
            for (String code : subjectCodes) {
                var row = tree.get(code);
                if (row == null) throw new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND);
                selected.put(code, row);
            }
            List<AccountingSubjectRecord> changing = selected.values().stream()
                .filter(subject -> subject.enabled() != enabled).toList();
            changing.forEach(AccountingSubjectRecord::requireIdentityForInheritance);
            if (enabled) {
                // 同批选择的父级将同时启用，校验结果与请求中的排列顺序无关。
                for (var row : changing) {
                    String block = enabledParentBlock(row, tree, selected.keySet());
                    if (block != null) throw new BusinessException(2006, block, HttpStatus.BAD_REQUEST);
                }
            }
            if (!changing.isEmpty()) {
                verifyMaintenanceUse(scope, changing, enabled ? MaintenanceAction.ENABLE : MaintenanceAction.DISABLE,
                    confirmedImpact);
            }
            List<Runnable> audits = new ArrayList<>();
            String action = enabled ? "启用科目" : "停用科目";
            String reason = subjectChangeReason(changeReason);
            for (AccountingSubjectRecord subject : changing) {
                AccountingSubjectRecord next = subject.withEnabled(enabled);
                var audit = beginSubjectAudit(scope, action, subject);
                repository.save(scope, next);
                AccountingSubjectRecord written = requireWrittenSubject(scope, next);
                var history = recordChange(scope, written, action,
                    "科目状态变更为" + (enabled ? "启用" : "停用"), reason);
                selected.put(written.subjectCode(), written);
                var proof = new SubjectContentAuditProof(scope, history, written, action,
                    subjectAuditSnapshot(subject, false), subjectAuditFacts(written)
                        .put("changeReason", reason).put("confirmedImpact", confirmedImpact).toString());
                audits.add(() -> audit.appendSubjectContentChange(proof));
            }
            audits.forEach(Runnable::run);
            return subjectCodes.stream().map(code -> selected.get(code).toResponse()).toList();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectExportResponse exportCsv(String tenantCode, int year, String format) {
        return exportCsv(tenantCode, year, null, format);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectExportResponse exportCsv(String tenantCode, int year, String versionCode, String format) {
        return exportCsv(tenantCode, year, versionCode, format, null, null, null, null, null, null, null, null, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectExportResponse exportCsv(String tenantCode, int year, String versionCode, String format,
        List<String> subjectCodes, String keyword, String category, String level, String status, String source,
        String leaf, String auxiliaryRule) {
        return exportCsv(tenantCode, year, versionCode, format, subjectCodes, keyword, category, level, status, source,
            leaf, auxiliaryRule, false);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectExportResponse exportCsv(
        String tenantCode,
        int year,
        String versionCode,
        String format,
        List<String> subjectCodes,
        String keyword,
        String category,
        String level,
        String status,
        String source,
        String leaf,
        String auxiliaryRule,
        boolean showParents
    ) {
        var selection = exportRows(tenantCode, year, versionCode, subjectCodes, keyword, category, level, status, source,
            leaf, auxiliaryRule, showParents);
        boolean excel = isExcel(format);
        var file = excel ? exportExcel(tenantCode, year, selection.rows()) : exportCsvFile(tenantCode, year, format, selection.rows());
        if (tableRoutes != null) {
            if (businessAuditWriter == null) throw new IllegalStateException("科目导出审计未装配");
            try (var scope = tableRoutes.currentSubjectView(tenantCode, SubjectViewAction.EXPORT)) {
                var facts = AUDIT_JSON.createObjectNode().put("year", year).put("versionCode", selection.versionCode())
                    .put("format", excel ? "XLSX" : "CSV").put("rowCount", selection.rows().size())
                    .put("showParents", showParents && subjectCodes == null)
                    .put("keywordFiltered", subjectCodes == null && keyword != null && !keyword.isBlank());
                var exportedCodes = facts.putArray("subjectCodes");
                selection.rows().forEach(row -> exportedCodes.add(row.subjectCode()));
                var auditScope = tableRoutes.currentSubjectExportAuditAppend(scope);
                businessAuditWriter.begin(auditScope, new TenantBusinessAuditWriter.ActionFacts(
                    "04", "科目导出", "科目版本", selection.versionCode(), "科目导出"))
                    .appendSuccess("{}", facts.toString());
            }
        }
        return file;
    }

    private AccountingSubjectExportResponse exportCsvFile(String tenantCode, int year, String format,
        List<AccountingSubjectRecord> rows) {
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(2007, "当前仅支持 CSV 导出", HttpStatus.BAD_REQUEST);
        }
        StringBuilder content = new StringBuilder(String.join(",", subjectHeaders())).append("\r\n");
        rows.forEach(subject -> content.append(subjectExportCells(subject).stream()
            .map(CsvRecords::spreadsheetText).map(this::csv)
            .collect(java.util.stream.Collectors.joining(","))).append("\r\n"));
        return new AccountingSubjectExportResponse(
            tenantCode + "-" + year + "-accounting-subjects.csv",
            "text/csv;charset=UTF-8",
            content.toString()
        );
    }

    @Transactional(readOnly = true, isolation = Isolation.READ_COMMITTED)
    public AccountingSubjectExportResponse template(String format) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("科目模板下载未取得当前本企业权限");
        String tenantCode = permissions.currentPrincipal().homeTenantCode();
        try (var scope = tableRoutes.currentSubjectView(tenantCode, SubjectViewAction.EXPORT)) {
            var file = renderTemplate(format);
            scope.checkCurrentAction();
            return file;
        }
    }

    private AccountingSubjectExportResponse renderTemplate(String format) {
        if (isExcel(format)) {
            return new AccountingSubjectExportResponse(
                "accounting-subject-template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                AccountingSubjectXlsxSupport.toBase64ImportTemplate(List.of(
                    importSubjectHeaders(),
                    List.of("1002", "招商银行", "资产", "借", "启用", "示例行"),
                    List.of("", "专项共同科目", "共同", "借", "启用", "一级科目示例")
                ), List.of(
                    List.of("字段", "必填", "填写说明"),
                    List.of("上级科目编码", "否", "填写已有上级科目的编码；新增一级科目时留空。"),
                    List.of("科目名称", "是", "填写科目名称。"),
                    List.of("科目类别", "是", "资产、负债、共同、权益、成本、损益；新增下级须与上级一致。"),
                    List.of("借贷方向", "是", "借或贷；新增下级须与上级一致。"),
                    List.of("状态", "否", "启用或停用，留空时默认启用。"),
                    List.of("备注", "否", "填写需要补充说明的内容。"),
                    List.of("导入前", "", "请替换或删除示例行。科目编码由系统生成，请勿添加科目编码列。")
                ))
            );
        }
        if (!"csv".equalsIgnoreCase(format)) {
            throw new BusinessException(2024, "模板格式只支持 CSV 或 Excel", HttpStatus.BAD_REQUEST);
        }
        return new AccountingSubjectExportResponse(
            "accounting-subject-template.csv",
            "text/csv;charset=UTF-8",
            String.join(",", importSubjectHeaders()) + "\n1002,招商银行,资产,借,启用,示例行\n,专项共同科目,共同,借,启用,一级科目示例\n"
        );
    }

    private AccountingSubjectExportResponse exportExcel(String tenantCode, int year, List<AccountingSubjectRecord> subjects) {
        List<List<String>> rows = new ArrayList<>();
        rows.add(subjectHeaders());
        subjects.forEach(subject -> rows.add(subjectExportCells(subject)));
        return new AccountingSubjectExportResponse(
            tenantCode + "-" + year + "-accounting-subjects.xlsx",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            AccountingSubjectXlsxSupport.toBase64Workbook(rows)
        );
    }

    private static List<String> subjectExportCells(AccountingSubjectRecord subject) {
        return List.of(Objects.toString(subject.parentCode(), ""), subject.subjectCode(), subject.subjectName(),
            subject.category(), subject.direction(), subject.enabled() ? "启用" : "停用", Objects.toString(subject.remark(), ""));
    }

    private SubjectExportSelection exportRows(
        String tenantCode,
        int year,
        String versionCode,
        List<String> subjectCodes,
        String keyword,
        String category,
        String level,
        String status,
        String source,
        String leaf,
        String auxiliaryRule,
        boolean showParents
    ) {
        AccountingSubjectRepository.SubjectViewRead read = repository.readSubjectView(tenantCode, year, versionCode,
            SubjectViewAction.EXPORT);
        String selectedVersionCode = resolveSubjectViewVersionCode(read, versionCode, false);
        Set<String> selectedCodes = subjectCodes == null
            ? Set.of()
            : subjectCodes.stream().filter(code -> code != null && !code.isBlank()).map(String::trim).collect(java.util.stream.Collectors.toSet());
        var versionRows = read.subjects().stream().filter(subject -> selectedVersionCode.equals(subject.versionCode())).toList();
        var rows = versionRows.stream()
            .filter(subject -> subjectCodes != null
                ? selectedCodes.contains(subject.subjectCode())
                : matchesExportFilter(subject, keyword, category, level, status, source, leaf,
                    auxiliaryRule, read.auxiliaryRules().get(subject.subjectCode())))
            .toList();
        if (showParents && subjectCodes == null && !rows.isEmpty()) {
            var byCode = versionRows.stream().collect(java.util.stream.Collectors.toMap(
                AccountingSubjectRecord::subjectCode, Function.identity()));
            var included = new HashSet<String>();
            for (var row : rows) {
                var current = row;
                while (included.add(current.subjectCode()) && current.parentCode() != null && !current.parentCode().isEmpty()) {
                    var parent = byCode.get(current.parentCode());
                    if (parent == null || parent.level() != current.level() - 1) {
                        throw new TenantLifecycleFenceException("导出科目的父级链无法核实");
                    }
                    current = parent;
                }
            }
            rows = versionRows.stream().filter(row -> included.contains(row.subjectCode())).toList();
        }
        return new SubjectExportSelection(selectedVersionCode, rows);
    }

    private record SubjectExportSelection(String versionCode, List<AccountingSubjectRecord> rows) { }

    private boolean matchesExportFilter(
        AccountingSubjectRecord subject,
        String keyword,
        String category,
        String level,
        String status,
        String source,
        String leaf,
        String auxiliaryRule,
        Boolean hasAuxiliaryRule
    ) {
        if (keyword != null && !keyword.isBlank()) {
            String value = keyword.trim().toLowerCase(Locale.ROOT);
            if (!subject.subjectCode().toLowerCase(Locale.ROOT).contains(value)
                && !subject.subjectName().toLowerCase(Locale.ROOT).contains(value)) {
                return false;
            }
        }
        if (category != null && !category.isBlank() && !"all".equals(category) && !subject.category().equals(category)) {
            return false;
        }
        if (level != null && !level.isBlank() && !"all".equals(level) && !Integer.toString(subject.level()).equals(level)) {
            return false;
        }
        if ("enabled".equals(status) && !subject.enabled()) {
            return false;
        }
        if ("disabled".equals(status) && subject.enabled()) {
            return false;
        }
        if (source != null && !source.isBlank() && !"all".equals(source) && !subject.source().equals(source)) {
            return false;
        }
        if ("yes".equals(leaf) && !subject.leaf()) {
            return false;
        }
        if ("no".equals(leaf) && subject.leaf()) {
            return false;
        }
        if (!"yes".equals(auxiliaryRule) && !"no".equals(auxiliaryRule)) return true;
        if (hasAuxiliaryRule == null) throw new TenantLifecycleFenceException("无法核实导出科目的辅助规则范围");
        return hasAuxiliaryRule == "yes".equals(auxiliaryRule);
    }

    public AccountingSubjectImportResult importCsv(String tenantCode, int year, byte[] contentBytes) {
        return importCsv(tenantCode, year, null, contentBytes);
    }

    public AccountingSubjectImportResult importCsv(String tenantCode, int year, String versionCode, byte[] contentBytes) {
        if (subjectImportBatches != null) {
            return importSubjectBatch(tenantCode, year, versionCode, java.util.UUID.randomUUID().toString(), "CSV", contentBytes);
        }
        return importRows(tenantCode, year, versionCode, "CSV", AccountingSubjectImportRow.readCsv(contentBytes));
    }

    public AccountingSubjectImportResult importExcel(String tenantCode, int year, byte[] contentBytes) {
        return importExcel(tenantCode, year, null, contentBytes);
    }

    public AccountingSubjectImportResult importExcel(String tenantCode, int year, String versionCode, byte[] contentBytes) {
        if (subjectImportBatches != null) {
            return importSubjectBatch(tenantCode, year, versionCode, java.util.UUID.randomUUID().toString(), "XLSX", contentBytes);
        }
        return importRows(tenantCode, year, versionCode, "XLSX", AccountingSubjectXlsxSupport.readImportRows(contentBytes));
    }

    public AccountingSubjectImportResult importSubjectBatch(String tenantCode, int year, String versionCode,
        String requestKey, String format, byte[] contentBytes) {
        requireSubjectBatchStore(requestKey);
        if (!("CSV".equals(format) || "XLSX".equals(format)) || contentBytes == null) {
            throw new BusinessException(400101, "科目导入只支持 CSV 或 XLSX 文件", HttpStatus.BAD_REQUEST);
        }
        String selectedVersion = versionCode == null || versionCode.isBlank() ? null : versionCode.trim();
        var command = new SubjectImportRequest(year, selectedVersion, format);
        byte[] body = importJson(command).getBytes(StandardCharsets.UTF_8);
        byte[] fileDigest = sha256(contentBytes);
        Batch original = importTransaction(tenantCode, null, scope -> {
            Batch existing = subjectImportBatches.findSubjectBatch(scope, requestKey);
            if (existing != null) {
                subjectImportBatches.requireOriginal(existing, body, fileDigest);
                importBatchTarget(scope.getTenantCode(), command, existing);
                return existing;
            }
            var target = importTarget(scope, year, selectedVersion);
            Batch written = subjectImportBatches.insertSubjectBatch(scope, requestKey, body, fileDigest,
                SUBJECT_IMPORT_TEMPLATE, importJson(target));
            if (!target.equals(importBatchTarget(scope.getTenantCode(), command, written))) {
                throw new TenantLifecycleFenceException("科目导入目标写入结果不可核");
            }
            return written;
        });
        if (original.state() != Status.PROCESSING) return getSubjectImportBatch(tenantCode, requestKey);
        if (!SUBJECT_IMPORT_TEMPLATE.equals(original.templateVersion())) {
            throw new BusinessException(409105, "原导入模板版本暂不可续办", HttpStatus.CONFLICT);
        }

        List<AccountingSubjectImportRow> rows;
        List<String> headers;
        Map<String, Integer> headerColumns;
        boolean containsSubjectCode;
        try {
            rows = ("XLSX".equals(format) ? AccountingSubjectXlsxSupport.readImportRows(contentBytes)
                : AccountingSubjectImportRow.readCsv(contentBytes)).stream().filter(row -> !row.isBlank()).toList();
            headers = rows.isEmpty() ? List.of() : rows.getFirst().cells();
            containsSubjectCode = containsSubjectCodeColumn(headers);
            headerColumns = headers.isEmpty() || containsSubjectCode ? Map.of() : importHeaderColumns(headers);
        } catch (BusinessException invalidFile) {
            if (invalidFile.status() != HttpStatus.BAD_REQUEST) throw invalidFile;
            return importTransaction(tenantCode, null, scope -> {
                Batch batch = requireSameImportBatch(scope, requestKey, original.id());
                if (batch.state() == Status.PROCESSING) {
                    subjectImportBatches.finish(scope, batch, Status.FAILED, importJson(invalidFile.getMessage()));
                    batch = requireSameImportBatch(scope, requestKey, original.id());
                }
                return readSubjectImportResult(scope, batch);
            });
        }

        var target = readImportJson(original.frozenTarget(), AccountingSubjectVersionConfig.class);
        Set<String> expectedRows = new LinkedHashSet<>();
        for (int index = 1; index < rows.size(); index++) {
            var row = rows.get(index);
            String rowKey = subjectImportRowKey(format, row.number());
            if (!expectedRows.add(rowKey)) throw new TenantLifecycleFenceException("科目导入来源行身份重复");
            String rowError = containsSubjectCode ? "导入科目时不允许填写科目编码，请删除该列后重新导入"
                : hasValuesWithoutHeader(row.cells(), headers) ? "有内容的列缺少表头，请使用科目导入模板" : null;
            try {
                importStoredSubjectRow(tenantCode, requestKey, original.id(), target, format, row, rowKey, headerColumns, rowError);
            } catch (BusinessException failure) {
                if (failure.code() != 503101) throw failure;
                boolean confirmed = importTransaction(tenantCode, null, scope -> {
                    Batch batch = requireSameImportBatch(scope, requestKey, original.id());
                    return hasStoredSubjectImportRow(scope, batch, rowKey, target);
                });
                if (!confirmed) throw failure;
            }
        }
        return importTransaction(tenantCode, null, scope -> {
            Batch batch = requireSameImportBatch(scope, requestKey, original.id());
            if (batch.state() == Status.PROCESSING) {
                var stored = subjectImportBatches.listRows(scope, batch);
                var storedKeys = stored.stream().map(RowResult::key).collect(java.util.stream.Collectors.toSet());
                if (stored.size() != expectedRows.size() || !storedKeys.equals(expectedRows)) {
                    throw new TenantLifecycleFenceException("科目导入未形成完整的原行结果");
                }
                boolean hasFailures = stored.stream().anyMatch(row -> "FAILED".equals(row.status()));
                subjectImportBatches.finish(scope, batch, hasFailures ? Status.COMPLETED_WITH_ERRORS : Status.COMPLETED, null);
                batch = requireSameImportBatch(scope, requestKey, original.id());
            }
            return readSubjectImportResult(scope, batch);
        });
    }

    public AccountingSubjectImportResult getSubjectImportBatch(String tenantCode, String requestKey) {
        requireSubjectBatchStore(requestKey);
        return importTransaction(tenantCode, null, scope -> {
            Batch batch = subjectImportBatches.findSubjectBatch(scope, requestKey);
            if (batch == null) throw new BusinessException(2004, "原科目导入批次未找到", HttpStatus.NOT_FOUND);
            return readSubjectImportResult(scope, batch);
        });
    }

    private void importStoredSubjectRow(String tenantCode, String requestKey, long batchId, AccountingSubjectVersionConfig target,
        String format, AccountingSubjectImportRow row, String rowKey, Map<String, Integer> columns, String rowError) {
        if (rowError != null) {
            persistImportFailure(tenantCode, requestKey, batchId, target, row, rowKey, rowError);
            return;
        }
        var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
        var rejection = new AtomicReference<String>();
        try {
            importTransaction(tenantCode, completion, scope -> {
                Batch batch = requireSameImportBatch(scope, requestKey, batchId);
                if (hasStoredSubjectImportRow(scope, batch, rowKey, target)) return null;
                requireFrozenImportTarget(scope, batch, target);
                AccountingSubjectResponse written;
                try {
                    written = importSubjectRow(scope, target.year(), target.versionCode(), row.cells(), columns,
                        new SubjectImportRowAudit(format, row.number(), Long.toString(batchId), rowKey));
                } catch (BusinessException invalidRow) {
                    if (invalidRow.status() == HttpStatus.BAD_REQUEST || invalidRow.status() == HttpStatus.NOT_FOUND
                        || invalidRow.status() == HttpStatus.CONFLICT) rejection.set(invalidRow.getMessage());
                    throw invalidRow;
                }
                assertImportedSubjectIdentity(written, target);
                subjectImportBatches.insertRow(scope, batch, new RowResult(rowKey, "SUCCEEDED", importJson(written)));
                return null;
            });
        } catch (RuntimeException failure) {
            if (completion.get() != TransactionSynchronization.STATUS_ROLLED_BACK) throw failure;
            if (rejection.get() == null) throw failure;
            persistImportFailure(tenantCode, requestKey, batchId, target, row, rowKey, rejection.get());
        }
    }

    private void persistImportFailure(String tenantCode, String requestKey, long batchId, AccountingSubjectVersionConfig target,
        AccountingSubjectImportRow row, String rowKey, String error) {
        importTransaction(tenantCode, null, scope -> {
            Batch batch = requireSameImportBatch(scope, requestKey, batchId);
            if (hasStoredSubjectImportRow(scope, batch, rowKey, target)) return null;
            requireFrozenImportTarget(scope, batch, target);
            subjectImportBatches.insertRow(scope, batch, new RowResult(rowKey, "FAILED",
                importJson(new AccountingSubjectImportError(row.number(), error))));
            return null;
        });
    }

    private boolean hasStoredSubjectImportRow(SubjectContentWriteScope scope, Batch batch, String rowKey,
        AccountingSubjectVersionConfig target) {
        RowResult stored = subjectImportBatches.findRow(scope, batch, rowKey);
        if (stored == null) return false;
        if (!rowKey.equals(stored.key())) throw new TenantLifecycleFenceException("科目导入原行身份不可核");
        readSubjectImportRow(stored, target);
        return true;
    }

    private AccountingSubjectImportResult readSubjectImportResult(SubjectContentWriteScope scope, Batch batch) {
        var request = readImportJson(new String(batch.requestBody(), StandardCharsets.UTF_8), SubjectImportRequest.class);
        var target = importBatchTarget(scope.getTenantCode(), request, batch);
        String rowPrefix = "XLSX".equals(request.format()) ? "XLSX:sheet1:" : "CSV:";
        var imported = new ArrayList<AccountingSubjectResponse>();
        var errors = new ArrayList<AccountingSubjectImportError>();
        for (var row : subjectImportBatches.listRows(scope, batch)) {
            if (row.key() == null || !row.key().startsWith(rowPrefix)
                || !row.key().substring(rowPrefix.length()).matches("[0-9]{10}")) {
                throw new TenantLifecycleFenceException("科目导入原行身份不可核");
            }
            var result = readSubjectImportRow(row, target);
            if (result.subject() != null) imported.add(result.subject());
            else errors.add(result.error());
        }
        Status state = batch.state();
        if ((state == Status.COMPLETED && !errors.isEmpty()) || (state == Status.COMPLETED_WITH_ERRORS && errors.isEmpty())) {
            throw new TenantLifecycleFenceException("科目导入批次状态与行结果不一致");
        }
        String failureReason = state == Status.FAILED ? readImportJson(batch.resultJson(), String.class) : null;
        return new AccountingSubjectImportResult(imported.size(), errors.size(), List.copyOf(errors), List.copyOf(imported),
            Long.toString(batch.id()), batch.status(), failureReason);
    }

    private record StoredSubjectImportRow(AccountingSubjectResponse subject, AccountingSubjectImportError error) { }

    private StoredSubjectImportRow readSubjectImportRow(RowResult row, AccountingSubjectVersionConfig target) {
        if ("SUCCEEDED".equals(row.status())) {
            var subject = readImportJson(row.json(), AccountingSubjectResponse.class);
            assertImportedSubjectIdentity(subject, target);
            return new StoredSubjectImportRow(subject, null);
        }
        if ("FAILED".equals(row.status())) {
            var error = readImportJson(row.json(), AccountingSubjectImportError.class);
            int rowNumber = error.rowNumber();
            if (rowNumber <= 0 || error.message() == null || !row.key().endsWith(":" + paddedImportRow(rowNumber))) {
                throw new TenantLifecycleFenceException("科目导入失败行结果不可核");
            }
            return new StoredSubjectImportRow(null, error);
        }
        throw new TenantLifecycleFenceException("科目导入原行状态不可核");
    }

    private static void assertImportedSubjectIdentity(AccountingSubjectResponse subject, AccountingSubjectVersionConfig target) {
        if (!target.tenantCode().equals(subject.tenantCode()) || subject.year() != target.year()
            || !target.versionCode().equals(subject.versionCode()) || subject.subjectId() == null || subject.subjectId().isBlank()) {
            throw new TenantLifecycleFenceException("科目导入新科目身份不可核");
        }
    }

    private Batch requireSameImportBatch(SubjectContentWriteScope scope, String requestKey, long batchId) {
        Batch batch = subjectImportBatches.findSubjectBatch(scope, requestKey);
        if (batch == null || batch.id() != batchId) throw new TenantLifecycleFenceException("原科目导入批次不可核");
        return batch;
    }

    private void requireFrozenImportTarget(SubjectContentWriteScope scope, Batch batch, AccountingSubjectVersionConfig target) {
        if (batch.state() != Status.PROCESSING || !target.equals(readImportJson(batch.frozenTarget(), AccountingSubjectVersionConfig.class))
            || !target.equals(importTarget(scope, target.year(), target.versionCode()))) {
            throw new BusinessException(409102, "导入批次状态或原目标科目版本已变化", HttpStatus.CONFLICT);
        }
    }

    private AccountingSubjectVersionConfig importBatchTarget(String tenantCode, SubjectImportRequest command, Batch batch) {
        var target = readImportJson(batch.frozenTarget(), AccountingSubjectVersionConfig.class);
        if (!tenantCode.equals(target.tenantCode()) || command.year() != target.year() || target.versionCode() == null
            || target.versionCode().isBlank() || command.versionCode() != null && !command.versionCode().equals(target.versionCode())
            || !("XLSX".equals(command.format()) || "CSV".equals(command.format()))) {
            throw new TenantLifecycleFenceException("科目导入目标身份不可核");
        }
        return target;
    }

    private void requireSubjectBatchStore(String requestKey) {
        if (requestKey == null || requestKey.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(requestKey)
            || requestKey.getBytes(StandardCharsets.UTF_8).length > 256 || requestKey.codePoints().anyMatch(Character::isISOControl)) {
            throw new BusinessException(400101, "科目导入请求编号无效", HttpStatus.BAD_REQUEST);
        }
        if (subjectImportBatches == null || subjectJson == null) throw new TenantLifecycleFenceException("科目导入批次服务未接线");
        requireIndependentSubjectImport();
    }

    private <T> T importTransaction(String tenantCode, AtomicInteger rowCompletion, Function<SubjectContentWriteScope, T> operation) {
        var completion = rowCompletion == null ? new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN) : rowCompletion;
        T result;
        try {
            result = subjectWriteTransaction.execute(status -> {
                if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("科目导入需要独立事务");
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int outcome) { completion.set(outcome); }
                });
                try (var scope = currentContentWriteScope(tenantCode, TenantTableRouteService.SubjectContentWriteAction.IMPORT)) {
                    T value = operation.apply(scope);
                    scope.checkCurrentAction();
                    return value;
                }
            });
        } catch (RuntimeException failure) {
            if (completion.get() == TransactionSynchronization.STATUS_ROLLED_BACK) throw failure;
            throw unknownImportResult();
        }
        if (completion.get() != TransactionSynchronization.STATUS_COMMITTED) throw unknownImportResult();
        return result;
    }

    private static BusinessException unknownImportResult() {
        return new BusinessException(503101, "导入结果未确认，请按原请求编号查询或续办", HttpStatus.SERVICE_UNAVAILABLE);
    }

    private String importJson(Object value) {
        try { return subjectJson.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new TenantLifecycleFenceException("科目导入批次内容无法保存"); }
    }

    private <T> T readImportJson(String value, Class<T> type) {
        try { return Objects.requireNonNull(subjectJson.readValue(value, type)); }
        catch (JsonProcessingException | IllegalArgumentException | NullPointerException invalid) {
            throw new TenantLifecycleFenceException("原科目导入事实无法回读");
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException("SHA-256 不可用", impossible); }
    }

    private static String subjectImportRowKey(String format, int rowNumber) {
        return ("XLSX".equals(format) ? "XLSX:sheet1:" : "CSV:") + paddedImportRow(rowNumber);
    }

    private static String paddedImportRow(int rowNumber) {
        return String.format(Locale.ROOT, "%010d", rowNumber);
    }

    private record SubjectImportRequest(int year, String versionCode, String format) { }

    private void requireIndependentSubjectImport() {
        if (subjectWriteTransaction == null || TransactionSynchronizationManager.isActualTransactionActive()
            || TransactionSynchronizationManager.isSynchronizationActive()
            || (subjectWriteTransaction.getTransactionManager() instanceof ResourceTransactionManager manager
                && TransactionSynchronizationManager.hasResource(manager.getResourceFactory()))) {
            throw new TenantLifecycleFenceException("科目逐行导入需要独立主库事务");
        }
    }

    private AccountingSubjectImportResult importRows(String tenantCode, int year, String versionCode,
        String format, List<AccountingSubjectImportRow> sourceRows) {
        requireIndependentSubjectImport();
        var target = subjectWriteTransaction.execute(status -> {
            if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("科目导入目标需要独立核对");
            try (var scope = currentContentWriteScope(tenantCode, TenantTableRouteService.SubjectContentWriteAction.IMPORT)) {
                return importTarget(scope, year, versionCode);
            }
        });
        if (target == null) throw new TenantLifecycleFenceException("科目导入目标不可核");
        List<AccountingSubjectImportError> errors = new ArrayList<>();
        List<AccountingSubjectResponse> importedSubjects = new ArrayList<>();
        var rows = sourceRows.stream().filter(row -> !row.isBlank()).iterator();
        List<String> headers = rows.hasNext() ? rows.next().cells() : List.of();
        boolean containsSubjectCodeColumn = containsSubjectCodeColumn(headers);
        var headerColumns = headers.isEmpty() || containsSubjectCodeColumn ? Map.<String, Integer>of() : importHeaderColumns(headers);
        while (rows.hasNext()) {
            AccountingSubjectImportRow row = rows.next();
            int rowNumber = row.number();
            if (containsSubjectCodeColumn) {
                errors.add(new AccountingSubjectImportError(rowNumber, "导入科目时不允许填写科目编码，请删除该列后重新导入"));
                continue;
            }
            if (hasValuesWithoutHeader(row.cells(), headers)) {
                errors.add(new AccountingSubjectImportError(rowNumber, "有内容的列缺少表头，请使用科目导入模板"));
                continue;
            }
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                var written = subjectWriteTransaction.execute(status -> {
                    if (!status.isNewTransaction()) throw new TenantLifecycleFenceException("科目导入行没有独立事务");
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCompletion(int result) {
                            completion.set(result);
                        }
                    });
                    try (var scope = currentContentWriteScope(tenantCode, TenantTableRouteService.SubjectContentWriteAction.IMPORT)) {
                        if (!target.equals(importTarget(scope, year, versionCode))) {
                            throw new BusinessException(409102, "导入目标科目版本已变化", HttpStatus.CONFLICT);
                        }
                        return importSubjectRow(scope, year, target.versionCode(), row.cells(), headerColumns,
                            new SubjectImportRowAudit(format, rowNumber));
                    }
                });
                if (written == null || completion.get() != TransactionSynchronization.STATUS_COMMITTED) {
                    throw new TenantLifecycleFenceException("科目导入行未确认提交");
                }
                importedSubjects.add(written);
            } catch (RuntimeException failure) {
                int outcome = completion.get();
                if (outcome != TransactionSynchronization.STATUS_ROLLED_BACK) {
                    String reason = outcome == TransactionSynchronization.STATUS_COMMITTED
                        ? "本行已提交，结果未返回，请先查询。" : "本行结果未确认，前面已提交的科目可能保留，请先查询。";
                    throw new BusinessException(503101, "导入在第" + rowNumber
                        + "行中止。" + reason, HttpStatus.SERVICE_UNAVAILABLE);
                }
                String reason = failure instanceof BusinessException business ? business.getMessage() : "本行处理失败，未写入";
                errors.add(new AccountingSubjectImportError(rowNumber, reason));
            }
        }
        return new AccountingSubjectImportResult(importedSubjects.size(), errors.size(), errors, importedSubjects);
    }

    private AccountingSubjectVersionConfig importTarget(SubjectContentWriteScope scope, int year, String versionCode) {
        String selected = resolveVersionCode(scope, year, versionCode);
        ensureVersionEditable(scope, year, selected);
        var versions = repository.findContentVersionSummaries(scope, year).stream()
            .filter(version -> selected.equals(version.versionCode())).toList();
        if (versions.size() != 1) throw new TenantLifecycleFenceException("科目导入目标不可核");
        return versions.getFirst();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markUsed(String tenantCode, int year, String subjectCode, String usage) {
        markUsed(tenantCode, year, null, subjectCode, usage);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markUsed(String tenantCode, int year, String versionCode, String subjectCode, String usage) {
        throw new TenantLifecycleFenceException("科目引用标记必须使用已核验的业务或企业创建作用域");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String requireEnabledVersionForBusinessWrite(String tenantCode, int year) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new TenantLifecycleFenceException("业务科目版本检查必须处于可写的READ_COMMITTED事务中");
        }
        throw new TenantLifecycleFenceException("业务科目年度必须由可信业务路由解析");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireEnabledVersionForBusinessWrite(String tenantCode, int year, String versionCode) {
        throw new TenantLifecycleFenceException("业务科目年度必须由可信业务路由解析");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String requireEnabledVersionForBusinessWrite(AccountingBusinessReadScope scope) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !Integer.valueOf(TransactionDefinition.ISOLATION_READ_COMMITTED)
                .equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel())) {
            throw new TenantLifecycleFenceException("业务科目版本检查必须处于可写的READ_COMMITTED事务中");
        }
        if (scope == null) throw new TenantLifecycleFenceException("业务科目年度上下文无效");
        scope.beforeSql();
        boolean claimed = false;
        try {
            AccountingBusinessReadScope.requireForSql(scope);
            claimed = true;
            if (scope.getVersionCode() == null || scope.getVersionCode().isBlank()) {
                throw new TenantLifecycleFenceException("可信业务科目版本无效");
            }
            return scope.getVersionCode();
        } finally {
            if (claimed) scope.afterSql();
        }
    }

    /**
     * 资产分类企业初始化在生命周期围栏落库前登记科目引用的受控入口。
     * 创建能力和当前事务由 ProvisioningContext 校验，普通 markUsed() 仍保持
     * 生命周期守卫，不允许借此入口绕过企业写边界。
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void markUsedForProvisioning(
        TenantService.ProvisioningContext provisioningContext,
        int year,
        String subjectCode,
        String usage
    ) {
        if (provisioningContext == null) {
            throw new TenantLifecycleFenceException("企业初始化必须由持有创建能力的企业创建事务发起");
        }
        String tenantCode = provisioningContext.tenantCode();
        transactionWriteLock.lock(tenantCode);
        lockSystem();
        String versionCode = resolveVersionCodeForRead(tenantCode, year, null,
            repository.findVersions(provisioningContext, year));
        repository.markUsed(provisioningContext, year, versionCode, subjectCode, usage);
    }

    private AccountingSubjectReferenceItemResponse referenceItem(
        AccountingSubjectRepository.SubjectBusinessReference reference) {
        String moduleName = reference.referenceType().startsWith("期初") ? "期初余额"
            : reference.referenceType().contains("凭证") || reference.referenceType().contains("分录")
                ? "凭证管理"
            : reference.referenceType().contains("报表") ? "财务报表"
            : reference.referenceType().contains("资产") || reference.referenceType().contains("折旧")
                ? "固定资产"
            : reference.referenceType().contains("资金") ? "资金管理"
            : reference.referenceType().contains("辅助") ? "辅助核算"
            : reference.referenceType().contains("期间") ? "会计期间" : "业务配置";
        String impact = "该科目在" + reference.referenceType() + "中存在实际引用（"
            + reference.status() + "；" + reference.periodClassification() + "），删除会影响业务追溯。";
        String suggestion = "请先调整对应业务记录或配置；如涉及已结账期间，保留其原始来源绑定。";
        return new AccountingSubjectReferenceItemResponse(
            moduleName,
            reference.referenceType(),
            "阻止删除",
            impact,
            suggestion
        );
    }

    private List<AccountingSubjectReferenceItemResponse> businessReferenceItems(
        SubjectReferenceReadScope scope, AccountingSubjectRecord subject) {
        return repository.findSubjectBusinessReferences(scope, subject.year(), subject.versionCode(),
            List.of(subject), false).stream().map(this::referenceItem).distinct().toList();
    }

    private List<AccountingSubjectRepository.SubjectBusinessReference> maintenanceReferences(
        SubjectReferenceReadScope scope, AccountingSubjectRecord subject) {
        return repository.findSubjectBusinessReferences(scope, subject.year(), subject.versionCode(), List.of(subject), false);
    }

    private enum MaintenanceAction { ADD_CHILD, ENABLE, DISABLE }

    private void verifyMaintenanceUse(SubjectContentWriteScope parent, List<AccountingSubjectRecord> subjects,
        MaintenanceAction action, boolean confirmedImpact) {
        var first = subjects.getFirst();
        var references = repository.findSubjectBusinessReferences(tableRoutes.currentSubjectReferenceRead(parent),
            first.year(), first.versionCode(), subjects, false);
        checkMaintenanceReferences(references, action, confirmedImpact);
    }

    private static void checkMaintenanceReferences(List<AccountingSubjectRepository.SubjectBusinessReference> references,
        MaintenanceAction action, boolean confirmedImpact) {
        int errorCode = action == MaintenanceAction.ADD_CHILD ? 2034 : 2006;
        if (action != MaintenanceAction.ENABLE) {
            var groups = references.stream()
                .filter(reference -> reference.maintenanceUse() == AccountingSubjectRepository.ReferenceUse.CURRENT_RULE
                    && reference.groupMemberCount() > 0)
                .toList();
            if (!groups.isEmpty()) {
                String names = groups.stream().map(AccountingSubjectRepository.SubjectBusinessReference::ruleName)
                    .filter(name -> name != null && !name.isBlank()).distinct().sorted()
                    .collect(java.util.stream.Collectors.joining("、"));
                String impact = names.isEmpty() ? "" : "（" + names + "）";
                String advice = groups.stream().anyMatch(group -> group.groupMemberCount() == 2)
                    ? "其中有仅含两个成员的科目组。请先停用原科目组规则（必要时改建单科目规则），或先将此成员替换为其他启用末级科目。"
                    : "请在辅助核算的规则模板中处理关联规则后重试。";
                throw new BusinessException(errorCode, "启用或待校验的辅助规则科目组" + impact
                    + "仍引用目标科目。" + advice, HttpStatus.BAD_REQUEST);
            }
        }
        for (var reference : references) {
            switch (reference.maintenanceUse()) {
                case HISTORY -> { }
                case CURRENT_REPORT -> {
                    if (action == MaintenanceAction.DISABLE) throw new BusinessException(errorCode,
                        "请先在报表模板中调整或停用当前取数来源", HttpStatus.BAD_REQUEST);
                }
                case CURRENT_INPUT, CURRENT_RULE -> {
                    if (action != MaintenanceAction.ENABLE) throw new BusinessException(errorCode,
                        reference.referenceType() + "仍依赖当前启用末级科目，请先在所属业务中处理后重试", HttpStatus.BAD_REQUEST);
                }
                case CURRENT_VOUCHER -> {
                    if (action != MaintenanceAction.ENABLE) throw new BusinessException(errorCode,
                        "未记账凭证仍引用此科目，请在凭证业务中调整原分录；待复核或已审核凭证须先按权限退回草稿",
                        HttpStatus.BAD_REQUEST);
                }
                case UNKNOWN -> throw new BusinessException(errorCode,
                    reference.referenceType() + "的归属或使用状态未核实，暂不能继续", HttpStatus.BAD_REQUEST);
            }
        }
        if (action == MaintenanceAction.DISABLE && !references.isEmpty() && !confirmedImpact) {
            throw new BusinessException(errorCode, "请确认仅停用未来使用，并保留历史引用", HttpStatus.BAD_REQUEST);
        }
    }

    private void verifyEditReferences(SubjectContentWriteScope parent, AccountingSubjectRecord before,
        AccountingSubjectRecord after, boolean renamed) {
        if (!renamed) return;
        var scope = tableRoutes.currentSubjectReferenceRead(parent);
        var current = maintenanceReferences(scope, before);
        // 仅按名称匹配的期初辅助规则可能因改名改变取数语义。其他来源继续保留原始绑定和历史。
        var prior = verifiedRuleScopes(current);
        var proposed = verifiedRuleScopes(maintenanceReferences(scope, after));
        if (!prior.equals(proposed)) {
            throw new BusinessException(2034, "名称变更会改变启用辅助规则的适用范围，请先核对辅助规则", HttpStatus.BAD_REQUEST);
        }
    }

    private Set<String> verifiedRuleScopes(List<AccountingSubjectRepository.SubjectBusinessReference> references) {
        Set<String> scopes = new LinkedHashSet<>();
        for (var reference : references) {
            if (reference.maintenanceUse() == AccountingSubjectRepository.ReferenceUse.UNKNOWN) {
                throw new BusinessException(2034, reference.referenceType() + "的归属或使用状态未核实", HttpStatus.BAD_REQUEST);
            }
            if (reference.maintenanceUse() == AccountingSubjectRepository.ReferenceUse.CURRENT_RULE) {
                scopes.add(reference.ruleScope());
            }
        }
        return scopes;
    }

    private String subjectChangeReason(String value) {
        if (value == null) return "调用未提供变更原因";
        String reason = value.trim();
        if (reason.isEmpty() || reason.codePointCount(0, reason.length()) > 1024) {
            throw new BusinessException(4002, "变更原因须为1至1024个字符", HttpStatus.BAD_REQUEST);
        }
        return reason;
    }

    private AccountingSubjectResponse importSubjectRow(SubjectContentWriteScope scope, int year,
        String versionCode, List<String> cells, Map<String, Integer> columns, SubjectImportRowAudit importRow) {
        String tenantCode = scope.getTenantCode();
        String parentCode = importCell(cells, columns, "上级科目编码").trim();
        String subjectName = importCell(cells, columns, "科目名称").trim();
        String category = importCell(cells, columns, "科目类别").trim();
        String direction = importCell(cells, columns, "借贷方向").trim();
        String status = importCell(cells, columns, "状态").trim();
        String remark = importCell(cells, columns, "备注");
        validateSubjectName(subjectName);
        validateCategory(category);
        validateDirection(direction);
        if (!status.isEmpty() && !"启用".equals(status) && !"停用".equals(status)) {
            throw new BusinessException(400101, "科目状态只能填写启用或停用", HttpStatus.BAD_REQUEST);
        }
        if (parentCode.isBlank()) {
            return createRoot(scope,
                tenantCode,
                year,
                versionCode,
                subjectName,
                category,
                direction,
                !"停用".equals(status),
                "导入生成",
                remark,
                "",
                importRow
            );
        }
        AccountingSubjectRecord parent = repository.find(scope, year, versionCode, parentCode)
            .orElseThrow(() -> new BusinessException(2004, "上级科目不存在", HttpStatus.NOT_FOUND));
        if (!parent.enabled()) {
            throw new BusinessException(2010, "父级科目已停用", HttpStatus.BAD_REQUEST);
        }
        if (!parent.category().equals(category)) {
            throw new BusinessException(2011, "与上级类别不一致", HttpStatus.BAD_REQUEST);
        }
        if (!parent.direction().equals(direction)) {
            throw new BusinessException(2012, "与上级借贷方向不一致", HttpStatus.BAD_REQUEST);
        }
        boolean enabled = !"停用".equals(status);
        return createChild(scope, tenantCode, year, versionCode, parentCode, subjectName, enabled,
            "导入生成", remark, importRow);
    }

    private AccountingSubjectRecord findRecord(SubjectContentWriteScope scope, int year,
        String versionCode, String subjectCode) {
        return repository.find(scope, year, versionCode, subjectCode)
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
    }

    private Map<String, Integer> importHeaderColumns(List<String> headers) {
        List<String> allowed = importSubjectHeaders();
        Map<String, Integer> columns = new LinkedHashMap<>();
        for (int index = 0; index < headers.size(); index++) {
            String header = headers.get(index).trim();
            if (header.isEmpty()) continue;
            if (!allowed.contains(header) || columns.putIfAbsent(header, index) != null) {
                throw new BusinessException(400101, "科目导入表头含有不支持或重复的列，请使用科目导入模板", HttpStatus.BAD_REQUEST);
            }
        }
        for (String required : List.of("科目名称", "科目类别", "借贷方向")) {
            if (!columns.containsKey(required)) {
                throw new BusinessException(400101, "科目导入表头缺少" + required, HttpStatus.BAD_REQUEST);
            }
        }
        return columns;
    }

    private String importCell(List<String> cells, Map<String, Integer> columns, String header) {
        Integer index = columns.get(header);
        return index == null || index >= cells.size() ? "" : cells.get(index);
    }

    private boolean hasValuesWithoutHeader(List<String> cells, List<String> headers) {
        for (int index = 0; index < cells.size(); index++) {
            if (!cells.get(index).isBlank() && (index >= headers.size() || headers.get(index).isBlank())) return true;
        }
        return false;
    }

    private String csv(String value) {
        if (value == null) {
            return "";
        }
        if (value.contains(",") || value.contains("\"") || value.contains("\n") || value.contains("\r")) {
            return "\"" + value.replace("\"", "\"\"") + "\"";
        }
        return value;
    }

    private List<String> subjectHeaders() {
        return List.of("上级科目编码", "科目编码", "科目名称", "科目类别", "借贷方向", "状态", "备注");
    }

    private List<String> importSubjectHeaders() {
        return List.of("上级科目编码", "科目名称", "科目类别", "借贷方向", "状态", "备注");
    }

    private boolean containsSubjectCodeColumn(List<String> headers) {
        return headers.stream().anyMatch(header -> "科目编码".equals(header == null ? "" : header.trim()));
    }

    private boolean isExcel(String format) {
        return "excel".equalsIgnoreCase(format) || "xlsx".equalsIgnoreCase(format);
    }

    private String nextChildCode(SubjectContentWriteScope scope, int year, String versionCode,
        AccountingSubjectRecord parent) {
        Map<String, AccountingSubjectRecord> subjectsByCode = new HashMap<>();
        boolean hasChildren = false;
        for (var record : repository.findByTenantYearAndVersion(scope, year, versionCode)) {
            if (record.year() != year || !versionCode.equals(record.versionCode())
                || !scope.getTenantCode().equals(record.tenantCode())
                || subjectsByCode.putIfAbsent(record.subjectCode(), record) != null) {
                throw new TenantLifecycleFenceException("科目版本内的编码或归属不唯一");
            }
            if (parent.subjectCode().equals(record.parentCode())) hasChildren = true;
        }
        if (parent.level() < 1 || !parent.equals(subjectsByCode.get(parent.subjectCode()))
            || parent.leaf() == hasChildren) throw new TenantLifecycleFenceException("父科目层级或末级标志与实际科目树不符");
        AccountingSubjectRecord ancestor = parent;
        for (int level = parent.level(); level > 0; level--) {
            String code = ancestor.subjectCode();
            if (ancestor.level() != level || code == null || !code.matches("[0-9]{4}([0-9]{2}){0,3}")
                || code.length() != 2 + 2 * level || !parent.category().equals(ancestor.category())
                || code.charAt(0) != firstDigitForCategory(ancestor.category())) {
                throw new TenantLifecycleFenceException("父科目编码、级次或根类别不一致");
            }
            if (!ancestor.enabled()) throw new BusinessException(2010, "上级科目已停用，不能新增下级", HttpStatus.BAD_REQUEST);
            if (level == 1) {
                if (!Objects.toString(ancestor.parentCode(), "").isEmpty()) throw new TenantLifecycleFenceException("一级科目上级关系无效");
            } else {
                String expectedParent = code.substring(0, code.length() - 2);
                if (!expectedParent.equals(ancestor.parentCode())) throw new TenantLifecycleFenceException("父科目层级链断开");
                ancestor = subjectsByCode.get(expectedParent);
                if (ancestor == null || ancestor.leaf()) throw new TenantLifecycleFenceException("父科目层级链断开");
            }
        }
        return firstFreeChildCode(subjectsByCode.keySet(), parent.subjectCode());
    }

    private String firstFreeChildCode(Set<String> usedCodes, String parentCode) {
        for (int index = 1; index <= 99; index++) {
            String candidate = parentCode + "%02d".formatted(index);
            if (!usedCodes.contains(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(2005, "下级科目编码已用完", HttpStatus.BAD_REQUEST);
    }

    private String nextRootCode(SubjectContentWriteScope scope, int year, String versionCode, String category) {
        Set<String> usedCodes = repository.findByTenantYearAndVersion(scope, year, versionCode).stream()
            .filter(record -> record.level() == 1)
            .map(AccountingSubjectRecord::subjectCode)
            .collect(java.util.stream.Collectors.toSet());
        return nextRootCode(usedCodes, category);
    }

    private String nextRootCode(Set<String> usedCodes, String category) {
        char prefix = firstDigitForCategory(category);
        for (int index = 1; index <= 999; index++) {
            String candidate = prefix + "%03d".formatted(index);
            if (!usedCodes.contains(candidate)) {
                return candidate;
            }
        }
        throw new BusinessException(2017, category + "类一级科目编码已用完", HttpStatus.BAD_REQUEST);
    }

    private String validateRequestedRootCode(SubjectContentWriteScope scope, int year, String versionCode,
        String subjectCode, String category) {
        if (!subjectCode.matches("\\d{4}")) {
            throw new BusinessException(2018, "一级科目编码必须为 4 位数字", HttpStatus.BAD_REQUEST);
        }
        if (subjectCode.charAt(0) != firstDigitForCategory(category)) {
            throw new BusinessException(2019, "科目编码首位与科目类别不一致", HttpStatus.BAD_REQUEST);
        }
        if (repository.find(scope, year, versionCode, subjectCode).isPresent()) {
            throw new BusinessException(2020, "编码 " + subjectCode + " 已存在", HttpStatus.BAD_REQUEST);
        }
        return subjectCode;
    }

    private void validateSubjectName(String subjectName) {
        if (subjectName == null || subjectName.isBlank()) {
            throw new BusinessException(2008, "科目名称不能为空", HttpStatus.BAD_REQUEST);
        }
        String name = subjectName.trim();
        if (name.codePointCount(0, name.length()) > 128 || name.lines().count() != 1
            || name.indexOf('\u2028') >= 0 || name.indexOf('\u2029') >= 0) {
            throw new BusinessException(4002, "科目名称须为单行且不超过128个字符", HttpStatus.BAD_REQUEST);
        }
    }

    private String validateSubjectRemark(String remark) {
        if (remark == null) return "";
        if (remark.codePointCount(0, remark.length()) > 512) {
            throw new BusinessException(4002, "科目备注不能超过512个字符", HttpStatus.BAD_REQUEST);
        }
        return remark;
    }

    private String validateCategory(String category) {
        if (category == null || category.isBlank()) {
            throw new BusinessException(2015, "科目类别不能为空", HttpStatus.BAD_REQUEST);
        }
        return switch (category.trim()) {
            case "资产", "负债", "共同", "权益", "成本", "损益" -> category.trim();
            default -> throw new BusinessException(2015, "科目类别不正确", HttpStatus.BAD_REQUEST);
        };
    }

    private String validateDirection(String direction) {
        if (direction == null || direction.isBlank()) {
            throw new BusinessException(2016, "借贷方向不能为空", HttpStatus.BAD_REQUEST);
        }
        return switch (direction.trim()) {
            case "借", "贷" -> direction.trim();
            default -> throw new BusinessException(2016, "借贷方向不正确", HttpStatus.BAD_REQUEST);
        };
    }

    private char firstDigitForCategory(String category) {
        return switch (category) {
            case "资产" -> '1';
            case "负债" -> '2';
            case "共同" -> '3';
            case "权益" -> '4';
            case "成本" -> '5';
            case "损益" -> '6';
            default -> throw new BusinessException(2015, "科目类别不正确", HttpStatus.BAD_REQUEST);
        };
    }

    private String versionCode(String tenantCode, int year) {
        return tenantCode + "-" + year + "-v1";
    }

    private static String unusedInitializationVersionCode(String tenantCode, int year, List<String> occupiedCodes) {
        String prefix = tenantCode + "-" + year + "-v";
        if (occupiedCodes == null || occupiedCodes.stream().anyMatch(code -> code == null || !code.startsWith(prefix))) {
            throw new TenantLifecycleFenceException("科目版本码完整占用范围无法核实");
        }
        var occupied = Set.copyOf(occupiedCodes);
        for (long number = 1; number <= (long) occupied.size() + 1; number++) {
            String candidate = prefix + number;
            if (candidate.length() > 64) break;
            if (!occupied.contains(candidate)) return candidate;
        }
        throw new BusinessException(2025, "没有可用的科目版本码", HttpStatus.CONFLICT);
    }

    private static String systemPresetVersionCode(int year) {
        return "SYS-SMALL-" + year + "-v1";
    }

    private static String generalSystemPresetVersionCode(int year) {
        return "SYS-GENERAL-" + year + "-v1";
    }

    /** 01从所选会计准则、建账财政年度确定04来源；旧字段只确认所见版本。 */
    public static String initializationPresetCode(AccountingStandard standard, int fiscalYear, String assertedVersionCode) {
        String selected = switch (standard) {
            case small -> systemPresetVersionCode(fiscalYear);
            case enterprise -> fiscalYear == 2026 ? SystemSubjectFixedDefinition.GENERAL_2026
                : generalSystemPresetVersionCode(fiscalYear);
        };
        if (assertedVersionCode != null && !assertedVersionCode.isBlank() && !selected.equals(assertedVersionCode.trim())) {
            throw new BusinessException(2034, "所填科目预置版本与初始化方案或建账财政年度不一致", HttpStatus.CONFLICT);
        }
        return selected;
    }

    public static void requireFixedSystemPresetForReport(int year, String versionCode,
        Map<String, AccountingSubjectResponse> subjects) {
        if (SystemSubjectFixedDefinition.isRegistered(year, versionCode)) {
            SystemSubjectFixedDefinition.read(year, versionCode, null).requireProjection(subjects);
        }
    }

    private String resolveSubjectViewVersionCode(AccountingSubjectRepository.SubjectViewRead read,
        String versionCode, boolean emptyWhenNoActiveVersion) {
        String requestedVersionCode = versionCode == null || versionCode.isBlank() ? null : versionCode.trim();
        if (requestedVersionCode != null) {
            if (read.versionCodes().isEmpty()) {
                throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
            }
            if (read.versionCodes().size() != 1) {
                throw new BusinessException(2026, "科目版本数据不唯一", HttpStatus.CONFLICT);
            }
            return read.versionCodes().get(0);
        }
        if (read.versionCodes().isEmpty()) {
            // 树查询在全年度只有停用关系时也可显示只读空态。异常活动关系会在读取身份时拒绝。
            if (emptyWhenNoActiveVersion) return "";
            throw new BusinessException(2026, "当前年度尚未启用科目版本", HttpStatus.NOT_FOUND);
        }
        if (read.versionCodes().size() != 1) {
            throw new BusinessException(2026, "当前年度启用科目版本不唯一", HttpStatus.CONFLICT);
        }
        return read.versionCodes().get(0);
    }

    private AccountingSubjectRecord findSubjectViewRecord(AccountingSubjectRepository.SubjectViewRead read,
        String versionCode, String subjectCode) {
        return read.subjects().stream()
            .filter(subject -> versionCode.equals(subject.versionCode()) && subject.subjectCode().equals(subjectCode))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2004, "科目不存在", HttpStatus.NOT_FOUND));
    }

    private String resolveVersionCodeForRead(String tenantCode, int year, String versionCode,
        List<AccountingSubjectVersionConfig> versions) {
        if (versionCode == null || versionCode.isBlank()) {
            return versions.stream()
                .filter(config -> VERSION_ENABLED.equals(config.status()))
                .findFirst()
                .map(AccountingSubjectVersionConfig::versionCode)
                .orElseThrow(() -> new BusinessException(2026, "当前年度尚未启用科目版本", HttpStatus.NOT_FOUND));
        }
        String normalized = versionCode.trim();
        boolean exists = versions.stream().anyMatch(config -> config.versionCode().equals(normalized));
        if (!exists) {
            throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
        }
        return normalized;
    }

    private String normalizeEffectiveYears(String effectiveYears) {
        String normalized = effectiveYears == null ? "" : effectiveYears.trim();
        if (normalized.isBlank()) {
            return "";
        }
        if (!normalized.matches("\\d{4}(\\s*,\\s*\\d{4})*")) {
            throw new BusinessException(2033, "适用年度只能填写年度，例如 2027 或 2027,2028", HttpStatus.BAD_REQUEST);
        }
        return normalized.replace(" ", "");
    }

    private void ensureVersionEditable(SubjectContentWriteScope scope, int year, String versionCode) {
        var versions = repository.findContentVersionSummaries(scope, year).stream()
            .filter(item -> item.year() == year && item.versionCode().equals(versionCode)).toList();
        if (versions.isEmpty()) throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
        if (versions.size() != 1) throw new BusinessException(2026, "科目年度版本关系不唯一", HttpStatus.CONFLICT);
        var version = versions.getFirst();
        requireMutableLifecycle(version);
        if (!mutableSubjectVersion(version)) {
            throw new BusinessException(409104, "科目年度版本状态不允许维护", HttpStatus.CONFLICT);
        }
        if (repository.isVersionUsedInOtherYear(scope, year, versionCode)) {
            throw new BusinessException(2036, "科目版本已跨年度复用，请复制为新版本后修改", HttpStatus.BAD_REQUEST);
        }
    }

    private static boolean mutableSubjectVersion(AccountingSubjectVersionConfig version) {
        if (VERSION_ENABLED.equals(version.status())) return ACTIVE.equals(version.lifecycleStatus());
        return VERSION_DISABLED.equals(version.status())
            && (DRAFT.equals(version.lifecycleStatus()) || ACTIVE.equals(version.lifecycleStatus()));
    }

    private String resolveVersionCode(SubjectContentWriteScope scope, int year, String versionCode) {
        List<AccountingSubjectVersionConfig> versions = repository.findContentVersionSummaries(scope, year);
        if (versionCode == null || versionCode.isBlank()) {
            List<AccountingSubjectVersionConfig> active = versions.stream()
                .filter(config -> VERSION_ENABLED.equals(config.status())).toList();
            // 普通科目维护只定位当前年度的启用关系。显式维护草稿仍走下方的版本校验。
            if (active.isEmpty()) throw new SubjectYearVersionMissingException(year);
            if (active.size() != 1) throw new BusinessException(2026, "当前年度启用科目版本不唯一", HttpStatus.CONFLICT);
            return active.getFirst().versionCode();
        }
        String normalized = versionCode.trim();
        if (versions.stream().noneMatch(config -> normalized.equals(config.versionCode()))) {
            throw new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND);
        }
        return normalized;
    }

    private String validateVersionCode(String tenantCode, int year, String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            throw new BusinessException(2024, "版本号不能为空", HttpStatus.BAD_REQUEST);
        }
        if (!normalized.matches("[A-Za-z0-9_-]+")) {
            throw new BusinessException(2024, "版本号只能包含字母、数字、下划线和中横线", HttpStatus.BAD_REQUEST);
        }
        if (!normalized.startsWith(tenantCode + "-" + year + "-")) {
            throw new BusinessException(2024, "版本号必须以企业编码和年度开头，例如 " + tenantCode + "-" + year + "-v2", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    private String resolveSystemPresetVersionCode(int year, String versionCode,
        List<AccountingSubjectVersionConfig> versions) {
        String normalized = versionCode == null || versionCode.isBlank()
            ? systemPresetVersionCode(year)
            : versionCode.trim();
        boolean exists = versions.stream()
            .anyMatch(config -> config.versionCode().equals(normalized));
        if (!exists) {
            throw new BusinessException(2026, "系统预置科目版本不存在", HttpStatus.NOT_FOUND);
        }
        return normalized;
    }

    private static void requireKnownPresetState(AccountingSubjectVersionConfig version) {
        if (!SYSTEM_PRESET_DRAFT.equals(version.status()) && !SYSTEM_PRESET_PUBLISHED.equals(version.status())
            && !SYSTEM_PRESET_CANCELED.equals(version.status())) {
            throw new TenantLifecycleFenceException("系统预置科目版本状态不可核");
        }
    }

    private void requirePresetTree(int year, String versionCode, List<AccountingSubjectRecord> subjects) {
        requireVersionTree(SYSTEM_TENANT_CODE, year, versionCode, subjects, true);
    }

    private void requireEnterpriseVersionTree(SubjectVersionManageScope scope, AccountingSubjectVersionConfig version,
        List<AccountingSubjectRecord> subjects, String emptyMessage) {
        requireEnterpriseVersionTree(scope.getTenantCode(), version, subjects, emptyMessage);
    }

    private void requireEnterpriseVersionTree(String tenantCode, AccountingSubjectVersionConfig version,
        List<AccountingSubjectRecord> subjects, String emptyMessage) {
        if (subjects.isEmpty()) throw new BusinessException(2026, emptyMessage, HttpStatus.BAD_REQUEST);
        requireVersionTree(tenantCode, version.year(), version.versionCode(), subjects, false);
        Set<Long> stableIds = new HashSet<>();
        for (AccountingSubjectRecord subject : subjects) {
            subject.requireIdentityForInheritance();
            if (!stableIds.add(subject.stableSubjectId())) {
                throw new BusinessException(409104, "科目版本内的稳定科目身份不唯一", HttpStatus.CONFLICT);
            }
        }
    }

    private Map<String, AccountingSubjectRecord> requireVersionTree(String tenantCode, int year, String versionCode,
        List<AccountingSubjectRecord> subjects, boolean preset) {
        String label = preset ? "预置科目" : "企业科目";
        Map<String, AccountingSubjectRecord> byCode = new LinkedHashMap<>();
        Set<String> parents = new HashSet<>();
        for (var row : subjects) {
            if (row == null || !tenantCode.equals(row.tenantCode()) || row.year() != year
                || !versionCode.equals(row.versionCode())) {
                throw new TenantLifecycleFenceException(label + "与选定来源版本不一致");
            }
            String code = row.subjectCode();
            if (code == null || !code.matches("[0-9]{4}([0-9]{2}){0,3}") || byCode.putIfAbsent(code, row) != null
                || row.level() != (code.length() - 2) / 2) {
                throw new TenantLifecycleFenceException(label + "编码、级次或唯一性不一致");
            }
            try {
                validateSubjectName(row.subjectName());
                validateCategory(row.category());
                validateDirection(row.direction());
            } catch (BusinessException invalid) {
                throw new TenantLifecycleFenceException(label + "的名称、类别或方向无效", invalid);
            }
            String parentCode = row.level() == 1 ? "" : code.substring(0, code.length() - 2);
            String actualParent = !preset && row.level() == 1 && row.parentCode() == null ? "" : row.parentCode();
            if (!parentCode.equals(actualParent)) {
                throw new TenantLifecycleFenceException(label + "父级编码不一致");
            }
            if (row.level() > 1) parents.add(parentCode);
        }
        for (var row : subjects) {
            if (row.level() > 1) {
                var parent = byCode.get(row.parentCode());
                if (parent == null || !parent.category().equals(row.category())) {
                    throw new TenantLifecycleFenceException(label + "父级缺失或类别不一致");
                }
            }
            boolean expectedLeaf = !parents.contains(row.subjectCode());
            if (row.leaf() != expectedLeaf) {
                throw new TenantLifecycleFenceException(label + "末级标记与下级目录不一致");
            }
        }
        return byCode;
    }

    static String validateSystemPresetVersionCode(String value) {
        String normalized = value == null ? "" : value.trim();
        if (normalized.isBlank()) {
            throw new BusinessException(2024, "版本号不能为空", HttpStatus.BAD_REQUEST);
        }
        if (!normalized.matches("[A-Za-z0-9_-]+")) {
            throw new BusinessException(2024, "版本号只能包含字母、数字、下划线和中横线", HttpStatus.BAD_REQUEST);
        }
        if (!normalized.startsWith("SYS-")) {
            throw new BusinessException(2024, "系统预置版本号必须以 SYS- 开头", HttpStatus.BAD_REQUEST);
        }
        return normalized;
    }

    /** 仅由实际预置状态变更或草稿复制签出，不接收外部主体或快照。 */
    public static final class SystemSubjectPresetAuditIntent {
        private final TenantTableRouteService.SystemSubjectPresetScope scope;
        private final int year;
        private final String actionType;
        private final String targetCode;
        private final String beforeStatus;
        private final String afterStatus;
        private final String beforeState;
        private final String afterState;
        private final String occurredAtIso;
        private final String copySourceVersion;
        private final int copySubjectCount;
        private final String draftSubjectCode;
        private FixedSystemPresetWrite fixedPublication;

        private SystemSubjectPresetAuditIntent(TenantTableRouteService.SystemSubjectPresetScope scope,
            FixedSystemPresetWrite plan, AccountingSubjectVersionConfig version, String sourceRevision) {
            this.scope = scope;
            this.year = plan.year();
            this.targetCode = plan.versionCode();
            this.draftSubjectCode = null;
            this.actionType = "系统科目预置版本发布";
            this.beforeStatus = null;
            this.afterStatus = version.status();
            this.beforeState = AUDIT_JSON.createObjectNode().put("exists", false)
                .put("year", year).put("versionCode", targetCode).toString();
            this.afterState = versionAuditFacts(version).put("subjectCount", plan.subjectCount())
                .put("definitionSha256", plan.definitionDigest).put("sourceRevision", sourceRevision).toString();
            this.occurredAtIso = plan.createdAt.toString();
            this.copySourceVersion = null;
            this.copySubjectCount = 0;
            this.fixedPublication = plan;
        }

        public boolean isForFixed(TenantTableRouteService.SystemSubjectPresetScope candidate, FixedSystemPresetWrite plan) {
            return scope == candidate && plan != null && fixedPublication == plan
                && SYSTEM_PRESET_PUBLISHED.equals(afterStatus);
        }

        private SystemSubjectPresetAuditIntent(TenantTableRouteService.SystemSubjectPresetScope scope,
            AccountingSubjectVersionConfig version, AccountingSubjectRecord before, AccountingSubjectRecord after,
            AccountingSubjectRecord parentBefore, AccountingSubjectRecord parentAfter, String reason,
            String beforeRevision, String afterRevision) {
            this.scope = scope;
            this.year = version.year();
            this.targetCode = version.versionCode();
            this.draftSubjectCode = after.subjectCode();
            this.actionType = "系统科目预置草稿维护";
            this.beforeStatus = version.status();
            this.afterStatus = version.status();
            this.beforeState = draftState(version, beforeRevision, before, parentBefore, reason);
            this.afterState = draftState(version, afterRevision, after, parentAfter, reason);
            this.occurredAtIso = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
            this.copySourceVersion = null;
            this.copySubjectCount = 0;
        }

        private static String draftState(AccountingSubjectVersionConfig version, String revision,
            AccountingSubjectRecord subject, AccountingSubjectRecord parent, String reason) {
            var state = versionAuditFacts(version).put("contentRevision", revision).put("changeReason", reason);
            if (subject == null) state.putNull("subject");
            else state.set("subject", subjectAuditFacts(subject).put("remark", subject.remark()));
            if (parent != null) state.set("parent", subjectAuditFacts(parent));
            return state.toString();
        }

        public boolean isForDraft(TenantTableRouteService.SystemSubjectPresetScope candidate, int year,
            String versionCode, String subjectCode) {
            return scope == candidate && this.year == year && targetCode.equals(versionCode)
                && subjectCode.equals(draftSubjectCode) && SYSTEM_PRESET_DRAFT.equals(beforeStatus)
                && SYSTEM_PRESET_DRAFT.equals(afterStatus);
        }

        private SystemSubjectPresetAuditIntent(TenantTableRouteService.SystemSubjectPresetScope scope,
            AccountingSubjectVersionConfig before, AccountingSubjectVersionConfig after,
            AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow lockedVersion,
            AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow writtenVersion, int subjectCount) {
            assert before.year() == after.year() && before.versionCode().equals(after.versionCode())
                : "系统科目预置状态变更的目标必须一致";
            var action = scope.getAction();
            if (!SYSTEM_TENANT_CODE.equals(before.tenantCode()) || !before.tenantCode().equals(after.tenantCode())
                || before.year() < 1 || before.year() != after.year() || before.versionCode() == null
                || !before.versionCode().equals(after.versionCode()) || before.versionCode().isBlank()
                || java.util.Objects.equals(before.status(), after.status())
                || !before.equals(lockedVersion.toConfig(SYSTEM_TENANT_CODE, before.year()))
                || !after.equals(writtenVersion.toConfig(SYSTEM_TENANT_CODE, after.year()))
                || subjectCount < 0
                || !(action == TenantTableRouteService.SystemSubjectPresetAction.PUBLISH
                        && SYSTEM_PRESET_PUBLISHED.equals(after.status())
                    || action == TenantTableRouteService.SystemSubjectPresetAction.CANCEL_PUBLISH
                        && SYSTEM_PRESET_PUBLISHED.equals(before.status())
                        && SYSTEM_PRESET_CANCELED.equals(after.status()))) {
                throw new TenantLifecycleFenceException("系统科目预置审计来源事实无效");
            }
            this.scope = scope;
            this.year = before.year();
            this.actionType = action == TenantTableRouteService.SystemSubjectPresetAction.PUBLISH
                ? "系统科目预置版本发布" : "系统科目预置版本取消发布";
            this.targetCode = before.versionCode();
            this.beforeStatus = before.status();
            this.afterStatus = after.status();
            this.beforeState = state(lockedVersion, subjectCount);
            this.afterState = state(writtenVersion, subjectCount);
            this.occurredAtIso = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
            this.copySourceVersion = null;
            this.copySubjectCount = 0;
            this.draftSubjectCode = null;
        }

        private SystemSubjectPresetAuditIntent(TenantTableRouteService.SystemSubjectPresetScope scope,
            AccountingSubjectVersionConfig source, AccountingSubjectVersionConfig target,
            List<AccountingSubjectRecord> sourceSubjects, List<AccountingSubjectRecord> copiedSubjects,
            String sourceRevision) {
            assert sourceSubjects.size() == copiedSubjects.size() : "复制科目数量必须与来源一致";
            assert copiedSubjects.stream().allMatch(subject -> subject.usedBy() != null && subject.usedBy().isEmpty())
                : "复制草稿的科目引用必须为空";
            if (scope.getAction() != TenantTableRouteService.SystemSubjectPresetAction.COPY_DRAFT
                || !SYSTEM_TENANT_CODE.equals(source.tenantCode()) || !SYSTEM_TENANT_CODE.equals(target.tenantCode())
                || source.year() < 1 || source.year() != target.year() || source.versionCode() == null
                || source.versionCode().isBlank() || target.versionCode() == null || target.versionCode().isBlank()
                || source.versionCode().equals(target.versionCode()) || !SYSTEM_PRESET_DRAFT.equals(target.status())
                || target.createdAt() == null
                || sourceSubjects.isEmpty() || sourceSubjects.size() != copiedSubjects.size()) {
                throw new TenantLifecycleFenceException("系统科目预置复制审计来源事实无效");
            }
            for (int index = 0; index < sourceSubjects.size(); index++) {
                AccountingSubjectRecord sourceSubject = sourceSubjects.get(index);
                if (sourceSubject == null || sourceSubject.year() != source.year()
                    || !SYSTEM_TENANT_CODE.equals(sourceSubject.tenantCode())
                    || !source.versionCode().equals(sourceSubject.versionCode())
                    || !sourceSubject.copyToVersion(target.versionCode()).equals(copiedSubjects.get(index))) {
                    throw new TenantLifecycleFenceException("系统科目预置复制内容与来源不一致");
                }
            }
            this.scope = scope;
            this.year = source.year();
            this.actionType = "系统科目预置草稿复制";
            this.targetCode = target.versionCode();
            this.beforeStatus = source.status();
            this.afterStatus = target.status();
            this.copySourceVersion = source.versionCode();
            this.copySubjectCount = copiedSubjects.size();
            this.draftSubjectCode = null;
            var sourceAuditFacts = scope.copySourceAuditFacts();
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("year", year);
            before.put("sourceVersionCode", copySourceVersion);
            before.put("sourceRevision", sourceRevision);
            before.put("sourceStatus", beforeStatus);
            before.put("sourceEffectiveYears", source.effectiveYears());
            before.put("sourceAutoReuse", source.autoReuse());
            before.put("sourceCreatedAt", sourceAuditFacts.createdAtIso());
            before.put("targetVersionCode", targetCode);
            before.put("targetExists", false);
            before.put("sourceSubjectCount", copySubjectCount);
            before.put("subjects", copySubjectFacts(sourceSubjects, sourceAuditFacts.subjects()));
            Map<String, Object> after = new LinkedHashMap<>();
            after.put("year", year);
            after.put("sourceVersionCode", copySourceVersion);
            after.put("sourceRevision", sourceRevision);
            after.put("targetVersionCode", targetCode);
            after.put("status", afterStatus);
            after.put("effectiveYears", target.effectiveYears());
            after.put("autoReuse", target.autoReuse());
            after.put("createdAt", target.createdAt().toString());
            after.put("copiedSubjectCount", copySubjectCount);
            after.put("insertedChangeCount", copySubjectCount);
            after.put("usageReferencesCleared", true);
            after.put("subjects", copySubjectFacts(copiedSubjects, null));
            this.beforeState = json(before);
            this.afterState = json(after);
            this.occurredAtIso = target.createdAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        private static List<Map<String, Object>> copySubjectFacts(List<AccountingSubjectRecord> subjects,
            List<TenantTableRouteService.SystemSubjectPresetScope.CopySourceUsage> sourceUsage) {
            if (sourceUsage != null && sourceUsage.size() != subjects.size()) {
                throw new TenantLifecycleFenceException("系统科目预置引用来源数量不一致");
            }
            List<Map<String, Object>> facts = new ArrayList<>(subjects.size());
            for (int index = 0; index < subjects.size(); index++) {
                AccountingSubjectRecord subject = subjects.get(index);
                Map<String, Object> fact = new LinkedHashMap<>();
                fact.put("year", subject.year());
                fact.put("versionCode", subject.versionCode());
                fact.put("subjectCode", subject.subjectCode());
                fact.put("parentCode", subject.parentCode());
                fact.put("subjectName", subject.subjectName());
                fact.put("category", subject.category());
                fact.put("direction", subject.direction());
                fact.put("level", subject.level());
                fact.put("enabled", subject.enabled());
                fact.put("source", subject.source());
                fact.put("leaf", subject.leaf());
                fact.put("remark", subject.remark());
                if (sourceUsage == null) {
                    fact.put("usedBy", subject.usedBy());
                } else {
                    var usage = sourceUsage.get(index);
                    if (usage == null || !subject.subjectCode().equals(usage.subjectCode())) {
                        throw new TenantLifecycleFenceException("系统科目预置引用来源身份不一致");
                    }
                    fact.put("usedBy", rawJson(usage.usedByJson()));
                }
                facts.add(fact);
            }
            return facts;
        }

        private static RawValue rawJson(String value) {
            if (value == null) return null;
            try (var parser = AUDIT_JSON.getFactory().createParser(value)) {
                if (parser.nextToken() == null) {
                    throw new TenantLifecycleFenceException("系统科目预置引用原值无效");
                }
                parser.skipChildren();
                if (parser.nextToken() != null) {
                    throw new TenantLifecycleFenceException("系统科目预置引用原值无效");
                }
            } catch (java.io.IOException invalid) {
                throw new TenantLifecycleFenceException("系统科目预置引用原值无效");
            }
            com.fms.audit.TenantAuditEventRow.requireJsonObject("{\"usedBy\":" + value + "}");
            return new RawValue(value);
        }

        private static String state(AccountingSubjectVersionMapper.SystemSubjectPresetVersionRow version, int subjectCount) {
            Map<String, Object> facts = new LinkedHashMap<>();
            facts.put("year", version.year());
            facts.put("versionCode", version.versionCode());
            facts.put("status", version.status());
            facts.put("effectiveYears", version.effectiveYears());
            facts.put("autoReuse", version.autoReuse() == 1);
            facts.put("createdAt", version.originalCreatedAtIso());
            facts.put("subjectCount", subjectCount);
            return json(facts);
        }

        private static String json(Map<String, Object> facts) {
            try {
                String json = AUDIT_JSON.writeValueAsString(facts);
                com.fms.audit.TenantAuditEventRow.requireJsonObject(json);
                return json;
            } catch (JsonProcessingException invalid) {
                throw new TenantLifecycleFenceException("系统科目预置审计事实无法编码");
            }
        }

        public boolean isFor(TenantTableRouteService.SystemSubjectPresetScope candidate, int lockedYear,
            String lockedVersion, String lockedStatus, String updatedStatus) {
            return scope == candidate && year == lockedYear && targetCode.equals(lockedVersion)
                && java.util.Objects.equals(beforeStatus, lockedStatus) && afterStatus.equals(updatedStatus);
        }
        public boolean isForCopy(TenantTableRouteService.SystemSubjectPresetScope candidate, int lockedYear,
            String sourceVersion, String sourceStatus, String targetVersion, int subjectCount) {
            return scope == candidate && year == lockedYear && java.util.Objects.equals(copySourceVersion, sourceVersion)
                && java.util.Objects.equals(beforeStatus, sourceStatus) && targetCode.equals(targetVersion)
                && SYSTEM_PRESET_DRAFT.equals(afterStatus) && copySubjectCount == subjectCount;
        }
        public String actionType() { return actionType; }
        public String targetCode() { return targetCode; }
        public String beforeState() { return beforeState; }
        public String afterState() { return afterState; }
        public String occurredAtIso() { return occurredAtIso; }
    }

    private void recordSystemPresetChange(TenantTableRouteService.SystemSubjectPresetScope scope,
        AccountingSubjectRecord subject, String changeType, String changeSummary, String changeReason) {
        repository.saveSystemPresetChange(scope, changeRecord(subject, changeType, changeSummary, changeReason,
            currentOperatorUserId()));
    }

    private AccountingSubjectVersionResponse versionResponse(AccountingSubjectVersionConfig config,
        int subjectCount, List<AccountingSubjectChangeRecord> changes) {
        int changeCount = (int) changes.stream()
            .filter(change -> change.versionCode().equals(config.versionCode()))
            .count();
        String latestChangeAt = changes.stream()
            .filter(change -> change.versionCode().equals(config.versionCode()))
            .map(AccountingSubjectChangeRecord::effectiveAt)
            .max(Comparator.naturalOrder())
            .map(Instant::toString)
            .orElse("");
        return new AccountingSubjectVersionResponse(
            config.tenantCode(),
            config.year(),
            config.versionCode(),
            config.status(),
            config.effectiveYears(),
            config.autoReuse(),
            subjectCount,
            changeCount,
            latestChangeAt,
            SYSTEM_TENANT_CODE.equals(config.tenantCode())
                ? "用于企业初始化生成企业科目版本。"
                : "请先选择要维护的科目版本；保存后只影响该版本。",
            null,
            config.lifecycleStatus()
        );
    }

    private String effectiveYears(String tenantCode, int year, String activeVersionCode) {
        String previousYearVersion = versionCode(tenantCode, year - 1);
        if (previousYearVersion.equals(activeVersionCode)) {
            return (year - 1) + "-" + year;
        }
        return String.valueOf(year);
    }

    private AccountingSubjectRecord copyForYear(AccountingSubjectRecord subject, int year) {
        subject.requireIdentityForInheritance();
        return subject.copyToYear(year);
    }

    private SubjectVersionManageScope currentVersionManageScope(String tenantCode,
        TenantTableRouteService.SubjectVersionManageAction action) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("科目版本固定路由未接线");
        BusinessWriteRoute route = tableRoutes.currentExclusiveWrite();
        if (tenantCode == null || !route.getTenantCode().equalsIgnoreCase(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的科目版本", HttpStatus.FORBIDDEN);
        }
        return tableRoutes.currentSubjectVersionManage(route, action);
    }

    private SubjectContentWriteScope currentContentWriteScope(String tenantCode,
        TenantTableRouteService.SubjectContentWriteAction action) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("科目内容固定路由未接线");
        BusinessWriteRoute route = tableRoutes.currentExclusiveWrite();
        if (tenantCode == null || !route.getTenantCode().equalsIgnoreCase(tenantCode)) {
            throw new BusinessException(4404, "不能访问其他企业的科目", HttpStatus.FORBIDDEN);
        }
        return tableRoutes.currentSubjectContentWrite(route, action);
    }

    private TenantBusinessAuditWriter.Context beginSubjectAudit(SubjectContentWriteScope scope, String action,
        AccountingSubjectRecord subject) {
        if (businessAuditWriter == null) throw new TenantLifecycleFenceException("科目变更审计依赖不可用");
        return businessAuditWriter.begin(tableRoutes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("04", action, "会计科目", subjectAuditTarget(subject), action));
    }

    private static String subjectAuditTarget(AccountingSubjectRecord subject) {
        return subject.subjectId() == null ? subject.subjectCode() : Long.toString(subject.subjectId());
    }

    private AccountingSubjectRecord requireWrittenSubject(SubjectContentWriteScope scope, AccountingSubjectRecord expected) {
        AccountingSubjectRecord written = repository.find(scope, expected.year(), expected.versionCode(), expected.subjectCode())
            .orElseThrow(AccountingSubjectService::invalidSubjectWrite);
        if (!expected.equals(written)) throw invalidSubjectWrite();
        return written;
    }

    private static TenantLifecycleFenceException invalidSubjectWrite() {
        return new TenantLifecycleFenceException("科目写入与实际读回不一致");
    }

    private static String subjectAuditSnapshot(AccountingSubjectRecord subject, boolean remarkChanged) {
        var facts = subjectAuditFacts(subject);
        if (remarkChanged) facts.put("remarkChanged", true).put("remark", subject.remark());
        return facts.toString();
    }

    private static void appendCreatedSubjectAudit(TenantBusinessAuditWriter.Context audit, SubjectContentWriteScope scope,
        AccountingSubjectChangeRecord history, String action, AccountingSubjectRecord before,
        AccountingSubjectRecord written, SubjectImportRowAudit importRow) {
        String beforeSnapshot = before == null ? "{}" : subjectAuditSnapshot(before, false);
        var after = subjectAuditFacts(written);
        if (importRow != null) {
            after.put("importFormat", importRow.format()).put("importRowNumber", importRow.rowNumber());
            if (importRow.batchId() != null) {
                after.put("importBatchId", importRow.batchId()).put("importSourceRowKey", importRow.sourceRowKey());
            }
        }
        audit.appendSubjectContentChange(new SubjectContentAuditProof(scope, history, written, action,
            beforeSnapshot, after.toString()));
    }

    private record SubjectImportRowAudit(String format, int rowNumber, String batchId, String sourceRowKey) {
        private SubjectImportRowAudit(String format, int rowNumber) { this(format, rowNumber, null, null); }
    }

    /** 从新插入并读回的科目内容变更历史签发，绑定原写作用域。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class SubjectContentAuditProof {
        private final SubjectContentWriteScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final long changeId;
        private final long actorUserId;
        private final String actionType;
        private final String targetCode;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private final String occurredAtIso;
        private boolean claimed;

        private SubjectContentAuditProof(SubjectContentWriteScope scope, AccountingSubjectChangeRecord history,
            AccountingSubjectRecord subject, String action, String beforeSnapshot, String afterSnapshot) {
            long actor = scope.getActorUserId();
            boolean allowedAction = switch (scope.getAction()) {
                case CREATE -> Set.of("新增科目", "新增下级科目", "科目末级变化").contains(action);
                case IMPORT -> Set.of("导入新增科目", "科目末级变化").contains(action);
                case EDIT -> "编辑科目".equals(action);
                case STATUS -> "启用科目".equals(action) || "停用科目".equals(action);
                case DELETE -> "删除科目".equals(action) || "科目末级变化".equals(action);
            };
            if (!allowedAction || history == null || history.changeId() <= 0 || actor <= 0
                || !scope.getTenantCode().equals(history.tenantCode()) || history.year() != subject.year()
                || !subject.versionCode().equals(history.versionCode()) || !subject.subjectCode().equals(history.subjectCode())
                || !Long.toString(actor).equals(history.operator()) || history.effectiveAt() == null) throw invalidSubjectWrite();
            this.sourceScope = scope;
            this.changeId = history.changeId();
            this.actorUserId = actor;
            this.actionType = action;
            this.targetCode = subjectAuditTarget(subject);
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
            this.occurredAtIso = history.effectiveAt().truncatedTo(ChronoUnit.SECONDS).toString();
        }

        public SubjectContentWriteScope sourceScope() { return sourceScope; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }
        public String occurredAtIso() { return occurredAtIso; }

        public boolean matches(String action, String targetType, String targetCode, Long operatorUserId) {
            return actionType.equals(action) && "会计科目".equals(targetType) && this.targetCode.equals(targetCode)
                && Long.valueOf(actorUserId).equals(operatorUserId);
        }

        public AuditEventIdentity claimAuditSource() {
            sourceScope.checkCurrentAction();
            if (Thread.currentThread() != owner || claimed || sourceScope.getActorUserId() != actorUserId) throw invalidSubjectWrite();
            claimed = true;
            return new AuditEventIdentity("subject.content-change.v1", Long.toString(changeId), null);
        }
    }

    private static ObjectNode subjectAuditFacts(AccountingSubjectRecord subject) {
        var facts = AUDIT_JSON.createObjectNode().put("year", subject.year()).put("versionCode", subject.versionCode())
            .put("subjectCode", subject.subjectCode()).put("parentCode", subject.parentCode())
            .put("subjectName", subject.subjectName()).put("category", subject.category()).put("direction", subject.direction())
            .put("level", subject.level()).put("leaf", subject.leaf()).put("enabled", subject.enabled())
            .put("source", subject.source()).put("sourceTemplateCode", subject.sourceTemplateCode())
            .put("sourceTemplateVersion", subject.sourceTemplateVersion());
        if (subject.subjectId() != null) facts.put("subjectId", Long.toString(subject.subjectId()));
        if (subject.stableSubjectId() != null) facts.put("stableSubjectId", Long.toString(subject.stableSubjectId()));
        if (subject.contentRevision() != null) facts.put("contentRevision", Long.toString(subject.contentRevision()));
        if (subject.inheritedFromSubjectId() != null) facts.put("inheritedFromSubjectId", Long.toString(subject.inheritedFromSubjectId()));
        if (subject.inheritedFromRevision() != null) facts.put("inheritedFromRevision", Long.toString(subject.inheritedFromRevision()));
        return facts;
    }

    private TenantBusinessAuditWriter.Context beginVersionAudit(SubjectVersionManageScope scope, String action,
        String versionCode) {
        if (businessAuditWriter == null) throw new TenantLifecycleFenceException("科目版本审计依赖不可用");
        return businessAuditWriter.begin(tableRoutes.currentHomeBusinessAuditAppend(scope),
            new TenantBusinessAuditWriter.ActionFacts("04", action, "科目版本", versionCode, action));
    }

    private static void appendVersionAuditAtCommit(TenantBusinessAuditWriter.Context audit, String before, String after) {
        appendVersionAuditAtCommit(() -> audit.appendSuccess(before, after));
    }

    private static void appendVersionAuditAtCommit(Runnable append) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }

            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly) throw new TenantLifecycleFenceException("科目版本审计要求原可写事务");
                append.run();
            }
        });
    }

    private AccountingSubjectVersionConfig requireWrittenVersion(SubjectVersionManageScope scope,
        AccountingSubjectVersionConfig expected) {
        var matches = repository.findVersionSummaries(scope, expected.year()).stream()
            .filter(config -> config.versionCode().equals(expected.versionCode())).toList();
        if (matches.size() != 1 || !expected.equals(matches.getFirst())) throw invalidVersionWrite();
        return matches.getFirst();
    }

    private List<AccountingSubjectRecord> requireCopiedSubjects(SubjectVersionManageScope scope,
        AccountingSubjectVersionConfig writtenVersion, List<AccountingSubjectRecord> expected) {
        var byCode = Comparator.comparing(AccountingSubjectRecord::subjectCode);
        var written = repository.findVersionSubjects(scope, writtenVersion.year(), writtenVersion.versionCode())
            .stream().sorted(byCode).toList();
        if (!expected.stream().sorted(byCode).toList().equals(written)) throw invalidVersionWrite();
        return written;
    }

    private AccountingSubjectVersionConfig writeVersionStatus(SubjectVersionManageScope scope,
        AccountingSubjectVersionConfig before, AccountingSubjectVersionConfig expected, String action, Instant effectiveAt,
        String reason) {
        var audit = beginVersionAudit(scope, action + "科目版本", expected.versionCode());
        repository.saveVersion(scope, expected);
        var written = requireWrittenVersion(scope, expected);
        var event = saveYearEvent(scope, written, action, effectiveAt, reason);
        var snapshot = versionAuditFacts(written).put("yearEventId", Long.toString(event.eventId()))
            .put("effectiveAt", event.effectiveAtIso()).put("reason", event.changeReason());
        var proof = new SubjectYearEventAuditProof(scope, event, versionAuditFacts(before).toString(), snapshot.toString());
        appendVersionAuditAtCommit(() -> audit.appendSubjectYearEvent(proof));
        return written;
    }

    /** 从写后读回的科目启停年度事件签发，供同一事务提交前追加。 */
    public static final class SubjectYearEventAuditProof {
        private final SubjectVersionManageScope sourceScope;
        private final Thread owner = Thread.currentThread();
        private final long eventId;
        private final long actorUserId;
        private final String versionCode;
        private final String actionType;
        private final String occurredAtIso;
        private final String beforeSnapshot;
        private final String afterSnapshot;
        private boolean claimed;

        private SubjectYearEventAuditProof(SubjectVersionManageScope scope, AccountingSubjectYearEventRow event,
            String beforeSnapshot, String afterSnapshot) {
            if (event.eventId() <= 0 || !Set.of("启用", "停用").contains(event.actionCode())) throw invalidVersionWrite();
            this.sourceScope = scope;
            this.eventId = event.eventId();
            this.actorUserId = scope.getActorUserId();
            if (actorUserId <= 0 || !Long.toString(actorUserId).equals(event.operatorIdentifier())) throw invalidVersionWrite();
            this.versionCode = event.versionCode();
            this.actionType = event.actionCode() + "科目版本";
            this.occurredAtIso = Instant.parse(event.effectiveAtIso()).truncatedTo(ChronoUnit.SECONDS).toString();
            this.beforeSnapshot = beforeSnapshot;
            this.afterSnapshot = afterSnapshot;
        }

        public SubjectVersionManageScope sourceScope() { return sourceScope; }
        public String occurredAtIso() { return occurredAtIso; }
        public String beforeSnapshot() { return beforeSnapshot; }
        public String afterSnapshot() { return afterSnapshot; }

        public boolean matches(String targetType, String targetCode, String action, long operatorUserId) {
            return "科目版本".equals(targetType) && versionCode.equals(targetCode)
                && actionType.equals(action) && actorUserId == operatorUserId;
        }

        public com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity claimAuditSource() {
            if (Thread.currentThread() != owner || claimed) throw invalidVersionWrite();
            claimed = true;
            return new com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity("subject.year-version-status.v1",
                Long.toString(eventId), null);
        }
    }

    private static ObjectNode versionAuditFacts(AccountingSubjectVersionConfig version) {
        return AUDIT_JSON.createObjectNode().put("year", version.year()).put("versionCode", version.versionCode())
            .put("status", version.status()).put("effectiveYears", version.effectiveYears()).put("autoReuse", version.autoReuse())
            .put("createdAt", Objects.toString(version.createdAt(), null)).put("lifecycleStatus", version.lifecycleStatus());
    }

    private static String versionCopySnapshot(AccountingSubjectVersionConfig version, int sourceYear, String sourceVersionCode,
        List<AccountingSubjectRecord> subjects, String sourceRevision) {
        var facts = versionAuditFacts(version).put("sourceYear", sourceYear).put("sourceVersionCode", sourceVersionCode)
            .put("subjectCount", subjects.size());
        if (sourceRevision != null) facts.put("sourceRevision", sourceRevision);
        var copied = facts.putArray("subjects");
        for (var subject : subjects) copied.add(subjectAuditFacts(subject));
        return facts.toString();
    }

    private static TenantLifecycleFenceException invalidVersionWrite() {
        return new TenantLifecycleFenceException("科目版本写入与实际读回不一致");
    }

    private AccountingSubjectYearEventRow saveYearEvent(SubjectVersionManageScope scope, AccountingSubjectVersionConfig config,
        String action, Instant effectiveAt, String reason) {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        return repository.saveYearEventForAudit(scope, new AccountingSubjectYearEventRow(0, config.year(), config.versionCode(),
            action, effectiveAt.toString(), null, Long.toString(principal.userId()), reason, null));
    }

    private AccountingSubjectVersionResponse versionResponse(SubjectVersionManageScope scope,
        AccountingSubjectVersionConfig config) {
        return versionResponse(config, repository.countSubjectsForVersion(scope, config.year(), config.versionCode()),
            repository.findVersionChanges(scope, config.year()));
    }

    private AccountingSubjectEnablePrecheckResponse assessEnable(int year, List<EnableVersionSnapshot> active,
        EnableVersionSnapshot target, SubjectReferenceReadScope referenceScope) {
        var providers = new ArrayList<Provider>();
        var blockers = new LinkedHashSet<Blocker>();
        String sourceVersion = null;
        String sourceRevision = null;
        if (active.size() > 1) {
            blockers.add(new Blocker("04", "REFERENCE_UNKNOWN", "当前年度有多个启用科目版本，请先核对年度关系"));
        } else if (active.size() == 1) {
            var source = active.getFirst();
            sourceVersion = source.version().versionCode();
            try {
                if (!ACTIVE.equals(source.version().lifecycleStatus())) {
                    throw new TenantLifecycleFenceException("当前年度科目版本全局状态不可用");
                }
                requireEnterpriseVersionTree(source.version().tenantCode(), source.version(), source.subjects(),
                    "当前年度启用版本没有科目数据");
                sourceRevision = copySourceRevision(source.version(), source.subjects());
            } catch (BusinessException | TenantLifecycleFenceException incomplete) {
                blockers.add(new Blocker("04", "REFERENCE_UNKNOWN", "当前年度科目树或身份不完整，请先核对当前启用版本"));
            }
            if (sourceRevision != null) addKnownEnableImpacts(referenceScope, source, target, blockers);
        }
        providers.add(new Provider("04", active.isEmpty() || sourceRevision != null ? Completeness.COMPLETE : Completeness.UNKNOWN));
        for (var source : annualBusinessSources()) {
            String module = source.module();
            if (source.references() == null) {
                providers.add(new Provider(module, Completeness.UNKNOWN));
                String message = "08".equals(module) ? periodEvidenceGap(referenceScope, year)
                    : "模块 " + module + " 的年度业务来源尚未完整核实";
                blockers.add(new Blocker(module, "REFERENCE_UNKNOWN", message));
            } else {
                providers.add(new Provider(module, Completeness.COMPLETE));
                if (source.references() > 0) {
                    blockers.add(new Blocker(module, "REFERENCE_EXISTS", "模块 " + module + " 的引用尚未取得兼容证明"));
                }
            }
        }
        boolean complete = providers.stream().allMatch(provider -> provider.completeness() == Completeness.COMPLETE);
        return new AccountingSubjectEnablePrecheckResponse(year, sourceVersion, sourceRevision, target.version().versionCode(),
            copySourceRevision(target.version(), target.subjects()), complete ? Completeness.COMPLETE : Completeness.UNKNOWN,
            complete && blockers.isEmpty(), List.copyOf(providers), List.copyOf(blockers));
    }

    private String periodEvidenceGap(SubjectReferenceReadScope scope, int year) {
        if (yearPeriodFacts != null) {
            try {
                var facts = yearPeriodFacts.read(scope, year);
                if (facts.year() == year) {
                    String periodEvidence = facts.periods().isEmpty() ? "本年度期间查询结果为空"
                        : "已核实本年度的期间及启用关系";
                    int overlaps = 0;
                    int enabled = 0;
                    int enablementUnknown = 0;
                    int outsideYear = 0;
                    int overlapUnknown = 0;
                    for (var rule : facts.currentTenantRules()) {
                        switch (rule.yearOverlap()) {
                            case OVERLAPS -> {
                                overlaps++;
                                if (Boolean.TRUE.equals(rule.enabled())) enabled++;
                                if (rule.enabled() == null) enablementUnknown++;
                            }
                            case DOES_NOT_OVERLAP -> outsideYear++;
                            case UNKNOWN -> overlapUnknown++;
                        }
                    }
                    return periodEvidence + "。本企当前结转配置的有效期与本年度相交 " + overlaps
                        + " 条（其中启用 " + enabled + " 条，启用状态待核 " + enablementUnknown + " 条），不相交 "
                        + outsideYear + " 条，日期范围待核 " + overlapUnknown + " 条。执行资格、实际执行及关账历史仍待核实。";
                }
            } catch (TenantLifecycleFenceException unavailable) {
                scope.checkCurrentAction();
            }
        }
        return "本年度期间或启用关系无法核实，结转配置、执行及关账历史仍待核实。";
    }

    private record AnnualSourceEvidence(String module, Long references) { }

    private static List<AnnualSourceEvidence> annualBusinessSources() {
        // 已有局部查询不能证明任何待接来源的完整年度范围。
        return List.of("05", "06", "07", "08", "09", "10", "11", "12", "17").stream()
            .map(module -> new AnnualSourceEvidence(module, null)).toList();
    }

    private static boolean annualBusinessSourcesConfirmNoReferences() {
        return annualBusinessSources().stream().allMatch(source -> Long.valueOf(0).equals(source.references()));
    }

    private void addKnownEnableImpacts(SubjectReferenceReadScope referenceScope, EnableVersionSnapshot source,
        EnableVersionSnapshot target, Set<Blocker> blockers) {
        List<AccountingSubjectRepository.SubjectBusinessReference> references;
        try {
            references = repository.findSubjectBusinessReferences(referenceScope, source.version().year(),
                source.version().versionCode(), source.subjects(), true);
        } catch (TenantLifecycleFenceException incomplete) {
            referenceScope.checkCurrentAction();
            return;
        }
        if (references.isEmpty()) return;
        Map<String, AccountingSubjectRecord> sourceByCode = new LinkedHashMap<>();
        Map<String, AccountingSubjectRecord> targetByCode = new LinkedHashMap<>();
        source.subjects().forEach(row -> sourceByCode.put(row.subjectCode(), row));
        target.subjects().forEach(row -> targetByCode.put(row.subjectCode(), row));
        var impacts = new LinkedHashMap<List<String>, Blocker>();
        for (var reference : references) {
            // 无原版本绑定的同码命中只能保留待核，不能证明目标版会改变历史。
            if (!source.version().versionCode().equals(reference.boundVersionCode())
                || reference.maintenanceUse() == AccountingSubjectRepository.ReferenceUse.UNKNOWN) continue;
            String module = switch (reference.referenceType()) {
                case "辅助核算规则范围" -> "05";
                case "期初余额" -> "06";
                case "凭证分录", "手工分录模板", "业务凭证模板", "生成时凭证模板快照" -> "07";
                case "期间结转规则" -> "08";
                case "当前报表模板", "历史报表模板版本", "历史报表模板版本未绑定科目版本" -> "10";
                case "资产类别资产科目", "资产类别累计折旧科目", "资产类别减值科目", "折旧费用科目" -> "11";
                case "资金制证规则", "资金账户关联科目" -> "12";
                default -> "04";
            };
            boolean closed = "已结账期间".equals(reference.periodClassification());
            var impactKey = List.of(module, closed ? "已结账" : "其他");
            if (impacts.containsKey(impactKey)) continue;
            reference.subjectCodes().stream().map(code -> referencedSubjectDifference(code, sourceByCode, targetByCode))
                .filter(Objects::nonNull).findFirst().ifPresent(difference -> impacts.put(impactKey,
                    new Blocker(module, "HISTORY_INCOMPATIBLE", difference + "。"
                        + (closed ? "涉及已结账期间。" : "") + "请核对目标版承接关系")));
        }
        blockers.addAll(impacts.values());
    }

    private String referencedSubjectDifference(String code, Map<String, AccountingSubjectRecord> sourceByCode,
        Map<String, AccountingSubjectRecord> targetByCode) {
        var source = sourceByCode.get(code);
        var target = targetByCode.get(code);
        if (target == null) return "目标版本缺少同码科目 " + code;
        if (source.stableSubjectId() == null || target.stableSubjectId() == null) return "科目 " + code + " 的稳定身份不明";
        if (!source.stableSubjectId().equals(target.stableSubjectId()) || !source.category().equals(target.category())
            || !source.direction().equals(target.direction())) return "科目 " + code + " 同码不同义";
        if (source.enabled() != target.enabled() || source.leaf() != target.leaf()) {
            return "科目 " + code + " 的启用或末级资格有变化";
        }
        for (String parentCode = source.parentCode(); parentCode != null && !parentCode.isEmpty(); ) {
            var sourceParent = sourceByCode.get(parentCode);
            var targetParent = targetByCode.get(parentCode);
            if (sourceParent.stableSubjectId() == null || targetParent.stableSubjectId() == null) {
                return "科目 " + code + " 的归集科目 " + parentCode + " 稳定身份不明";
            }
            if (!sourceParent.stableSubjectId().equals(targetParent.stableSubjectId())
                || !sourceParent.category().equals(targetParent.category())
                || !sourceParent.direction().equals(targetParent.direction())) {
                return "科目 " + code + " 的归集科目 " + parentCode + " 含义有变化";
            }
            parentCode = sourceParent.parentCode();
        }
        return null;
    }

    private boolean hasBusinessReference(SubjectVersionManageScope scope, int year, String versionCode) {
        SubjectReferenceReadScope referenceScope = tableRoutes.currentSubjectReferenceRead(scope);
        List<AccountingSubjectRecord> subjects = repository.findVersionSubjects(scope, year, versionCode);
        return !repository.findSubjectBusinessReferences(referenceScope, year, versionCode, subjects, true).isEmpty();
    }

    private void ensureVersionEditable(SubjectVersionManageScope scope, int year, String versionCode) {
        requireMutableLifecycle(findVersionConfig(scope, year, versionCode));
        if (repository.isVersionUsedInOtherYear(scope, year, versionCode)) {
            throw new BusinessException(2036, "科目版本已跨年度复用，请复制为新版本后修改", HttpStatus.BAD_REQUEST);
        }
    }

    private static void requireMutableLifecycle(AccountingSubjectVersionConfig version) {
        if (!DRAFT.equals(version.lifecycleStatus()) && !ACTIVE.equals(version.lifecycleStatus())) {
            throw new BusinessException(409104, "已归档或状态未核实的科目版本不允许继续使用或修改", HttpStatus.CONFLICT);
        }
    }

    private AccountingSubjectVersionConfig findVersionConfig(SubjectVersionManageScope scope, int year,
        String versionCode) {
        return repository.findVersionSummaries(scope, year).stream()
            .filter(config -> config.versionCode().equals(versionCode))
            .findFirst()
            .orElseThrow(() -> new BusinessException(2026, "科目版本不存在", HttpStatus.NOT_FOUND));
    }

    private void lockTenant(String tenantCode) {
        if (SYSTEM_TENANT_CODE.equals(tenantCode)) {
            lockSystem();
            return;
        }
        lifecycleWriteGuard.lockForEnabledTenant(tenantCode);
    }

    private void lockSystem() {
        transactionWriteLock.lock("system");
    }

    private static AccountingSubjectChangeRecord changeRecord(AccountingSubjectRecord subject, String changeType,
        String changeSummary, String changeReason, String operatorUserId) {
        return new AccountingSubjectChangeRecord(0, subject.tenantCode(), subject.year(), subject.versionCode(),
            subject.subjectCode(), subject.subjectName(), subject.category(), subject.level(), subject.parentCode(),
            subject.leaf(), subject.enabled(), subject.direction(), "未配置", changeType, changeSummary, operatorUserId,
            changeReason == null ? "" : changeReason, Instant.now());
    }

    private String currentOperatorUserId() {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (principal.userId() <= 0) throw new TenantLifecycleFenceException("科目变更操作者身份无效");
        return Long.toString(principal.userId());
    }

    private static String provisioningOperatorUserId(TenantService.ProvisioningContext context) {
        Long userId = context == null ? null : context.getCreatedByUserId();
        if (userId == null || userId <= 0) throw new TenantLifecycleFenceException("企业创建科目操作者身份无效");
        return Long.toString(userId);
    }

    private AccountingSubjectChangeRecord recordChange(SubjectContentWriteScope scope, AccountingSubjectRecord subject, String changeType,
        String changeSummary, String changeReason) {
        return repository.saveContentChangeAndReadBack(scope, changeRecord(subject, changeType, changeSummary, changeReason,
            currentOperatorUserId()));
    }

    private void recordChange(SubjectVersionManageScope scope, AccountingSubjectRecord subject, String changeType,
        String changeSummary, String changeReason) {
        repository.saveChange(scope, changeRecord(subject, changeType, changeSummary, changeReason,
            currentOperatorUserId()));
    }

    private void recordChange(TenantService.ProvisioningContext context, AccountingSubjectRecord subject,
        String changeType, String changeSummary, String changeReason) {
        repository.saveChange(context, changeRecord(subject, changeType, changeSummary, changeReason,
            provisioningOperatorUserId(context)));
    }

    private void recordChange(SubjectInitializationScope scope, AccountingSubjectRecord subject, String changeType,
        String changeSummary, String changeReason) {
        repository.saveChange(scope, changeRecord(subject, changeType, changeSummary, changeReason,
            Long.toString(scope.getActorUserId())));
    }
    List<AccountingSubjectRecord> smallBusinessSubjects(String tenantCode, int year, String versionCode) {
        List<AccountingSubjectRecord> subjects = new ArrayList<>();
        List<SubjectTemplate> templates = List.of(
            template("1001", "库存现金", "借"),
            template("1002", "银行存款", "借"),
            template("1012", "其他货币资金", "借"),
            template("1101", "短期投资", "借"),
            template("1121", "应收票据", "借"),
            template("1122", "应收账款", "借"),
            template("1123", "预付账款", "借"),
            template("1131", "应收股利", "借"),
            template("1132", "应收利息", "借"),
            template("1221", "其他应收款", "借"),
            template("1401", "材料采购", "借"),
            template("1402", "在途物资", "借"),
            template("1403", "原材料", "借"),
            template("1404", "材料成本差异", "借"),
            template("1405", "库存商品", "借"),
            template("1406", "商品进销差价", "贷"),
            template("1407", "委托加工物资", "借"),
            template("1411", "周转材料", "借"),
            template("1421", "消耗性生物资产", "借"),
            template("1501", "长期债券投资", "借"),
            template("1511", "长期股权投资", "借"),
            template("1601", "固定资产", "借"),
            template("1602", "累计折旧", "贷"),
            template("1604", "在建工程", "借"),
            template("1605", "工程物资", "借"),
            template("1606", "固定资产清理", "借"),
            template("1621", "生产性生物资产", "借"),
            template("1622", "生产性生物资产累计折旧", "贷"),
            template("1701", "无形资产", "借"),
            template("1702", "累计摊销", "贷"),
            template("1801", "长期待摊费用", "借"),
            template("1901", "待处理财产损溢", "借"),
            template("2001", "短期借款", "贷"),
            template("2201", "应付票据", "贷"),
            template("2202", "应付账款", "贷"),
            template("2203", "预收账款", "贷"),
            template("2211", "应付职工薪酬", "贷"),
            template("2221", "应交税费", "贷"),
            template("2231", "应付利息", "贷"),
            template("2232", "应付利润", "贷"),
            template("2241", "其他应付款", "贷"),
            template("2401", "递延收益", "贷"),
            template("2501", "长期借款", "贷"),
            template("2701", "长期应付款", "贷"),
            template("3001", "实收资本", "贷"),
            template("3002", "资本公积", "贷"),
            template("3101", "盈余公积", "贷"),
            template("3103", "本年利润", "贷"),
            template("3104", "利润分配", "贷"),
            template("4001", "生产成本", "借"),
            template("4101", "制造费用", "借"),
            template("4301", "研发支出", "借"),
            template("4401", "工程施工", "借"),
            template("5001", "主营业务收入", "贷"),
            template("5051", "其他业务收入", "贷"),
            template("5111", "投资收益", "贷"),
            template("5301", "营业外收入", "贷"),
            template("5401", "主营业务成本", "借"),
            template("5402", "其他业务成本", "借"),
            template("5403", "税金及附加", "借"),
            template("5601", "销售费用", "借"),
            template("5602", "管理费用", "借"),
            template("5603", "财务费用", "借"),
            template("5711", "营业外支出", "借"),
            template("5801", "所得税费用", "借")
        );
        templates.forEach(template -> subjects.add(subject(
            tenantCode, year, versionCode, template.subjectCode(), template.subjectName(),
            smallBusinessCategoryLabel(template.subjectCode()), template.direction()
        )));
        return subjects;
    }

    List<AccountingSubjectRecord> defaultSubjects(String tenantCode, int year, String versionCode) {
        List<AccountingSubjectRecord> subjects = new ArrayList<>();
        List<SubjectTemplate> templates = List.of(
            template("1001", "库存现金", "借"),
            template("1002", "银行存款", "借"),
            template("1012", "其他货币资金", "借"),
            template("1101", "交易性金融资产", "借"),
            template("1121", "应收票据", "借"),
            template("1122", "应收账款", "借"),
            template("1123", "预付账款", "借"),
            template("1124", "应收款项融资", "借"),
            template("1131", "应收股利", "借"),
            template("1132", "应收利息", "借"),
            template("1221", "其他应收款", "借"),
            template("1231", "坏账准备", "贷"),
            template("1321", "合同资产", "借"),
            template("1322", "合同资产减值准备", "贷"),
            template("1401", "材料采购", "借"),
            template("1402", "在途物资", "借"),
            template("1403", "原材料", "借"),
            template("1404", "材料成本差异", "借"),
            template("1405", "库存商品", "借"),
            template("1406", "发出商品", "借"),
            template("1407", "商品进销差价", "贷"),
            template("1408", "委托加工物资", "借"),
            template("1411", "周转材料", "借"),
            template("1421", "消耗性生物资产", "借"),
            template("1471", "存货跌价准备", "贷"),
            template("1481", "持有待售资产", "借"),
            template("1482", "持有待售资产减值准备", "贷"),
            template("1501", "债权投资", "借"),
            template("1502", "债权投资减值准备", "贷"),
            template("1503", "其他债权投资", "借"),
            template("1504", "其他权益工具投资", "借"),
            template("1511", "长期股权投资", "借"),
            template("1512", "长期股权投资减值准备", "贷"),
            template("1521", "投资性房地产", "借"),
            template("1522", "投资性房地产累计折旧（摊销）", "贷"),
            template("1523", "投资性房地产减值准备", "贷"),
            template("1524", "投资性房地产公允价值变动", "借"),
            template("1531", "长期应收款", "借"),
            template("1532", "未实现融资收益", "贷"),
            template("1601", "固定资产", "借"),
            template("1602", "累计折旧", "贷"),
            template("1603", "固定资产减值准备", "贷"),
            template("1604", "在建工程", "借"),
            template("1605", "工程物资", "借"),
            template("1606", "固定资产清理", "借"),
            template("1611", "未担保余值", "借"),
            template("1621", "生产性生物资产", "借"),
            template("1622", "生产性生物资产累计折旧", "贷"),
            template("1631", "油气资产", "借"),
            template("1632", "累计折耗", "贷"),
            template("1633", "油气资产减值准备", "贷"),
            template("1701", "无形资产", "借"),
            template("1702", "累计摊销", "贷"),
            template("1703", "无形资产减值准备", "贷"),
            template("1711", "商誉", "借"),
            template("1801", "长期待摊费用", "借"),
            template("1811", "递延所得税资产", "借"),
            template("1812", "使用权资产累计折旧", "贷"),
            template("1813", "使用权资产减值准备", "贷"),
            template("1901", "待处理财产损溢", "借"),
            template("2001", "短期借款", "贷"),
            template("2101", "交易性金融负债", "贷"),
            template("2201", "应付票据", "贷"),
            template("2202", "应付账款", "贷"),
            template("2203", "预收账款", "贷"),
            template("2204", "合同负债", "贷"),
            template("2211", "应付职工薪酬", "贷"),
            template("2221", "应交税费", "贷"),
            template("2231", "应付利息", "贷"),
            template("2232", "应付股利", "贷"),
            template("2241", "其他应付款", "贷"),
            template("2245", "持有待售负债", "贷"),
            template("2401", "递延收益", "贷"),
            template("2411", "合同负债", "贷"),
            template("2501", "长期借款", "贷"),
            template("2502", "应付债券", "贷"),
            template("2701", "长期应付款", "贷"),
            template("2702", "租赁负债", "贷"),
            template("2711", "专项应付款", "贷"),
            template("2801", "预计负债", "贷"),
            template("2901", "递延所得税负债", "贷"),
            template("3101", "衍生工具", "借"),
            template("3201", "套期工具", "借"),
            template("3202", "被套期项目", "借"),
            template("4001", "实收资本（或股本）", "贷"),
            template("4002", "资本公积", "贷"),
            template("4003", "其他综合收益", "贷"),
            template("4101", "盈余公积", "贷"),
            template("4103", "本年利润", "贷"),
            template("4104", "利润分配", "贷"),
            template("4201", "库存股", "借"),
            template("4301", "专项储备", "贷"),
            template("4401", "其他权益工具", "贷"),
            template("5001", "生产成本", "借"),
            template("5101", "制造费用", "借"),
            template("5201", "劳务成本", "借"),
            template("5301", "研发支出", "借"),
            template("6001", "主营业务收入", "贷"),
            template("6051", "其他业务收入", "贷"),
            template("6101", "公允价值变动损益", "贷"),
            template("6111", "投资收益", "贷"),
            template("6115", "资产处置损益", "贷"),
            template("6117", "其他收益", "贷"),
            template("6301", "营业外收入", "贷"),
            template("6401", "主营业务成本", "借"),
            template("6402", "其他业务成本", "借"),
            template("6403", "税金及附加", "借"),
            template("6601", "销售费用", "借"),
            template("6602", "管理费用", "借"),
            template("6603", "财务费用", "借"),
            template("6604", "研发费用", "借"),
            template("6701", "资产减值损失", "借"),
            template("6702", "信用减值损失", "借"),
            template("6711", "营业外支出", "借"),
            template("6801", "所得税费用", "借"),
            template("6901", "以前年度损益调整", "借")
        );
        templates.forEach(template -> subjects.add(subject(
            tenantCode,
            year,
            versionCode,
            template.subjectCode(),
            template.subjectName(),
            template.direction()
        )));
        return subjects;
    }

    private SubjectTemplate template(String subjectCode, String subjectName, String direction) {
        return new SubjectTemplate(subjectCode, subjectName, direction);
    }

    private AccountingSubjectRecord subject(
        String tenantCode,
        int year,
        String versionCode,
        String subjectCode,
        String subjectName,
        String direction
    ) {
        return subject(tenantCode, year, versionCode, subjectCode, subjectName, categoryLabel(subjectCode), direction);
    }

    private AccountingSubjectRecord subject(
        String tenantCode,
        int year,
        String versionCode,
        String subjectCode,
        String subjectName,
        String category,
        String direction
    ) {
        return withNewSubjectIdentity(new AccountingSubjectRecord(
            tenantCode,
            year,
            versionCode,
            subjectCode,
            "",
            subjectName,
            category,
            direction,
            1,
            true,
            "系统预置",
            true,
            "",
            new LinkedHashSet<>()
        ));
    }

    private AccountingSubjectRecord withNewSubjectIdentity(AccountingSubjectRecord record) {
        return SYSTEM_TENANT_CODE.equals(record.tenantCode()) ? record : record.withNewIdentity();
    }

    private String categoryLabel(String subjectCode) {
        return switch (subjectCode.charAt(0)) {
            case '1' -> "资产";
            case '2' -> "负债";
            case '3' -> "共同";
            case '4' -> "权益";
            case '5' -> "成本";
            case '6' -> "损益";
            default -> "其他";
        };
    }

    private String smallBusinessCategoryLabel(String subjectCode) {
        return switch (subjectCode.charAt(0)) {
            case '1' -> "资产";
            case '2' -> "负债";
            case '3' -> "权益";
            case '4' -> "成本";
            case '5' -> "损益";
            default -> "其他";
        };
    }

    public record ReportBusinessSubjects(String versionCode, List<AccountingSubjectResponse> subjects) {
        public ReportBusinessSubjects {
            subjects = List.copyOf(subjects);
        }
    }

    private record SubjectTemplate(String subjectCode, String subjectName, String direction) {
    }
}
