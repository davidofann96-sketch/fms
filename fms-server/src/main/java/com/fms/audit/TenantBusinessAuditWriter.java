package com.fms.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.asset.AssetCategoryStatusReceipts;
import com.fms.asset.AssetLabelOperationReceipts;
import com.fms.external.ExternalSystemOperationReceipts;
import com.fms.voucher.VoucherSelectedExportReceipts;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantTableRouteService;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.IntConsumer;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.Authentication;

/** 普通企业home业务写入的同事务审计生产者。 */
@Service
public final class TenantBusinessAuditWriter {
    private static final ObjectMapper FAILURE_JSON = new ObjectMapper();
    private static final String ASSET_SAVE_SUCCESS_ACTION = "资产入账";
    private static final String ASSET_SAVE_FAILURE_ACTION = "资产保存自动生成凭证失败";
    private final TenantBusinessAuditSubjectService subjects;
    private final TenantBusinessAuditMapper mapper;
    private final TenantTableRouteService routes;
    private final DataSource primaryDataSource;
    private final TransactionTemplate failureTransaction;
    private com.fms.tenant.TenantTransactionWriteLock lifecycleWriteLock;
    private final TenantSystemTaskAuditWriter systemTaskAuditWriter;
    private final com.fms.tenant.PlatformIdentityLoginAuditWriter platformIdentityAuditWriter;
    private final SqlSessionTemplate sessions;

    public TenantBusinessAuditWriter(TenantBusinessAuditSubjectService subjects,
        TenantBusinessAuditMapper mapper, TenantTableRouteService routes,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource) {
        this(subjects, mapper, routes, transactionManager, primaryDataSource, null, null);
    }

    public TenantBusinessAuditWriter(TenantBusinessAuditSubjectService subjects,
        TenantBusinessAuditMapper mapper, TenantTableRouteService routes,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource,
        TenantSystemTaskAuditWriter systemTaskAuditWriter) {
        this(subjects, mapper, routes, transactionManager, primaryDataSource, systemTaskAuditWriter, null);
    }

    public TenantBusinessAuditWriter(TenantBusinessAuditSubjectService subjects,
        TenantBusinessAuditMapper mapper, TenantTableRouteService routes,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource,
        TenantSystemTaskAuditWriter systemTaskAuditWriter,
        com.fms.tenant.PlatformIdentityLoginAuditWriter platformIdentityAuditWriter) {
        this(subjects, mapper, routes, transactionManager, primaryDataSource, systemTaskAuditWriter,
            platformIdentityAuditWriter, null);
    }

    @Autowired
    public TenantBusinessAuditWriter(TenantBusinessAuditSubjectService subjects,
        TenantBusinessAuditMapper mapper, TenantTableRouteService routes,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource,
        TenantSystemTaskAuditWriter systemTaskAuditWriter,
        com.fms.tenant.PlatformIdentityLoginAuditWriter platformIdentityAuditWriter, SqlSessionTemplate sessions) {
        this.subjects = Objects.requireNonNull(subjects);
        this.mapper = Objects.requireNonNull(mapper);
        this.routes = Objects.requireNonNull(routes);
        this.primaryDataSource = Objects.requireNonNull(primaryDataSource);
        this.systemTaskAuditWriter = systemTaskAuditWriter;
        this.platformIdentityAuditWriter = platformIdentityAuditWriter;
        this.sessions = sessions;
        this.failureTransaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.failureTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        this.failureTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.failureTransaction.setReadOnly(false);
    }

    @Autowired
    void setLifecycleWriteLock(com.fms.tenant.TenantTransactionWriteLock lock) {
        this.lifecycleWriteLock = Objects.requireNonNull(lock);
    }

    /** 在原业务主事务中分配一次事件键并冻结可信主体及动作身份。 */
    public Context begin(TenantTableRouteService.BusinessAuditAppendScope scope, ActionFacts facts) {
        return begin(scope, facts, false);
    }

    Context beginAssetSaveAutoPosting(TenantTableRouteService.BusinessAuditAppendScope scope, long assetId) {
        Objects.requireNonNull(scope, "固定资产保存自动制证审计追加能力不能为空");
        if (assetId <= 0) {
            scope.close();
            throw new IllegalArgumentException("固定资产审计目标ID无效");
        }
        return begin(scope, new ActionFacts("11", ASSET_SAVE_SUCCESS_ACTION, "固定资产",
            Long.toString(assetId), ASSET_SAVE_SUCCESS_ACTION), true);
    }

    private Context begin(TenantTableRouteService.BusinessAuditAppendScope scope, ActionFacts facts,
        boolean assetSaveAutoPosting) {
        Objects.requireNonNull(scope, "普通企业审计追加能力不能为空");
        if (!hasPrimaryWriteTransaction()) {
            scope.close();
            throw new IllegalStateException("普通企业审计必须绑定活动可写主事务");
        }
        long originThreadId = Thread.currentThread().getId();
        CompletionMarker completion = new CompletionMarker(originThreadId);
        AtomicReference<Context> prepared = new AtomicReference<>();
        try {
            registerSuccessAudit(() -> {
                Context context = prepared.get();
                if (context == null) throw sanitize("普通企业审计上下文未准备完成");
                context.requireSuccessAuditBeforeCommit();
            }, status -> {
                try { completion.record(status); }
                finally { scope.close(); }
            });
            Objects.requireNonNull(facts, "普通企业审计动作事实不能为空");
            TenantBusinessAuditSubjectService.HomeIdentityFacts subject = subjects.capture(scope);
            scope.requireAuditSession(sessions);
            TenantBusinessAuditMapper currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
            BigInteger allocated = withSql(scope, () -> currentMapper.allocateId(scope));
            long eventId = requirePositiveLong(allocated);
            String occurredAtIso = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
            Context context = new Context(scope, currentMapper, sessions, facts, subject, eventId, occurredAtIso, completion,
                originThreadId, assetSaveAutoPosting);
            prepared.set(context);
            return context;
        } catch (RuntimeException | Error failed) {
            scope.close();
            if (failed instanceof Error error) throw error;
            throw sanitize("普通企业审计上下文准备失败");
        }
    }

    long appendAssetSaveAutoPostingFailure(FailureIntent intent) {
        Objects.requireNonNull(intent, "资产保存自动制证失败审计意图不能为空");
        if (!intent.assetSaveAutoPosting) throw sanitize("失败审计意图不是资产保存自动制证用途");
        return appendFailureAfterRollback(intent);
    }

    /** 用户／角色管理成功审计沿原管理动作scope，只能追加一条固定类型事件。 */
    public ManagementContext beginManagement(TenantTableRouteService.ManagementAuditAppendScope scope,
        ManagementActionFacts facts) {
        return beginManagement(scope, facts, null);
    }

    public ManagementContext beginRecoveryRequest(TenantTableRouteService.ManagementAuditAppendScope scope,
        com.fms.user.UserService.PasswordRecoveryRequestAuditSource source) {
        Objects.requireNonNull(source, "密码恢复申请来源不能为空");
        return beginManagement(scope, source.facts(), new ManagementAuditSource(source::claim, source.occurredAtIso()));
    }

    public ManagementContext beginUserWrite(TenantTableRouteService.ManagementAuditAppendScope scope,
        com.fms.user.UserService.UserWriteAuditSource source) {
        Objects.requireNonNull(source, "用户写入审计来源不能为空");
        return beginManagement(scope, source.facts(), new ManagementAuditSource(source::claim, null));
    }

    public ManagementContext beginRoleWrite(TenantTableRouteService.ManagementAuditAppendScope scope,
        com.fms.role.RoleService.RoleWriteAuditSource source) {
        Objects.requireNonNull(source, "角色写入审计来源不能为空");
        return beginManagement(scope, source.facts(), new ManagementAuditSource(source::claim, null));
    }

    private ManagementContext beginManagement(TenantTableRouteService.ManagementAuditAppendScope scope,
        ManagementActionFacts facts, ManagementAuditSource source) {
        Objects.requireNonNull(scope, "身份管理审计追加能力不能为空");
        if (!hasPrimaryWriteTransaction()) {
            scope.close();
            throw new IllegalStateException("身份管理审计必须绑定活动可写主事务");
        }
        long originThreadId = Thread.currentThread().getId();
        CompletionMarker completion = new CompletionMarker(originThreadId);
        AtomicReference<ManagementContext> prepared = new AtomicReference<>();
        try {
            registerSuccessAudit(() -> {
                ManagementContext context = prepared.get();
                if (context == null) throw sanitize("身份管理审计上下文未准备完成");
                context.requireSuccessAuditBeforeCommit();
            }, status -> {
                try { completion.record(status); }
                finally { scope.close(); }
            });
            Objects.requireNonNull(facts, "身份管理审计事实不能为空");
            scope.checkCurrentAction();
            facts.requireScope(scope);
            TenantBusinessAuditSubjectService.ManagementIdentityFacts subject = subjects.capture(scope);
            TenantBusinessAuditMapper managementMapper = managementAuditMapper(scope);
            BigInteger allocated = withSql(scope, () -> managementMapper.allocateManagementId(scope));
            long eventId = requirePositiveLong(allocated);
            String occurredAtIso = source == null || source.occurredAtIso == null
                ? Instant.now().truncatedTo(ChronoUnit.SECONDS).toString() : source.occurredAtIso;
            ManagementContext context = new ManagementContext(scope, managementMapper, sessions, facts, subject,
                eventId, occurredAtIso, completion, originThreadId, source);
            prepared.set(context);
            return context;
        } catch (RuntimeException | Error failed) {
            scope.close();
            if (failed instanceof Error error) throw error;
            throw sanitize("身份管理审计上下文准备失败");
        }
    }

    private TenantBusinessAuditMapper managementAuditMapper(
        TenantTableRouteService.ManagementAuditAppendScope scope) {
        scope.requireAuditSession(sessions);
        return sessions.getMapper(TenantBusinessAuditMapper.class);
    }

    /** 企业创建中的报表审计先封存原事实，在创建业务收尾后同事务追加。 */
    public long appendReportTemplateInitializationSuccess(
        TenantTableRouteService.ReportInitializationScope scope,
        TenantTableRouteService.ReportInitializationAuditFacts facts
    ) {
        Objects.requireNonNull(scope, "报表初始化审计追加能力不能为空");
        if (!hasPrimaryWriteTransaction()) {
            scope.close();
            throw sanitize("报表初始化审计必须绑定活动可写主事务");
        }
        AtomicInteger completion = new AtomicInteger(0);
        try {
            registerSuccessAudit(() -> {
                if (completion.get() != 1) throw sanitize("报表初始化事务提交前必须完成成功审计");
            }, status -> {
                try { completion.set(status == TransactionSynchronization.STATUS_COMMITTED ? 2 : 3); }
                finally { scope.close(); }
            });
            Objects.requireNonNull(facts, "报表初始化审计事实不能为空");
            scope.checkCurrentAction();
            scope.beginAudit(facts);
            var reportMapper = reportInitializationMapper(scope);
            BigInteger allocated = withSql(scope, () -> reportMapper.allocateReportInitializationId(scope));
            long eventId = requirePositiveLong(allocated);
            var actor = scope.getActor();
            TenantAuditEventRow row = new TenantAuditEventRow(eventId, scope.getTenantCode(), scope.getTenantName(),
                "PLATFORM_USER", actor.userId(), actor.username(), actor.realName(), actor.clientIp(), "10",
                facts.actionType(), "报表模板", facts.targetTemplateCode(), facts.changeSummary(),
                facts.beforeState(), facts.afterState(), 0, null, Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            var context = scope.provisioningContext();
            scope.freezePreparedAudit(context);
            context.addPreparedReportAudit(new PreparedReportInitializationAudit(this, scope, row, completion));
            return eventId;
        } catch (RuntimeException | Error failed) {
            scope.close();
            completion.set(3);
            if (failed instanceof Error error) throw error;
            throw sanitize("报表初始化成功审计追加失败");
        }
    }

    /** 仅承接本次企业创建事务中已读回的单个报表初始化事件。 */
    public static final class PreparedReportInitializationAudit {
        private final TenantBusinessAuditWriter owner;
        private final TenantTableRouteService.ReportInitializationScope scope;
        private final TenantAuditEventRow row;
        private final AtomicInteger completion;
        private boolean registered;
        private boolean identityLocked;

        private PreparedReportInitializationAudit(TenantBusinessAuditWriter owner,
            TenantTableRouteService.ReportInitializationScope scope, TenantAuditEventRow row, AtomicInteger completion) {
            this.owner = owner;
            this.scope = scope;
            this.row = row;
            this.completion = completion;
        }

        public void registerFor(com.fms.tenant.TenantService.ProvisioningContext context) {
            scope.requireProvisioningContext(context);
            scope.requireAuditPrepared();
            if (registered || completion.get() != 0) throw sanitize("报表初始化审计重复登记");
            registered = true;
        }

        public void lockIdentityFor(com.fms.tenant.TenantService.ProvisioningContext context) {
            scope.requireProvisioningContext(context);
            scope.requireAuditPrepared();
            if (!registered || identityLocked || completion.get() != 0) throw sanitize("报表初始化审计锁状态无效");
            var mapper = owner.reportInitializationMapper(scope);
            requireIdentityGuard(withSql(scope, () -> mapper.lockReportInitializationIdentity(scope)));
            scope.confirmAuditIdentityLock();
            identityLocked = true;
        }

        public void appendFor(com.fms.tenant.TenantService.ProvisioningContext context) {
            scope.requireProvisioningContext(context);
            scope.requireAuditPrepared();
            if (!registered || !identityLocked || completion.get() != 0) throw sanitize("报表初始化审计收尾状态无效");
            var mapper = owner.reportInitializationMapper(scope);
            if (withSql(scope, () -> mapper.appendReportInitializationSuccess(scope, row)) != 1) {
                throw sanitize("报表初始化成功审计追加行数不符");
            }
            context.assertBound(owner.sessions.getConnection());
            scope.requireAuditRecorded();
            if (!completion.compareAndSet(0, 1)) throw sanitize("报表初始化审计提交标记无效");
        }
    }

    private TenantBusinessAuditMapper reportInitializationMapper(TenantTableRouteService.ReportInitializationScope scope) {
        var context = scope.provisioningContext();
        if (sessions == null || sessions.getExecutorType() != ExecutorType.SIMPLE) throw sanitize("报表初始化审计会话不可用");
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw sanitize("报表初始化审计会话不可用");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        return sessions.getMapper(TenantBusinessAuditMapper.class);
    }

    /** 模块13原关系、分配、切换及生命周期子事件与既有父事务同提交。 */
    public long appendCrossAuthorizationSuccess(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        Objects.requireNonNull(intent, "模块13审计意图不能为空");
        if (!hasPrimaryWriteTransaction()) throw sanitize("模块13审计必须绑定活动可写主事务");
        return appendCrossAuthorization(() -> routes.currentCrossAuthorizationAuditAppend(intent));
    }

    /** 真实13来源已完成变更时冻结事件与ID；源历史仍须在审计锚前写入。 */
    public PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
            com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        return prepareCrossAuthorizationSuccess(List.of(intent));
    }

