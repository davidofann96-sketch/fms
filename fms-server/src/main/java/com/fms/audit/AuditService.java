package com.fms.audit;

import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TenantUserFactsRow;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantStatus;
import com.fms.voucher.VoucherFileResponse;
import com.fms.voucher.VoucherXlsxSupport;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class AuditService {
    private final AuditEventRepository repository;
    private final TenantAuditEventQueryMapper queryMapper;
    private final AuditArchivalService archivalService;
    private final CurrentTenantUserFactsReader userFacts;
    private final CurrentTenantEffectivePermissionsReader currentPermissions;
    private final CrossTenantBusinessReadAuditService crossTenantReadAudit;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TenantDirectoryMapper directories;
    private final TransactionTemplate auditTransaction;
    private final ObjectProvider<TenantBusinessAuditWriter> tenantBusinessAuditWriter;
    private final PlatformIdentityAuthorizationReader platformIdentities;
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;
    private VoucherAuditProjection voucherAuditProjection;
    private PlatformAuditLogReads platformReads;

    @Autowired void setPlatformReads(PlatformAuditLogReads reads) { this.platformReads = reads; }

    @Autowired
    void setVoucherAuditProjection(VoucherAuditProjection projection) {
        this.voucherAuditProjection = Objects.requireNonNull(projection);
    }

    /** 仅供不走审计列表读取的旧单元夹具使用。 */
    public AuditService(AuditEventRepository repository) {
        this.repository = repository;
        this.queryMapper = null;
        this.archivalService = null;
        this.userFacts = null;
        this.currentPermissions = null;
        this.crossTenantReadAudit = null;
        this.lifecycleFence = null;
        this.directories = null;
        this.auditTransaction = null;
        this.tenantBusinessAuditWriter = null;
        this.platformIdentities = null;
        this.transactions = null;
        this.sessions = null;
    }

    public AuditService(AuditEventRepository repository, TenantAuditEventQueryMapper queryMapper,
        AuditArchivalService archivalService, CurrentTenantUserFactsReader userFacts,
        CurrentTenantEffectivePermissionsReader currentPermissions,
        CrossTenantBusinessReadAuditService crossTenantReadAudit,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        PlatformTransactionManager transactionManager) {
        this.repository = Objects.requireNonNull(repository);
        this.queryMapper = Objects.requireNonNull(queryMapper);
        this.archivalService = Objects.requireNonNull(archivalService);
        this.userFacts = Objects.requireNonNull(userFacts);
        this.currentPermissions = Objects.requireNonNull(currentPermissions);
        this.crossTenantReadAudit = Objects.requireNonNull(crossTenantReadAudit);
        this.lifecycleFence = Objects.requireNonNull(lifecycleFence);
        this.directories = Objects.requireNonNull(directories);
        this.auditTransaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.auditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.tenantBusinessAuditWriter = null;
        this.platformIdentities = null;
        this.transactions = null;
        this.sessions = null;
    }

    public AuditService(AuditEventRepository repository, TenantAuditEventQueryMapper queryMapper,
        AuditArchivalService archivalService, CurrentTenantUserFactsReader userFacts,
        CurrentTenantEffectivePermissionsReader currentPermissions,
        CrossTenantBusinessReadAuditService crossTenantReadAudit,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        PlatformTransactionManager transactionManager,
        ObjectProvider<TenantBusinessAuditWriter> tenantBusinessAuditWriter,
        PlatformIdentityAuthorizationReader platformIdentities) {
        this(repository, queryMapper, archivalService, userFacts, currentPermissions, crossTenantReadAudit,
            lifecycleFence, directories, transactionManager, tenantBusinessAuditWriter, platformIdentities, null, null);
    }

    @Autowired
    public AuditService(AuditEventRepository repository, TenantAuditEventQueryMapper queryMapper,
        AuditArchivalService archivalService, CurrentTenantUserFactsReader userFacts,
        CurrentTenantEffectivePermissionsReader currentPermissions,
        CrossTenantBusinessReadAuditService crossTenantReadAudit,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        PlatformTransactionManager transactionManager,
        ObjectProvider<TenantBusinessAuditWriter> tenantBusinessAuditWriter,
        PlatformIdentityAuthorizationReader platformIdentities,
        PrimaryTransactionContexts transactions, SqlSessionTemplate sessions) {
        this.repository = Objects.requireNonNull(repository);
        this.queryMapper = Objects.requireNonNull(queryMapper);
        this.archivalService = Objects.requireNonNull(archivalService);
        this.userFacts = Objects.requireNonNull(userFacts);
        this.currentPermissions = Objects.requireNonNull(currentPermissions);
        this.crossTenantReadAudit = Objects.requireNonNull(crossTenantReadAudit);
        this.lifecycleFence = Objects.requireNonNull(lifecycleFence);
        this.directories = Objects.requireNonNull(directories);
        this.auditTransaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.auditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.tenantBusinessAuditWriter = Objects.requireNonNull(tenantBusinessAuditWriter);
        this.platformIdentities = platformIdentities;
        this.transactions = transactions;
        this.sessions = sessions;
    }

    public void record(
        String tenantCode,
        String action,
        String targetType,
        String targetCode,
        Object before,
        Object after
    ) {
        CrossTenantAuditContext crossTenantContext = currentCrossTenantContext(tenantCode);
        repository.save(new AuditEvent(
            repository.nextId(), tenantCode, action, targetType, targetCode, snapshot(before), snapshot(after),
            currentOperator(), crossTenantContext.crossTenant(), crossTenantContext.sourceTenantCode(),
            LocalDateTime.now()
        ));
    }

    public void recordPermissionDenied(
        String tenantCode,
        String targetType,
        String targetCode,
        Object before,
        Object after
    ) {
        JwtUserPrincipal principal = currentPrincipal();
        if (!Objects.equals(tenantCode, principal.tenantCode())
            || !Objects.equals(before, "用户=" + principal.username())
            || targetType == null || !java.util.Set.of("权限点", "企业管理", "科目版本").contains(targetType)
            || targetCode == null || targetCode.length() > 160
            || !targetCode.matches("[a-z][a-z0-9_]*(?::[a-z][a-z0-9_]*)+")
            || !(after instanceof String reason)
            || !java.util.Set.of("拒绝", "非可信本企业管理上下文", "非系统管理上下文", "无目标企业查看权限").contains(reason)) {
            throw new IllegalStateException("权限拒绝来源与当前身份或固定分类不一致");
        }
        TenantBusinessAuditWriter writer = requireTenantBusinessAuditWriter();
        appendOrDeferDenial(writer, () -> writer.appendPermissionDenied(tenantCode, targetType, targetCode,
            "用户=" + currentPrincipal().username(), reason, capturePlatformAuditActorIfSystem(tenantCode)));
    }

    public void recordCrossAuthorizationSuccess(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        if (intent == null) throw new IllegalArgumentException("模块13审计意图不能为空");
        TenantBusinessAuditWriter writer = requireTenantBusinessAuditWriter();
        if (intent.action() == com.fms.crossauth.CrossTenantAuthorizationService.AuditAction.EXPIRE) {
            writer.appendCrossAuthorizationExpiration(intent);
        } else {
            writer.appendCrossAuthorizationSuccess(intent);
        }
    }

    public TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
            com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        return requireTenantBusinessAuditWriter().prepareCrossAuthorizationSuccess(intent);
    }

    public TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents) {
        return requireTenantBusinessAuditWriter().prepareCrossAuthorizationSuccess(intents);
    }
    public TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives) {
        return requireTenantBusinessAuditWriter().prepareCrossAuthorizationSuccess(intents, archives);
    }
    public void recordCrossAuthorizationLifecycle(
        com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent intent) {
        if (intent == null) throw new IllegalArgumentException("模块13生命周期审计意图不能为空");
        requireTenantBusinessAuditWriter().appendCrossAuthorizationLifecycle(intent);
    }

    public void recordCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents) {
        requireTenantBusinessAuditWriter().appendCrossAuthorizationLifecycleBatch(intents);
    }

    public TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents) {
        return prepareCrossAuthorizationLifecycleBatch(intents, List.of());
    }

    public TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives) {
        return requireTenantBusinessAuditWriter().prepareCrossAuthorizationLifecycleBatch(intents, archives);
    }

    public void appendCrossAuthorizationLifecycleFailures(List<com.fms.tenant.TenantArchiveService.CrossAuthorizationFailureEvent> events) {
        requireTenantBusinessAuditWriter().appendCrossAuthorizationLifecycleFailures(events);
    }

    public void recordCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents) {
        requireTenantBusinessAuditWriter().appendCrossAuthorizationExpirations(intents);
    }

    public void recordCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        java.util.function.Consumer<List<String>> closeSource) {
        requireTenantBusinessAuditWriter().appendCrossAuthorizationExpirations(intents, closeSource);
    }

    public void recordCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives,
        java.util.function.Consumer<List<String>> closeSource) {
        requireTenantBusinessAuditWriter().appendCrossAuthorizationExpirations(intents, archives, closeSource);
    }

    public void recordCrossAuthorizationDetailDenied() {
        TenantBusinessAuditWriter writer = requireTenantBusinessAuditWriter();
        appendOrDeferDenial(writer, () -> writer.appendCrossAuthorizationDetailDenied(
            capturePlatformAuditActorIfSystem(currentPrincipalTenantCode())));
    }

    private void appendOrDeferDenial(TenantBusinessAuditWriter writer, Runnable append) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.userId() <= 0) {
            throw new IllegalStateException("权限拒绝缺少可信认证主体");
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new PendingPermissionDenial(writer.observeDenialOrigin(), authentication, principal, writer, append);
        }
        try {
            writer.requireOutsideOriginalTransaction();
            append.run();
        } catch (RuntimeException unavailable) {
            throw denialAuditUnavailable();
        }
    }

    static BusinessException denialAuditUnavailable() {
        return new BusinessException(9001, "权限拒绝审计未确认", HttpStatus.SERVICE_UNAVAILABLE);
    }

    /** 只由以上两个固定来源产生。回调不写库，交由同次请求退出业务栈后消费。 */
    static final class PendingPermissionDenial extends RuntimeException {
        private final Thread owner = Thread.currentThread();
        private final AuditTransactionCompletion origin;
        private final java.lang.ref.WeakReference<Authentication> authentication;
        private final java.lang.ref.WeakReference<JwtUserPrincipal> principal;
        private final TenantBusinessAuditWriter writer;
        private Runnable append;

        private PendingPermissionDenial(AuditTransactionCompletion origin, Authentication authentication,
            JwtUserPrincipal principal, TenantBusinessAuditWriter writer, Runnable append) {
            super("权限拒绝待原事务结束后记录");
            this.origin = origin;
            this.authentication = new java.lang.ref.WeakReference<>(authentication);
            this.principal = new java.lang.ref.WeakReference<>(principal);
            this.writer = writer;
            this.append = append;
        }

        void complete() {
            Authentication current = SecurityContextHolder.getContext().getAuthentication();
            if (Thread.currentThread() != owner || append == null || !origin.finished()
                || current == null || current != authentication.get() || !current.isAuthenticated()
                || current.getPrincipal() == null || current.getPrincipal() != principal.get()) {
                throw new IllegalStateException("安全拒绝的原事务或身份未确认");
            }
            Runnable action = append;
            append = null;
            writer.requireOutsideOriginalTransaction();
            action.run();
        }
    }

    /** 13详情只查关系本企状态历史，不开放通用审计查询权限。 */
    public List<com.fms.crossauth.CrossTenantAuthorizationService.VersionedRelationHistory> readCrossAuthorizationHistory(
            com.fms.crossauth.CrossTenantAuthorizationService.RelationHistoryProof proof) {
        var scope = new CrossRelationQuery(proof, sessions);
        var result = new ArrayList<com.fms.crossauth.CrossTenantAuthorizationService.VersionedRelationHistory>();
        for (var event : queryMapper.selectCrossRelationHistory(scope)) {
            try {
                var snapshot = CROSS_RELATION_JSON.readTree(event.afterSnapshot());
                String state = snapshot.path("status").textValue();
                if (state == null || !java.util.Set.of("ACTIVE", "EXPIRED", "REVOKED").contains(state)) continue;
                String time = Instant.parse(event.occurredAtIso()).atZone(ZoneId.of("Asia/Shanghai")).toOffsetDateTime().toString();
                String actor = event.operatorRealName() == null || event.operatorRealName().isBlank()
                    ? event.operatorUsername() : event.operatorRealName();
                String reason = "企业生命周期关闭跨企业授权".equals(event.action())
                    ? event.action() : snapshot.path("reason").textValue();
                result.add(new com.fms.crossauth.CrossTenantAuthorizationService.VersionedRelationHistory(state, time,
                    actor, reason));
            } catch (com.fasterxml.jackson.core.JsonProcessingException | java.time.DateTimeException invalid) {
                throw new TenantLifecycleFenceException("跨企业关系审计历史不可核");
            }
        }
        scope.getAuthorizationId();
        return List.copyOf(result);
    }

    /** 原关闭仅核结果及真实审计引用，不返回另一审计域的记录。 */
    public boolean confirmsCrossAuthorizationRevocation(
        com.fms.crossauth.CrossTenantAuthorizationService.RevocationAuditProof proof,
        com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        String reference = proof.expectedReference();
        return archive.confirmsRevocation(proof, eventId ->
            reference == null || reference.equals(AuditEventReference.tenant(proof.tenantCode(), eventId)));
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper CROSS_RELATION_JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    static final class CrossRelationQuery {
        private final com.fms.crossauth.CrossTenantAuthorizationService.RelationHistoryProof proof;
        private final SqlSessionTemplate sessions;

        private CrossRelationQuery(com.fms.crossauth.CrossTenantAuthorizationService.RelationHistoryProof proof,
                SqlSessionTemplate sessions) {
            this.proof = Objects.requireNonNull(proof);
            this.sessions = Objects.requireNonNull(sessions);
        }

        public String getOwnerCode() { return proof.ownerCode(sessions); }
        public String getAuthorizationId() { return Long.toString(proof.relationId(sessions)); }
        public String getAuditTable() {
            String owner = getOwnerCode();
            TenantCodeValidator.requireValid(owner);
            return owner.toLowerCase(Locale.ROOT) + "_audit_event";
        }
    }

    private PlatformIdentityAuthorizationReader.PlatformManagementActor capturePlatformAuditActorIfSystem(
        String tenantCode) {
        if (!"system".equalsIgnoreCase(tenantCode)) return null;
        if (platformIdentities == null || auditTransaction == null) {
            throw new IllegalStateException("平台拒绝审计当前身份读取器未配置");
        }
        PlatformIdentityAuthorizationReader.PlatformManagementActor actor =
            auditTransaction.execute(status -> platformIdentities.requireCurrentVoucherAuditActor());
        if (actor == null) throw new IllegalStateException("平台拒绝审计当前主体未确认");
        return actor;
    }

    private static String currentPrincipalTenantCode() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new IllegalStateException("权限拒绝审计缺少当前身份");
        }
        return principal.tenantCode();
    }

    private TenantBusinessAuditWriter requireTenantBusinessAuditWriter() {
        if (tenantBusinessAuditWriter == null) throw new IllegalStateException("企业独立审计Writer未配置");
        TenantBusinessAuditWriter writer = tenantBusinessAuditWriter.getIfAvailable();
        if (writer == null) throw new IllegalStateException("企业独立审计Writer未解析");
        return writer;
    }

    public List<AuditEvent> listCurrentTenant() {
        return listCurrentTenant(new AuditLogQuery(null, null, null, null, null, null));
    }

    public List<AuditEvent> listCurrentTenant(AuditLogQuery query) {
        return archivalService.read(() -> listCurrentTenantAuthorized(query,new AuditReadPage(null)));
    }

    private List<AuditEvent> listCurrentTenantAuthorized(AuditLogQuery query,AuditReadPage page) {
        JwtUserPrincipal principal = currentPrincipal();
        if (platform(principal)) return platformEvents(principal,queryWindow(query).criteria(),null,HomeReadAction.LIST,page);
        if (principal.isCrossTenant()) {
            if (query != null && query.ip() != null && !query.ip().isEmpty()) throw new BusinessException(90150002, "无权按IP筛选", HttpStatus.FORBIDDEN);
            return crossTenantReadAudit.withAuditLogRead(CrossTenantBusinessReadAuditService.Action.AUDIT_LOG_QUERY,
                principal.tenantCode(), () -> queryWindow(query).criteria(),
                proof -> readCrossTenant(proof, proof.getCriteria(),page));
        }
        return withHomeReadAudit(principal, HomeReadAction.LIST,
            proof -> readHomeTenant(proof, queryWindow(query).criteria(),null,page));
    }

    AuditLogView.Page page(AuditLogView.PageRequest page) {
        var principal = currentPrincipal();
        return archivalService.read(() -> {
            var result = new AuditReadPage(page);
            var events = listCurrentTenantAuthorized(page.filters(),result);
            return result.response(events,!principal.isCrossTenant(),platform(principal));
        });
    }

    java.util.Map<String,Object> detailView(String eventRef) {
        var principal = currentPrincipal();
        return AuditLogView.row(detailCurrentTenant(eventRef), true, !principal.isCrossTenant(), platform(principal));
    }

    public AuditEvent detailCurrentTenant(long eventId) {
        return archivalService.read(() -> detailCurrentTenantAuthorized(eventId));
    }

    private AuditEvent detailCurrentTenantAuthorized(long eventId) {
        JwtUserPrincipal principal = currentPrincipal();
        QueryWindow window = queryWindow(null);
        var criteria = window.criteria().forEvent(eventId);
        if (platform(principal)) return requireSingleEvent(platformEvents(principal,criteria,null,HomeReadAction.DETAIL,new AuditReadPage(null)));
        if (principal.isCrossTenant()) {
            return crossTenantReadAudit.withAuditLogRead(CrossTenantBusinessReadAuditService.Action.AUDIT_LOG_DETAIL,
                principal.tenantCode(), criteria,
                proof -> requireSingleEvent(readCrossTenant(proof, criteria)));
        }
        return withHomeReadAudit(principal, HomeReadAction.DETAIL,
            proof -> requireSingleEvent(readHomeTenant(proof, criteria)));
    }

    /** 原始事件号保留；跨域详情以服务端签发的无权能定位值选择真实来源。 */
    public AuditEvent detailCurrentTenant(String eventRef) {
        return archivalService.read(() -> detailCurrentTenantAuthorized(eventRef));
    }

    private AuditEvent detailCurrentTenantAuthorized(String eventRef) {
        AuditEventReference.Location location;
        try { location = AuditEventReference.parse(eventRef); }
        catch (IllegalArgumentException invalid) {
            throw new BusinessException(90150001, "审计日志定位值无效", HttpStatus.BAD_REQUEST);
        }
        JwtUserPrincipal principal = currentPrincipal();
        if (platform(principal)) return requireReferencedEvent(platformEvents(principal,
            queryWindow(null).criteria().forEvent(location.eventId()),location,HomeReadAction.DETAIL,new AuditReadPage(null)),eventRef);
        if (location.source() == AuditEventReference.Source.PLATFORM_BUSINESS) throw forbidden();
        if (location.source() == AuditEventReference.Source.TENANT
            && !Objects.equals(location.owner(), principal.tenantCode())
            || location.source() == AuditEventReference.Source.PUBLIC_IDENTITY && principal.isCrossTenant()) {
            throw new BusinessException(90150003, "审计日志不存在", HttpStatus.NOT_FOUND);
        }
        var criteria = queryWindow(null).criteria().forEvent(location.eventId());
        if (principal.isCrossTenant()) {
            return crossTenantReadAudit.withAuditLogRead(CrossTenantBusinessReadAuditService.Action.AUDIT_LOG_DETAIL,
                principal.tenantCode(), criteria,
                proof -> requireReferencedEvent(readCrossTenant(proof, criteria), eventRef));
        }
        return withHomeReadAudit(principal, HomeReadAction.DETAIL,
            proof -> requireReferencedEvent(readHomeTenant(proof, criteria, location), eventRef));
    }

    private static boolean platform(JwtUserPrincipal p) {
        return !p.isCrossTenant() && "system".equals(p.tenantCode()) && "system".equals(p.homeTenantCode());
    }

    private List<AuditEvent> platformEvents(JwtUserPrincipal principal, TenantAuditEventQueryMapper.Criteria criteria,
        AuditEventReference.Location requested, HomeReadAction action,AuditReadPage page) {
        var completion = new AuditTransactionCompletion();
        var result = transactions.execute(auditTransaction,status -> {
            completion.observe();
            try (var tx = transactions.requireCurrent()) {
                tx.assertBound(sessions.getConnection());
                var actor = platformIdentities.requireCurrentAuditActor(false);
                var proof = new PlatformReadProof(tx,sessions,actor,principal);
                List<PlatformAuditLogReads.Owner> owners = List.of();
                if (requested == null || requested.source() == AuditEventReference.Source.TENANT) {
                    String ownerCode = requested == null ? null : requested.owner();
                    owners = platformReads.owners(proof,directories,ownerCode,false);
                    for (var owner : owners) {
                        if (owner.retired()) {
                            lifecycleFence.lockExistingCodeForShare(owner.code());
                            platformReads.requireRetired(proof,owner);
                            continue;
                        }
                        var fence = lifecycleFence.lockForShare(owner.code());
                        if (fence == null || fence.tenantId() != owner.id())
                            throw new BusinessException(90150005,"审计企业稳定身份不可核",HttpStatus.SERVICE_UNAVAILABLE);
                    }
                    if (!owners.equals(platformReads.owners(proof,directories,ownerCode,true)))
                        throw new BusinessException(90150005,"审计目录在读取期间变化",HttpStatus.SERVICE_UNAVAILABLE);
                }
                for (boolean identity : List.of(true,false)) {
                    var domain = identity ? AuditEventReference.Source.PUBLIC_IDENTITY : AuditEventReference.Source.PLATFORM_BUSINESS;
                    if (requested != null && requested.source() != domain) continue;
                    page.archived(archivalService.platform(proof,identity,criteria));
                    page.online(criteria,c -> platformReads.online(proof,identity,c),
                        rows -> rows.stream().filter(criteria::matches).toList());
                }
                var mapper = sessions.getMapper(TenantAuditEventQueryMapper.class);
                for (var owner : owners) {
                    var enterprise = new QueryProof(owner.code(),owner.id(),null,principal,tx,sessions,proof);
                    addEnterpriseSources(page,enterprise,criteria,mapper,true);
                }
                var visible = page.collect().stream().map(e -> "07".equals(e.moduleCode())
                    ? e.withSnapshots("{\"restricted\":true}","{\"restricted\":true}") : e).toList();
                if (action == HomeReadAction.DETAIL) AuditLogView.requireSnapshots(requireSingleEvent(visible));
                platformReads.append(proof,action == HomeReadAction.DETAIL);
                return visible;
            }
        });
        completion.requireCommitted();
        return result;
    }

    /** 平台审计列表和详情的同连接、同会话证明。 */
    public static final class PlatformReadProof {
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final PlatformIdentityAuthorizationReader.PlatformManagementActor actor;
        private final JwtUserPrincipal principal;
        private final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        private PlatformReadProof(PrimaryTransactionContexts.CurrentTransaction binding, SqlSessionTemplate sessions,
            PlatformIdentityAuthorizationReader.PlatformManagementActor actor,JwtUserPrincipal principal) {
            this.binding=binding;
            this.sessions=sessions;
            this.actor=actor;
            this.principal=principal;
            requireCurrent();
        }

        public void requireCurrent() {
            binding.assertBound(sessions.getConnection());
            if (!platform(principal) || authentication == null || !authentication.isAuthenticated()
                || authentication != SecurityContextHolder.getContext().getAuthentication() || authentication.getPrincipal() != principal
                || !Objects.equals(principal.userId(),actor.userId())) throw new IllegalStateException("平台审计授权已失效");
        }

        void requireConnection(java.sql.Connection connection) { binding.assertBound(connection); }

        PlatformIdentityAuthorizationReader.PlatformManagementActor actor() { requireCurrent(); return actor; }

        public AuditEvent project(long id,boolean identity,Integer schema,String kind,Long userId,String username,
            String display,String ip,String module,String action,String type,String code,String summary,String before,
            String after,String time,Long archiveBatch) {
            requireCurrent();
            if (!identity && !Integer.valueOf(1).equals(schema) && !Integer.valueOf(0).equals(schema))
                throw new BusinessException(90150005,"平台事件版本不可解释",HttpStatus.SERVICE_UNAVAILABLE);
            var instant = Instant.parse(time);
            if (id <= 0 || !instant.toString().equals(time)) throw new IllegalStateException("平台事件身份或时刻不可核");
            return new AuditEvent(id,null,action,type,code,before,after,display == null || display.isBlank() ? username : display,
                false,null,instant.atZone(ZoneId.systemDefault()).toLocalDateTime(),module,summary,time,
                identity ? AuditEventReference.publicIdentity(id) : AuditEventReference.platformBusiness(id),schema)
                .withReadFacts(new AuditEvent.ReadFacts(kind,userId,username,null,ip,archiveBatch == null ? null : archiveBatch.toString()));
        }
    }

    private AuditEvent requireReferencedEvent(List<AuditEvent> events, String eventRef) {
        var matching = events.stream().filter(event -> eventRef.equals(event.eventRef())).toList();
        if (matching.isEmpty()) throw new BusinessException(90150003, "审计日志不存在", HttpStatus.NOT_FOUND);
        if (matching.size() != 1) throw new TenantLifecycleFenceException("审计事件来源身份不唯一");
        AuditLogView.requireSnapshots(matching.get(0));
        return matching.get(0);
    }
    private <T> T withHomeReadAudit(JwtUserPrincipal principal, HomeReadAction action, Function<QueryProof, T> read) {
        if (transactions == null || sessions == null) throw new IllegalStateException("本人审计读取缺少原主事务证明");
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("本人审计读取会话不可用");
        }
        var completion = new AuditTransactionCompletion();
        T response = transactions.execute(auditTransaction, status -> {
            completion.observe();
            var completed = new java.util.concurrent.atomic.AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !completed.get()) throw new IllegalStateException("本人读取审计尚未完成");
                }
            });
            try (var binding = transactions.requireCurrent()) {
                binding.assertBound(sessions.getConnection());
                VerifiedHome home = verifiedHomeProof(principal, binding, "audit:view");
                T result = read.apply(home.proof());
                HomeReadProof proof = new HomeReadProof(home, action, currentPeerAddress(), binding, sessions);
                try {
                    var mapper = sessions.getMapper(TenantAuditEventQueryMapper.class);
                    long eventId = requirePositiveLong(mapper.allocateHomeReadId(proof));
                    TenantAuditEventRow row = proof.bindRow(eventId);
                    if (!List.of(1).equals(mapper.lockHomeReadIdentity(proof))) {
                        throw new TenantLifecycleFenceException("本人读取审计锁锚不可用");
                    }
                    proof.confirmLock();
                    if (mapper.appendHomeRead(proof, row) != 1) {
                        throw new TenantLifecycleFenceException("本人读取审计未写入唯一一行");
                    }
                    proof.requireActive();
                    completed.set(true);
                    return result;
                } finally {
                    proof.close();
                }
            }
        });
        completion.requireCommitted();
        return response;
    }

    private AuditEvent requireSingleEvent(List<AuditEvent> events) {
        if (events == null || events.isEmpty()) {
            throw new BusinessException(4502, "审计日志不存在", HttpStatus.NOT_FOUND);
        }
        if (events.size() != 1) throw new TenantLifecycleFenceException("审计事件编号在当前查询域不唯一");
        return events.get(0);
    }

    public VoucherFileResponse exportCurrentTenant(AuditLogQuery query) {
        return archivalService.read(() -> exportCurrentTenantAuthorized(query));
    }

    private VoucherFileResponse exportCurrentTenantAuthorized(AuditLogQuery query) {
        JwtUserPrincipal principal = currentPrincipal();
        if (principal.isCrossTenant()) throw forbidden();
        if (transactions == null || sessions == null) throw new IllegalStateException("审计导出缺少原主事务证明");
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("审计导出会话不可用");
        }
        var completion = new AuditTransactionCompletion();
        VoucherFileResponse response = transactions.execute(auditTransaction, status -> {
            completion.observe();
            var completed = new java.util.concurrent.atomic.AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !completed.get()) throw new IllegalStateException("审计导出事件尚未完成");
                }
            });
            try (var binding = transactions.requireCurrent()) {
                binding.assertBound(sessions.getConnection());
                VerifiedHome home = verifiedHomeProof(principal, binding, "audit:export", "audit:view");
                List<AuditEvent> events = readHomeTenant(home.proof(), queryWindow(query).criteria());
                List<List<String>> rows = new ArrayList<>();
                rows.add(List.of("操作时间","操作人","模块","操作类型","操作对象","变更摘要","IP","来源企业","变更前","变更后"));
                for (AuditEvent event : events) {
                    rows.add(java.util.stream.Stream.of(event.occurredAtIso(),event.operator(),AuditLogView.moduleName(event.moduleCode()),
                        AuditLogView.actionName(event.action()),event.targetCode(),event.changeSummary(),
                        event.readFacts() == null ? null : event.readFacts().ip(),event.sourceTenantCode(),
                        event.beforeSnapshot(),event.afterSnapshot()).map(v -> v == null ? "" : v).toList());
                }
                String workbook = VoucherXlsxSupport.toBase64Workbook(rows);
                ExportProof exportProof = new ExportProof(home, events.size(), currentPeerAddress(), binding, sessions);
                try {
                    var mapper = sessions.getMapper(TenantAuditEventQueryMapper.class);
                    long eventId = requirePositiveLong(mapper.allocateExportId(exportProof));
                    exportProof.bindEventId(eventId);
                    TenantAuditEventRow event = new TenantAuditEventRow(eventId, exportProof.tenantCode,
                        exportProof.tenantName, "USER", exportProof.operatorUserId, exportProof.operatorUsername,
                        exportProof.operatorRealName, exportProof.clientIp, "audit_log", "导出审计日志",
                        "审计日志", "audit-logs", exportProof.changeSummary(),
                        "{\"exportedCount\":" + exportProof.exportedCount + "}",
                        "{\"result\":\"success\",\"format\":\"xlsx\"}", 0, null,
                        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
                    if (!List.of(1).equals(mapper.lockExportIdentity(exportProof))) {
                        throw new TenantLifecycleFenceException("审计导出锁锚不可用");
                    }
                    exportProof.confirmLock();
                    if (mapper.appendExport(exportProof, event) != 1) {
                        throw new TenantLifecycleFenceException("审计导出成功事件未写入唯一一行");
                    }
                    exportProof.requireActive();
                    completed.set(true);
                } finally {
                    exportProof.close();
                }
                return new VoucherFileResponse(
                    "audit-logs-" + principal.tenantCode() + ".xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", workbook);
            }
        });
        completion.requireCommitted();
        return response;
    }

    private List<AuditEvent> readHomeTenant(QueryProof proof, TenantAuditEventQueryMapper.Criteria criteria) {
        return readHomeTenant(proof,criteria,null,new AuditReadPage(null));
    }

    private List<AuditEvent> readHomeTenant(QueryProof proof,TenantAuditEventQueryMapper.Criteria criteria,
        AuditEventReference.Location location) {
        return readHomeTenant(proof,criteria,location,new AuditReadPage(null));
    }

    private List<AuditEvent> readHomeTenant(QueryProof proof,TenantAuditEventQueryMapper.Criteria criteria,
        AuditEventReference.Location location,AuditReadPage page) {
        var mapper = sessions.getMapper(TenantAuditEventQueryMapper.class);
        if (location == null || location.source() == AuditEventReference.Source.PUBLIC_IDENTITY) {
            page.archived(archivalService.homeIdentity(proof,criteria));
            page.online(criteria,c -> mapper.selectHomeIdentityLogin(proof,c).stream().map(row ->
                row.toAuditEvent(proof).withReference(AuditEventReference.publicIdentity(row.eventId()))).toList(),Function.identity());
            page.online(criteria,c -> mapper.selectHomeIdentityLogout(proof,c).stream().map(row ->
                row.toAuditEvent(proof).withReference(AuditEventReference.publicIdentity(row.eventId()))).toList(),Function.identity());
        }
        if (location == null || location.source() == AuditEventReference.Source.TENANT)
            addEnterpriseSources(page,proof,criteria,mapper,false);
        return page.collect();
    }

    private void addEnterpriseSources(AuditReadPage page,QueryProof proof,TenantAuditEventQueryMapper.Criteria criteria,
        TenantAuditEventQueryMapper mapper,boolean platform) {
        Function<List<AuditEvent>,List<AuditEvent>> project = platform ? Function.identity() : rows -> projectVoucherEvents(rows,false);
        page.archived(project.apply(archivalService.findArchived(proof,criteria,mapper).stream()
            .map(e -> tenantLocated(e,proof.getTenantCode())).toList()));
        page.online(criteria,c -> mapper.selectHome(proof,c).stream().map(TenantAuditEventQueryMapper.EventRow::toAuditEvent)
            .map(e -> tenantLocated(e,proof.getTenantCode())).toList(),project);
    }

    private List<AuditEvent> readCrossTenant(CrossTenantBusinessReadAuditService.Proof proof,TenantAuditEventQueryMapper.Criteria criteria) {
        return readCrossTenant(proof,criteria,new AuditReadPage(null));
    }

    private List<AuditEvent> readCrossTenant(CrossTenantBusinessReadAuditService.Proof proof,TenantAuditEventQueryMapper.Criteria criteria,
        AuditReadPage page) {
        var mapper = sessions.getMapper(TenantAuditEventQueryMapper.class);
        Function<List<AuditEvent>,List<AuditEvent>> project = rows -> projectVoucherEvents(CrossTenantAuditProjection.requireKnownSources(rows),true);
        page.archived(project.apply(archivalService.findArchivedCross(proof,criteria,mapper).stream()
            .map(e -> tenantLocated(e,proof.getAuditTenantCode())).toList()));
        page.online(criteria,c -> mapper.selectCross(proof,c).stream().map(TenantAuditEventQueryMapper.EventRow::toAuditEvent)
            .map(e -> tenantLocated(e,proof.getAuditTenantCode())).toList(),project);
        return page.collect();
    }

    private static AuditEvent tenantLocated(AuditEvent event, String tenantCode) {
        if (event == null || !Objects.equals(tenantCode, event.tenantCode())) {
            throw new IllegalStateException("审计事件与可信企业不一致");
        }
        return event.withReference(AuditEventReference.tenant(tenantCode, event.eventId()));
    }
    private List<AuditEvent> projectVoucherEvents(List<AuditEvent> events, boolean crossTenant) {
        if (voucherAuditProjection == null) {
            if (events.stream().anyMatch(event -> "07".equals(event.moduleCode()))) {
                throw new IllegalStateException("凭证审计字段投影未装配");
            }
            return events;
        }
        return voucherAuditProjection.project(events, crossTenant);
    }

    private VerifiedHome verifiedHomeProof(JwtUserPrincipal principal,
        PrimaryTransactionContexts.CurrentTransaction binding, String... actionPermissions) {
        if (principal.isCrossTenant() || principal.tenantCode() == null
            || !principal.tenantCode().equals(principal.homeTenantCode())) {
            throw forbidden();
        }
        if (actionPermissions == null || actionPermissions.length == 0) {
            throw new IllegalArgumentException("本人审计动作权限不能为空");
        }
        String tenantCode = principal.tenantCode();
        TenantCodeValidator.requireValid(tenantCode);
        TenantLifecycleFenceState state = lifecycleFence.lockForShare(tenantCode);
        TenantDirectoryRow directory = directories.findDirectory(tenantCode);
        if (state == null || state.status() != TenantStatus.enabled || state.tenantId() <= 0
            || !tenantCode.equals(state.tenantCode()) || directory == null
            || directory.getId() == null || state.tenantId() != directory.getId()
            || !tenantCode.equals(directory.getTenantCode())
            || !TenantStatus.enabled.name().equals(directory.getStatus())) {
            throw new TenantLifecycleFenceException("本人企业目录与生命周期事实不可用");
        }
        TenantUserFactsRow actor = userFacts.requireCurrentHomeUserFacts();
        var roles = currentPermissions.readCurrentHomePermissions();
        if (!Objects.equals(actor.getUserId(), principal.userId()) || !Objects.equals(actor.getUsername(), principal.username())
            || !tenantCode.equals(roles.homeTenantCode()) || !Objects.equals(roles.userId(), actor.getUserId())) {
            throw forbidden();
        }
        Long restrictedUserId = null;
        for (String actionPermission : actionPermissions) {
            var grant = roles.forAction(actionPermission).orElseThrow(this::forbidden);
            if (grant.dataScope() == com.fms.role.DataScope.SELF) restrictedUserId = principal.userId();
            else if (grant.dataScope() != com.fms.role.DataScope.ALL) throw forbidden();
        }
        return new VerifiedHome(new QueryProof(tenantCode, state.tenantId(), restrictedUserId, principal, binding, sessions), directory, actor);
    }

    private static String currentPeerAddress() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new TenantLifecycleFenceException("审计导出缺少可信HTTP连接来源");
        }
        return attributes.getRequest().getRemoteAddr();
    }

    private static long requirePositiveLong(BigInteger value) {
        if (value == null || value.signum() <= 0 || value.bitLength() > 63) {
            throw new TenantLifecycleFenceException("审计导出事件键不可用");
        }
        return value.longValueExact();
    }

    private static QueryWindow queryWindow(AuditLogQuery requested) {
        LocalDateTime now = LocalDateTime.now();
        AuditLogQuery query = requested == null ? new AuditLogQuery(null, null, null, null, null, null) : requested;
        LocalDateTime from = query.from() == null ? now.minusDays(30) : query.from();
        LocalDateTime to = query.to() == null ? now : query.to();
        if (to.isBefore(from)) {
            throw new BusinessException(4501, "审计查询结束时间不得早于开始时间", HttpStatus.BAD_REQUEST);
        }
        LocalDateTime cutoff = now.minusMonths(6);
        return new QueryWindow(new TenantAuditEventQueryMapper.Criteria(
            utcBoundary(query.fromInstant() == null ? from.atZone(ZoneId.systemDefault()).toInstant() : query.fromInstant(), true),
            utcBoundary(query.toInstant() == null ? to.atZone(ZoneId.systemDefault()).toInstant() : query.toInstant(), false),
            utcBoundary(cutoff.atZone(ZoneId.systemDefault()).toInstant(), true),
            TenantAuditEventQueryMapper.ArchivePart.ALL, text(query.operator()), text(query.module()),
            text(query.action()), text(query.keyword()), null, query.userId(), query.ip() == null ? "" : query.ip()));
    }

    private static String utcBoundary(Instant instant, boolean roundUp) {
        Instant wholeSecond = instant.truncatedTo(ChronoUnit.SECONDS);
        if (roundUp && instant.getNano() != 0) wholeSecond = wholeSecond.plusSeconds(1);
        return wholeSecond.toString();
    }

    private static String text(String value) { return value == null || value.isBlank() ? "" : value; }

    private JwtUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        return principal;
    }

    private BusinessException forbidden() {
        return new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
    }

    private String snapshot(Object value) { return value == null ? "" : value.toString(); }

    private String currentOperator() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null) return "system";
        String operator = authentication.getPrincipal() instanceof JwtUserPrincipal principal
            ? principal.username() : authentication.getName();
        return operator.length() <= 128 ? operator : operator.substring(0, 128);
    }

    private CrossTenantAuditContext currentCrossTenantContext(String targetTenantCode) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            return new CrossTenantAuditContext(false, null);
        }
        if (principal.isCrossTenant()) return new CrossTenantAuditContext(true, principal.homeTenantCode());
        if (!targetTenantCode.equals(principal.tenantCode())) {
            return new CrossTenantAuditContext(true, principal.tenantCode());
        }
        return new CrossTenantAuditContext(false, null);
    }

    private record QueryWindow(TenantAuditEventQueryMapper.Criteria criteria) { }

    private record VerifiedHome(QueryProof proof, TenantDirectoryRow directory, TenantUserFactsRow actor) { }

    private enum HomeReadAction {
        LIST("QUERY", "event_list", "本人企业审计日志查询"),
        DETAIL("DETAIL", "event_detail", "本人企业审计日志详情查看");

        private final String actionType, targetCode, summary;
        HomeReadAction(String actionType, String targetCode, String summary) {
            this.actionType = actionType;
            this.targetCode = targetCode;
            this.summary = summary;
        }
    }

    static final class HomeReadProof {
        private final VerifiedHome home;
        private final HomeReadAction action;
        private final String clientIp;
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final Thread owner = Thread.currentThread();
        private boolean active = true, allocated, lockClaimed, locked, appended;
        private TenantAuditEventRow row;

        private HomeReadProof(VerifiedHome home, HomeReadAction action, String clientIp,
            PrimaryTransactionContexts.CurrentTransaction binding, SqlSessionTemplate sessions) {
            this.home = Objects.requireNonNull(home);
            this.action = Objects.requireNonNull(action);
            this.clientIp = Objects.requireNonNull(clientIp);
            this.binding = Objects.requireNonNull(binding);
            this.sessions = Objects.requireNonNull(sessions);
            requireActive();
        }

        HomeReadProof claimAllocation() {
            requireActive();
            if (allocated) throw new IllegalStateException("本人读取审计编号已分配");
            allocated = true;
            return this;
        }

        TenantAuditEventRow bindRow(long eventId) {
            requireActive();
            if (!allocated || row != null || eventId <= 0) throw new IllegalStateException("本人读取审计编号无效");
            row = new TenantAuditEventRow(eventId, home.proof().getTenantCode(), home.directory().getTenantName(),
                "USER", home.actor().getUserId(), home.actor().getUsername(), home.actor().getRealName(), clientIp,
                "audit_log", action.actionType, "audit_log", action.targetCode, action.summary, "{}",
                "{\"scope\":\"HOME\",\"rangeType\":\"" + action.name() + "\",\"result\":\"success\"}",
                0, null, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            return row;
        }

        HomeReadProof claimLock() {
            requireActive();
            if (row == null || lockClaimed) throw new IllegalStateException("本人读取审计锁顺序无效");
            lockClaimed = true;
            return this;
        }

        void confirmLock() {
            requireActive();
            if (!lockClaimed || locked) throw new IllegalStateException("本人读取审计锁状态无效");
            locked = true;
        }

        HomeReadProof claimAppend(TenantAuditEventRow supplied) {
            requireActive();
            if (!locked || appended || supplied == null || supplied != row) {
                throw new IllegalStateException("本人读取审计事实不一致");
            }
            appended = true;
            return this;
        }

        public String getAuditTable() { requireActive(); return home.proof().getAuditTable(); }
        public String getAuditIdentityGuardTable() {
            requireActive();
            return home.proof().getTenantCode().toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }
        private void requireActive() {
            if (!active || owner != Thread.currentThread()) throw new TenantLifecycleFenceException("本人读取审计证明已失效");
            binding.assertBound(sessions.getConnection());
        }
        private void close() { active = false; }
    }

    public static final class QueryProof {
        private final PlatformReadProof platformRead;
        private final long tenantId;
        private final Long restrictedUserId;
        private final String tenantCode;
        private final JwtUserPrincipal principal;
        private final Authentication authentication;
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final Thread owner = Thread.currentThread();

        private QueryProof(String tenantCode, long tenantId, Long restrictedUserId, JwtUserPrincipal principal,
            PrimaryTransactionContexts.CurrentTransaction binding, SqlSessionTemplate sessions) {
            this(tenantCode,tenantId,restrictedUserId,principal,binding,sessions,null);
        }

        private QueryProof(String tenantCode,long tenantId,Long restrictedUserId,JwtUserPrincipal principal,
            PrimaryTransactionContexts.CurrentTransaction binding,SqlSessionTemplate sessions,PlatformReadProof platformRead) {
            this.platformRead = platformRead;
            TenantCodeValidator.requireValid(tenantCode);
            this.tenantCode = tenantCode;
            this.tenantId = tenantId;
            this.restrictedUserId = restrictedUserId;
            this.principal = Objects.requireNonNull(principal);
            this.authentication = SecurityContextHolder.getContext().getAuthentication();
            this.binding = Objects.requireNonNull(binding);
            this.sessions = Objects.requireNonNull(sessions);
            requireBound();
        }

        public String getTenantCode() { requireBound(); return tenantCode; }
        public long getTenantId() { requireBound(); return tenantId; }
        public Long getRestrictedUserId() { requireBound(); return restrictedUserId; }
        public AuditEvent projectIdentity(long id, String actor, String action, String type, Long userId,
            byte[] username, Long subjectId, byte[] subjectName, String before, String after, String summary,
            String time, String ip, long batch) {
            requireBound();
            var event = "AUTH_LOGOUT".equals(action)
                ? new TenantAuditEventQueryMapper.IdentityLogoutRow(id,userId,username,subjectId,subjectName,
                    getTenantCodeBytes(),before,after,summary,time,ip).toAuditEvent(this)
                : new TenantAuditEventQueryMapper.IdentityLoginRow(id,actor,action,type,userId,username,subjectId,subjectName,
                    getTenantCodeBytes(),before,after,summary,time,ip).toAuditEvent(this);
            var facts = event.readFacts();
            return event.withReadFacts(new AuditEvent.ReadFacts(facts.actorKind(),facts.userId(),facts.username(),null,
                facts.ip(),Long.toString(batch))).withReference(AuditEventReference.publicIdentity(id));
        }

        public byte[] getTenantCodeBytes() {
            requireBound();
            return tenantCode.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }

        public String getAuditTable() {
            requireBound();
            TenantCodeValidator.requireValid(tenantCode);
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_event";
        }

        private void requireBound() {
            if (platformRead != null) {
                platformRead.requireCurrent();
                return;
            }
            if (owner != Thread.currentThread() || authentication == null || !authentication.isAuthenticated()
                || SecurityContextHolder.getContext().getAuthentication() != authentication
                || authentication.getPrincipal() != principal || principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())) {
                throw new TenantLifecycleFenceException("本人审计查询证明已失效");
            }
            binding.assertBound(sessions.getConnection());
        }
    }

    static final class ExportProof {
        private final String tenantCode;
        private final String tenantName;
        private final Long operatorUserId;
        private final String operatorUsername;
        private final String operatorRealName;
        private final String clientIp;
        private final int exportedCount;
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final Thread owner = Thread.currentThread();
        private boolean active = true;
        private boolean allocationClaimed;
        private boolean appendClaimed;
        private boolean lockClaimed;
        private boolean locked;
        private Long eventId;

        private ExportProof(VerifiedHome home, int exportedCount, String clientIp,
            PrimaryTransactionContexts.CurrentTransaction binding, SqlSessionTemplate sessions) {
            Objects.requireNonNull(home);
            if (exportedCount < 0) throw new IllegalArgumentException("导出记录数无效");
            this.tenantCode = home.proof().getTenantCode();
            this.tenantName = Objects.requireNonNull(home.directory().getTenantName());
            this.operatorUserId = Objects.requireNonNull(home.actor().getUserId());
            this.operatorUsername = Objects.requireNonNull(home.actor().getUsername());
            this.operatorRealName = Objects.requireNonNull(home.actor().getRealName());
            this.clientIp = Objects.requireNonNull(clientIp);
            this.exportedCount = exportedCount;
            this.binding = Objects.requireNonNull(binding);
            this.sessions = Objects.requireNonNull(sessions);
            TenantCodeValidator.requireValid(tenantCode);
            requireActive();
        }

        ExportProof claimAllocation() {
            requireActive();
            if (allocationClaimed) throw new IllegalStateException("导出审计事件键只能分配一次");
            allocationClaimed = true;
            return this;
        }

        void bindEventId(long value) {
            requireActive();
            if (!allocationClaimed || eventId != null || value <= 0) {
                throw new IllegalStateException("导出审计事件键绑定无效");
            }
            eventId = value;
        }

        ExportProof claimLock() {
            requireActive();
            if (eventId == null || lockClaimed) throw new IllegalStateException("导出审计锁顺序无效");
            lockClaimed = true;
            return this;
        }

        void confirmLock() {
            requireActive();
            if (!lockClaimed || locked) throw new IllegalStateException("导出审计锁状态无效");
            locked = true;
        }

        ExportProof claimAppend(TenantAuditEventRow row) {
            requireActive();
            if (!locked || appendClaimed || eventId == null || row == null || !Objects.equals(eventId, row.eventId())
                || !Objects.equals(tenantCode, row.tenantCode())
                || !Objects.equals(tenantName, row.tenantName()) || !"USER".equals(row.actorKind())
                || !Objects.equals(operatorUserId, row.operatorUserId())
                || !Objects.equals(operatorUsername, row.operatorUsername())
                || !Objects.equals(operatorRealName, row.operatorRealName())
                || !Objects.equals(clientIp, row.clientIp()) || !"audit_log".equals(row.moduleCode())
                || !"导出审计日志".equals(row.actionType()) || !"审计日志".equals(row.targetType())
                || !"audit-logs".equals(row.targetCode())
                || !changeSummary().equals(row.changeSummary())
                || !("{\"exportedCount\":" + exportedCount + "}").equals(row.beforeSnapshot())
                || !"{\"result\":\"success\",\"format\":\"xlsx\"}".equals(row.afterSnapshot())
                || !Integer.valueOf(0).equals(row.crossTenant()) || row.sourceTenantCode() != null) {
                throw new IllegalArgumentException("审计导出事件与固定导出证明不一致");
            }
            appendClaimed = true;
            return this;
        }

        public String getTenantCode() { requireActive(); return tenantCode; }
        public String getAuditTable() {
            requireActive();
            TenantCodeValidator.requireValid(tenantCode);
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_event";
        }
        public String getAuditIdentityGuardTable() {
            requireActive();
            return tenantCode.toLowerCase(Locale.ROOT) + "_audit_identity_guard";
        }
        String changeSummary() { return "筛选结果=" + exportedCount + "条；Excel 导出成功"; }
        void close() { active = false; }

        private void requireActive() {
            if (!active || Thread.currentThread() != owner) {
                throw new TenantLifecycleFenceException("审计导出追加证明已失效");
            }
            binding.assertBound(sessions.getConnection());
        }
    }

    private record CrossTenantAuditContext(boolean crossTenant, String sourceTenantCode) { }
}
