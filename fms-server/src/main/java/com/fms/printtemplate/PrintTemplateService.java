package com.fms.printtemplate;

import com.fms.audit.AuditService;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.audit.TenantPrintTemplateAuditWriter;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantTableRouteService.PrintManageScope;
import com.fms.tenant.TenantTableRouteService.PrintUseScope;
import com.fms.tenant.TenantTableRouteService.PrintViewScope;
import com.fms.tenant.TenantService;
import com.fms.voucher.VoucherPrintSource;
import com.fms.voucher.VoucherService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrintTemplateService {
    private static final String COPY_AUDIT_ACTION = "复制系统打印模板";
    private static final String BLANK_LAYOUT = """
        {"schemaVersion":1,"paper":{"paperKind":"A4","widthMm":210,"heightMm":297,"orientation":"PORTRAIT",
        "marginTopMm":10,"marginRightMm":10,"marginBottomMm":10,"marginLeftMm":10},
        "outputStyle":{"fontResourceId":"%s","fontSizePt":12,"fontWeight":400},"nodes":[]}"""
        .formatted(StandardPrintTemplates.FONT_ID);
    private static final ObjectMapper JSON = new ObjectMapper();

    private final VoucherService voucherService;
    private final TenantService tenantService;
    private final AuditService auditService;
    private final SystemPrintTemplateMapper systemTemplates;
    private final EnterprisePrintTemplateMapper enterpriseTemplates;
    private final TenantTableRouteService routes;
    private final SqlSessionTemplate printSessions;
    private final TenantPrintTemplateAuditWriter printAudit;
    private PrintTemplateImageStore imageStore;

    @Autowired
    void bindImageStore(PrintTemplateImageStore store) { this.imageStore = store; }

    private final com.fms.auth.PlatformIdentityAuthorizationReader platformAuthorization;
    private final javax.sql.DataSource primaryDataSource;

    @Autowired
    public PrintTemplateService(
        VoucherService voucherService,
        TenantService tenantService,
        AuditService auditService,
        SystemPrintTemplateMapper systemTemplates,
        EnterprisePrintTemplateMapper enterpriseTemplates,
        TenantTableRouteService routes,
        SqlSessionTemplate printSessions,
        TenantPrintTemplateAuditWriter printAudit,
        com.fms.auth.PlatformIdentityAuthorizationReader platformAuthorization,
        javax.sql.DataSource primaryDataSource
    ) {
        this.voucherService = voucherService;
        this.tenantService = tenantService;
        this.auditService = auditService;
        this.systemTemplates = systemTemplates;
        this.enterpriseTemplates = enterpriseTemplates;
        this.routes = routes;
        this.printSessions = printSessions;
        this.printAudit = printAudit;
        this.platformAuthorization = platformAuthorization;
        this.primaryDataSource = primaryDataSource;
    }

    public PrintTemplateService(VoucherService voucherService, TenantService tenantService, AuditService auditService,
        SystemPrintTemplateMapper systemTemplates, EnterprisePrintTemplateMapper enterpriseTemplates,
        TenantTableRouteService routes) {
        this(voucherService, tenantService, auditService, systemTemplates, enterpriseTemplates, routes, null, null, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<PrintTemplateListResponse> list(String tenantCode) {
        try (PrintViewScope scope = routes.currentPrintView(tenantCode)) {
            return Stream.concat(
                    systemTemplates.findTemplates(scope).stream().map(row -> toListResponse("SYSTEM", row)),
                    enterpriseTemplates.findTemplates(scope).stream().map(row -> toListResponse(scope.getTenantCode(), row)))
                .sorted(Comparator
                    .comparingInt((PrintTemplateListResponse row) -> voucherTypeOrder(row.voucherType()))
                    .thenComparingInt(row -> "SYSTEM".equals(row.tenantCode()) ? 0 : 1)
                    .thenComparing(PrintTemplateListResponse::templateCode))
                .toList();
        }
    }

    static PrintTemplateListResponse toListResponse(String tenantCode, PrintTemplatePersistenceRow row) {
        List<String> components = row.components();
        return new PrintTemplateListResponse(
            tenantCode, row.templateCode(), row.templateName(), row.voucherType(), row.source(),
            row.defaultTemplate() == 1, row.enabled() == 1, row.sourceTemplateCode(),
            components == null ? List.of() : components, row.componentsJson(), row.layoutJson(), Long.toString(row.id()),
            Long.toString(row.revision()), decimal(row.currentVersionId()), decimal(row.currentVersionNo()),
            row.sourceDomain(), decimal(row.sourceTemplateId()), decimal(row.sourceVersionId())
        );
    }

    private static String decimal(Long value) { return value == null ? null : value.toString(); }

    private PrintTemplateVersionMapper versionMapper() {
        return printSessions.getMapper(PrintTemplateVersionMapper.class);
    }

    private PrintTemplatePersistenceRow lockedImageTemplate(PrintManageScope scope, long id) {
        return writeTemplates(scope).findTemplatesForWrite(scope).stream()
            .filter(row -> row.id() == id && PrintTemplateRecord.ENTERPRISE_SOURCE.equals(row.source()))
            .findFirst().orElseThrow(PrintTemplateService::notFound);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateImage uploadImage(String tenantCode, String templateId, PrintTemplateImageStore.Upload upload) {
        long id = PrintTemplateCreateRequest.id(templateId);
        try (var scope = routes.currentPrintManageWrite(tenantCode)) {
            lockedImageTemplate(scope, id);
            return imageStore.stage(scope.getTenantId(), id, scope.getActorUserId(), upload);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateImage.Content readImage(String tenantCode, String templateId, String resourceId, String versionId) {
        long id = PrintTemplateCreateRequest.id(templateId);
        if (!PrintTemplateImage.validId(resourceId)) throw PrintTemplateImage.unavailable();
        if (versionId == null) {
            try (var scope = routes.currentPrintManageWrite(tenantCode)) {
                lockedImageTemplate(scope, id);
                scope.beforeSql();
                PrintManageScope.requireForSql(scope);
                boolean saved = printSessions.getMapper(PrintTemplateImageVersionMapper.class)
                    .hasSavedReference(scope, id, resourceId);
                scope.afterSql();
                if (saved) throw PrintTemplateImage.unavailable();
                return imageStore.readDraft(scope.getTenantId(), id, scope.getActorUserId(), resourceId);
            }
        }
        long version = PrintTemplateCreateRequest.id(versionId);
        try (var scope = routes.currentPrintView(tenantCode)) {
            visible(scope, templateId, "ID");
            scope.beforeSql();
            PrintViewScope.requireForSql(scope);
            var snapshot = versionMapper().byId(scope, id, version);
            scope.afterSql();
            if (snapshot == null || snapshot.templateId() != id || snapshot.versionId() != version) throw notFound();
            String sha = PrintTemplateLayout.verifiedImages(snapshot).get(resourceId);
            if (sha == null) throw PrintTemplateImage.unavailable();
            return imageStore.readVersion(scope.getTenantId(), resourceId, sha);
        }
    }

    private void freezeImages(PrintManageScope scope, PrintTemplateVersionRow layout,
        long templateId, Map<String,String> current) {
        for (var ref : PrintTemplateLayout.verifiedImages(layout).entrySet()) {
            try {
                if (ref.getValue().equals(current.get(ref.getKey()))) {
                    imageStore.readVersion(scope.getTenantId(), ref.getKey(), ref.getValue());
                } else {
                    imageStore.freezeDraft(scope.getTenantId(), templateId, scope.getActorUserId(), ref.getKey(), ref.getValue());
                }
            } catch (BusinessException cause) {
                if (cause.code() != 90160003) throw cause;
                int index = PrintTemplateLayout.firstImageComponent(layout.layoutJson(), ref.getKey());
                throw index > 0 ? PrintTemplateLayout.componentFailure(index, cause) : cause;
            }
        }
    }

    private record InitializationSource(PrintTemplatePersistenceRow master, PrintTemplateVersionRow version,
        PrintInitializationPlan.Source identity) { }

    /** 仅由受理01自动初始化的原主事务读取并冻结平台来源。 */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public PrintInitializationPlan captureInitializationPlan() {
        platformAuthorization.requireCurrentTenantCreationActor(true);
        var env = printSessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (env.getDataSource() != primaryDataSource
            || !(env.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || !(org.springframework.transaction.support.TransactionSynchronizationManager.getResource(primaryDataSource)
                instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)
            || holder.getConnection() != printSessions.getConnection()) throw initializationConflict();
        return freezeCurrentInitializationSources();
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public PrintInitializationPlan captureManualInitializationPlan(TenantTableRouteService.InitializationWriteScope scope) {
        scope.requireManualComponentAccess(com.fms.tenant.TenantQueryModels.InitializationComponent.PRINT_TEMPLATES);
        // 补初始化由本企成员受理。只读取本次选中的四类公共来源，锁定当前版后将其交给01随原键保存。
        scope.requireManualPrintSourceSession(printSessions);
        var plan = freezeCurrentInitializationSources();
        scope.requireManualPrintSourceSession(printSessions);
        return plan;
    }

    private PrintInitializationPlan freezeCurrentInitializationSources() {
        return PrintInitializationPlan.freeze(initializationSources(null).stream()
            .map(InitializationSource::identity).toList());
    }

    private List<InitializationSource> initializationSources(TenantTableRouteService.PrintInitializationScope scope) {
        var locked = new LinkedHashMap<String, InitializationSource>();
        for (String type : StandardPrintTemplates.TYPES.stream().sorted(Comparator.comparing(StandardPrintTemplates::code)).toList()) {
            locked.put(type, initializationSource(type, scope));
        }
        return StandardPrintTemplates.TYPES.stream().map(locked::get).toList();
    }

    private InitializationSource initializationSource(String type, TenantTableRouteService.PrintInitializationScope scope) {
        byte[] code = PrintTemplatePersistenceRow.encodeTemplateCode(StandardPrintTemplates.code(type));
        if (scope != null) scope.beforeSql();
        var master = printSessions.getMapper(SystemPrintTemplateMapper.class).selectCopySourceForShare(code);
        if (scope != null) scope.afterSql();
        if (master == null || master.enabled() != 1) {
            if (scope != null) scope.rejectChangedRetrySource();
            throw initializationConflict();
        }
        if (!PlatformPrintTemplateService.isPreset(master.checked())
            || !StandardPrintTemplates.voucherType(type).equals(master.voucherType()) || master.currentVersionId() == null) {
            if (scope != null) scope.rejectUnverifiedRetrySource();
            throw initializationConflict();
        }
        if (scope != null) scope.beforeSql();
        var version = versionMapper().platformVersion(master.id(), master.currentVersionId());
        if (scope != null) scope.afterSql();
        if (version == null || !master.id().equals(version.templateId()) || !Arrays.equals(code, version.sourceCodeBytes())
            || !master.currentVersionNo().equals(version.versionNo())
            || !Objects.equals(master.componentsJson(), version.componentsJson())
            || !Objects.equals(master.layoutJson(), version.layoutJson())) {
            if (scope != null) scope.rejectUnverifiedRetrySource();
            throw initializationConflict();
        }
        StandardPrintTemplates.requireUsable(version);
        var identity = new PrintInitializationPlan.Source(type, master.id().toString(), version.versionId().toString(),
            java.util.HexFormat.of().formatHex(version.semanticSha256()));
        return new InitializationSource(master, version, identity);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
        isolation = Isolation.READ_COMMITTED)
    public List<PrintTemplateListResponse> initializeStandardCopies(TenantTableRouteService.PrintInitializationScope scope) {
        scope.requireSourceSession(printSessions);
        String tenant = scope.tenantCode();
        long actor = scope.actorUserId();
        var sources = initializationSources(scope);
        if (!scope.plan().sources().equals(sources.stream().map(InitializationSource::identity).toList())) {
            scope.rejectChangedRetrySource();
            throw initializationConflict();
        }
        var mapper = printSessions.getMapper(PrintTemplateInitializationMapper.class);
        scope.beforeSql();
        mapper.lockTargets(scope);
        scope.afterSql();
        scope.beforeSql();
        var targets = new ArrayList<>(enterpriseTemplates.selectRawTemplates(scope).stream()
            .map(PrintTemplatePersistenceRow::checked).toList());
        scope.afterSql();
        var result = new ArrayList<PrintTemplateListResponse>();
        for (var source : sources) {
            String code = tenant + "-" + source.master().templateCode();
            var target = targets.stream().filter(row -> row.templateCode().equals(code)).findFirst().orElse(null);
            PrintTemplateVersionRow firstCopy = null;
            if (target == null) {
                String name = source.master().templateName() + "（企业副本）";
                String type = source.master().voucherType();
                requireUniqueTemplateName(targets, type, name, null);
                int firstForType = targets.stream().noneMatch(row -> type.equals(row.voucherType())) ? 1 : 0;
                byte[] codeBytes = PrintTemplatePersistenceRow.encodeTemplateCode(code);
                scope.beforeSql();
                int inserted = mapper.insertMaster(scope, codeBytes, name, source.master(), source.version(), firstForType);
                scope.afterSql();
                if (inserted != 1) throw initializationConflict();
                scope.beforeSql();
                var newRow = enterpriseTemplates.selectRawTemplate(scope, codeBytes);
                scope.afterSql();
                if (newRow == null || newRow.checked().currentVersionId() != null) throw initializationConflict();
                scope.beforeSql();
                int appended = mapper.insertVersion(scope, newRow.id(), source.version(), actor);
                scope.afterSql();
                if (appended != 1) throw initializationConflict();
                scope.beforeSql();
                var version = mapper.firstVersion(scope, newRow.id());
                scope.afterSql();
                firstCopy = version;
                if (version == null || !Arrays.equals(version.semanticSha256(), source.version().semanticSha256())
                    || !Objects.equals(version.componentsJson(), source.version().componentsJson())
                    || !Objects.equals(version.layoutJson(), source.version().layoutJson())) throw initializationConflict();
                scope.beforeSql();
                int updated = mapper.pointFirst(scope, newRow.id(), version.versionId());
                scope.afterSql();
                if (updated != 1) throw initializationConflict();
                scope.beforeSql();
                target = enterpriseTemplates.selectRawTemplate(scope, codeBytes);
                scope.afterSql();
                if (target == null || !version.versionId().equals(target.checked().currentVersionId())
                    || target.enabled() != 1 || target.defaultTemplate() != firstForType) throw initializationConflict();
                targets.add(target);
            }
            if (!"PLATFORM".equals(target.sourceDomain()) || !Objects.equals(target.sourceTemplateId(), source.master().id())
                || !Objects.equals(target.sourceVersionId(), source.version().versionId()) || target.currentVersionId() == null
                || !Objects.equals(target.sourceTemplateCode(), source.master().templateCode())
                || !PrintTemplateRecord.ENTERPRISE_SOURCE.equals(target.source())
                || !source.master().voucherType().equals(target.voucherType())) throw initializationConflict();
            if (scope.isManualInitialization()) {
                // 企业可在补初始化前已编辑或停用副本。核对不可变首版的来源，再核当前指针，保留企业自己的修改。
                if (firstCopy == null) {
                    scope.beforeSql();
                    firstCopy = mapper.firstVersion(scope, target.id());
                    scope.afterSql();
                }
                requireFrozenFirstCopy(target, firstCopy, source.version());
                var current = firstCopy;
                if (!firstCopy.versionId().equals(target.currentVersionId())) {
                    scope.beforeSql();
                    current = versionMapper().byId(scope, target.id(), target.currentVersionId());
                    scope.afterSql();
                }
                if (current == null || !target.currentVersionNo().equals(current.versionNo())
                    || !Objects.equals(target.componentsJson(), current.componentsJson())
                    || !Objects.equals(target.layoutJson(), current.layoutJson())) throw initializationConflict();
            }
            result.add(toListResponse(tenant, target));
        }
        scope.requireSourceSession(printSessions);
        return List.copyOf(result);
    }

    private static void requireFrozenFirstCopy(PrintTemplatePersistenceRow target, PrintTemplateVersionRow first,
        PrintTemplateVersionRow frozen) {
        if (first == null || !target.id().equals(first.templateId()) || !Long.valueOf(1).equals(first.versionNo())
            || first.versionId() == null || first.versionId() <= 0
            || !Objects.equals(first.schemaVersion(), frozen.schemaVersion())
            || !Objects.equals(first.componentsJson(), frozen.componentsJson())
            || !Objects.equals(first.layoutJson(), frozen.layoutJson())
            || !Arrays.equals(first.semanticSha256(), frozen.semanticSha256())
            || !Arrays.equals(first.fieldCatalogSha256(), frozen.fieldCatalogSha256())
            || !Arrays.equals(first.imageRefsSha256(), frozen.imageRefsSha256())
            || !Arrays.equals(first.fontRefsSha256(), frozen.fontRefsSha256())) throw initializationConflict();
    }

    private static BusinessException initializationConflict() {
        return new BusinessException(90160008, "打印模板初始化来源或副本与已受理清单不符", HttpStatus.CONFLICT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateListResponse detail(String tenantCode, String identifier, String identityKind) {
        try (PrintViewScope scope = routes.currentPrintView(tenantCode)) {
            return toListResponse(scope.getTenantCode(), visible(scope, identifier, identityKind));
        }
    }

    private PrintTemplatePersistenceRow visible(PrintViewScope scope, String identifier, String identityKind) {
        if ("CODE".equals(identityKind))
            return enterpriseTemplates.findTemplate(scope, identifier).orElseThrow(PrintTemplateService::notFound);
        if (!"ID".equals(identityKind)) throw PrintTemplateCreateRequest.invalid();
        long id = PrintTemplateCreateRequest.id(identifier);
        scope.beforeSql();
        PrintViewScope.requireForSql(scope);
        var row = enterpriseTemplates.selectTemplateById(scope, id);
        scope.afterSql();
        if (row == null || row.checked().id() != id) throw notFound();
        return row;
    }

    static void requireRevision(String expected, long actual, boolean changed) {
        if (expected == null) {
            if (changed) throw new BusinessException(90160005, "请先取得模板修订后再保存", HttpStatus.CONFLICT);
        } else if (PrintTemplateCreateRequest.id(expected) != actual) {
            throw new BusinessException(90160006, "打印模板已被修改，请重新读取", HttpStatus.CONFLICT);
        }
    }

    private static BusinessException notFound() {
        return new BusinessException(90160013, "打印模板或所选版本不存在", HttpStatus.NOT_FOUND);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateVersionRow.Page versions(String tenantCode, String templateId, int page, int pageSize) {
        if (page < 1 || pageSize < 1 || pageSize > 100) throw PrintTemplateCreateRequest.invalid();
        try (PrintViewScope scope = routes.currentPrintView(tenantCode)) {
            long id = visible(scope, templateId, "ID").id();
            var versions = versionMapper();
            scope.beforeSql();
            PrintViewScope.requireForSql(scope);
            long total = versions.count(scope, id);
            scope.afterSql();
            scope.beforeSql();
            PrintViewScope.requireForSql(scope);
            var rows = versions.page(scope, id, pageSize, (page - 1L) * pageSize);
            scope.afterSql();
            return new PrintTemplateVersionRow.Page(rows,
                Long.toString(total), page, pageSize);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateVersionRow.Detail version(String tenantCode, String templateId, String versionId) {
        long vid = PrintTemplateCreateRequest.id(versionId);
        try (PrintViewScope scope = routes.currentPrintView(tenantCode)) {
            long id = visible(scope, templateId, "ID").id();
            scope.beforeSql();
            PrintViewScope.requireForSql(scope);
            var row = versionMapper().byId(scope, id, vid);
            scope.afterSql();
            if (row == null) throw notFound();
            return row.detail();
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateListResponse create(String tenantCode, PrintTemplateCreateRequest request) {
        boolean fromPlatform = "COPY_SYSTEM".equals(request.createMode());
        try (PrintManageScope scope = routes.currentPrintMasterCreate(tenantCode,
            fromPlatform ? request.sourceTemplateId() : null)) {
            var templates = writeTemplates(scope);
            var existing = templates.findTemplatesForWrite(scope);
            requireUniqueTemplateName(existing, request.voucherType(), request.templateName(), null);
            PrintTemplatePersistenceRow source = null;
            PrintTemplateVersionRow content;
            String domain = null;
            String action = "新建打印模板";
            if ("BLANK".equals(request.createMode())) {
                content = PrintTemplateLayout.validate(BLANK_LAYOUT, request.voucherType());
            } else {
                if (fromPlatform) {
                    domain = "PLATFORM";
                    action = "从系统模板新建";
                    var lock = scope.getLockedCreateSystemSource();
                    if (lock == null || !Objects.equals(lock.id(), request.sourceTemplateId())) throw notFound();
                    scope.beforeSql();
                    PrintManageScope.requireForPlatformCreateSourceSql(scope);
                    source = copySourceTemplates(scope).selectCopySourceForShare(lock.templateCodeBytes());
                    scope.afterPlatformCreateSourceSql(source == null ? null
                        : new com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow(source.id(), source.templateCodeBytes()));
                    if (source == null || !PlatformPrintTemplateService.isPreset(source.checked()))
                        throw notFound();
                    scope.beforeSql();
                    PrintManageScope.requireForPlatformCreateSourceSql(scope);
                    content = versionMapper().platformVersion(source.id(), request.sourceVersionId());
                    if (content == null) throw notFound();
                    scope.afterPlatformCreateSourceSql(new com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow(
                        content.templateId(), content.sourceCodeBytes()));
                } else {
                    domain = "ENTERPRISE";
                    action = "克隆企业打印模板";
                    source = existing.stream().filter(row -> row.id().equals(request.sourceTemplateId()))
                        .findFirst().orElseThrow(PrintTemplateService::notFound);
                    scope.beforeSql();
                    PrintManageScope.requireForSql(scope);
                    content = versionMapper().byId(scope, source.id(), request.sourceVersionId());
                    scope.afterSql();
                }
                if (content == null || !content.templateId().equals(source.id())
                    || !source.voucherType().equals(request.voucherType())) throw notFound();
                content.summary();
                if (!fromPlatform && content.imageRefsSha256() != null) {
                    var checked = PrintTemplateLayout.validateEnterprise(content.layoutJson(), source.voucherType());
                    if (!Arrays.equals(checked.semanticSha256(), content.semanticSha256())
                        || !Arrays.equals(checked.fontRefsSha256(), content.fontRefsSha256())
                        || !Arrays.equals(checked.fieldCatalogSha256(), content.fieldCatalogSha256())
                        || !Arrays.equals(checked.imageRefsSha256(), content.imageRefsSha256()))
                        throw PrintTemplateImage.unavailable();
                    var inherited = PrintTemplateLayout.verifiedImages(content);
                    for (var ref : inherited.entrySet())
                        imageStore.readVersion(scope.getTenantId(), ref.getKey(), ref.getValue());
                } else {
                    PrintTemplateContent.requireCopyable(content);
                }
            }
            String code = "PT-" + java.util.UUID.randomUUID();
            var target = new PrintTemplatePersistenceRow(null, PrintTemplatePersistenceRow.encodeTemplateCode(code),
                request.templateName(), PrintTemplatePersistenceRow.encodeTemplateCode(request.voucherType()),
                PrintTemplateRecord.ENTERPRISE_SOURCE, 0, 0, source == null ? null : source.templateCodeBytes(),
                content.componentsJson(), content.layoutJson(), 1L, null, null, domain,
                request.sourceTemplateId(), request.sourceVersionId());
            scope.requireSuccessfulAudit();
            write(scope, PrintManageScope.WriteKind.CREATE, code, () -> templates.insertTemplate(scope, target));
            var inserted = enterpriseTemplate(scope, templates, code);
            requirePersisted(target, inserted);
            var writes = new ArrayList<PrintManageScope.WriteReceipt>();
            writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.CREATE, code));
            appendAndPoint(scope, inserted, content, true, writes);
            var saved = enterpriseTemplate(scope, templates, code);
            if (saved.currentVersionId() == null || saved.currentVersionNo() != 1L || saved.revision() != 1L)
                throw new IllegalStateException("新建模板版本未生效");
            var response = toListResponse(scope.getTenantCode(), saved);
            printAudit.appendSuccess(scope, new PrintAuditIntent(scope, action, saved, writes,
                Map.of("targetExists", false), templateState(saved)));
            return response;
        }
    }

    private static void write(PrintManageScope scope, PrintManageScope.WriteKind kind, String code,
        java.util.function.IntSupplier operation) {
        scope.beforeWrite(kind, code);
        try {
            PrintManageScope.requireForWrite(scope);
            scope.afterWrite(operation.getAsInt());
        } catch (RuntimeException | Error failure) {
            scope.failWrite();
            throw failure;
        }
    }

    private void appendAndPoint(PrintManageScope scope, PrintTemplatePersistenceRow master,
        PrintTemplateVersionRow content, boolean newInstance, List<PrintManageScope.WriteReceipt> writes) {
        var versions = versionMapper();
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        var previous = versions.newest(scope, master.id());
        scope.afterSql();
        long number = previous == null ? 1L : Math.incrementExact(previous.versionNo());
        long actorId = scope.getActorUserId();
        String code = master.templateCode();
        write(scope, PrintManageScope.WriteKind.VERSION, code,
            () -> versions.append(scope, master.id(), number, content, actorId));
        writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.VERSION, code));
        scope.beforeSql();
        PrintManageScope.requireForSql(scope);
        var saved = versions.newest(scope, master.id());
        scope.afterSql();
        if (saved == null || saved.versionNo() != number || !Objects.equals(saved.componentsJson(), content.componentsJson())
            || !Objects.equals(saved.layoutJson(), content.layoutJson())
            || !Arrays.equals(saved.semanticSha256(), content.semanticSha256())
            || !Arrays.equals(saved.imageRefsSha256(), content.imageRefsSha256())) throw new IllegalStateException("打印模板版本写入不一致");
        write(scope, PrintManageScope.WriteKind.POINT_VERSION, code, () -> versions.point(scope, master.id(),
            master.revision(), master.currentVersionId(), saved.versionId(), newInstance ? 0 : 1));
        writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.POINT_VERSION, code));
    }

    static int voucherTypeOrder(String voucherType) {
        return switch (voucherType) {
            case "记账凭证" -> 1;
            case "收款凭证" -> 2;
            case "付款凭证" -> 3;
            case "转账凭证" -> 4;
            default -> 99;
        };
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse copySystemTemplate(String tenantCode, String sourceTemplateCode) {
        try (PrintManageScope scope = routes.currentPrintCopy(tenantCode, sourceTemplateCode)) {
            EnterprisePrintTemplateMapper templates = writeTemplates(scope);
            PrintTemplatePersistenceRow source = copySourceTemplates(scope).findCopySource(scope)
                .orElseThrow(() -> new BusinessException(7601, "打印模板不存在", HttpStatus.NOT_FOUND));
            if (!PrintTemplateRecord.SYSTEM_SOURCE.equals(source.source())) {
                throw new BusinessException(7602, "只能从系统预置模板复制", HttpStatus.BAD_REQUEST);
            }
            if (source.templateName() == null || source.templateName().isBlank()) {
                throw new BusinessException(7608, "模板名称不能为空", HttpStatus.BAD_REQUEST);
            }
            List<PrintTemplatePersistenceRow> existingRows = templates.findTemplatesForWrite(scope);
            String nextCode = scope.getTenantCode() + "-" + source.templateCode();
            var existing = existingRows.stream().filter(item -> item.templateCode().equals(nextCode)).findFirst();
            if (existing.isPresent()) {
                PrintTemplatePersistenceRow current = existing.get();
                if (!PrintTemplateRecord.ENTERPRISE_SOURCE.equals(current.source())
                    || current.sourceDomain() != null && (!"PLATFORM".equals(current.sourceDomain())
                        || !source.id().equals(current.sourceTemplateId()))
                    || !Arrays.equals(current.sourceTemplateCodeBytes(), source.templateCodeBytes())
                    || !Arrays.equals(current.voucherTypeBytes(), source.voucherTypeBytes())) {
                    throw new BusinessException(7608, "企业模板编码已被其他模板占用", HttpStatus.CONFLICT);
                }
                requireUniqueTemplateName(existingRows, current.voucherType(), current.templateName(), nextCode);
                return toMutationResponse(scope.getTenantCode(), current);
            }

            String copiedName = source.templateName() + "（企业副本）";
            requireUniqueTemplateName(existingRows, source.voucherType(), copiedName, null);
            boolean firstForType = existingRows.stream().noneMatch(item -> item.voucherType().equals(source.voucherType()));
            if (source.currentVersionId() != null) {
                scope.beforeSql();
                PrintManageScope.requireForPlatformCopySql(scope);
                var version = versionMapper().platformVersion(source.id(), source.currentVersionId());
                if (version == null) throw notFound();
                scope.afterPlatformCopySql(new com.fms.tenant.PlatformPrintTemplateLockMapper.LockedTemplateRow(
                    version.templateId(), version.sourceCodeBytes()));
                if (!Objects.equals(version.componentsJson(), source.componentsJson())
                    || !Objects.equals(version.layoutJson(), source.layoutJson()))
                    throw new BusinessException(90160008, "系统模板与其当前版本内容不一致", HttpStatus.CONFLICT);
                PrintTemplateContent.requireCopyable(version);
            }
            var copied = new PrintTemplatePersistenceRow(
                null, PrintTemplatePersistenceRow.encodeTemplateCode(nextCode),
                copiedName, source.voucherTypeBytes(),
                PrintTemplateRecord.ENTERPRISE_SOURCE, firstForType ? 1 : 0, 1,
                source.templateCodeBytes(), source.componentsJson(), source.layoutJson(), 1L, null, null,
                source.currentVersionId() == null ? null : "PLATFORM", source.currentVersionId() == null ? null : source.id(),
                source.currentVersionId()
            );
            scope.requireSuccessfulAudit();
            templates.insert(scope, copied);
            PrintTemplatePersistenceRow saved = templates.findTemplateForWrite(scope, nextCode)
                .orElseThrow(() -> new IllegalArgumentException("复制后的企业打印模板未能读取"));
            requirePersisted(copied, saved);
            PrintTemplateResponse response = toMutationResponse(scope.getTenantCode(), saved);
            Map<String, Object> before = new LinkedHashMap<>();
            before.put("targetExists", false);
            before.put("sourceTemplate", templateFact(source));
            var intent = new PrintAuditIntent(scope, COPY_AUDIT_ACTION, saved,
                List.of(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.INSERT, nextCode)),
                before, templateState(saved));
            printAudit.appendSuccess(scope, intent);
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateListResponse saveLayout(String tenantCode, String identifier, PrintLayoutRequest request) {
        long id = PrintTemplateCreateRequest.id(identifier);
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            var templates = writeTemplates(scope);
            var rows = templates.findTemplatesForWrite(scope);
            var before = rows.stream().filter(row -> row.id() == id).findFirst().orElseThrow(PrintTemplateService::notFound);
            if (!PrintTemplateRecord.ENTERPRISE_SOURCE.equals(before.source())) throw notFound();
            String code = before.templateCode();
            requireRevision(request.expectedVersion(), before.revision(), true);
            requireUniqueTemplateName(rows, before.voucherType(), request.name(), code);
            var content = PrintTemplateLayout.validateEnterprise(request.layoutJson(), before.voucherType());
            if (content.imageRefsSha256() != null) {
                Map<String,String> inherited = Map.of();
                if (before.currentVersionId() != null) {
                    scope.beforeSql();
                    PrintManageScope.requireForSql(scope);
                    var current = versionMapper().byId(scope, id, before.currentVersionId());
                    scope.afterSql();
                    if (current == null || current.templateId() != id || !before.currentVersionId().equals(current.versionId()))
                        throw PrintTemplateImage.unavailable();
                    inherited = PrintTemplateLayout.verifiedImages(current);
                }
                freezeImages(scope, content, id, inherited);
            }
            boolean changed = PrintTemplateLayout.contentChanged(before, content);
            if (!changed && request.name().equals(before.templateName())) return toListResponse(scope.getTenantCode(), before);
            String components = changed ? content.componentsJson() : before.componentsJson();
            String raw = changed ? request.layoutJson() : before.layoutJson();
            var writes = new ArrayList<PrintManageScope.WriteReceipt>();
            scope.requireSuccessfulAudit();
            if (!request.name().equals(before.templateName()) || !Objects.equals(components, before.componentsJson())
                || !Objects.equals(raw, before.layoutJson())) {
                write(scope, PrintManageScope.WriteKind.EDIT, code, () -> templates.updateLayout(scope, id,
                    before.revision(), request.name(), components, raw));
                writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.EDIT, code));
            }
            if (changed) {
                appendAndPoint(scope, before, content, false, writes);
            } else {
                write(scope, PrintManageScope.WriteKind.POINT_VERSION, code, () -> versionMapper().point(scope, id,
                    before.revision(), before.currentVersionId(), before.currentVersionId(), 1));
                writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.POINT_VERSION, code));
            }
            var after = enterpriseTemplate(scope, templates, code);
            requireSavedLayout(before, after, request.name(), components, raw, changed);
            var response = toListResponse(scope.getTenantCode(), after);
            printAudit.appendSuccess(scope, new PrintAuditIntent(scope, "修改打印模板", after, writes,
                templateState(before), templateState(after)));
            return response;
        }
    }

    static void requireSavedLayout(PrintTemplatePersistenceRow before, PrintTemplatePersistenceRow after, String name,
        String components, String layout, boolean contentChanged) {
        if (!Objects.equals(before.id(), after.id()) || after.revision() != Math.incrementExact(before.revision())
            || !name.equals(after.templateName()) || !Objects.equals(components, after.componentsJson())
            || !Objects.equals(layout, after.layoutJson()) || after.currentVersionId() == null
            || contentChanged == Objects.equals(before.currentVersionId(), after.currentVersionId()))
            throw new IllegalStateException("打印模板布局保存结果不一致");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse update(String tenantCode, String templateCode, PrintTemplateUpdateRequest request) {
        return update(tenantCode, templateCode, null, request);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse update(String tenantCode, String templateCode, String kind, PrintTemplateUpdateRequest request) {
        if (kind != null && !"CODE".equals(kind) || kind == null && request.expectedVersion() != null)
            throw new BusinessException(90160004, "模板标识种类和请求字段不匹配", HttpStatus.BAD_REQUEST);
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            EnterprisePrintTemplateMapper templates = writeTemplates(scope);
            PrintTemplatePersistenceRow template = enterpriseTemplate(scope, templates, templateCode);
            String templateName = request.templateName();
            if (templateName == null || templateName.isBlank()
                || templateName.indexOf('\r') >= 0 || templateName.indexOf('\n') >= 0) {
                throw new BusinessException(7608, "模板名称须为非空的单行文字", HttpStatus.BAD_REQUEST);
            }
            List<String> components = request.components();
            if (components == null || components.isEmpty()
                || components.stream().anyMatch(item -> item == null || item.isBlank())) {
                throw new BusinessException(7609, "打印字段不能为空", HttpStatus.BAD_REQUEST);
            }
            List<PrintTemplatePersistenceRow> existingRows = templates.findTemplatesForWrite(scope);
            requireUniqueTemplateName(existingRows, template.voucherType(), templateName, templateCode);
            boolean sameComponents = components.equals(template.components());
            boolean changed = !templateName.equals(template.templateName()) || !sameComponents;
            requireRevision(request.expectedVersion(), template.revision(), changed);
            if (!changed) return toMutationResponse(scope.getTenantCode(), template);
            if (!sameComponents && template.layoutJson() != null) {
                throw new BusinessException(90160001, "此模板已保存布局，请在布局编辑器中修改组件", HttpStatus.BAD_REQUEST);
            }
            String componentsJson = sameComponents ? template.componentsJson() : componentsJson(components);
            PrintTemplatePersistenceRow expected = new PrintTemplatePersistenceRow(
                template.id(), template.templateCodeBytes(), templateName, template.voucherTypeBytes(),
                template.source(), template.defaultTemplate(), template.enabled(), template.sourceTemplateCodeBytes(),
                componentsJson, template.layoutJson(), template.revision(), template.currentVersionId(),
                template.currentVersionNo(), template.sourceDomain(), template.sourceTemplateId(), template.sourceVersionId()
            ).checked();
            scope.requireSuccessfulAudit();
            templates.updateTemplateFields(scope, templateCode, templateName, componentsJson);
            var writes = new ArrayList<PrintManageScope.WriteReceipt>();
            writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.EDIT, templateCode));
            if (!sameComponents || template.currentVersionId() == null) {
                appendAndPoint(scope, template,
                    PrintTemplateContent.compatibilityVersion(componentsJson, template.layoutJson()), false, writes);
            } else {
                write(scope, PrintManageScope.WriteKind.POINT_VERSION, templateCode,
                    () -> versionMapper().point(scope, template.id(), template.revision(), template.currentVersionId(),
                        template.currentVersionId(), 1));
                writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.POINT_VERSION, templateCode));
            }
            PrintTemplatePersistenceRow saved = enterpriseTemplate(scope, templates, templateCode);
            if (saved.revision() != Math.incrementExact(template.revision())) throw new IllegalStateException("模板修订未生效");
            requirePersisted(expected, saved);
            PrintTemplateResponse response = toMutationResponse(scope.getTenantCode(), saved);
            var intent = new PrintAuditIntent(scope, "修改打印模板", saved,
                writes, templateState(template), templateState(saved));
            printAudit.appendSuccess(scope, intent);
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void delete(String tenantCode, String templateCode) {
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            PrintTemplatePersistenceRow template = enterpriseTemplate(scope, writeTemplates(scope), templateCode);
            if (template.defaultTemplate() == 1) {
                throw new BusinessException(7610, "默认打印模板不能删除，请先设置其他默认模板", HttpStatus.BAD_REQUEST);
            }
            scope.beforeSql();
            PrintManageScope.requireForSql(scope);
            long copies = versionMapper().enterpriseCopies(scope, template.id());
            scope.afterSql();
            if (copies > 0) throw new BusinessException(7610, "已有企业模板引用此来源", HttpStatus.CONFLICT);
            // shortcut: all deletions stay blocked while reference sources and instance identity are unverified; remove after exact-source closure is implemented.
            throw new BusinessException(7610, "模板引用来源尚未核清，暂不可删除", HttpStatus.CONFLICT);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse enable(String tenantCode, String templateCode) {
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            EnterprisePrintTemplateMapper templates = writeTemplates(scope);
            PrintTemplatePersistenceRow template = enterpriseTemplate(scope, templates, templateCode);
            requireUniqueTemplateName(templates.findTemplatesForWrite(scope), template.voucherType(),
                template.templateName(), templateCode);
            if (template.enabled() == 1) return toMutationResponse(scope.getTenantCode(), withEnabled(template, 1));
            scope.requireSuccessfulAudit();
            templates.updateEnabled(scope, templateCode, true);
            PrintTemplatePersistenceRow saved = enterpriseTemplate(scope, templates, templateCode);
            requirePersisted(withEnabled(template, 1), saved);
            PrintTemplateResponse response = toMutationResponse(scope.getTenantCode(), saved);
            var intent = new PrintAuditIntent(scope, "启用打印模板", saved,
                List.of(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.ENABLE, templateCode)),
                templateState(template), templateState(saved));
            printAudit.appendSuccess(scope, intent);
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse disable(String tenantCode, String templateCode) {
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            EnterprisePrintTemplateMapper templates = writeTemplates(scope);
            PrintTemplatePersistenceRow template = enterpriseTemplate(scope, templates, templateCode);
            requireUniqueTemplateName(templates.findTemplatesForWrite(scope), template.voucherType(),
                template.templateName(), templateCode);
            if (template.enabled() == 0) return toMutationResponse(scope.getTenantCode(), withEnabled(template, 0));
            scope.requireSuccessfulAudit();
            templates.updateEnabled(scope, templateCode, false);
            PrintTemplatePersistenceRow saved = enterpriseTemplate(scope, templates, templateCode);
            requirePersisted(withEnabled(template, 0), saved);
            PrintTemplateResponse response = toMutationResponse(scope.getTenantCode(), saved);
            var intent = new PrintAuditIntent(scope, "停用打印模板", saved,
                List.of(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.DISABLE, templateCode)),
                templateState(template), templateState(saved));
            printAudit.appendSuccess(scope, intent);
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplateResponse setDefault(String tenantCode, String templateCode) {
        try (PrintManageScope scope = routes.currentPrintManageWrite(tenantCode)) {
            EnterprisePrintTemplateMapper templates = writeTemplates(scope);
            PrintTemplatePersistenceRow template = enterpriseTemplate(scope, templates, templateCode);
            if (template.enabled() == 0) {
                throw new BusinessException(7604, "停用的打印模板不能设为默认", HttpStatus.BAD_REQUEST);
            }
            List<PrintTemplatePersistenceRow> existingRows = templates.findTemplatesForWrite(scope);
            requireUniqueTemplateName(existingRows, template.voucherType(), template.templateName(), templateCode);
            PrintTemplatePersistenceRow listed = existingRows.stream()
                .filter(item -> item.templateCode().equals(template.templateCode())).findFirst()
                .orElseThrow(() -> new IllegalStateException("打印模板列表缺少目标"));
            requirePersisted(template, listed);
            List<PrintTemplatePersistenceRow> changedBefore = new ArrayList<>();
            List<PrintTemplatePersistenceRow> expectedAfter = new ArrayList<>();
            List<PrintManageScope.WriteReceipt> writes = new ArrayList<>();
            for (PrintTemplatePersistenceRow item : existingRows) {
                if (!item.templateCode().equals(template.templateCode())
                    && item.voucherType().equals(template.voucherType()) && item.defaultTemplate() == 1) {
                    changedBefore.add(item);
                    expectedAfter.add(withDefault(item, 0));
                    writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.CLEAR_DEFAULT,
                        item.templateCode()));
                }
            }
            if (template.defaultTemplate() == 0) {
                changedBefore.add(template);
                expectedAfter.add(withDefault(template, 1));
                writes.add(new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.SET_DEFAULT, templateCode));
            }
            assert writes.size() == changedBefore.size() && writes.size() == expectedAfter.size()
                : "默认模板变更前后数量必须一致";
            if (writes.isEmpty()) return toMutationResponse(scope.getTenantCode(), withDefault(template, 1));
            scope.requireSuccessfulAudit();
            for (PrintManageScope.WriteReceipt write : writes) {
                templates.updateDefault(scope, write.templateCode(), write.kind() == PrintManageScope.WriteKind.SET_DEFAULT);
            }
            List<PrintTemplatePersistenceRow> actualRows = templates.findTemplatesForWrite(scope);
            if (actualRows.size() != existingRows.size()) throw new IllegalStateException("打印模板集合发生变化");
            Map<String, PrintTemplatePersistenceRow> actualByCode = new LinkedHashMap<>();
            for (PrintTemplatePersistenceRow row : actualRows) {
                if (actualByCode.putIfAbsent(row.templateCode(), row) != null) {
                    throw new IllegalStateException("打印模板编码不唯一");
                }
            }
            Map<String, PrintTemplatePersistenceRow> expectedByCode = new LinkedHashMap<>();
            for (PrintTemplatePersistenceRow row : expectedAfter) expectedByCode.put(row.templateCode(), row);
            for (PrintTemplatePersistenceRow row : existingRows) {
                requirePersisted(expectedByCode.getOrDefault(row.templateCode(), row), actualByCode.get(row.templateCode()));
            }
            List<PrintTemplatePersistenceRow> changedAfter = writes.stream()
                .map(write -> actualByCode.get(write.templateCode())).toList();
            PrintTemplatePersistenceRow saved = actualByCode.get(templateCode);
            PrintTemplateResponse response = toMutationResponse(scope.getTenantCode(), saved);
            var intent = new PrintAuditIntent(scope, "设置默认打印模板", saved, writes,
                defaultState(template, changedBefore), defaultState(saved, changedAfter));
            printAudit.appendSuccess(scope, intent);
            return response;
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PrintTemplatePreviewResponse preview(PrintTemplatePreviewRequest request) {
        List<Long> voucherIds = request.voucherIds();
        if (voucherIds == null || voucherIds.isEmpty() || voucherIds.size() > 50) {
            throw new BusinessException(7605, "打印预览须选择1至50张凭证", HttpStatus.BAD_REQUEST);
        }
        if (voucherIds.stream().anyMatch(id -> id == null || id <= 0)
            || voucherIds.stream().distinct().count() != voucherIds.size()) {
            throw new BusinessException(7605, "打印预览的凭证编号不得无效或重复", HttpStatus.BAD_REQUEST);
        }
        try (PrintUseScope scope = routes.currentPrintUse(request.tenantCode(), request.templateCode())) {
            if (voucherIds.size() > 1) scope.requireBatch();
            PrintTemplatePersistenceRow template = enterpriseTemplates.findTemplate(scope)
                .or(() -> systemTemplates.findUseSource(scope))
                .orElseThrow(() -> new BusinessException(7601, "打印模板不存在", HttpStatus.NOT_FOUND));
            if (template.enabled() == 0) {
                String message = template.defaultTemplate() == 1
                    ? "默认打印模板已停用，请选择已启用的模板或重新设置默认模板" : "停用的打印模板不能用于打印";
                throw new BusinessException(7606, message, HttpStatus.BAD_REQUEST);
            }
            String tenantCode = scope.getTenantCode();
            PrintTemplateVersionRow version = currentPreviewVersion(scope, template);
            var font = StandardPrintTemplates.previewFont(version.fontRefsSha256());
            Map<String, PrintTemplateImage.Content> images = new LinkedHashMap<>();
            // 只读当前不可变版本已绑定的原件，避免草稿或外部图片改变本版输出。
            PrintTemplateLayout.verifiedImages(version).forEach((id, sha) ->
                images.put(id, imageStore.readVersion(scope.getTenantId(), id, sha)));
            String companyName = companyName(tenantCode);
            List<PrintVoucherPreviewResponse> vouchers = voucherIds.stream()
                .map(voucherId -> voucherService.sourceForPrinting(scope, voucherId))
                .map(source -> toPreview(tenantCode, companyName, template.voucherType(), source))
                .toList();
            LocalDate printDate = LocalDate.now(ZoneId.of("Asia/Shanghai"));
            var pages = PrintBusinessPreviewRenderer.render(version.layoutJson(), font, images, vouchers, printDate);
            PrintTemplatePreviewResponse response = new PrintTemplatePreviewResponse(
                template.templateCode(),
                template.templateName(),
                template.voucherType(),
                components(template),
                vouchers,
                version.versionId().toString(),
                version.versionNo().toString(),
                pages.size(),
                pages
            );
            auditService.record(
                tenantCode,
                "凭证打印预览",
                "打印模板",
                template.templateCode(),
                "-",
                "凭证数：" + vouchers.size()
            );
            scope.checkCurrentAction();
            return response;
        }
    }

    private PrintTemplateVersionRow currentPreviewVersion(PrintUseScope scope, PrintTemplatePersistenceRow template) {
        if (template.currentVersionId() == null) throw PrintTemplateImage.unavailable();
        var versions = versionMapper();
        PrintTemplateVersionRow version;
        scope.beforeSql();
        if (PrintTemplateRecord.SYSTEM_SOURCE.equals(template.source())) {
            PrintUseScope.requireForPlatformSourceSql(scope);
            version = versions.platformVersion(template.id(), template.currentVersionId());
            if (version == null) throw PrintTemplateImage.unavailable();
            scope.afterPlatformSourceSql(new LockedTemplateRow(version.templateId(), version.sourceCodeBytes()));
            StandardPrintTemplates.requireUsable(version);
        } else {
            PrintUseScope.requireForSql(scope);
            version = versions.byId(scope, template.id(), template.currentVersionId());
            scope.afterSql();
            if (version == null) throw PrintTemplateImage.unavailable();
            verifyEnterprisePreviewVersion(template.voucherType(), version);
        }
        if (!Objects.equals(template.id(), version.templateId())
            || !Objects.equals(template.currentVersionId(), version.versionId())
            || !Objects.equals(template.currentVersionNo(), version.versionNo())
            || version.archivedAt() != null) throw PrintTemplateImage.unavailable();
        return version;
    }

    private static void verifyEnterprisePreviewVersion(String voucherType, PrintTemplateVersionRow version) {
        if (!PrintTemplateLayout.isLayoutCatalog(version.fieldCatalogSha256())) {
            // 由标准版复制的企业模板可保留标准版目录与字体摘要。
            StandardPrintTemplates.requireUsable(version);
            return;
        }
        var checked = PrintTemplateLayout.validateEnterprise(version.layoutJson(), voucherType);
        if (!Objects.equals(checked.schemaVersion(), version.schemaVersion())
            || !PrintTemplateContent.semanticMatches(version)
            || !Arrays.equals(checked.semanticSha256(), version.semanticSha256())
            || !Arrays.equals(checked.fieldCatalogSha256(), version.fieldCatalogSha256())
            || !Arrays.equals(checked.imageRefsSha256(), version.imageRefsSha256())
            || !Arrays.equals(checked.fontRefsSha256(), version.fontRefsSha256())) throw PrintTemplateImage.unavailable();
    }

    private PrintVoucherPreviewResponse toPreview(String tenantCode, String companyName, String templateType,
        VoucherPrintSource source) {
        var voucher = source.voucher();
        if (!tenantCode.equals(voucher.tenantCode())) {
            throw new BusinessException(2402, "凭证不属于当前企业", HttpStatus.FORBIDDEN);
        }
        String typeCode = voucher.voucherTypeId();
        if (typeCode == null || typeCode.isBlank()) {
            throw new BusinessException(7605, "所选凭证缺少确切类型，无法预览", HttpStatus.BAD_REQUEST);
        }
        String voucherType = switch (typeCode) {
            case "GL" -> "记账凭证";
            case "REC" -> "收款凭证";
            case "PAY" -> "付款凭证";
            case "TRF" -> "转账凭证";
            default -> null;
        };
        // 凭证字可由不同类型共用，预览按实际保存的类型编码判定版式。
        if (voucherType == null) {
            throw new BusinessException(7605, "本版打印预览仅支持记账、收款、付款和转账凭证", HttpStatus.BAD_REQUEST);
        }
        if (!voucherType.equals(templateType)) {
            throw new BusinessException(7605, "所选凭证与模板类型不匹配", HttpStatus.BAD_REQUEST);
        }
        String internalNo = voucher.businessNo() == null || voucher.businessNo().isBlank()
            ? voucher.internalNo() : voucher.businessNo();
        boolean posted = "已记账".equals(voucher.status());
        String actualNo = posted ? voucher.formalNo() : internalNo;
        if (actualNo == null || actualNo.isBlank()) {
            throw new BusinessException(7605, "所选凭证缺少可用于预览的编号", HttpStatus.BAD_REQUEST);
        }
        String voucherNo = posted ? actualNo : actualNo + "（未记账未编号）";
        return new PrintVoucherPreviewResponse(
            voucher.voucherId(),
            companyName,
            voucherNo,
            voucher.voucherDate(),
            voucher.voucherType(),
            voucher.summary(),
            source.createdBy(),
            source.reviewedBy(),
            source.postedBy(),
            voucher.entries(),
            voucher.attachmentCount(),
            internalNo,
            source.debitSubject(),
            source.creditSubject()
        );
    }

    private String companyName(String tenantCode) {
        return tenantService.directoryInfo(tenantCode).tenantName();
    }

    private PrintTemplatePersistenceRow enterpriseTemplate(PrintManageScope scope,
        EnterprisePrintTemplateMapper templates, String templateCode) {
        PrintTemplatePersistenceRow template = templates.findTemplateForWrite(scope, templateCode)
            .orElseThrow(() -> new BusinessException(7601, "打印模板不存在", HttpStatus.NOT_FOUND));
        if (!PrintTemplateRecord.ENTERPRISE_SOURCE.equals(template.source())) {
            throw new BusinessException(7607, "系统预置模板不能直接修改", HttpStatus.BAD_REQUEST);
        }
        return template;
    }

    private EnterprisePrintTemplateMapper writeTemplates(PrintManageScope scope) {
        if (printSessions == null || printAudit == null) throw new IllegalStateException("打印模板成功审计未接线");
        scope.requireWritePermissions();
        scope.requireSourceSession(printSessions);
        return printSessions.getMapper(EnterprisePrintTemplateMapper.class);
    }

    private SystemPrintTemplateMapper copySourceTemplates(PrintManageScope scope) {
        scope.requireSourceSession(printSessions);
        return printSessions.getMapper(SystemPrintTemplateMapper.class);
    }

    private static void requirePersisted(PrintTemplatePersistenceRow expected, PrintTemplatePersistenceRow actual) {
        assert actual != null && actual.id() != null && actual.id() > 0 : "打印模板写入必须有真实正数ID";
        if (expected == null || actual == null || actual.id() == null || actual.id() <= 0
            || expected.id() != null && !expected.id().equals(actual.id())
            || !Arrays.equals(expected.templateCodeBytes(), actual.templateCodeBytes())
            || !Objects.equals(expected.templateName(), actual.templateName())
            || !Arrays.equals(expected.voucherTypeBytes(), actual.voucherTypeBytes())
            || !Objects.equals(expected.source(), actual.source())
            || !Objects.equals(expected.defaultTemplate(), actual.defaultTemplate())
            || !Objects.equals(expected.enabled(), actual.enabled())
            || !Arrays.equals(expected.sourceTemplateCodeBytes(), actual.sourceTemplateCodeBytes())
            || !Objects.equals(expected.sourceDomain(), actual.sourceDomain())
            || !Objects.equals(expected.sourceTemplateId(), actual.sourceTemplateId())
            || !Objects.equals(expected.sourceVersionId(), actual.sourceVersionId())
            || !Objects.equals(expected.componentsJson(), actual.componentsJson())
            || !Objects.equals(expected.layoutJson(), actual.layoutJson())) {
            throw new IllegalStateException("打印模板写入结果与原事实不一致");
        }
    }

    static Map<String, Object> templateFact(PrintTemplatePersistenceRow row) {
        row.checked();
        Map<String, Object> fact = new LinkedHashMap<>();
        fact.put("id", Long.toString(row.id()));
        fact.put("templateCode", row.templateCode());
        fact.put("templateName", row.templateName());
        fact.put("voucherType", row.voucherType());
        fact.put("source", row.source());
        fact.put("defaultTemplate", row.defaultTemplate() == 1);
        fact.put("enabled", row.enabled() == 1);
        fact.put("sourceTemplateCode", row.sourceTemplateCode());
        fact.put("revision", decimal(row.revision()));
        fact.put("currentVersionId", decimal(row.currentVersionId()));
        fact.put("currentVersionNo", decimal(row.currentVersionNo()));
        fact.put("sourceDomain", row.sourceDomain());
        fact.put("sourceTemplateId", decimal(row.sourceTemplateId()));
        fact.put("sourceVersionId", decimal(row.sourceVersionId()));
        fact.put("componentsJson", row.componentsJson());
        fact.put("layoutJson", row.layoutJson());
        return fact;
    }

    private static Map<String, Object> templateState(PrintTemplatePersistenceRow row) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("template", templateFact(row));
        return state;
    }

    private static Map<String, Object> defaultState(PrintTemplatePersistenceRow target,
        List<PrintTemplatePersistenceRow> changed) {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("targetId", Long.toString(target.id()));
        state.put("targetTemplateCode", target.templateCode());
        state.put("templates", changed.stream().map(PrintTemplateService::templateFact).toList());
        return state;
    }

    /** 仅由本服务的真实打印模板写入与回读形成，不能由请求签出。 */
    public static final class PrintAuditIntent {
        private final PrintManageScope scope;
        private final String actionType, targetId, beforeState, afterState, occurredAtIso;
        private final List<PrintManageScope.WriteReceipt> writes;
        private final AuditEventIdentity sourceIdentity;

        private PrintAuditIntent(PrintManageScope scope, String actionType, PrintTemplatePersistenceRow target,
            List<PrintManageScope.WriteReceipt> writes, Map<String, Object> before, Map<String, Object> after) {
            if (scope == null || target == null || target.id() == null || target.id() <= 0
                || writes == null || writes.isEmpty() || !List.of(COPY_AUDIT_ACTION, "新建打印模板", "克隆企业打印模板", "从系统模板新建", "修改打印模板",
                    "启用打印模板", "停用打印模板", "设置默认打印模板").contains(actionType)) {
                throw new IllegalStateException("打印模板审计来源无效");
            }
            this.scope = scope;
            this.actionType = actionType;
            this.targetId = Long.toString(target.id());
            this.writes = List.copyOf(writes);
            if (COPY_AUDIT_ACTION.equals(actionType)) {
                var insertion = new PrintManageScope.WriteReceipt(PrintManageScope.WriteKind.INSERT, target.templateCode());
                if (!this.writes.equals(List.of(insertion))) {
                    throw new IllegalStateException("打印模板复制审计缺少对应的新增记录");
                }
                this.sourceIdentity = new AuditEventIdentity("print.template-copy-created.v1", this.targetId, null);
            } else {
                this.sourceIdentity = null;
            }
            this.beforeState = jsonState(before);
            this.afterState = jsonState(after);
            this.occurredAtIso = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        private static String jsonState(Map<String, Object> state) {
            try {
                String json = JSON.writeValueAsString(state);
                TenantAuditEventRow.requireJsonObject(json);
                return json;
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("打印模板审计事实无法编码");
            }
        }

        public boolean isFor(PrintManageScope candidate, List<PrintManageScope.WriteReceipt> actualWrites) {
            return scope == candidate && writes.equals(actualWrites);
        }
        public boolean matchesRow(TenantAuditEventRow row) {
            return row != null && "16".equals(row.moduleCode()) && "打印模板".equals(row.targetType())
                && actionType.equals(row.actionType()) && actionType.equals(row.changeSummary())
                && targetId.equals(row.targetCode()) && beforeState.equals(row.beforeSnapshot())
                && afterState.equals(row.afterSnapshot()) && occurredAtIso.equals(row.occurredAtIso());
        }
        public AuditEventIdentity sourceIdentity() { return sourceIdentity; }
        public String actionType() { return actionType; }
        public String targetId() { return targetId; }
        public String beforeState() { return beforeState; }
        public String afterState() { return afterState; }
        public String occurredAtIso() { return occurredAtIso; }
    }

    static PrintTemplateResponse toMutationResponse(String tenantCode, PrintTemplatePersistenceRow row) {
        return new PrintTemplateResponse(
            tenantCode, row.templateCode(), row.templateName(), row.voucherType(), row.source(),
            row.defaultTemplate() == 1, row.enabled() == 1, row.sourceTemplateCode(), components(row)
        );
    }

    static void requireUniqueTemplateName(List<PrintTemplatePersistenceRow> rows, String voucherType,
        String templateName, String exceptTemplateCode) {
        if (templateName == null || templateName.isBlank()) return;
        boolean duplicate = rows.stream().anyMatch(row -> row.voucherType().equals(voucherType)
            && !row.templateCode().equals(exceptTemplateCode)
            && templateName.equals(row.templateName()));
        if (duplicate) throw new BusinessException(7608, "模板名称已存在", HttpStatus.CONFLICT);
    }

    private static List<String> components(PrintTemplatePersistenceRow row) {
        List<String> components = row.components();
        return components == null ? List.of() : components;
    }

    private static String componentsJson(List<String> components) {
        try {
            return JSON.writeValueAsString(components);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("打印模板组件列表无法序列化", exception);
        }
    }

    private static PrintTemplatePersistenceRow withEnabled(PrintTemplatePersistenceRow row, int enabled) {
        return new PrintTemplatePersistenceRow(row.id(), row.templateCodeBytes(), row.templateName(),
            row.voucherTypeBytes(), row.source(), row.defaultTemplate(), enabled, row.sourceTemplateCodeBytes(),
            row.componentsJson(), row.layoutJson(), row.enabled() == enabled ? row.revision() : Math.incrementExact(row.revision()),
            row.currentVersionId(), row.currentVersionNo(), row.sourceDomain(), row.sourceTemplateId(), row.sourceVersionId()).checked();
    }

    private static PrintTemplatePersistenceRow withDefault(PrintTemplatePersistenceRow row, int isDefault) {
        return new PrintTemplatePersistenceRow(row.id(), row.templateCodeBytes(), row.templateName(),
            row.voucherTypeBytes(), row.source(), isDefault, row.enabled(), row.sourceTemplateCodeBytes(),
            row.componentsJson(), row.layoutJson(), row.defaultTemplate() == isDefault ? row.revision() : Math.incrementExact(row.revision()),
            row.currentVersionId(), row.currentVersionNo(), row.sourceDomain(), row.sourceTemplateId(), row.sourceVersionId()).checked();
    }
}