    public PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
            List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents) {
        return prepareCrossAuthorizationSuccess(intents, List.of());
    }

    public PreparedCrossAuthorizationBatch prepareCrossAuthorizationSuccess(
            List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
            List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives) {
        if (!hasPrimaryWriteTransaction() || intents.isEmpty() || intents.stream().anyMatch(i -> i.expirationInvocation() != null)) {
            throw sanitize("模块13审计准备缺少原业务事务");
        }
        List<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>> acquisitions = new ArrayList<>();
        for (var intent : List.copyOf(intents)) acquisitions.add(() -> routes.currentCrossAuthorizationAuditAppend(intent));
        return prepareCrossAuthorizationBatch(acquisitions, List.copyOf(archives));
    }
    public long appendCrossAuthorizationLifecycle(
        com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent intent) {
        Objects.requireNonNull(intent, "模块13生命周期审计意图不能为空");
        if (!hasPrimaryWriteTransaction()) throw sanitize("模块13生命周期审计必须绑定活动可写主事务");
        return appendCrossAuthorization(() -> routes.currentCrossAuthorizationLifecycleAuditAppend(intent));
    }

    public List<Long> appendCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents) {
        var prepared = prepareCrossAuthorizationLifecycleBatch(intents);
        prepared.lockIdentities();
        return prepared.appendAll();
    }

    public PreparedCrossAuthorizationBatch prepareCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents) {
        return prepareCrossAuthorizationLifecycleBatch(intents, List.of());
    }

    public PreparedCrossAuthorizationBatch prepareCrossAuthorizationLifecycleBatch(
        List<com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives) {
        if (!hasPrimaryWriteTransaction()) throw sanitize("模块13审计必须绑定活动可写主事务");
        List<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>> acquisitions = new ArrayList<>();
        for (var intent : List.copyOf(Objects.requireNonNull(intents))) {
            acquisitions.add(() -> routes.currentCrossAuthorizationLifecycleAuditAppend(intent));
        }
        return prepareCrossAuthorizationBatch(acquisitions, List.copyOf(archives));
    }

    public void appendCrossAuthorizationLifecycleFailures(List<com.fms.tenant.TenantArchiveService.CrossAuthorizationFailureEvent> events) {
        requireOutsideOriginalTransaction();
        var frozen = List.copyOf(events);
        var ownersByRelation = new java.util.HashMap<Long, java.util.Set<Long>>();
        for (var event : frozen) {
            if (!ownersByRelation.computeIfAbsent(event.authorizationId(), ignored -> new java.util.HashSet<>()).add(event.ownerId())) {
                throw sanitize("模块13生命周期失败双边事件重复");
            }
        }
        if (ownersByRelation.isEmpty() || ownersByRelation.values().stream().anyMatch(owners -> owners.size() != 2)) {
            throw sanitize("模块13生命周期失败双边事件不完整");
        }
        var completion = new AuditTransactionCompletion();
        failureTransaction.executeWithoutResult(ignored -> {
            completion.observe();
            var acquisitions = new ArrayList<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>>();
            for (var event : frozen) {
                acquisitions.add(() -> routes.currentCrossAuthorizationLifecycleFailureAppend(event));
            }
            appendCrossAuthorizationBatch(acquisitions);
        });
        completion.requireCommitted();
    }

    private long appendCrossAuthorization(Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope> acquire) {
        return appendCrossAuthorizationBatch(List.of(acquire)).getFirst();
    }

    private List<Long> appendCrossAuthorizationBatch(
        List<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>> acquisitions) {
        var prepared = prepareCrossAuthorizationBatch(acquisitions);
        prepared.lockIdentities();
        return prepared.appendAll();
    }

    private PreparedCrossAuthorizationBatch prepareCrossAuthorizationBatch(
        List<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>> acquisitions) {
        return prepareCrossAuthorizationBatch(acquisitions, List.of());
    }

    private PreparedCrossAuthorizationBatch prepareCrossAuthorizationBatch(
        List<Supplier<TenantTableRouteService.CrossAuthorizationAuditAppendScope>> acquisitions,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives) {
        if (!archives.isEmpty() && archives.size() != acquisitions.size()) throw sanitize("模块13审计归档范围不完整");
        AtomicInteger completion = new AtomicInteger(0);
        List<TenantTableRouteService.CrossAuthorizationAuditAppendScope> acquired = new ArrayList<>();
        try {
            registerSuccessAudit(() -> {
                if (completion.get() != 1) throw sanitize("模块13关系事务提交前必须完成审计追加");
            }, status -> acquired.forEach(TenantTableRouteService.CrossAuthorizationAuditAppendScope::close));
            List<PreparedCrossAudit> prepared = new ArrayList<>();
            var domains = new TreeMap<Long, TenantTableRouteService.CrossAuthorizationAuditAppendScope>();
            // 主体、目录和全部来源事实先就绪，取得首个审计锚后不再反取这些业务锁。
            for (var acquire : acquisitions) {
                var scope = Objects.requireNonNull(acquire.get());
                acquired.add(scope);
                scope.requireAuditSession(sessions);
                Long tenantId = scope.getTenantId();
                if (tenantId == null || tenantId <= 0) throw sanitize("模块13审计域身份无效");
                var previous = domains.putIfAbsent(tenantId, scope);
                if (previous != null && !previous.getTenantCode().equals(scope.getTenantCode())) {
                    throw sanitize("模块13审计域身份与编码不一致");
                }
                var subject = subjects.capture(scope);
                var currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
                long eventId = requirePositiveLong(withSql(scope, () -> currentMapper.allocateCrossAuthorizationId(scope)));
                String occurredAt = scope.getOccurredAtIso();
                if (occurredAt == null) occurredAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
                var row = new TenantAuditEventRow(eventId, subject.tenantCode(), subject.tenantName(),
                    subject.actorKind(), subject.operatorUserId(), subject.operatorUsername(), subject.operatorRealName(),
                    subject.clientIp(), "13", scope.getActionType(), "跨企业授权", scope.getTargetCode(),
                    scope.getChangeSummary(), scope.getBeforeSnapshot(), scope.getAfterSnapshot(),
                    scope.getCrossTenant(), scope.getSourceTenantCode(), occurredAt);
                var archive = archives.isEmpty() ? null : archives.get(prepared.size());
                Long originalEventId = null;
                if (!scope.usesNewRelationId()) {
                    originalEventId = archive == null ? findCrossAuthorizationEvent(currentMapper, scope, row)
                        : archive.previewReference(scope, row,
                            cursor -> withSql(scope, () -> currentMapper.findCrossAuthorizationSourceCandidates(scope, cursor)));
                }
                prepared.add(new PreparedCrossAudit(scope, row, originalEventId, archive));
            }
            return new PreparedCrossAuthorizationBatch(List.copyOf(prepared), acquired, completion);
        } catch (RuntimeException | Error failed) {
            completion.set(2);
            acquired.forEach(TenantTableRouteService.CrossAuthorizationAuditAppendScope::close);
            if (failed instanceof Error error) throw error;
            throw sanitize("模块13成功审计追加失败");
        }
    }

    private static Long findCrossAuthorizationEvent(TenantBusinessAuditMapper mapper,
        TenantTableRouteService.CrossAuthorizationAuditAppendScope scope, TenantAuditEventRow row) {
        var source = scope.sourceForComparison();
        if (source == null) return null;
        return TenantAuditSourceComparison.findReusableEvent(row, source,
            cursor -> withSql(scope, () -> mapper.findArchivedCrossAuthorizationSources(scope, cursor)),
            cursor -> withSql(scope, () -> mapper.findCrossAuthorizationSourceCandidates(scope, cursor)));
    }

    private record PreparedCrossAudit(TenantTableRouteService.CrossAuthorizationAuditAppendScope scope,
        TenantAuditEventRow row, Long originalEventId,
        com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
        long eventId() { return originalEventId == null ? row.eventId() : originalEventId; }
    }

    public record LifecycleAssignmentOrigin(long actorUserId, String occurredAt, String eventReference) { }

    /** 原生命周期事务使用的固定企业审计批次；先全序锁企业域，再由父动作完成平台域锁定。 */
    public final class PreparedCrossAuthorizationBatch {
        private final List<PreparedCrossAudit> prepared;
        private final List<TenantTableRouteService.CrossAuthorizationAuditAppendScope> acquired;
        private final AtomicInteger completion;
        private final Thread owner = Thread.currentThread();
        private final List<PreparedCrossAudit> lockOrder;
        private int nextLock;
        private int phase;

        private PreparedCrossAuthorizationBatch(List<PreparedCrossAudit> prepared,
            List<TenantTableRouteService.CrossAuthorizationAuditAppendScope> acquired, AtomicInteger completion) {
            this.prepared = prepared;
            this.acquired = acquired;
            this.completion = completion;
            var ordered = new ArrayList<>(prepared);
            ordered.sort(java.util.Comparator.comparing(event -> event.scope().getTenantId()));
            this.lockOrder = List.copyOf(ordered);
        }

        /** 单个已冻结企业事件的canonical定位值；仍须同事务完成原审计追加。 */
        public String singleEventReference() {
            requirePhase(0);
            if (prepared.size() != 1) throw sanitize("模块13审计事件引用来源不唯一");
            return eventReference(0);
        }

        public LifecycleAssignmentOrigin lifecycleAssignmentOrigin(int index, String tenantCode, long authorizationId) {
            requirePhase(0);
            var event = prepared.get(index);
            var row = event.row();
            if (!"LIFECYCLE_ASSIGNMENT_CLEAR".equals(event.scope().getActionKind())
                || !tenantCode.equals(row.tenantCode()) || !Long.toString(authorizationId).equals(row.targetCode())
                || !"PLATFORM_USER".equals(row.actorKind()) || row.operatorUserId() == null || row.operatorUserId() <= 0) {
                throw sanitize("模块13生命周期分配历史缺少真实审计来源");
            }
            return new LifecycleAssignmentOrigin(row.operatorUserId(), row.occurredAtIso(), eventReference(index));
        }

        public String eventReference(int index) {
            requirePhase(0);
            var event = prepared.get(index);
            long eventId = event.eventId();
            String reference = AuditEventReference.tenant(event.row().tenantCode(), eventId);
            var location = AuditEventReference.parse(reference);
            if (location.source() != AuditEventReference.Source.TENANT
                || !location.owner().equals(event.row().tenantCode()) || location.eventId() != eventId
                || reference.getBytes(java.nio.charset.StandardCharsets.US_ASCII).length > 128) {
                throw sanitize("模块13审计事件引用不可核");
            }
            return reference;
        }
        public void lockIdentities() {
            requirePhase(0);
            while (nextTenantId() != null) lockNextIdentity();
            finishIdentityLocks();
        }

        public Long nextTenantId() {
            requirePhase(0);
            return nextLock < lockOrder.size() ? lockOrder.get(nextLock).scope().getTenantId() : null;
        }

        public String nextTenantCode() {
            requirePhase(0);
            return nextLock < lockOrder.size() ? lockOrder.get(nextLock).scope().getTenantCode() : null;
        }

        public void lockNextIdentity() {
            requirePhase(0);
            try {
                if (nextLock >= lockOrder.size()) throw sanitize("模块13审计域已全部锁定");
                var scope = lockOrder.get(nextLock).scope();
                scope.requireAuditSession(sessions);
                var currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
                scope.confirmIdentityLock(withSql(scope, () -> currentMapper.lockCrossAuthorizationIdentity(scope)));
                nextLock++;
            } catch (RuntimeException | Error failed) {
                fail();
                throw failed;
            }
        }

        public void finishIdentityLocks() {
            requirePhase(0);
            if (nextLock != lockOrder.size()) throw sanitize("模块13审计域尚未全部锁定");
            phase = 1;
        }

        public List<Long> appendAll() {
            requirePhase(1);
            try {
                List<Long> eventIds = new ArrayList<>();
                for (var event : prepared) {
                    var scope = event.scope();
                    scope.requireAuditSession(sessions);
                    var currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
                    Long originalEventId = event.archive() == null ? findCrossAuthorizationEvent(currentMapper, scope, event.row())
                        : event.archive().reusable(scope, event.row(),
                            cursor -> withSql(scope, () -> currentMapper.findCrossAuthorizationSourceCandidates(scope, cursor)));
                    if (scope.usesNewRelationId() && originalEventId != null) {
                        throw sanitize("新建跨企业授权已存在同源审计");
                    }
                    if (!Objects.equals(event.originalEventId(), originalEventId)) {
                        throw sanitize("模块13审计引用已变化，原事务不得提交");
                    }
                    if (originalEventId == null
                        && withSql(scope, () -> currentMapper.appendCrossAuthorizationSuccess(scope, event.row())) != 1) {
                        throw sanitize("模块13成功审计追加行数不符");
                    }
                    eventIds.add(event.eventId());
                }
                if (!completion.compareAndSet(0, 1)) throw sanitize("模块13成功审计提交标记无效");
                phase = 2;
                return List.copyOf(eventIds);
            } catch (RuntimeException | Error failed) {
                fail();
                throw failed;
            }
        }

        private void requirePhase(int expected) {
            if (Thread.currentThread() != owner || phase != expected || completion.get() != 0
                || !hasPrimaryWriteTransaction()) throw sanitize("模块13审计批次已失效或阶段无效");
        }
        private void fail() {
            phase = 3;
            completion.set(2);
            acquired.forEach(TenantTableRouteService.CrossAuthorizationAuditAppendScope::close);
        }
    }

    public long appendCrossAuthorizationExpiration(
        com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent intent) {
        if (systemTaskAuditWriter == null) throw sanitize("模块13到期审计生产者未配置");
        return systemTaskAuditWriter.appendCrossAuthorizationExpiration(intent);
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents) {
        if (systemTaskAuditWriter == null) throw sanitize("模块13到期审计生产者未配置");
        return systemTaskAuditWriter.appendCrossAuthorizationExpirations(intents);
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        java.util.function.Consumer<List<String>> closeSource) {
        if (systemTaskAuditWriter == null) throw sanitize("模块13到期审计生产者未配置");
        return systemTaskAuditWriter.appendCrossAuthorizationExpirations(intents, closeSource);
    }

    public List<Long> appendCrossAuthorizationExpirations(
        List<com.fms.crossauth.CrossTenantAuthorizationService.AuditIntent> intents,
        List<com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive> archives,
        java.util.function.Consumer<List<String>> closeSource) {
        if (systemTaskAuditWriter == null) throw sanitize("模块13到期审计生产者未配置");
        return systemTaskAuditWriter.appendCrossAuthorizationExpirations(intents, archives, closeSource);
    }

    /** 五处原拒绝调用统一走一次RC独立事务；拒绝事实不转回旧repository。 */
    public long appendPermissionDenied(String ownerTenantCode, String targetType, String targetCode,
        Object before, Object after,
        com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor) {
        String moduleCode = switch (targetType == null ? "" : targetType) {
            case "权限点" -> "02";
            case "企业管理" -> "01";
            case "科目版本" -> "04";
            default -> throw sanitize("权限拒绝审计来源未列入固定映射");
        };
        String beforeText = requireDeniedText(before, "权限拒绝审计前态");
        String afterText = requireDeniedText(after, "权限拒绝审计原因");
        JwtUserPrincipal principal = currentJwtPrincipal();
        if (!Objects.equals("用户=" + principal.username(), beforeText)) {
            throw sanitize("权限拒绝审计操作者与当前身份不一致");
        }
        ObjectNode beforeState = FAILURE_JSON.createObjectNode().put("operatorUsername", principal.username())
            .put("permission", requireDeniedTargetCode(targetCode));
        ObjectNode afterState = FAILURE_JSON.createObjectNode().put("result", afterText);
        return appendPermissionDenied(ownerTenantCode, targetType, targetCode, beforeText, afterText,
            beforeState.toString(), afterState.toString(), moduleCode, false, platformActor);
    }

    public long appendCrossAuthorizationDetailDenied(
        com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor) {
        JwtUserPrincipal principal = currentJwtPrincipal();
        ObjectNode before = FAILURE_JSON.createObjectNode().put("operation", "详情查看");
        ObjectNode after = FAILURE_JSON.createObjectNode().put("result", "无操作权限");
        return appendPermissionDenied(principal.tenantCode(), "跨企业授权", "cross:manage/cross:assign",
            "详情查看", "无操作权限", before.toString(), after.toString(), "13", true, platformActor);
    }

    private long appendPermissionDenied(String ownerTenantCode, String targetType, String targetCode,
        String before, String after, String beforeState, String afterState, String moduleCode,
        boolean crossAuthorizationDetail,
        com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor platformActor) {
        if (targetCode == null || targetCode.isBlank() || targetCode.length() > 160) {
            throw sanitize("权限拒绝审计目标无效");
        }
        requireOutsideOriginalTransaction();
        var completion = new AuditTransactionCompletion();
        Long eventId;
        try {
            eventId = failureTransaction.execute(status -> {
                completion.observe();
                if (!hasPrimaryWriteTransaction()
                    || !(TransactionSynchronizationManager.getResource(primaryDataSource)
                        instanceof org.springframework.jdbc.datasource.ConnectionHolder)) {
                    throw sanitize("权限拒绝审计未取得可写RC主事务");
                }
                if (platformActor != null) {
                    if (!"system".equalsIgnoreCase(ownerTenantCode) || platformIdentityAuditWriter == null) {
                        throw sanitize("平台拒绝审计公共Writer未配置");
                    }
                    return platformIdentityAuditWriter.appendPermissionDeniedInCurrentTransaction(platformActor,
                        moduleCode, targetType, targetCode, after, beforeState, afterState);
                }
                if ("system".equalsIgnoreCase(ownerTenantCode)) {
                    throw sanitize("无可信平台profile时不得生成公共权限拒绝事件");
                }
                TenantTableRouteService.CrossAuthorizationAuditAppendScope scope = crossAuthorizationDetail
                    ? routes.currentCrossAuthorizationDetailDeniedAuditAppend(before, after, beforeState, afterState)
                    : routes.currentPermissionDeniedAuditAppend(ownerTenantCode, targetType, targetCode,
                        before, after, beforeState, afterState, moduleCode);
                try {
                    TenantBusinessAuditSubjectService.CrossAuthorizationIdentityFacts subject = subjects.capture(scope);
                    scope.requireAuditSession(sessions);
                    var currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
                    BigInteger allocated = withSql(scope, () -> currentMapper.allocateCrossAuthorizationId(scope));
                    long checkedId = requirePositiveLong(allocated);
                    TenantAuditEventRow row = new TenantAuditEventRow(checkedId, subject.tenantCode(),
                        subject.tenantName(), subject.actorKind(), subject.operatorUserId(), subject.operatorUsername(),
                        subject.operatorRealName(), subject.clientIp(), moduleCode, "权限拒绝", targetType, targetCode,
                        after, beforeState, afterState, scope.getCrossTenant(), scope.getSourceTenantCode(),
                        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
                    scope.confirmIdentityLock(withSql(scope, () -> currentMapper.lockCrossAuthorizationIdentity(scope)));
                    if (withSql(scope, () -> currentMapper.appendCrossAuthorizationSuccess(scope, row)) != 1) {
                        throw sanitize("权限拒绝审计追加行数不符");
                    }
                    return checkedId;
                } finally {
                    scope.close();
                }
            });
        } catch (RuntimeException failed) {
            throw sanitize("权限拒绝审计未确认");
        }
        completion.requireCommitted();
        if (eventId == null || eventId <= 0) throw sanitize("权限拒绝审计未确认");
        return eventId;
    }

    private static JwtUserPrincipal currentJwtPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)
            || principal.username() == null || principal.username().isBlank() || principal.userId() <= 0) {
            throw sanitize("权限拒绝审计缺少当前认证主体");
        }
        return principal;
    }

    private static String requireDeniedText(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 1024
            || !StandardCharsets.UTF_8.newEncoder().canEncode(text)) throw sanitize(field + "无效");
        return text;
    }

    private static String requireDeniedTargetCode(String value) {
        if (value == null || value.isBlank() || value.length() > 160
            || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw sanitize("权限拒绝审计权限码无效");
        return value;
    }

    /** 原动作事务回滚且主资源解绑后启动独立审计事务；仅允许NOT_SUPPORTED留下的空同步壳。 */
    public long appendFailureAfterRollback(FailureIntent intent) {
        Objects.requireNonNull(intent, "普通企业失败审计意图不能为空");
        requireOutsideOriginalTransaction();
        intent.markRolledBackReady();
        try {
            var completion = new AuditTransactionCompletion();
            Long eventId = failureTransaction.execute(status -> {
                completion.observe();
                if (!TransactionSynchronizationManager.isActualTransactionActive()
                    || !TransactionSynchronizationManager.isSynchronizationActive()
                    || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                    || !TransactionSynchronizationManager.hasResource(primaryDataSource)) {
                    throw sanitize("回滚后失败审计未取得可写主事务");
                }
                TenantTableRouteService.FailureAuditAppendScope scope =
                    routes.currentHomeAuditFailureAppend(intent);
                try {
                    subjects.recheck(scope);
                    if (!Objects.equals(intent.tenantId, scope.getTenantId())
                        || !Objects.equals(intent.tenantCode, scope.getTenantCode())) {
                        throw sanitize("回滚后失败审计企业身份已变化");
                    }
                    scope.requireAuditSession(sessions);
                    var currentMapper = sessions.getMapper(TenantBusinessAuditMapper.class);
                    requireIdentityGuard(withSql(scope, () -> currentMapper.lockFailureIdentity(scope)));
                    int count = withSql(scope, () -> currentMapper.appendFailure(scope, intent.row));
                    if (count != 1) throw sanitize("回滚后失败审计追加行数不符；结果未确认");
                    return intent.row.eventId();
                } catch (RuntimeException failed) {
                    throw sanitize("回滚后失败审计追加失败；结果未确认");
                } finally {
                    scope.close();
                }
            });
            completion.requireCommitted();
            if (eventId == null) throw sanitize("回滚后失败审计未确认");
            return eventId;
        } catch (RuntimeException failed) {
            throw sanitize("回滚后失败审计未确认");
        }
    }

    void requireOutsideOriginalTransaction() {
        if (TransactionSynchronizationManager.isActualTransactionActive()
            || (TransactionSynchronizationManager.isSynchronizationActive()
                && !TransactionSynchronizationManager.getSynchronizations().isEmpty())
            || TransactionSynchronizationManager.hasResource(primaryDataSource)) {
            throw sanitize("失败审计只能在原事务回滚且主连接资源释放后启动");
        }
        if (lifecycleWriteLock == null) throw sanitize("缺少企业生命周期写锁状态");
        lifecycleWriteLock.requireCurrentThreadReleased();
    }

    AuditTransactionCompletion observeDenialOrigin() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
            || !(TransactionSynchronizationManager.getResource(primaryDataSource) instanceof ConnectionHolder)) {
            throw sanitize("安全拒绝缺少原主事务");
        }
        var completion = new AuditTransactionCompletion();
        completion.observe();
        return completion;
    }

    private static long requirePositiveLong(BigInteger allocated) {
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) {
            throw new IllegalStateException("普通企业审计编号不是正长整型");
        }
        return allocated.longValueExact();
    }

    private static boolean hasPrimaryWriteTransaction() {
        return TransactionSynchronizationManager.isActualTransactionActive()
            && TransactionSynchronizationManager.isSynchronizationActive()
            && !TransactionSynchronizationManager.isCurrentTransactionReadOnly();
    }

    private void registerSuccessAudit(Runnable requireCompletedAppend, IntConsumer finish) {
        var synchronization = new TransactionSynchronization() {
            private final Thread owner = Thread.currentThread();
            private ConnectionHolder holder;
            private Connection connection;
            private Connection physicalConnection;
            private Authentication authentication;
            private JwtUserPrincipal principal;
            private boolean valid;

            private void bind() {
                if (!(TransactionSynchronizationManager.getResource(primaryDataSource) instanceof ConnectionHolder resource)) {
                    throw sanitize("成功审计缺少原主连接");
                }
                holder = resource;
                connection = holder.getConnection();
                physicalConnection = requirePhysicalTransaction(connection);
                authentication = SecurityContextHolder.getContext().getAuthentication();
                if (authentication == null || !authentication.isAuthenticated()
                    || !(authentication.getPrincipal() instanceof JwtUserPrincipal original)) {
                    throw sanitize("成功审计缺少原认证主体");
                }
                principal = original;
                valid = true;
            }

            @Override public void suspend() { valid = false; }

            @Override public void beforeCommit(boolean readOnly) {
                if (!valid || readOnly || Thread.currentThread() != owner || !hasPrimaryWriteTransaction()
                    || TransactionSynchronizationManager.getResource(primaryDataSource) != holder
                    || holder.getConnection() != connection) {
                    throw sanitize("成功审计原主事务绑定已失效");
                }
                if (SecurityContextHolder.getContext().getAuthentication() != authentication
                    || !authentication.isAuthenticated() || authentication.getPrincipal() != principal) {
                    throw sanitize("成功审计原认证主体已失效");
                }
                if (requirePhysicalTransaction(connection) != physicalConnection) {
                    throw sanitize("成功审计原物理连接已变化");
                }
                requireCompletedAppend.run();
            }

            @Override public void afterCompletion(int status) {
                valid = false;
                finish.accept(status);
            }
        };
        // 先登记，使绑定失败即使被来源捕获，原事务也不能提交。
        TransactionSynchronizationManager.registerSynchronization(synchronization);
        synchronization.bind();
    }

    private static Connection requirePhysicalTransaction(Connection connection) {
        try {
            if (connection != null && !connection.isClosed()) {
                Connection physical = DataSourceUtils.getTargetConnection(connection);
                if (physical != null && !physical.isClosed() && !physical.getAutoCommit()
                    && physical.getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED) {
                    return physical;
                }
            }
        } catch (SQLException unavailable) {
            throw sanitize("成功审计无法核实原物理事务");
        }
        throw sanitize("成功审计缺少可用的原 READ_COMMITTED 物理事务");
    }

    private static void requireIdentityGuard(List<Integer> rows) {
        if (!List.of(1).equals(rows)) throw sanitize("审计身份锁锚缺失或结构事实不一致");
    }

    private static <T> T withSql(TenantTableRouteService.BusinessAuditAppendScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        return completeSql(scope::afterSql, operation);
    }

    private static <T> T withSql(TenantTableRouteService.ReportInitializationScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        return completeSql(scope::afterSql, operation);
    }

    private static <T> T withSql(TenantTableRouteService.FailureAuditAppendScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        return completeSql(scope::afterSql, operation);
    }

    private static <T> T withSql(TenantTableRouteService.ManagementAuditAppendScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        return completeSql(scope::afterSql, operation);
    }

    private static <T> T withSql(TenantTableRouteService.CrossAuthorizationAuditAppendScope scope,
        Supplier<T> operation) {
        scope.beforeSql();
        return completeSql(scope::afterSql, operation);
    }

    private static <T> T completeSql(Runnable afterSql, Supplier<T> operation) {
        Throwable primaryFailure = null;
        try {
            return operation.get();
        } catch (RuntimeException | Error failed) {
            primaryFailure = failed;
            throw failed;
        } finally {
            try {
                afterSql.run();
            } catch (RuntimeException | Error afterFailure) {
                if (primaryFailure == null) throw afterFailure;
                primaryFailure.addSuppressed(afterFailure);
            }
        }
    }

    private static IllegalStateException sanitize(String message) { return new IllegalStateException(message); }

    private static String requireText(String value, int maxCharacters, String field) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)
            || value.codePointCount(0, value.length()) > maxCharacters) {
            throw new IllegalArgumentException("普通企业审计" + field + "无效");
        }
        return value;
    }

    /** 由B/C按动作白名单提供；不接受请求DTO、整对象或任意映射。 */
    public record ActionFacts(String moduleCode, String actionType, String targetType,
        String targetCode, String changeSummary) {
        public ActionFacts {
            requireText(moduleCode, 64, "模块编码");
            requireText(actionType, 32, "动作编码");
            requireText(targetType, 64, "对象类型");
            requireText(targetCode, 160, "对象编码");
            requireText(changeSummary, 1024, "操作摘要");
        }

        @Override public String toString() { return "普通企业审计动作事实（目标及摘要不回显）"; }
    }

    /** 用户与角色管理只允许正式映射中的封闭成功事实；不能由任意JSON或请求对象构造。 */
    public sealed interface ManagementActionFacts permits UserCreateFacts, UserUpdateFacts,
        UserStatusChangeFacts, UserDeleteFacts, UserPasswordResetFacts, UserPasswordRecoveryRequestFacts,
        TenantAdminPasswordResetFacts, UserExportFacts, RoleCreateFacts, RoleUpdateFacts, RoleDeleteFacts {
        String actionType();
        String targetType();
        String targetCode();
        String changeSummary();
        String beforeSnapshot();
        String afterSnapshot();
        void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope);
        default String moduleCode() { return "user_permission"; }
    }

    public record UserExportFacts(java.util.UUID fileRef, String format, int rowCount, boolean download)
            implements ManagementActionFacts {
        public UserExportFacts {
            if (fileRef == null || !("CSV".equals(format) || "XLSX".equals(format)) || rowCount <= 0) {
                throw new IllegalArgumentException("用户导出审计事实不完整");
            }
        }

        @Override public String actionType() { return download ? "USER_EXPORT_DOWNLOAD" : "USER_EXPORT_PUBLISH"; }
        @Override public String targetType() { return "USER_EXPORT"; }
        @Override public String targetCode() { return fileRef.toString(); }
        @Override public String changeSummary() { return download ? "下载用户列表" : "生成用户列表导出文件"; }
        @Override public String beforeSnapshot() { return "{}"; }
        @Override public String afterSnapshot() {
            return "{\"format\":\"" + format + "\",\"rowCount\":" + rowCount + "}";
        }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "EXPORT");
        }
        @Override public String toString() { return "UserExportFacts"; }
    }

    public enum UserChangedField {
        REAL_NAME("realName"), PHONE("phone"), EMAIL("email"), ROLE_CODES("roleCodes");
        private final String jsonName;
        UserChangedField(String jsonName) { this.jsonName = jsonName; }
    }

    /** 不含联系方式原值或权限缓存；角色绑定原列表的顺序、重复及NULL保留。 */
    public record ManagedUserState(long userId, String username, String realName, List<String> roleCodes,
        boolean enabled, boolean deleted, boolean forceChangePassword, boolean phonePresent, boolean emailPresent) {
        public ManagedUserState {
            requirePositiveId(userId, "用户ID");
            requireManagementText(username, "用户名");
            requireManagementNullableText(realName, "姓名");
            roleCodes = copyNullableTextList(roleCodes, "角色编码");
        }
        @Override public String toString() { return "ManagedUserState[用户事实不回显]"; }
    }

    /** 权限列表只保留数据库原列表值；不把它展开成任何授权结论。 */
    public record ManagedRoleState(long roleId, String roleCode, String roleName, String dataScope,
        List<String> permissions, boolean preset, boolean enabled, Long revision, boolean remarkPresent) {
        public ManagedRoleState {
            requirePositiveId(roleId, "角色ID");
            requireManagementText(roleCode, "角色编码");
            requireManagementText(roleName, "角色名称");
            requireManagementText(dataScope, "数据范围代码");
            if (revision != null && revision <= 0) throw new IllegalArgumentException("角色修订无效");
            permissions = copyNullableTextList(permissions, "权限原列表");
        }
        public ManagedRoleState(long roleId, String roleCode, String roleName, String dataScope,
                List<String> permissions, boolean preset, boolean enabled, Long revision) {
            this(roleId, roleCode, roleName, dataScope, permissions, preset, enabled, revision, false);
        }
        public ManagedRoleState(long roleId, String roleCode, String roleName, String dataScope,
                List<String> permissions, boolean preset, boolean enabled) {
            this(roleId, roleCode, roleName, dataScope, permissions, preset, enabled, null);
        }
        @Override public String toString() { return "ManagedRoleState[角色事实不回显]"; }
    }

    public record ManagedRoleField(String resourceCode, String fieldCode, String accessLevel, long revision) {
        public ManagedRoleField {
            requireManagementText(resourceCode, "资源代码");
            requireManagementText(fieldCode, "字段代码");
            if (!java.util.Set.of("HIDDEN", "MASKED", "READ", "EDIT").contains(accessLevel) || revision <= 0) {
                throw new IllegalArgumentException("角色字段规则事实无效");
            }
        }
        @Override public String toString() { return "ManagedRoleField[规则事实不回显]"; }
    }

    public record UserCreateFacts(ManagedUserState after) implements ManagementActionFacts {
        public UserCreateFacts { Objects.requireNonNull(after); }
        @Override public String actionType() { return "USER_CREATE"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return after.username(); }
        @Override public String changeSummary() { return "创建用户"; }
        @Override public String beforeSnapshot() { return "{\"exists\":false}"; }
        @Override public String afterSnapshot() { return userSnapshot(after, null); }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "CREATE");
        }
        @Override public String toString() { return "UserCreateFacts[事实不回显]"; }
    }

    public record UserUpdateFacts(ManagedUserState before, ManagedUserState after,
        List<UserChangedField> changedFields) implements ManagementActionFacts {
        public UserUpdateFacts {
            requireSameUser(before, after);
            changedFields = copyChangedFields(changedFields);
            if (changedFields.isEmpty()) throw new IllegalArgumentException("用户变更字段不能为空");
            if (!Objects.equals(before.realName(), after.realName())
                != changedFields.contains(UserChangedField.REAL_NAME)
                || !Objects.equals(before.roleCodes(), after.roleCodes())
                    != changedFields.contains(UserChangedField.ROLE_CODES)
                || (before.phonePresent() != after.phonePresent()
                    && !changedFields.contains(UserChangedField.PHONE))
                || (before.emailPresent() != after.emailPresent()
                    && !changedFields.contains(UserChangedField.EMAIL))) {
                throw new IllegalArgumentException("用户审计变更字段与前后事实不一致");
            }
        }
        @Override public String actionType() { return "USER_UPDATE"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return after.username(); }
        @Override public String changeSummary() { return "编辑用户"; }
        @Override public String beforeSnapshot() { return userSnapshot(before, changedFields); }
        @Override public String afterSnapshot() { return userSnapshot(after, changedFields); }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "EDIT");
        }
        @Override public String toString() { return "UserUpdateFacts[事实不回显]"; }
    }

    public record UserStatusChangeFacts(long userId, String username, boolean beforeEnabled,
        boolean afterEnabled) implements ManagementActionFacts {
        public UserStatusChangeFacts {
            requirePositiveId(userId, "用户ID");
            requireManagementText(username, "用户名");
            if (beforeEnabled == afterEnabled) throw new IllegalArgumentException("用户状态审计必须记录实际变化");
        }
        @Override public String actionType() { return "USER_STATUS_CHANGE"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return username; }
        @Override public String changeSummary() { return afterEnabled ? "启用用户" : "禁用用户"; }
        @Override public String beforeSnapshot() { return userStatusSnapshot(userId, username, beforeEnabled); }
        @Override public String afterSnapshot() { return userStatusSnapshot(userId, username, afterEnabled); }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "STATUS");
        }
        @Override public String toString() { return "UserStatusChangeFacts[事实不回显]"; }
    }

    public record UserDeleteFacts(long userId, String username) implements ManagementActionFacts {
        public UserDeleteFacts { requirePositiveId(userId, "用户ID"); requireManagementText(username, "用户名"); }
        @Override public String actionType() { return "USER_DELETE"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return username; }
        @Override public String changeSummary() { return "删除用户"; }
        @Override public String beforeSnapshot() { return userDeleteSnapshot(userId, username, false); }
        @Override public String afterSnapshot() { return userDeleteSnapshot(userId, username, true); }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "DELETE");
        }
        @Override public String toString() { return "UserDeleteFacts[事实不回显]"; }
    }

    public record UserPasswordResetFacts(long userId, String username, boolean beforeForceChangePassword,
        boolean afterForceChangePassword) implements ManagementActionFacts {
        public UserPasswordResetFacts {
            requirePositiveId(userId, "用户ID");
            requireManagementText(username, "用户名");
            if (!afterForceChangePassword) throw new IllegalArgumentException("重置密码后必须要求首次改密");
        }
        @Override public String actionType() { return "USER_RESET_PASSWORD"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return username; }
        @Override public String changeSummary() { return "重置用户密码"; }
        @Override public String beforeSnapshot() {
            return passwordResetSnapshot(userId, username, beforeForceChangePassword);
        }
        @Override public String afterSnapshot() {
            return passwordResetSnapshot(userId, username, afterForceChangePassword);
        }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "RESET_PASSWORD");
        }
        @Override public String toString() { return "UserPasswordResetFacts[凭据与事实不回显]"; }
    }

    /** 普通成员恢复仅发起请求，不把它记成已修改公共凭据。 */
    public record UserPasswordRecoveryRequestFacts(long requestId, long userId, String username)
            implements ManagementActionFacts {
        public UserPasswordRecoveryRequestFacts {
            requirePositiveId(requestId, "恢复请求ID");
            requirePositiveId(userId, "用户ID");
            requireManagementText(username, "用户名");
        }
        @Override public String actionType() { return "USER_RESET_PASSWORD"; }
        @Override public String targetType() { return "USER"; }
        @Override public String targetCode() { return username; }
        @Override public String changeSummary() { return "发起密码恢复"; }
        @Override public String beforeSnapshot() { return "{\"exists\":false}"; }
        @Override public String afterSnapshot() {
            var snapshot = FAILURE_JSON.createObjectNode();
            snapshot.put("requestId", Long.toString(requestId));
            snapshot.put("userId", Long.toString(userId));
            snapshot.put("state", "PENDING");
            return managementSnapshot(snapshot);
        }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireUserScope(scope, "RESET_PASSWORD");
        }
        @Override public String toString() { return "UserPasswordRecoveryRequestFacts[事实不回显]"; }
    }

    public record TenantAdminPasswordResetFacts(long userId, boolean beforeForceChangePassword)
        implements ManagementActionFacts {
        public TenantAdminPasswordResetFacts { requirePositiveId(userId, "初始管理员用户ID"); }
        @Override public String actionType() { return "TENANT_ADMIN_PASSWORD_RESET"; }
        @Override public String targetType() { return "TENANT_ADMIN"; }
        @Override public String targetCode() { return Long.toString(userId); }
        @Override public String changeSummary() { return "重置企业初始管理员密码"; }
        @Override public String beforeSnapshot() {
            return tenantAdminPasswordResetSnapshot(userId, beforeForceChangePassword);
        }
        @Override public String afterSnapshot() { return tenantAdminPasswordResetSnapshot(userId, true); }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            if (scope == null || scope.getUserAction()
                    != TenantTableRouteService.UserManageAction.TENANT_ADMIN_RESET_PASSWORD
                || scope.getRoleAction() != null || !scope.isPlatformActor()
                || !Objects.equals(scope.getFixedTargetUserId(), userId)) {
                throw sanitize("初始管理员重置审计事实与固定Scope不一致");
            }
        }
        @Override public String toString() { return "TenantAdminPasswordResetFacts[凭据不回显]"; }
    }

    public record ManagedRoleCopySource(long roleId, String roleCode, long revision) {
        public ManagedRoleCopySource {
            requirePositiveId(roleId, "复制来源角色ID");
            requireManagementText(roleCode, "复制来源角色编码");
            if (revision <= 0) throw new IllegalArgumentException("复制来源角色修订无效");
        }
        @Override public String toString() { return "ManagedRoleCopySource[来源事实不回显]"; }
    }

    public record RoleCreateFacts(ManagedRoleState after, List<ManagedRoleField> fields, ManagedRoleCopySource copiedFrom)
        implements ManagementActionFacts {
        public RoleCreateFacts {
            Objects.requireNonNull(after);
            fields = fields == null ? null : List.copyOf(fields);
            if (copiedFrom != null && (copiedFrom.roleId() == after.roleId() || copiedFrom.roleCode().equals(after.roleCode()))) {
                throw new IllegalArgumentException("角色复制来源与新角色重复");
            }
        }
        public RoleCreateFacts(ManagedRoleState after, List<ManagedRoleField> fields) { this(after, fields, null); }
        public RoleCreateFacts(ManagedRoleState after) { this(after, null, null); }
        @Override public String actionType() { return "ROLE_CREATE"; }
        @Override public String targetType() { return "ROLE"; }
        @Override public String targetCode() { return after.roleCode(); }
        @Override public String changeSummary() { return copiedFrom == null ? "创建角色" : "复制角色"; }
        @Override public String beforeSnapshot() { return "{\"exists\":false}"; }
        @Override public String afterSnapshot() {
            var node = roleSnapshotObject(after, fields);
            if (copiedFrom != null) {
                node.putObject("copiedFrom").put("roleId", Long.toString(copiedFrom.roleId()))
                    .put("roleCode", copiedFrom.roleCode()).put("revision", Long.toString(copiedFrom.revision()));
            }
            return managementSnapshot(node);
        }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireRoleScope(scope, "CREATE");
        }
        @Override public String toString() { return "RoleCreateFacts[事实不回显]"; }
    }

    public record RoleUpdateFacts(ManagedRoleState before, ManagedRoleState after,
        List<ManagedRoleField> beforeFields, List<ManagedRoleField> afterFields, boolean remarkChanged)
        implements ManagementActionFacts {
        public RoleUpdateFacts {
            Objects.requireNonNull(before);
            Objects.requireNonNull(after);
            if (before.roleId() != after.roleId() || !before.roleCode().equals(after.roleCode())) {
                throw new IllegalArgumentException("角色审计目标身份不能改变");
            }
            if ((before.revision() != null || after.revision() != null)
                && (before.revision() == null || after.revision() == null || before.revision() == Long.MAX_VALUE
                    || after.revision() != before.revision() + 1)) {
                throw new IllegalArgumentException("角色更新审计修订不连续");
            }
            if ((beforeFields == null) != (afterFields == null)) throw new IllegalArgumentException("角色字段审计来源缺失");
            beforeFields = beforeFields == null ? null : List.copyOf(beforeFields);
            afterFields = afterFields == null ? null : List.copyOf(afterFields);
        }
        public RoleUpdateFacts(ManagedRoleState before, ManagedRoleState after,
                List<ManagedRoleField> beforeFields, List<ManagedRoleField> afterFields) {
            this(before, after, beforeFields, afterFields, false);
        }
        public RoleUpdateFacts(ManagedRoleState before, ManagedRoleState after) { this(before, after, null, null); }
        @Override public String actionType() { return "ROLE_UPDATE"; }
        @Override public String targetType() { return "ROLE"; }
        @Override public String targetCode() { return after.roleCode(); }
        @Override public String changeSummary() { return "编辑角色"; }
        @Override public String beforeSnapshot() { return roleSnapshot(before, beforeFields); }
        @Override public String afterSnapshot() {
            return managementSnapshot(roleSnapshotObject(after, afterFields).put("remarkChanged", remarkChanged));
        }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireRoleScope(scope, "UPDATE");
        }
        @Override public String toString() { return "RoleUpdateFacts[事实不回显]"; }
    }

    public record RoleDeleteFacts(ManagedRoleState before, List<ManagedRoleField> fields) implements ManagementActionFacts {
        public RoleDeleteFacts { Objects.requireNonNull(before); fields = fields == null ? null : List.copyOf(fields); }
        public RoleDeleteFacts(ManagedRoleState before) { this(before, null); }
        @Override public String actionType() { return "ROLE_DELETE"; }
        @Override public String targetType() { return "ROLE"; }
        @Override public String targetCode() { return before.roleCode(); }
        @Override public String changeSummary() { return "删除角色"; }
        @Override public String beforeSnapshot() { return roleSnapshot(before, fields); }
        @Override public String afterSnapshot() { return "{\"exists\":false}"; }
        @Override public void requireScope(TenantTableRouteService.ManagementAuditAppendScope scope) {
            requireRoleScope(scope, "DELETE");
        }
        @Override public String toString() { return "RoleDeleteFacts[事实不回显]"; }
    }

    private static void requireUserScope(TenantTableRouteService.ManagementAuditAppendScope scope, String action) {
        if (scope == null || scope.getUserAction() == null || !action.equals(scope.getUserAction().name())
            || scope.getRoleAction() != null) throw sanitize("用户审计事实与管理Scope不一致");
    }

    private static void requireRoleScope(TenantTableRouteService.ManagementAuditAppendScope scope, String action) {
        if (scope == null || scope.getRoleAction() == null || !action.equals(scope.getRoleAction().name())
            || scope.getUserAction() != null) throw sanitize("角色审计事实与管理Scope不一致");
    }

    private static ObjectNode userNode(ManagedUserState user) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("userId", user.userId());
        node.put("username", user.username());
        if (user.realName() == null) node.putNull("realName"); else node.put("realName", user.realName());
        putStringList(node, "roleCodes", user.roleCodes());
        node.put("enabled", user.enabled());
        node.put("deleted", user.deleted());
        node.put("forceChangePassword", user.forceChangePassword());
        node.put("phonePresent", user.phonePresent());
        node.put("emailPresent", user.emailPresent());
        return node;
    }

    private static String userSnapshot(ManagedUserState user, List<UserChangedField> changedFields) {
        ObjectNode node = userNode(user);
        if (changedFields != null) {
            var array = node.putArray("changedFields");
            changedFields.forEach(field -> array.add(field.jsonName));
        }
        return managementSnapshot(node);
    }

    private static String userStatusSnapshot(long userId, String username, boolean enabled) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("userId", userId);
        node.put("username", username);
        node.put("enabled", enabled);
        return managementSnapshot(node);
    }

    private static String userDeleteSnapshot(long userId, String username, boolean deleted) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("userId", userId);
        node.put("username", username);
        node.put("deleted", deleted);
        return managementSnapshot(node);
    }

    private static String passwordResetSnapshot(long userId, String username, boolean forceChangePassword) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("userId", userId);
        node.put("username", username);
        node.put("forceChangePassword", forceChangePassword);
        return managementSnapshot(node);
    }

    private static String tenantAdminPasswordResetSnapshot(long userId, boolean forceChangePassword) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("userId", userId);
        node.put("forceChangePassword", forceChangePassword);
        return managementSnapshot(node);
    }

    private static String roleSnapshot(ManagedRoleState role, List<ManagedRoleField> fields) {
        return managementSnapshot(roleSnapshotObject(role, fields));
    }

    private static ObjectNode roleSnapshotObject(ManagedRoleState role, List<ManagedRoleField> fields) {
        ObjectNode node = FAILURE_JSON.createObjectNode();
        node.put("roleId", Long.toString(role.roleId()));
        node.put("roleCode", role.roleCode());
        node.put("roleName", role.roleName());
        node.put("remarkPresent", role.remarkPresent());
        node.put("dataScope", role.dataScope());
        putStringList(node, "permissions", role.permissions());
        node.put("preset", role.preset());
        node.put("enabled", role.enabled());
        if (role.revision() == null) node.putNull("revision");
        else node.put("revision", role.revision().toString());
        if (fields != null) {
            var array = node.putArray("fieldRules");
            for (var field : fields) {
                var item = array.addObject();
                item.put("resourceCode", field.resourceCode());
                item.put("fieldCode", field.fieldCode());
                item.put("accessLevel", field.accessLevel());
                item.put("revision", Long.toString(field.revision()));
            }
        }
        return node;
    }

    private static void putStringList(ObjectNode node, String name, List<String> values) {
        if (values == null) { node.putNull(name); return; }
        var array = node.putArray(name);
        values.forEach(array::add);
    }

    private static String managementSnapshot(ObjectNode node) {
        try { return FAILURE_JSON.writeValueAsString(node); }
        catch (JsonProcessingException invalid) { throw sanitize("身份管理审计事实编码失败"); }
    }

    private static void requireSameUser(ManagedUserState before, ManagedUserState after) {
        Objects.requireNonNull(before);
        Objects.requireNonNull(after);
        if (before.userId() != after.userId() || !before.username().equals(after.username())) {
            throw new IllegalArgumentException("用户审计目标身份不能改变");
        }
    }

    private static List<UserChangedField> copyChangedFields(List<UserChangedField> fields) {
        Objects.requireNonNull(fields);
        if (fields.stream().anyMatch(Objects::isNull) || fields.stream().distinct().count() != fields.size()) {
            throw new IllegalArgumentException("用户审计变更字段无效");
        }
        return List.copyOf(fields);
    }

    private static List<String> copyNullableTextList(List<String> values, String field) {
        if (values == null) return null;
        var copy = new ArrayList<String>(values.size());
        for (String value : values) {
            requireManagementText(value, field);
            copy.add(value);
        }
        return List.copyOf(copy);
    }

    private static void requirePositiveId(long value, String field) {
        if (value <= 0) throw new IllegalArgumentException("身份管理审计" + field + "无效");
    }

    private static void requireManagementNullableText(String value, String field) {
        if (value != null && !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException("身份管理审计" + field + "不是合法UTF-8");
        }
    }

    private static void requireManagementText(String value, String field) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException("身份管理审计" + field + "无效");
        }
    }

    public enum FactAvailability { NOT_APPLICABLE, NOT_QUERIED, ABSENT, PRESENT }

    /** 保留合法TINYINT事实三态；INVALID只标记读到的非法值，不携带原值，也不是可写的第四状态。 */
    public enum NullableFlagValue { SQL_NULL, ZERO, ONE, INVALID }

    /** B06期初年度状态字段的目标赋值；PRESERVE表示本动作不改该列。 */
    public enum FlagAssignment { PRESERVE, SET_NULL, SET_ZERO, SET_ONE, NOT_QUERIED }

    public enum ReportPeriodType { MONTH, QUARTER, HALF_YEAR, YEAR }
    public enum ReportSnapshotStatus {
        GENERATED("已生成"), REVIEWED("已复核"), LOCKED("已锁定"), VOIDED("已作废");

        private final String storedValue;
        ReportSnapshotStatus(String storedValue) { this.storedValue = storedValue; }
        public String storedValue() { return storedValue; }
    }

    public sealed interface PeriodFacts permits UnavailablePeriodFacts, InitialBalancePeriodFacts,
        InitialBalanceYearFacts, FinancialReportPeriodFacts, CashFlowPeriodFacts, FixedAssetPostingPeriodFacts {
        FactAvailability availability();
    }

    /** 仅接受明确不适用、未查询或查无目标期；没有假定期间。 */
    public record UnavailablePeriodFacts(FactAvailability availability) implements PeriodFacts {
        public UnavailablePeriodFacts {
            requireUnavailable(availability, "期间");
        }
        @Override public String toString() { return "期间事实（未回显）"; }
    }

    /** B06稳定期间身份，periodId按可信原始UTF-8值保留。 */
    public record InitialBalancePeriodFacts(int year, String periodId, String subjectCode,
        String versionCode) implements PeriodFacts {
        public InitialBalancePeriodFacts {
            requireYear(year);
            requireFactText(periodId, "期间编码");
            requireFactText(subjectCode, "科目编码");
            requireFactText(versionCode, "版本编码");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "期初期间身份（原码不回显）"; }
    }

    /** 期初年度sealed/balanced状态仅以年度为身份，不伪造period_id。 */
    public record InitialBalanceYearFacts(int year) implements PeriodFacts {
        public InitialBalanceYearFacts { requireYear(year); }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "期初年度身份（不回显）"; }
    }

    public record FinancialReportPeriodFacts(int year, int month, ReportPeriodType periodType,
        int startMonth, int endMonth, String templateCode, String reportType) implements PeriodFacts {
        public FinancialReportPeriodFacts {
            requireYear(year);
            requireMonth(month);
            Objects.requireNonNull(periodType, "报表期间类型不能为空");
            requireMonth(startMonth);
            requireMonth(endMonth);
            if (startMonth > endMonth) throw new IllegalArgumentException("报表期间范围无效");
            requireFactText(templateCode, "报表模板编码");
            requireFactText(reportType, "报表类型");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "报表期间身份（编码不回显）"; }
    }

    public record CashFlowPeriodFacts(int year, int month, String itemKey) implements PeriodFacts {
        public CashFlowPeriodFacts {
            requireYear(year);
            requireMonth(month);
            requireFactText(itemKey, "现金流项目编码");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "现金流期间身份（编码不回显）"; }
    }

    public record FixedAssetPostingPeriodFacts(int year, int month) implements PeriodFacts {
        public FixedAssetPostingPeriodFacts {
            requireYear(year);
            requireMonth(month);
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "固定资产入账期间（不回显）"; }
    }

    public sealed interface OriginalStateFacts permits UnavailableOriginalStateFacts,
        InitialBalanceYearStateFacts, ReportSnapshotStateFacts, ExistingRowWithoutStatusFacts,
        FixedAssetPostingStateFacts {
        FactAvailability availability();
    }

    public record UnavailableOriginalStateFacts(FactAvailability availability)
        implements OriginalStateFacts {
        public UnavailableOriginalStateFacts {
            requireUnavailable(availability, "原状态");
        }
        @Override public String toString() { return "原状态取得情况（未回显）"; }
    }

    public record InitialBalanceYearStateFacts(NullableFlagValue sealed, NullableFlagValue balanced)
        implements OriginalStateFacts {
        public InitialBalanceYearStateFacts {
            Objects.requireNonNull(sealed, "sealed原值取得情况不能为空");
            Objects.requireNonNull(balanced, "balanced原值取得情况不能为空");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "期初年度状态（SQL三态及非法标记不回显）"; }
    }

    public record ReportSnapshotStateFacts(ReportSnapshotStatus status) implements OriginalStateFacts {
        public ReportSnapshotStateFacts { Objects.requireNonNull(status, "报表原状态不能为空"); }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "报表原状态（不回显）"; }
    }

    /** 主档行存在但没有对象status列；versionCode保留实际已知值。 */
    public record ExistingRowWithoutStatusFacts(String versionCode) implements OriginalStateFacts {
        public ExistingRowWithoutStatusFacts { requireFactText(versionCode, "版本编码"); }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "主档存在且无对象状态（版本不回显）"; }
    }

    public record FixedAssetPostingStateFacts(String postingStatus) implements OriginalStateFacts {
        public FixedAssetPostingStateFacts {
            if (postingStatus != null) requireText(postingStatus, 64, "固定资产入账状态");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "固定资产原入账状态（不回显）"; }
    }

    public sealed interface ProposedStateFacts permits UnavailableProposedStateFacts,
        InitialBalanceYearProposalFacts, ReportSnapshotProposalFacts, FixedAssetPostingProposalFacts {
        FactAvailability availability();
    }

    public record UnavailableProposedStateFacts(FactAvailability availability)
        implements ProposedStateFacts {
        public UnavailableProposedStateFacts {
            if (availability != FactAvailability.NOT_APPLICABLE
                && availability != FactAvailability.NOT_QUERIED) {
                throw new IllegalArgumentException("拟状态只能明确不适用或尚未取得");
            }
        }
        @Override public String toString() { return "拟状态取得情况（未回显）"; }
    }

    public record InitialBalanceYearProposalFacts(FlagAssignment sealed, FlagAssignment balanced)
        implements ProposedStateFacts {
        public InitialBalanceYearProposalFacts {
            Objects.requireNonNull(sealed, "sealed拟动作不能为空");
            Objects.requireNonNull(balanced, "balanced拟动作不能为空");
        }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "期初年度拟状态（不回显）"; }
    }

    public record ReportSnapshotProposalFacts(ReportSnapshotStatus status) implements ProposedStateFacts {
        public ReportSnapshotProposalFacts { Objects.requireNonNull(status, "报表拟状态不能为空"); }
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "报表拟状态（不回显）"; }
    }

    public record FixedAssetPostingProposalFacts() implements ProposedStateFacts {
        @Override public FactAvailability availability() { return FactAvailability.PRESENT; }
        @Override public String toString() { return "固定资产拟入账状态（不回显）"; }
    }

    public sealed interface SafeFailureCode permits PublicBusinessCode, InternalFailureCategory {
        String snapshotValue();
    }

    /** 仅允许B/C首批动作现有的公开BusinessException正整数码。 */
    public enum PublicBusinessCode implements SafeFailureCode {
        CODE_2004(2004), CODE_2026(2026), CODE_2302(2302),
        CODE_2201(2201), CODE_2202(2202), CODE_2203(2203), CODE_2204(2204),
        CODE_2205(2205), CODE_2206(2206), CODE_2207(2207),
        CODE_2210(2210), CODE_2211(2211), CODE_2212(2212), CODE_2213(2213),
        CODE_2214(2214), CODE_2215(2215), CODE_2216(2216),
        CODE_2601(2601), CODE_2602(2602), CODE_2603(2603), CODE_2604(2604), CODE_2605(2605),
        CODE_2606(2606), CODE_2607(2607), CODE_2608(2608), CODE_2609(2609),
        CODE_2610(2610), CODE_2611(2611), CODE_2612(2612), CODE_2613(2613);

        private final int code;
        PublicBusinessCode(int code) { this.code = code; }
        public int code() { return code; }
        @Override public String snapshotValue() { return Integer.toString(code); }

        public static PublicBusinessCode fromCode(int code) {
            for (PublicBusinessCode candidate : values()) {
                if (candidate.code == code) return candidate;
            }
            throw new IllegalArgumentException("普通企业审计业务失败码不在固定白名单中");
        }
    }

    public enum InternalFailureCategory implements SafeFailureCode {
        TRUSTED_ROUTE_OR_PERMISSION_REJECTED,
        STATE_INTEGRITY_REJECTED,
        ROLLED_BACK_STORAGE_FAILURE;

        @Override public String snapshotValue() { return name(); }
    }

    /** 失败快照仅允许期间、原事实取得情况、拟状态和固定安全失败码。 */
    public record FailureFacts(PeriodFacts period, OriginalStateFacts originalState,
        ProposedStateFacts proposedState, SafeFailureCode safeFailureCode) {
        public FailureFacts {
            Objects.requireNonNull(period, "失败审计期间事实不能为空；无期间时使用明确的封闭状态");
            Objects.requireNonNull(originalState, "失败审计原事实取得情况不能为空");
            Objects.requireNonNull(proposedState, "失败审计拟状态取得情况不能为空");
            Objects.requireNonNull(safeFailureCode, "失败审计安全失败码不能为空");
        }

        private String beforeSnapshot() {
            ObjectNode root = FAILURE_JSON.createObjectNode();
            writePeriod(root.putObject("period"), period);
            writeOriginalState(root.putObject("originalState"), originalState);
            return snapshotJson(root);
        }

        private String afterSnapshot() {
            ObjectNode root = FAILURE_JSON.createObjectNode();
            writeProposedState(root.putObject("proposedState"), proposedState);
            root.put("result", "FAILED");
            if (safeFailureCode instanceof PublicBusinessCode businessCode) {
                root.put("failureCode", businessCode.code());
            } else {
                root.put("failureCode", safeFailureCode.snapshotValue());
            }
            return snapshotJson(root);
        }

        private static void writePeriod(ObjectNode node, PeriodFacts facts) {
            node.put("availability", facts.availability().name());
            if (facts instanceof InitialBalancePeriodFacts value) {
                node.put("kind", "INITIAL_BALANCE_PERIOD");
                node.put("year", value.year());
                node.put("periodId", value.periodId());
                node.put("subjectCode", value.subjectCode());
                node.put("versionCode", value.versionCode());
            } else if (facts instanceof InitialBalanceYearFacts value) {
                node.put("kind", "INITIAL_BALANCE_YEAR");
                node.put("year", value.year());
            } else if (facts instanceof FinancialReportPeriodFacts value) {
                node.put("kind", "FINANCIAL_REPORT_PERIOD");
                node.put("year", value.year());
                node.put("month", value.month());
                node.put("periodType", value.periodType().name());
                node.put("startMonth", value.startMonth());
                node.put("endMonth", value.endMonth());
                node.put("templateCode", value.templateCode());
                node.put("reportType", value.reportType());
            } else if (facts instanceof CashFlowPeriodFacts value) {
                node.put("kind", "CASH_FLOW_PERIOD");
                node.put("year", value.year());
                node.put("month", value.month());
                node.put("itemKey", value.itemKey());
            } else if (facts instanceof FixedAssetPostingPeriodFacts value) {
                node.put("kind", "FIXED_ASSET_POSTING_PERIOD");
                node.put("year", value.year());
                node.put("month", value.month());
            }
        }

        private static void writeOriginalState(ObjectNode node, OriginalStateFacts facts) {
            node.put("availability", facts.availability().name());
            if (facts instanceof InitialBalanceYearStateFacts value) {
                node.put("kind", "INITIAL_BALANCE_YEAR_FLAGS");
                node.put("sealed", value.sealed().name());
                node.put("balanced", value.balanced().name());
            } else if (facts instanceof ReportSnapshotStateFacts value) {
                node.put("kind", "REPORT_SNAPSHOT_STATUS");
                node.put("status", value.status().storedValue());
            } else if (facts instanceof ExistingRowWithoutStatusFacts value) {
                node.put("kind", "ROW_PRESENT_WITHOUT_OBJECT_STATUS");
                node.put("versionCode", value.versionCode());
            } else if (facts instanceof FixedAssetPostingStateFacts value) {
                node.put("kind", "FIXED_ASSET_POSTING_STATUS");
                if (value.postingStatus() == null) node.putNull("status");
                else node.put("status", value.postingStatus());
            }
        }

        private static void writeProposedState(ObjectNode node, ProposedStateFacts facts) {
            node.put("availability", facts.availability().name());
            if (facts instanceof InitialBalanceYearProposalFacts value) {
                node.put("kind", "INITIAL_BALANCE_YEAR_FLAGS");
                node.put("sealed", value.sealed().name());
                node.put("balanced", value.balanced().name());
            } else if (facts instanceof ReportSnapshotProposalFacts value) {
                node.put("kind", "REPORT_SNAPSHOT_STATUS");
                node.put("status", value.status().storedValue());
            } else if (facts instanceof FixedAssetPostingProposalFacts) {
                node.put("kind", "FIXED_ASSET_POSTING_STATUS");
                node.put("status", "DRAFT_CREATED");
            }
        }

        private static String snapshotJson(ObjectNode node) {
            try {
                return FAILURE_JSON.writeValueAsString(node);
            } catch (JsonProcessingException invalid) {
                throw sanitize("普通企业审计失败事实编码失败");
            }
        }

        @Override public String toString() { return "普通企业审计失败事实（身份、状态与失败码不回显）"; }
    }

    private static void requireUnavailable(FactAvailability availability, String field) {
        if (availability == null || availability == FactAvailability.PRESENT) {
            throw new IllegalArgumentException("普通企业审计" + field + "不可用状态无效");
        }
    }

    private static void requireYear(int year) {
        if (year <= 0) throw new IllegalArgumentException("普通企业审计年度事实无效");
    }

    private static void requireMonth(int month) {
        if (month < 1 || month > 12) throw new IllegalArgumentException("普通企业审计月份事实无效");
    }

    private static String requireFactText(String value, String field) {
        if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException("普通企业审计" + field + "事实无效");
        }
        return value;
    }

    /** 原事务完成回调仅记录Spring结果；就绪须由外层入口在资源解绑后显式授予。 */
    private static final class CompletionMarker {
        private final long originThreadId;
        private final AtomicInteger status = new AtomicInteger(-1);

        private CompletionMarker(long originThreadId) { this.originThreadId = originThreadId; }

        private void record(int completedStatus) {
            if (Thread.currentThread().getId() != originThreadId || !status.compareAndSet(-1, completedStatus)) {
                throw sanitize("普通企业审计事务完成标记无效");
            }
        }

        private int status() { return status.get(); }
    }

    /** 身份管理审计上下文；不生成回滚后失败意图。 */
    /** 仅由固定身份管理来源的追加入口构造，不能由调用方直接提供来源键。 */
    public static final class ManagementAuditSource {
        private final BiFunction<TenantTableRouteService.ManagementAuditAppendScope,
            TenantAuditEventRow, AuditEventIdentity> claim;
        private final String occurredAtIso;

        private ManagementAuditSource(BiFunction<TenantTableRouteService.ManagementAuditAppendScope,
            TenantAuditEventRow, AuditEventIdentity> claim, String occurredAtIso) {
            this.claim = claim;
            this.occurredAtIso = occurredAtIso;
        }

        public AuditEventIdentity claim(TenantTableRouteService.ManagementAuditAppendScope scope, TenantAuditEventRow row) {
            return Objects.requireNonNull(claim.apply(scope, row), "身份管理固定审计来源不能为空");
        }
    }

    public static final class ManagementContext {
        private static final int ACTIVE = 0;
        private static final int APPEND_IN_PROGRESS = 1;
        private static final int WRITTEN = 2;
        private static final int FAILED = 3;

        private final TenantTableRouteService.ManagementAuditAppendScope scope;
        private final TenantBusinessAuditMapper mapper;
        private final SqlSessionTemplate sessions;
        private final ManagementActionFacts facts;
        private final TenantBusinessAuditSubjectService.ManagementIdentityFacts subject;
        private final long eventId;
        private final String occurredAtIso;
        private final CompletionMarker completion;
        private final long originThreadId;
        private final AtomicInteger state = new AtomicInteger(ACTIVE);
        private final ManagementAuditSource source;

        private ManagementContext(TenantTableRouteService.ManagementAuditAppendScope scope,
            TenantBusinessAuditMapper mapper, SqlSessionTemplate sessions, ManagementActionFacts facts,
            TenantBusinessAuditSubjectService.ManagementIdentityFacts subject, long eventId,
            String occurredAtIso, CompletionMarker completion, long originThreadId,
            ManagementAuditSource source) {
            this.scope = scope;
            this.mapper = mapper;
            this.sessions = sessions;
            this.facts = facts;
            this.subject = subject;
            this.eventId = eventId;
            this.occurredAtIso = occurredAtIso;
            this.completion = completion;
            this.originThreadId = originThreadId;
            this.source = source;
        }

        public long appendSuccess() {
            requireOriginAndActive();
            facts.requireScope(scope);
            if (!state.compareAndSet(ACTIVE, APPEND_IN_PROGRESS)) {
                throw sanitize("身份管理审计上下文已使用");
            }
            Long originalEventId;
            try {
                TenantAuditEventRow row = new TenantAuditEventRow(eventId, subject.tenantCode(),
                    subject.tenantName(), subject.actorKind(), subject.operatorUserId(),
                    subject.operatorUsername(), subject.operatorRealName(), subject.clientIp(),
                    facts.moduleCode(), facts.actionType(), facts.targetType(), facts.targetCode(),
                    facts.changeSummary(), facts.beforeSnapshot(), facts.afterSnapshot(), 0, null, occurredAtIso);
                scope.requireAuditSession(sessions);
                scope.freezeForAudit(row, source);
                requireIdentityGuard(withSql(scope, () -> mapper.lockManagementIdentity(scope)));
                scope.confirmAuditIdentityLock();
                var sourceColumns = scope.sourceForComparison();
                originalEventId = sourceColumns == null ? null : TenantAuditSourceComparison.findReusableEvent(row, sourceColumns,
                    cursor -> withSql(scope, () -> mapper.findArchivedManagementSources(scope, cursor)),
                    cursor -> withSql(scope, () -> mapper.findManagementSourceCandidates(scope, cursor)));
                if (source != null && originalEventId != null) {
                    throw sanitize("本次身份管理变更已存在同源审计");
                }
                if (originalEventId == null && withSql(scope, () -> mapper.appendManagementSuccess(scope, row)) != 1) {
                    throw sanitize("身份管理成功审计追加行数不符");
                }
                scope.requireAuditSession(sessions);
                scope.checkCurrentAction();
            } catch (RuntimeException | Error failed) {
                state.compareAndSet(APPEND_IN_PROGRESS, FAILED);
                if (failed instanceof Error error) throw error;
                throw sanitize("身份管理成功审计追加失败");
            }
            if (!state.compareAndSet(APPEND_IN_PROGRESS, WRITTEN)) {
                state.compareAndSet(APPEND_IN_PROGRESS, FAILED);
                throw sanitize("身份管理审计追加状态无效");
            }
            return originalEventId == null ? eventId : originalEventId;
        }

        private void requireOriginAndActive() {
            if (Thread.currentThread().getId() != originThreadId || completion.status() != -1
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || state.get() != ACTIVE) {
                throw sanitize("身份管理审计上下文已失效");
            }
            scope.checkCurrentAction();
        }

        private void requireSuccessAuditBeforeCommit() {
            if (Thread.currentThread().getId() != originThreadId || completion.status() != -1
                || state.get() != WRITTEN) {
                throw sanitize("身份管理事务提交前必须恰好完成成功审计追加");
            }
        }
    }

    /** 原业务审计上下文；仅本线程、原事务内使用。 */
    public static final class Context {
        private static final String AUXILIARY_OPERATION_RESULT = "AUXILIARY_OPERATION_RESULT";
        private static final int ACTIVE = 0;
        private static final int SUCCESS_APPEND_IN_PROGRESS = 1;
        private static final int SUCCESS_WRITTEN = 2;
        private static final int SUCCESS_APPEND_FAILED = 3;
        private static final int FAILURE_INTENT_CREATED = 4;

        private final TenantTableRouteService.BusinessAuditAppendScope scope;
        private final TenantBusinessAuditMapper mapper;
        private final SqlSessionTemplate sessions;
        private final ActionFacts action;
        private final TenantBusinessAuditSubjectService.HomeIdentityFacts subject;
        private final long eventId;
        private final String occurredAtIso;
        private final CompletionMarker completion;
        private final long originThreadId;
        private final boolean assetSaveAutoPosting;
        private final AtomicInteger state = new AtomicInteger(ACTIVE);

        private Context(TenantTableRouteService.BusinessAuditAppendScope scope, TenantBusinessAuditMapper mapper,
            SqlSessionTemplate sessions, ActionFacts action,
            TenantBusinessAuditSubjectService.HomeIdentityFacts subject, long eventId, String occurredAtIso,
            CompletionMarker completion, long originThreadId, boolean assetSaveAutoPosting) {
            this.scope = scope;
            this.mapper = mapper;
            this.sessions = sessions;
            this.action = action;
            this.subject = subject;
            this.eventId = eventId;
            this.occurredAtIso = occurredAtIso;
            this.completion = completion;
            this.originThreadId = originThreadId;
            this.assetSaveAutoPosting = assetSaveAutoPosting;
        }

        public long appendSuccess(String beforeSnapshot, String afterSnapshot) {
            if (assetSaveAutoPosting) throw sanitize("资产保存自动制证成功审计必须通过固定适配器追加");
            if ("05".equals(action.moduleCode()) && AUXILIARY_OPERATION_RESULT.equals(action.actionType())) {
                throw sanitize("辅助规则操作收据缺少原业务提交证明");
            }
            if (AssetCategoryStatusReceipts.AUDIT_ACTION.equals(action.actionType())) {
                throw sanitize("资产分类批量启停收据缺少原业务提交证明");
            }
            if (AssetLabelOperationReceipts.AUDIT_ACTION.equals(action.actionType())) {
                throw sanitize("资产标签操作收据缺少原业务提交证明");
            }
            if (ExternalSystemOperationReceipts.AUDIT_ACTION.equals(action.actionType())) {
                throw sanitize("来源系统操作收据缺少原业务提交证明");
            }
            if (VoucherSelectedExportReceipts.AUDIT_ACTION.equals(action.actionType())) {
                throw sanitize("选中凭证导出收据缺少原业务提交证明");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso, null);
        }

        public long appendThemeChange(com.fms.tenant.TenantThemeService.ChangeProof proof) {
            if (proof == null || assetSaveAutoPosting || !proof.matches(subject.tenantCode(), subject.operatorUserId(), action)) {
                throw sanitize("企业主题审计与真实变更不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindThemeChange(proof), null, true);
        }

        public long appendPeriodCloseResult(com.fms.period.AccountingPeriodCloseCoordinator.ResultProof proof,
            String beforeSnapshot, String afterSnapshot,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (proof == null || archive == null || assetSaveAutoPosting || !"08".equals(action.moduleCode())
                || !"结账".equals(action.actionType()) || !"会计期间".equals(action.targetType())
                || !proof.periodId().equals(action.targetCode()) || proof.actorUserId() != subject.operatorUserId()
                || !(proof.succeeded() ? "结账成功" : "结账失败").equals(action.changeSummary())) {
                throw sanitize("结账审计与原命令结果不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, proof.occurredAtIso(),
                () -> scope.bindPeriodCloseResult(proof), archive, false);
        }

        public long appendReportEvent(com.fms.report.FinancialReportService.ReportEventAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            return appendReportEvent(proof, beforeSnapshot, afterSnapshot, null);
        }

        public long appendReportEvent(com.fms.report.FinancialReportService.ReportEventAuditProof proof,
            String beforeSnapshot, String afterSnapshot,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (proof == null || assetSaveAutoPosting || !"10".equals(action.moduleCode())
                || !proof.matches(action.targetType(), action.targetCode(), action.actionType())) {
                throw sanitize("报表审计与原业务事件不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, proof.occurredAtIso(),
                () -> scope.bindReportEvent(proof), archive, false);
        }

        public long appendMappingTemplateChange(
            com.fms.businessvoucher.BusinessVoucherTemplateService.TemplateChangeAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            if (proof == null || assetSaveAutoPosting || !"07".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("业务凭证模板审计与实际变更记录不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, proof.occurredAtIso(),
                () -> scope.bindMappingTemplateChange(proof), null, true);
        }

        public long appendVoucherSummaryCreated(com.fms.voucher.VoucherService.SummaryCreatedAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"07".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("常用摘要审计与实际新增记录不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindVoucherSummaryCreated(proof), null, true);
        }

        public long appendFundTransactionChange(com.fms.fund.FundService.TransactionAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资金流水审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindFundTransactionChange(proof), null, true);
        }

        public long appendFundAccountChange(com.fms.fund.FundService.AccountAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资金账户审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindFundAccountChange(proof), null, true);
        }

        public long appendFundSettlementCreated(com.fms.fund.FundService.SettlementCreatedAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("结算方式审计与实际新增记录不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindFundSettlementCreated(proof), null, true);
        }

        public long appendFundRuleVersion(com.fms.fund.FundVoucherAutomationService.RuleVersionAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资金制证规则审计与实际新增版本不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindFundRuleVersion(proof), null, true);
        }

        public long appendFundManualTask(com.fms.fund.FundVoucherAutomationService.ManualTaskAuditProof proof) {
            return appendFundManualTask(proof, null);
        }

        public long appendFundManualTask(com.fms.fund.FundVoucherAutomationService.ManualTaskAuditProof proof,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("手工资金制证审计与原任务结果不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindFundManualTask(proof), archive, proof.isNewTask());
        }

        public long appendSubjectYearEvent(com.fms.subject.AccountingSubjectService.SubjectYearEventAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"04".equals(action.moduleCode())
                || !proof.matches(action.targetType(), action.targetCode(), action.actionType(), subject.operatorUserId())) {
                throw sanitize("科目版本启停审计与年度事件不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindSubjectYearEvent(proof), null, true);
        }

        public long appendSubjectContentChange(com.fms.subject.AccountingSubjectService.SubjectContentAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"04".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("科目变更审计与实际科目历史不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindSubjectContentChange(proof), null, true);
        }

        public long appendAuxiliaryRecord(com.fms.auxiliary.AuxiliaryService.RecordAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"05".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("辅助核算审计与实际业务记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindAuxiliaryRecord(proof), null, true);
        }

        public long appendAuxiliaryRuleChange(com.fms.auxiliary.AuxiliaryService.RuleChangeAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"05".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("辅助规则审计与实际变更历史不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindAuxiliaryRuleChange(proof), null, true);
        }

        public long appendAuxiliaryRuleOperation(com.fms.auxiliary.AuxiliaryRuleOperationReceipts.Append proof) {
            if (proof == null || assetSaveAutoPosting || !"05".equals(action.moduleCode())
                || !AUXILIARY_OPERATION_RESULT.equals(action.actionType()) || !AUXILIARY_OPERATION_RESULT.equals(action.changeSummary())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("辅助规则操作收据与原业务提交证明不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindAuxiliaryRuleOperation(proof), null, true);
        }

        public long appendAssetCategoryStatus(AssetCategoryStatusReceipts.Append proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !AssetCategoryStatusReceipts.AUDIT_ACTION.equals(action.actionType())
                || !AssetCategoryStatusReceipts.AUDIT_ACTION.equals(action.changeSummary())
                || !AssetCategoryStatusReceipts.TARGET_TYPE.equals(action.targetType())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("资产分类批量启停收据与原业务提交证明不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindAssetCategoryStatus(proof), null, true);
        }

        public long appendAssetLabelOperation(AssetLabelOperationReceipts.Append proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !AssetLabelOperationReceipts.AUDIT_ACTION.equals(action.changeSummary())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("资产标签操作收据与原业务提交证明不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindAssetLabelOperation(proof), null, true);
        }

        public long appendExternalSystemOperation(ExternalSystemOperationReceipts.Append proof) {
            if (proof == null || assetSaveAutoPosting || !"17".equals(action.moduleCode())
                || !ExternalSystemOperationReceipts.AUDIT_ACTION.equals(action.changeSummary())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("来源系统操作收据与原业务提交证明不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindExternalSystemOperation(proof), null, true);
        }

        public long appendVoucherSelectedExport(VoucherSelectedExportReceipts.Append proof) {
            if (proof == null || assetSaveAutoPosting || !"07".equals(action.moduleCode())
                || !VoucherSelectedExportReceipts.AUDIT_ACTION.equals(action.actionType())
                || !VoucherSelectedExportReceipts.AUDIT_ACTION.equals(action.changeSummary())
                || !VoucherSelectedExportReceipts.TARGET_TYPE.equals(action.targetType())
                || !VoucherSelectedExportReceipts.TARGET_CODE.equals(action.targetCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), subject.operatorUserId())) {
                throw sanitize("选中凭证导出收据与原业务提交证明不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindVoucherSelectedExport(proof), null, true);
        }

        public long appendAssetCardChange(com.fms.asset.FixedAssetService.CardAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资产卡片审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindAssetCardChange(proof), null, true);
        }

        public long appendAssetCategoryChange(com.fms.asset.AssetCategoryService.CategoryAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资产分类审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindAssetCategoryChange(proof), null, true);
        }

        public long appendAssetAttachmentChange(com.fms.asset.FixedAssetAttachmentService.AttachmentAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资产附件审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindAssetAttachmentChange(proof), null, true);
        }

        public long appendAssetDisposalSuccess(com.fms.asset.AssetDisposalService.DisposalCreatedAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资产处置审计与实际处置及新凭证不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso,
                () -> scope.bindAssetDisposalCreated(proof), null, true);
        }

        public long appendAssetInventoryCreated(com.fms.asset.AssetInventoryService.InventoryCreatedAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("盘点新增审计与实际主档不一致");
            }
            return appendSuccessInternal("{}", proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindAssetInventoryCreated(proof), null, true);
        }

        public long appendAssetInventoryVoucher(com.fms.asset.AssetInventoryService.DifferenceVoucherAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("盘点差异审计与实际新增凭证不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso,
                () -> scope.bindAssetInventoryVoucher(proof), null, true);
        }

        long appendAssetPostingSuccess(com.fms.asset.FixedAssetPostingService.PostingVoucherAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            if (proof == null || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode(), assetSaveAutoPosting)) {
                throw sanitize("资产入账审计与实际新增凭证不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso,
                () -> scope.bindAssetPostingVoucher(proof), null, true);
        }

        public long appendFundVoucherCreated(com.fms.fund.FundVoucherPostingService.VoucherCreatedAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资金制证审计与实际新增凭证不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso,
                () -> scope.bindFundVoucherCreated(proof), null, true);
        }

        public long appendAssetPostingSync(com.fms.asset.FixedAssetPostingService.PostingSyncAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资产入账同步审计与实际变更记录不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindAssetPostingSync(proof), null, true);
        }

        public long appendFundVoucherLinkChange(com.fms.fund.FundVoucherPostingService.VoucherLinkAuditProof proof) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("资金凭证关联审计与实际写入不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), occurredAtIso,
                () -> scope.bindFundVoucherLinkChange(proof), null, true);
        }

        public long appendDepreciationSuccess(com.fms.asset.AssetDepreciationPostingService.DepreciationAuditProof proof,
            String beforeSnapshot, String afterSnapshot) {
            return appendDepreciationSuccess(proof, beforeSnapshot, afterSnapshot, null);
        }

        public long appendDepreciationSuccess(com.fms.asset.AssetDepreciationPostingService.DepreciationAuditProof proof,
            String beforeSnapshot, String afterSnapshot,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (proof == null || assetSaveAutoPosting || !"11".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("折旧审计与原动作结果不一致");
            }
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, proof.occurredAtIso(),
                proof.hasSourceKey() ? () -> scope.bindDepreciationSuccess(proof) : null, archive, proof.requiresNewSource());
        }

        public long appendBankReconciliation(com.fms.fund.BankReconciliationService.BankAuditProof proof) {
            return appendBankReconciliation(proof, null);
        }

        public long appendBankReconciliation(com.fms.fund.BankReconciliationService.BankAuditProof proof,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive) {
            if (proof == null || assetSaveAutoPosting || !"12".equals(action.moduleCode())
                || !proof.matches(action.actionType(), action.targetType(), action.targetCode())) {
                throw sanitize("银行对账审计与实际写入不一致");
            }
            return appendSuccessInternal(proof.beforeSnapshot(), proof.afterSnapshot(), proof.occurredAtIso(),
                () -> scope.bindBankReconciliation(proof), archive, proof.isNewImport());
        }

        long appendAssetSaveAutoPostingSuccess(String beforeSnapshot, String afterSnapshot) {
            if (!assetSaveAutoPosting) throw sanitize("审计上下文不是资产保存自动制证用途");
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, occurredAtIso, null);
        }

        private long appendSuccessInternal(String beforeSnapshot, String afterSnapshot,
            String eventTime, Runnable bindSource) {
            return appendSuccessInternal(beforeSnapshot, afterSnapshot, eventTime, bindSource, null, false);
        }

        private long appendSuccessInternal(String beforeSnapshot, String afterSnapshot, String eventTime, Runnable bindSource,
            com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive archive, boolean requireNewSource) {
            requireOriginAndActive();
            if (!state.compareAndSet(ACTIVE, SUCCESS_APPEND_IN_PROGRESS)) {
                throw sanitize("普通企业审计上下文已使用");
            }
            long persistedEventId = eventId;
            try {
                if (bindSource != null) bindSource.run();
                TenantAuditEventRow row = new TenantAuditEventRow(eventId, subject.tenantCode(), subject.tenantName(),
                    "USER", subject.operatorUserId(), subject.operatorUsername(), subject.operatorRealName(),
                    subject.clientIp(), action.moduleCode(), action.actionType(), action.targetType(), action.targetCode(),
                    action.changeSummary(), beforeSnapshot, afterSnapshot, 0, null, eventTime);
                scope.requireAuditSession(sessions);
                requireIdentityGuard(withSql(scope, () -> mapper.lockBusinessIdentity(scope)));
                Long found = null;
                if (bindSource != null) {
                    var source = scope.beginIdentityComparison();
                    found = archive == null ? matchingBusinessEvent(row, source) : archive.reusable(scope, row, source,
                        cursor -> withSql(scope, () -> mapper.findBusinessSourceCandidates(scope, cursor)));
                }
                if (found != null) {
                    if (requireNewSource) throw sanitize("新登记的业务对象已存在同源审计");
                    persistedEventId = found;
                } else if (withSql(scope, () -> mapperAppendSuccess(row)) != 1) {
                    throw sanitize("普通企业成功审计追加行数不符");
                }
                scope.requireAuditSession(sessions);
            } catch (RuntimeException failed) {
                state.compareAndSet(SUCCESS_APPEND_IN_PROGRESS, SUCCESS_APPEND_FAILED);
                if (failed instanceof com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged changed) throw changed;
                throw sanitize("普通企业成功审计追加失败");
            } catch (Error failed) {
                state.compareAndSet(SUCCESS_APPEND_IN_PROGRESS, SUCCESS_APPEND_FAILED);
                throw failed;
            }
            if (!state.compareAndSet(SUCCESS_APPEND_IN_PROGRESS, SUCCESS_WRITTEN)) {
                state.compareAndSet(SUCCESS_APPEND_IN_PROGRESS, SUCCESS_APPEND_FAILED);
                throw sanitize("普通企业成功审计追加状态无效");
            }
            return persistedEventId;
        }

        private Long matchingBusinessEvent(TenantAuditEventRow proposed, TenantTableRouteService.AuditSourceColumns source) {
            return TenantAuditSourceComparison.findReusableEvent(proposed, source,
                cursor -> withSql(scope, () -> mapper.findArchivedBusinessSources(scope, cursor)),
                cursor -> withSql(scope, () -> mapper.findBusinessSourceCandidates(scope, cursor)));
        }

        /** 在原事务仍有效时冻结最小失败事实；不能读取异常、请求或回滚后的业务状态。 */
        public FailureIntent toFailureIntent(FailureFacts facts) {
            int expectedState = requireOriginForFailureIntent();
            Objects.requireNonNull(facts, "普通企业失败审计事实不能为空");
            Long currentTenantId;
            String currentTenantCode;
            try {
                currentTenantId = scope.getTenantId();
                currentTenantCode = scope.getTenantCode();
            } catch (RuntimeException invalidScope) {
                throw sanitize("普通企业失败审计原追加能力已失效");
            }
            if (!Objects.equals(subject.tenantId(), currentTenantId)
                || !Objects.equals(subject.tenantCode(), currentTenantCode)) {
                throw sanitize("普通企业失败审计原主体身份已变化");
            }
            String actionType = assetSaveAutoPosting ? ASSET_SAVE_FAILURE_ACTION : action.actionType();
            String changeSummary = assetSaveAutoPosting ? ASSET_SAVE_FAILURE_ACTION : action.changeSummary();
            TenantAuditEventRow row = new TenantAuditEventRow(eventId, subject.tenantCode(), subject.tenantName(),
                "USER", subject.operatorUserId(), subject.operatorUsername(), subject.operatorRealName(),
                subject.clientIp(), action.moduleCode(), actionType, action.targetType(), action.targetCode(),
                changeSummary, facts.beforeSnapshot(), facts.afterSnapshot(), 0, null, occurredAtIso);
            if (!state.compareAndSet(expectedState, FAILURE_INTENT_CREATED)) {
                throw sanitize("普通企业审计上下文已使用");
            }
            return new FailureIntent(subject.tenantId(), subject.tenantCode(), subject.operatorUserId(),
                subject.operatorUsername(), row, originThreadId, completion, assetSaveAutoPosting);
        }

        private int mapperAppendSuccess(TenantAuditEventRow row) {
            return mapper.appendSuccess(scope, row);
        }

        private void requireOriginAndActive() {
            if (Thread.currentThread().getId() != originThreadId
                || completion.status() != -1
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || state.get() != ACTIVE) {
                throw sanitize("普通企业审计上下文已失效");
            }
        }

        private int requireOriginForFailureIntent() {
            int currentState = state.get();
            if (Thread.currentThread().getId() != originThreadId
                || completion.status() != -1
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || currentState != ACTIVE) {
                throw sanitize("普通企业审计上下文已失效");
            }
            return currentState;
        }

        private void requireSuccessAuditBeforeCommit() {
            if (Thread.currentThread().getId() != originThreadId
                || completion.status() != -1
                || state.get() != SUCCESS_WRITTEN) {
                throw sanitize("普通企业业务事务提交前必须恰好完成成功审计追加");
            }
        }
    }

    /** 仅由Context生成；只携带事件快照和原完成标记，不持Route、scope、连接或锁。 */
    public static final class FailureIntent {
        private static final int WAITING_FOR_COMPLETION = 0;
        private static final int ROLLED_BACK_READY = 1;
        private static final int CLAIMED = 2;

        private final Long tenantId;
        private final String tenantCode;
        private final Long userId;
        private final String username;
        private final TenantAuditEventRow row;
        private final long originThreadId;
        private final CompletionMarker completion;
        private final boolean assetSaveAutoPosting;
        private final AtomicInteger state = new AtomicInteger(WAITING_FOR_COMPLETION);

        private FailureIntent(Long tenantId, String tenantCode, Long userId, String username,
            TenantAuditEventRow row, long originThreadId, CompletionMarker completion,
            boolean assetSaveAutoPosting) {
            this.tenantId = Objects.requireNonNull(tenantId);
            this.tenantCode = Objects.requireNonNull(tenantCode);
            this.userId = Objects.requireNonNull(userId);
            this.username = Objects.requireNonNull(username);
            this.row = Objects.requireNonNull(row);
            this.originThreadId = originThreadId;
            this.completion = Objects.requireNonNull(completion);
            this.assetSaveAutoPosting = assetSaveAutoPosting;
        }

        public Long getTenantId() { return tenantId; }
        public String getTenantCode() { return tenantCode; }
        public Long getUserId() { return userId; }
        public String getUsername() { return username; }

        /** Route仅能在Writer确认原事务回滚和资源解绑后消费。 */
        public void claimAfterRollback() {
            if (Thread.currentThread().getId() != originThreadId
                || completion.status() != TransactionSynchronization.STATUS_ROLLED_BACK
                || !state.compareAndSet(ROLLED_BACK_READY, CLAIMED)) {
                throw sanitize("失败审计意图尚未就绪或已消费");
            }
        }

        private void markRolledBackReady() {
            if (Thread.currentThread().getId() != originThreadId
                || completion.status() != TransactionSynchronization.STATUS_ROLLED_BACK
                || !state.compareAndSet(WAITING_FOR_COMPLETION, ROLLED_BACK_READY)) {
                throw sanitize("失败审计意图事务完成状态无效");
            }
        }

        @Override public String toString() { return "普通企业审计失败意图（身份与事实不回显）"; }
    }
}
