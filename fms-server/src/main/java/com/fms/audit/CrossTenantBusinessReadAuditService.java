package com.fms.audit;

import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.auth.PrimaryTransactionContexts;
import com.fms.auth.TenantUserFactsRow;
import com.fms.common.exception.BusinessException;
import com.fms.crossauth.CrossTenantCurrentGrantReader;
import com.fms.crossauth.CrossTenantPermission;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantLifecycleFenceRepository;
import com.fms.tenant.TenantLifecycleFenceState;
import com.fms.tenant.TenantStatus;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import com.fms.tenant.PlatformCreationArchivePrefetcher;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantVoucherArchive;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 已获准跨企业读取的同事务审计证明、读取与追加。 */
@Service
public class CrossTenantBusinessReadAuditService {
    public enum Action {
        TRIAL_BALANCE("ledger:balance_view", CrossTenantPermission.QUERY,
            "ledger", "QUERY", "ledger_view", "trial_balance"),
        AUDIT_LOG_QUERY("audit:view", CrossTenantPermission.AUDIT,
            "audit_log", "QUERY", "audit_log", "event_list"),
        AUDIT_LOG_DETAIL("audit:view", CrossTenantPermission.AUDIT,
            "audit_log", "DETAIL", "audit_log", "event_detail"),
        VOUCHER_REVIEW_LIST("voucher:review", CrossTenantPermission.REVIEW,
            "07", "QUERY", "VOUCHER_REVIEW", "review_list"),
        VOUCHER_REVIEW_DETAIL("voucher:review", CrossTenantPermission.REVIEW,
            "07", "DETAIL", "VOUCHER_REVIEW", "review_detail"),
        VOUCHER_REVIEW_APPROVE("voucher:review", CrossTenantPermission.REVIEW,
            "07", "STATUS", "VOUCHER", ""),
        VOUCHER_REVIEW_BATCH_APPROVE("voucher:review", CrossTenantPermission.REVIEW,
            "07", "STATUS", "VOUCHER", ""),
        VOUCHER_REVIEW_RETURN("voucher:review", CrossTenantPermission.REVIEW,
            "07", "STATUS", "VOUCHER", "");

        private boolean voucherWrite() {
            return this == VOUCHER_REVIEW_APPROVE || this == VOUCHER_REVIEW_BATCH_APPROVE || this == VOUCHER_REVIEW_RETURN;
        }

        private final String actionPermission;
        private final CrossTenantPermission crossPermission;
        private final String moduleCode;
        private final String actionType;
        private final String targetType;
        private final String targetCode;

        Action(String actionPermission, CrossTenantPermission crossPermission,
            String moduleCode, String actionType, String targetType, String targetCode) {
            this.actionPermission = actionPermission;
            this.crossPermission = crossPermission;
            this.moduleCode = moduleCode;
            this.actionType = actionType;
            this.targetType = targetType;
            this.targetCode = targetCode;
        }
    }

    private final TransactionTemplate transaction;
    private final CurrentTenantUserFactsReader userFacts;
    private final CurrentTenantEffectivePermissionsReader currentPermissions;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TenantDirectoryMapper directories;
    private final CrossTenantCurrentGrantReader currentGrants;
    private final CrossTenantBusinessReadAuditMapper auditMapper;
    private final PrimaryTransactionContexts transactions;
    private final SqlSessionTemplate sessions;
    private final com.fms.auth.CurrentActionAvailabilityReader actionAvailability;
    private org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> crossIdentityServices;
    private com.fms.tenant.TenantTransactionWriteLock crossVoucherWriteLock;
    private org.springframework.beans.factory.ObjectProvider<com.fms.wecom.WecomNoticeBindingService> wecomNoticeBindings;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    @Autowired
    void setArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = Objects.requireNonNull(archivePrefetcher);
    }

    @Autowired
    void setWecomNoticeBindings(org.springframework.beans.factory.ObjectProvider<com.fms.wecom.WecomNoticeBindingService> bindings) {
        this.wecomNoticeBindings = bindings;
    }

    @Autowired
    void setCrossVoucherWriteLock(com.fms.tenant.TenantTransactionWriteLock lock) {
        this.crossVoucherWriteLock = lock;
    }

    @Autowired
    void setCrossIdentityServices(org.springframework.beans.factory.ObjectProvider<com.fms.auth.AuthService> services) {
        this.crossIdentityServices = services;
    }

    public CrossTenantBusinessReadAuditService(PlatformTransactionManager transactionManager,
        CurrentTenantUserFactsReader userFacts, CurrentTenantEffectivePermissionsReader currentPermissions,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        CrossTenantCurrentGrantReader currentGrants, CrossTenantBusinessReadAuditMapper auditMapper) {
        this(transactionManager, userFacts, currentPermissions, lifecycleFence, directories, currentGrants,
            auditMapper, null, null);
    }

    public CrossTenantBusinessReadAuditService(PlatformTransactionManager transactionManager,
        CurrentTenantUserFactsReader userFacts, CurrentTenantEffectivePermissionsReader currentPermissions,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        CrossTenantCurrentGrantReader currentGrants, CrossTenantBusinessReadAuditMapper auditMapper,
        PrimaryTransactionContexts transactions, SqlSessionTemplate sessions) {
        this(transactionManager, userFacts, currentPermissions, lifecycleFence, directories, currentGrants,
            auditMapper, transactions, sessions, null);
    }

    @Autowired
    public CrossTenantBusinessReadAuditService(PlatformTransactionManager transactionManager,
        CurrentTenantUserFactsReader userFacts, CurrentTenantEffectivePermissionsReader currentPermissions,
        TenantLifecycleFenceRepository lifecycleFence, TenantDirectoryMapper directories,
        CrossTenantCurrentGrantReader currentGrants, CrossTenantBusinessReadAuditMapper auditMapper,
        PrimaryTransactionContexts transactions, SqlSessionTemplate sessions,
        com.fms.auth.CurrentActionAvailabilityReader actionAvailability) {
        this.transaction = new TransactionTemplate(Objects.requireNonNull(transactionManager));
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.userFacts = Objects.requireNonNull(userFacts);
        this.currentPermissions = Objects.requireNonNull(currentPermissions);
        this.lifecycleFence = Objects.requireNonNull(lifecycleFence);
        this.directories = Objects.requireNonNull(directories);
        this.currentGrants = Objects.requireNonNull(currentGrants);
        this.auditMapper = Objects.requireNonNull(auditMapper);
        this.transactions = transactions;
        this.sessions = sessions;
        this.actionAvailability = actionAvailability;
    }

    /** 为当前认证主体计算菜单和请求入口的动作；目标业务仍须在自己的事务核对对象和字段。 */
    public Set<String> currentAuthenticatedCrossActions() {
        if (transactions == null || sessions == null) throw new IllegalStateException("跨企当前事实读取未装配");
        return transactions.execute(transaction, status -> {
            try (var binding = transactions.requireCurrent()) {
                JwtUserPrincipal principal = currentPrincipal();
                if (!principal.isCrossTenant() || principal.crossAuthorizationId() == null
                    || principal.crossAuthorizationId() <= 0 || principal.homeTenantCode() == null
                    || principal.tenantCode() == null || principal.homeTenantCode().equals(principal.tenantCode())) return Set.of();
                var locked = lockAndReadDirectories(principal.homeTenantCode(), principal.tenantCode(), false);
                var home = locked.get(principal.homeTenantCode());
                var target = locked.get(principal.tenantCode());
                var lifecycle = new CrossTenantIdentityLifecycle(binding, sessions, principal, home, target);
                requireCurrentPublicIdentity(binding, lifecycle);
                var actor = userFacts.requireCurrentHomeUserFacts();
                if (actor == null || !Objects.equals(principal.userId(), actor.getUserId())
                    || !Objects.equals(currentMemberUsername(principal), actor.getUsername())
                    || !Integer.valueOf(1).equals(actor.getEnabled()) || !Integer.valueOf(0).equals(actor.getDeleted())) return Set.of();
                var grant = currentGrants.findCurrentVersionedGrant(principal.crossAuthorizationId(), principal.userId(),
                    sessions, binding).orElse(null);
                if (grant == null || grant.sourceTenantId() != target.state().tenantId()
                    || grant.targetTenantId() != home.state().tenantId()
                    || !grant.sourceTenantCode().equals(principal.tenantCode())
                    || !grant.targetTenantCode().equals(principal.homeTenantCode())) return Set.of();
                var today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
                var relationshipVersion = grant.relationshipVersion();
                var assignmentVersion = grant.assignmentVersion();
                Set<String> actions = new java.util.TreeSet<>();
                boolean unknown = false;
                for (var action : com.fms.auth.CrossTenantActionCode.values()) {
                    if (!grant.allowsPackageAction(action, today)) continue;
                    var source = new AuthenticatedModuleSource(lifecycle, action);
                    var module = com.fms.tenant.TenantModuleAvailability.readForAuthenticatedAction(source, binding, sessions);
                    if (!module.enabledFor(lifecycle.targetId, lifecycle.targetCode, action.moduleCode(), binding,
                            sessions.getConnection())) continue;
                    if (actionAvailability == null) throw new IllegalStateException("跨企业动作发布事实未装配");
                    var opening = actionAvailability.openingForVersions(action, module, binding, relationshipVersion, assignmentVersion);
                    if (opening == com.fms.auth.CurrentActionAvailabilityReader.Opening.OPEN) actions.add(action.code());
                    else if (opening == com.fms.auth.CurrentActionAvailabilityReader.Opening.UNKNOWN) unknown = true;
                }
                requireCurrentPublicIdentity(binding, lifecycle);
                grant.revalidate();
                if (actions.isEmpty() && unknown) throw new BusinessException(90130006, "当前跨企业动作开放事实不可核",
                    HttpStatus.SERVICE_UNAVAILABLE);
                return Set.copyOf(actions);
            }
        });
    }
    public <T> T withReadAudit(Action action, String requestedTenantCode, Supplier<T> read) {
        Objects.requireNonNull(read, "读取回调不能为空");
        return execute(action, requestedTenantCode, CrossTenantBusinessReadAuditService::defaultCriteria,
            proof -> read.get());
    }

    public <T> T withAuditLogRead(Action action, String requestedTenantCode,
        TenantAuditEventQueryMapper.Criteria criteria, Function<Proof, T> read) {
        return withAuditLogRead(action, requestedTenantCode, () -> criteria, read);
    }

    public <T> T withAuditLogRead(Action action, String requestedTenantCode,
        Supplier<TenantAuditEventQueryMapper.Criteria> criteria, Function<Proof, T> read) {
        if (action != Action.AUDIT_LOG_QUERY && action != Action.AUDIT_LOG_DETAIL) {
            throw new IllegalArgumentException("审计日志读取动作无效");
        }
        return execute(action, requestedTenantCode, criteria, read);
    }

    public <T> T withVoucherReviewList(String requestedTenantCode, Function<Proof, T> read) {
        return execute(Action.VOUCHER_REVIEW_LIST, requestedTenantCode,
            CrossTenantBusinessReadAuditService::defaultCriteria, read);
    }

    public <T> T withVoucherReviewDetail(String requestedTenantCode, Function<Proof, T> read) {
        return execute(Action.VOUCHER_REVIEW_DETAIL, requestedTenantCode,
            CrossTenantBusinessReadAuditService::defaultCriteria, read);
    }
    public <T> T withVoucherReviewApproval(String requestedTenantCode, Function<Proof, T> write) {
        return execute(Action.VOUCHER_REVIEW_APPROVE, requestedTenantCode,
            CrossTenantBusinessReadAuditService::defaultCriteria, write);
    }

    public <T> T withVoucherReviewBatchApproval(String requestedTenantCode, Function<Proof, T> write) {
        return execute(Action.VOUCHER_REVIEW_BATCH_APPROVE, requestedTenantCode,
            CrossTenantBusinessReadAuditService::defaultCriteria, write);
    }
    public <T> T withVoucherReviewReturn(String requestedTenantCode, Function<Proof, T> write) {
        return execute(Action.VOUCHER_REVIEW_RETURN, requestedTenantCode,
            CrossTenantBusinessReadAuditService::defaultCriteria, write);
    }
    private <T> T execute(Action action, String requestedTenantCode,
        Supplier<TenantAuditEventQueryMapper.Criteria> criteria, Function<Proof, T> read) {
        if (!Objects.requireNonNull(action).voucherWrite()) {
            return executeAttempt(action, requestedTenantCode, criteria, read, false, Map.of());
        }
        if (archivePrefetcher == null) throw new IllegalStateException("跨企凭证归档读取未装配");
        List<VoucherArchiveSource> sources;
        try {
            executeAttempt(action, requestedTenantCode, criteria, read, true, Map.of());
            throw new IllegalStateException("跨企凭证归档准备未返回来源");
        } catch (VoucherArchivePlanRequired plan) {
            sources = plan.sources;
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            Map<AuditEventIdentity, TenantVoucherArchive> archives = new HashMap<>();
            for (var source : sources) {
                if (archives.putIfAbsent(source.identity(), archivePrefetcher.prefetchTenantVoucher(source)) != null) {
                    throw new IllegalStateException("跨企凭证归档来源重复");
                }
            }
            try {
                return executeAttempt(action, requestedTenantCode, criteria, read, false, archives);
            } catch (ArchiveSnapshotChanged changed) {
                // 原业务已回滚，保持同一复核请求重取归档原文。
                continue;
            }
        }
        throw new TenantLifecycleFenceException("跨企凭证审计归档候选已变化，请重试");
    }

    private <T> T executeAttempt(Action action, String requestedTenantCode,
        Supplier<TenantAuditEventQueryMapper.Criteria> criteria, Function<Proof, T> read,
        boolean planningArchives, Map<AuditEventIdentity, TenantVoucherArchive> archives) {
        Objects.requireNonNull(action, "跨企业读取用途不能为空");
        Objects.requireNonNull(criteria, "跨企业审计查询条件提供器不能为空");
        Objects.requireNonNull(read, "业务读取回调不能为空");
        TenantCodeValidator.requireValid(requestedTenantCode);
        if (transactions == null || sessions == null) throw new IllegalStateException("跨企业读取缺少原主事务证明");
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("跨企业读取审计会话不可用");
        }
        var completion = new AuditTransactionCompletion();
        try {
        T response = transactions.execute(transaction, status -> {
            completion.observe();
            var completed = new java.util.concurrent.atomic.AtomicBoolean();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !completed.get()) throw new IllegalStateException("跨企业读取审计尚未完成");
                }
            });
            try (var binding = transactions.requireCurrent()) {
                binding.assertBound(sessions.getConnection());
                CrossVoucherNoticePreparation preparation = action == Action.VOUCHER_REVIEW_RETURN
                    ? prepareCrossVoucherCandidate(requestedTenantCode, binding) : null;
                var noticeBindings = preparation == null || wecomNoticeBindings == null ? null : wecomNoticeBindings.getIfAvailable();
                if (preparation != null && noticeBindings == null) throw new IllegalStateException("跨企凭证通知准备未装配");
                try (com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared prepared = preparation == null
                        ? null : noticeBindings.prepareCrossVoucher(preparation)) {
                    VerifiedRead verified = verifyCurrentRead(action, requestedTenantCode, binding);
                    if (preparation != null) preparation.requireActualTarget(verified.target());
                    Proof proof = new Proof(verified.target().getTenantCode(),
                        Objects.requireNonNull(criteria.get(), "跨企业审计查询条件不能为空"), binding, sessions,
                        verified.versionedGrant(), action, verified.target().getId(), prepared, planningArchives);
                    try {
                    T result;
                    if (verified.versionedGrant() == null) {
                        result = read.apply(proof);
                    } else {
                        if (actionAvailability == null) throw new IllegalStateException("跨企业动作发布事实未装配");
                        requireCurrentPublicIdentity(binding, verified.identityLifecycle());
                        var grant = verified.versionedGrant();
                        String relationshipVersion = grant.relationshipVersion();
                        String assignmentVersion = grant.assignmentVersion();
                        var targetAction = proof.permitsModuleAction(com.fms.auth.CrossTenantActionCode.AUDIT_VIEW)
                            ? com.fms.auth.CrossTenantActionCode.AUDIT_VIEW : com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW;
                        var module = targetAction == com.fms.auth.CrossTenantActionCode.AUDIT_VIEW
                            ? com.fms.tenant.TenantModuleAvailability.readForCrossAudit(proof, grant, binding, sessions)
                            : com.fms.tenant.TenantModuleAvailability.readForCrossVoucherReview(proof, grant, binding, sessions);
                        if (!module.enabledFor(verified.target().getId(), verified.target().getTenantCode(),
                            targetAction.moduleCode(), binding, sessions.getConnection())) throw forbidden();
                        try (var context = actionAvailability.bindContext(module, binding, relationshipVersion);
                             var memberContext = actionAvailability.bindContext(module, binding, assignmentVersion)) {
                            var published = actionAvailability.resolveActionAvailability(targetAction.code(), context);
                            var memberPublished = actionAvailability.resolveActionAvailability(targetAction.code(), memberContext);
                            if (targetAction == com.fms.auth.CrossTenantActionCode.AUDIT_VIEW) {
                                proof.auditScope = com.fms.crossauth.CrossTenantBusinessScope.requireCurrentAction(
                                    proof, grant, binding, sessions, module, published, memberPublished);
                            } else {
                                published.requireOpen();
                                memberPublished.requireOpen();
                                proof.enableVoucherRead(module, published, memberPublished);
                            }
                            result = read.apply(proof);
                            requireCurrentPublicIdentity(binding, verified.identityLifecycle());
                            TenantUserFactsRow actorNow = userFacts.requireCurrentHomeUserFacts();
                            if (!Objects.equals(verified.actor().getUserId(), actorNow.getUserId())
                                || !Objects.equals(verified.actor().getUsername(), actorNow.getUsername())
                                || !Objects.equals(verified.actor().getRealName(), actorNow.getRealName())
                                || !Integer.valueOf(1).equals(actorNow.getEnabled())
                                || !Integer.valueOf(0).equals(actorNow.getDeleted())) throw forbidden();
                            if (proof.auditScope != null) {
                                proof.requireAuditRead();
                            } else {
                                grant.revalidate();
                                if (!module.enabledFor(verified.target().getId(), verified.target().getTenantCode(),
                                    targetAction.moduleCode(), binding, sessions.getConnection())) throw forbidden();
                                published.requireOpen();
                                memberPublished.requireOpen();
                            }
                        }
                    }
                    if (planningArchives) throw new VoucherArchivePlanRequired(proof.plannedArchiveSources);
                    var mapper = sessions.getMapper(CrossTenantBusinessReadAuditMapper.class);
                    var intents = action.voucherWrite() ? proof.requireVoucherWriteIntents() : List.<com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent>of();
                    int count = action.voucherWrite() ? intents.size() : 1;
                    List<Command> commands = new java.util.ArrayList<>(count);
                    var sourcesSeen = new java.util.HashSet<AuditEventIdentity>();
                    for (int i = 0; i < count; i++) {
                        long eventId = requireEventId(mapper.allocateId(proof));
                        proof.bindEventId(eventId);
                        var intent = action.voucherWrite() ? intents.get(i) : null;
                        var row = createAuditRow(eventId, action, verified, proof, intent);
                        var identity = intent == null ? null : intent.sourceIdentity();
                        if (identity != null && (!sourcesSeen.add(identity) || !archives.containsKey(identity))) {
                            throw new TenantLifecycleFenceException("跨企凭证审计来源已变化，请刷新后重试");
                        }
                        var source = AuditSourceColumns.forTenant(identity, proof.targetTenantId);
                        commands.add(new Command(proof, row, source, identity == null ? null : archives.get(identity)));
                    }
                    if (!sourcesSeen.equals(archives.keySet())) throw new TenantLifecycleFenceException("跨企凭证审计来源集合已变化");
                    if (!List.of(1).equals(mapper.lockIdentity(proof))) {
                        throw new IllegalStateException("跨企业读取审计锁锚不可用");
                    }
                    proof.confirmLock();
                    for (Command command : commands) {
                        Long originalEventId = command.archive == null ? null : command.archive.reusable(command,
                            cursor -> mapper.findSourceCandidates(command, cursor));
                        if (originalEventId != null) {
                            command.completeReuse(originalEventId);
                        } else if (mapper.append(command) != 1) {
                            throw new IllegalStateException("跨企业读取审计追加未写入唯一一行");
                        }
                    }
                    proof.requireAuditComplete();
                    completed.set(true);
                    return result;
                    } finally {
                        proof.close();
                    }
                }
            }
        });
        completion.requireCommitted();
        return response;
        } catch (VoucherArchivePlanRequired | ArchiveSnapshotChanged retry) {
            if (!completion.rolledBack()) {
                throw new TenantLifecycleFenceException("跨企凭证事务状态未确认");
            }
            throw retry;
        }
    }

    private VerifiedRead verifyCurrentRead(Action action, String targetTenantCode,
        PrimaryTransactionContexts.CurrentTransaction binding) {
        JwtUserPrincipal principal = currentPrincipal();
        if (!principal.isCrossTenant() || principal.tenantCode() == null
            || !targetTenantCode.equals(principal.tenantCode()) || principal.homeTenantCode() == null
            || principal.homeTenantCode().equals(targetTenantCode)) {
            throw forbidden();
        }
        TenantCodeValidator.requireValid(principal.homeTenantCode());
        Map<String, LockedDirectory> locked = lockAndReadDirectories(principal.homeTenantCode(), targetTenantCode, action.voucherWrite());
        LockedDirectory home = locked.get(principal.homeTenantCode());
        LockedDirectory target = locked.get(targetTenantCode);

        CrossTenantIdentityLifecycle identityLifecycle = action == Action.TRIAL_BALANCE ? null
            : new CrossTenantIdentityLifecycle(binding, sessions, principal, home, target);
        if (identityLifecycle != null) requireCurrentPublicIdentity(binding, identityLifecycle);
        TenantUserFactsRow actor = userFacts.requireCurrentHomeUserFacts();
        if (!Objects.equals(principal.userId(), actor.getUserId())
            || !Objects.equals(action == Action.TRIAL_BALANCE ? principal.username() : currentMemberUsername(principal), actor.getUsername())) throw forbidden();

        if (action != Action.TRIAL_BALANCE) {
            var targetAction = action == Action.AUDIT_LOG_QUERY || action == Action.AUDIT_LOG_DETAIL
                ? com.fms.auth.CrossTenantActionCode.AUDIT_VIEW
                : com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW;
            var grant = currentGrants.findCurrentVersionedGrant(principal.crossAuthorizationId(), actor.getUserId(),
                sessions, binding).orElseThrow(CrossTenantBusinessReadAuditService::forbidden);
            if (grant.sourceTenantId() != target.state().tenantId()
                || !grant.sourceTenantCode().equals(target.directory().getTenantCode())
                || grant.targetTenantId() != home.state().tenantId()
                || !grant.targetTenantCode().equals(home.directory().getTenantCode())
                || !grant.allowsPackageAction(targetAction,
                    LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))) throw forbidden();
            return new VerifiedRead(actor, principal.crossAuthorizationId(), home.directory(), target.directory(),
                peerAddress(), grant, identityLifecycle);
        }

        CurrentTenantEffectivePermissionsReader.CurrentHomePermissions roles = currentPermissions.readCurrentHomePermissions();
        if (!principal.homeTenantCode().equals(roles.homeTenantCode())
            || !Objects.equals(principal.userId(), roles.userId())
            || roles.forAction(action.actionPermission).isEmpty()) throw forbidden();
        CrossTenantCurrentGrantReader.CurrentGrant grant = currentGrants.findCurrentGrant(
            principal.crossAuthorizationId(), actor.getUserId()).orElseThrow(CrossTenantBusinessReadAuditService::forbidden);
        if (grant.sourceTenantId() != target.state().tenantId()
            || !grant.sourceTenantCode().equals(target.directory().getTenantCode())
            || grant.targetTenantId() != home.state().tenantId()
            || !grant.targetTenantCode().equals(home.directory().getTenantCode())
            || !grant.allows(action.crossPermission, LocalDate.now())) throw forbidden();
        return new VerifiedRead(actor, grant.authorizationId(), home.directory(), target.directory(), peerAddress(), null, null);
    }

    /** 原认证来源与安全版本必须在同一主事务核实；企业成员状态不代公共身份。 */
    private void requireCurrentPublicIdentity(PrimaryTransactionContexts.CurrentTransaction binding,
            CrossTenantIdentityLifecycle lifecycle) {
        var auth = crossIdentityServices == null ? null : crossIdentityServices.getIfAvailable();
        if (auth == null || lifecycle == null) throw new BusinessException(90150005, "跨企业主体当前资格暂不可核", HttpStatus.SERVICE_UNAVAILABLE);
        auth.requireCurrentCrossPublicIdentity(binding, sessions, lifecycle);
    }
    private Map<String, LockedDirectory> lockAndReadDirectories(String homeCode, String targetCode, boolean voucherWrite) {
        if (voucherWrite) {
            if (crossVoucherWriteLock == null) throw new IllegalStateException("跨企凭证原写锁未装配");
            crossVoucherWriteLock.requireExclusiveLifecycleAvailable(targetCode);
        }
        Map<String, LockedDirectory> locked = new HashMap<>();
        List.of(homeCode, targetCode).stream().sorted(Comparator.naturalOrder()).forEach(code -> {
            TenantLifecycleFenceState state = voucherWrite && code.equals(targetCode)
                ? lifecycleFence.lockForUpdate(code) : lifecycleFence.lockForShare(code);
            if (state == null || !code.equals(state.tenantCode()) || state.status() != TenantStatus.enabled
                || state.tenantId() <= 0) {
                throw new TenantLifecycleFenceException("跨企业读取涉及的生命周期身份不可用");
            }
            TenantDirectoryRow directory = directories.findDirectory(code);
            if (directory == null || !code.equals(directory.getTenantCode())
                || directory.getId() == null || state.tenantId() != directory.getId()
                || !TenantStatus.enabled.name().equals(directory.getStatus())) {
                throw new TenantLifecycleFenceException("跨企业读取涉及的目录与生命周期事实不一致");
            }
            locked.put(code, new LockedDirectory(state, directory));
        });
        if (voucherWrite) crossVoucherWriteLock.lockExclusiveLifecycle(targetCode);
        return Map.copyOf(locked);
    }

    private TenantAuditEventRow createAuditRow(long eventId, Action action, VerifiedRead verified, Proof proof,
            com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent writeIntent) {
        String summary = switch (action) {
            case TRIAL_BALANCE -> "跨企业试算平衡查询";
            case AUDIT_LOG_QUERY -> "跨企业审计日志查询";
            case AUDIT_LOG_DETAIL -> "跨企业审计日志详情查看";
            case VOUCHER_REVIEW_LIST -> "跨企业待复核凭证列表查看";
            case VOUCHER_REVIEW_DETAIL -> "跨企业待复核凭证详情查看";
            case VOUCHER_REVIEW_APPROVE, VOUCHER_REVIEW_BATCH_APPROVE -> "复核凭证";
            case VOUCHER_REVIEW_RETURN -> "退回凭证";
        } + "；授权ID=" + verified.authorizationId();
        String targetType = action.targetType;
        String targetCode = action.targetCode;
        if (action == Action.VOUCHER_REVIEW_LIST || action == Action.VOUCHER_REVIEW_DETAIL) {
            var source = proof.requireVoucherReadIntent();
            targetType = source.targetType();
            targetCode = source.targetCode();
        }
        String before = "{}";
        String after = "{\"authorizationId\":" + verified.authorizationId() + ",\"result\":\"success\"}";
        if (action.voucherWrite()) {
            var source = Objects.requireNonNull(writeIntent);
            targetType = "VOUCHER";
            targetCode = Long.toString(source.targetVoucherId());
            before = source.beforeSnapshot();
            after = source.afterSnapshot();
            summary = action == Action.VOUCHER_REVIEW_RETURN ? "退回凭证" : "复核凭证";
        }
        return new TenantAuditEventRow(eventId, verified.target().getTenantCode(), verified.target().getTenantName(),
            "USER", verified.actor().getUserId(), verified.actor().getUsername(), verified.actor().getRealName(),
            verified.clientIp(), action.moduleCode, action.actionType, targetType, targetCode,
            summary, before, after, 1, verified.home().getTenantCode(),
            Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
    }

    private static TenantAuditEventQueryMapper.Criteria defaultCriteria() {
        String now = Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        return new TenantAuditEventQueryMapper.Criteria("0001-01-01T00:00:00Z", "9999-12-31T23:59:59Z",
            now, TenantAuditEventQueryMapper.ArchivePart.ALL, "", "", "", "", null);
    }

    private String peerAddress() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)
            || attributes.getRequest() == null || attributes.getRequest().getRemoteAddr() == null
            || attributes.getRequest().getRemoteAddr().isBlank()) {
            throw new TenantLifecycleFenceException("缺少可信HTTP连接对端地址");
        }
        return attributes.getRequest().getRemoteAddr();
    }

    private static long requireEventId(BigInteger id) {
        if (id == null) throw new IllegalStateException("跨企业读取审计事件键不可用");
        try {
            long value = id.longValueExact();
            if (value <= 0) throw new IllegalStateException("跨企业读取审计事件键无效");
            return value;
        } catch (ArithmeticException invalid) {
            throw new IllegalStateException("跨企业读取审计事件键超出范围");
        }
    }

    private static String currentMemberUsername(JwtUserPrincipal principal) {
        if (principal == null) throw forbidden();
        if ("wecom-session".equals(principal.authenticationSource())) {
            if (principal.wecomSession() == null || principal.wecomSession().memberUsername() == null
                || principal.wecomSession().memberUsername().isBlank()) throw forbidden();
            return principal.wecomSession().memberUsername();
        }
        if ("password-session".equals(principal.authenticationSource()) && principal.username() != null
            && !principal.username().isBlank()) return principal.username();
        throw forbidden();
    }
    private static JwtUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        return principal;
    }

    private static BusinessException forbidden() {
        return new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
    }

    private CrossVoucherNoticePreparation prepareCrossVoucherCandidate(String requested,
            PrimaryTransactionContexts.CurrentTransaction binding) {
        JwtUserPrincipal principal = currentPrincipal();
        if (!principal.isCrossTenant() || !Objects.equals(requested, principal.tenantCode())
            || principal.homeTenantCode() == null || principal.homeTenantCode().equals(requested)) throw forbidden();
        TenantDirectoryRow candidate = directories.findDirectory(requested);
        if (candidate == null || candidate.getId() == null || candidate.getId() <= 0
            || !requested.equals(candidate.getTenantCode())) throw forbidden();
        return new CrossVoucherNoticePreparation(binding, sessions, principal, candidate.getId(), requested);
    }

    /** 仅为03锁登记提供候选；不是授权、凭证结果或通知意图。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class CrossVoucherNoticePreparation {
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext context;
        private final Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long tenantId;
        private final String tenantCode;
        private CrossVoucherNoticePreparation(PrimaryTransactionContexts.CurrentTransaction binding,
                SqlSessionTemplate sessions, JwtUserPrincipal principal, long tenantId, String tenantCode) {
            this.binding = binding; this.sessions = sessions; this.principal = principal;
            this.tenantId = tenantId; this.tenantCode = tenantCode;
            this.context = SecurityContextHolder.getContext(); this.authentication = context.getAuthentication();
            requireBound(sessions.getConnection(), binding);
        }
        public void requireBound(java.sql.Connection connection, PrimaryTransactionContexts.CurrentTransaction consumer) {
            if (owner != Thread.currentThread() || consumer == null || tenantId <= 0
                || context != SecurityContextHolder.getContext() || context.getAuthentication() != authentication
                || authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() != principal
                || !principal.isCrossTenant() || !tenantCode.equals(principal.tenantCode())
                || sessions.getConnection() != connection) throw new IllegalStateException("跨企通知候选绑定已失效");
            binding.assertBound(connection);
            consumer.assertBound(connection);
        }
        public long sourceTenantId() { requireBound(sessions.getConnection(), binding); return tenantId; }
        public String sourceTenantCode() { requireBound(sessions.getConnection(), binding); return tenantCode; }
        private void requireActualTarget(TenantDirectoryRow actual) {
            requireBound(sessions.getConnection(), binding);
            if (actual == null || !Long.valueOf(tenantId).equals(actual.getId())
                || !tenantCode.equals(actual.getTenantCode())) throw new IllegalStateException("跨企通知候选与锁后目标不一致");
        }
        @Override public String toString() { return "跨企凭证通知登记候选"; }
    }
    private record LockedDirectory(TenantLifecycleFenceState state, TenantDirectoryRow directory) { }

    /** 仅可为已核双边、本人及分配的单个动作读取授权方模块。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class AuthenticatedModuleSource {
        private final CrossTenantIdentityLifecycle lifecycle;
        private final com.fms.auth.CrossTenantActionCode action;
        private AuthenticatedModuleSource(CrossTenantIdentityLifecycle lifecycle, com.fms.auth.CrossTenantActionCode action) {
            this.lifecycle = lifecycle;
            this.action = action;
        }
        public boolean permits(com.fms.auth.CrossTenantActionCode expected,
                PrimaryTransactionContexts.CurrentTransaction consumer, SqlSessionTemplate sessions) {
            lifecycle.requireHome(consumer, sessions, lifecycle.principal);
            return action == expected;
        }
        public com.fms.auth.CrossTenantActionCode action() { return action; }
        public long tenantId() { return lifecycle.targetId; }
        public String tenantCode() { return lifecycle.targetCode; }
    }

    private record VerifiedRead(TenantUserFactsRow actor, long authorizationId,
        TenantDirectoryRow home, TenantDirectoryRow target, String clientIp,
        CrossTenantCurrentGrantReader.VersionedGrant versionedGrant, CrossTenantIdentityLifecycle identityLifecycle) { }

    /** 双边生命周期SQL与目录已核后的本人认证只读来源；不能构造企业业务权。 */
    public static final class CrossTenantIdentityLifecycle {
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final JwtUserPrincipal principal;
        private final org.springframework.security.core.context.SecurityContext securityContext;
        private final Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private final long homeId;
        private final String homeCode;
        private final long targetId;
        private final String targetCode;

        private CrossTenantIdentityLifecycle(PrimaryTransactionContexts.CurrentTransaction binding,
                SqlSessionTemplate sessions, JwtUserPrincipal principal, LockedDirectory home, LockedDirectory target) {
            this.binding = Objects.requireNonNull(binding);
            this.sessions = Objects.requireNonNull(sessions);
            this.principal = Objects.requireNonNull(principal);
            this.securityContext = SecurityContextHolder.getContext();
            this.authentication = securityContext.getAuthentication();
            this.homeId = home.state().tenantId();
            this.homeCode = home.directory().getTenantCode();
            this.targetId = target.state().tenantId();
            this.targetCode = target.directory().getTenantCode();
            requireHome(binding, sessions, principal);
        }

        public long requireHome(PrimaryTransactionContexts.CurrentTransaction consumer,
                SqlSessionTemplate expected, JwtUserPrincipal current) {
            if (owner != Thread.currentThread() || consumer != binding || expected != sessions || current != principal
                || SecurityContextHolder.getContext() != securityContext || securityContext.getAuthentication() != authentication
                || authentication == null || !authentication.isAuthenticated() || authentication.getPrincipal() != principal
                || !principal.isCrossTenant() || homeId <= 0 || targetId <= 0 || homeId == targetId
                || !Objects.equals(homeCode, principal.homeTenantCode())
                || !Objects.equals(targetCode, principal.tenantCode()) || Objects.equals(homeCode, targetCode)) {
                throw new IllegalStateException("跨企业公共身份生命周期来源不可核");
            }
            binding.assertBound(sessions.getConnection());
            return homeId;
        }
    }

    private static final class VoucherArchivePlanRequired extends RuntimeException {
        private final List<VoucherArchiveSource> sources;
        private VoucherArchivePlanRequired(List<VoucherArchiveSource> sources) { this.sources = List.copyOf(sources); }
    }

    /** 复核权限及实际锁定凭证核定后签出的归档来源，跨事务仅限原请求。 */
    public static final class VoucherArchiveSource {
        private final AuditEventIdentity identity;
        private final long tenantId;
        private final String tenantCode;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security = SecurityContextHolder.getContext();
        private final Authentication authentication = security.getAuthentication();
        private final org.springframework.web.context.request.RequestAttributes request = RequestContextHolder.getRequestAttributes();

        private VoucherArchiveSource(Proof proof, AuditEventIdentity identity) {
            proof.requireBound();
            this.identity = Objects.requireNonNull(identity);
            this.tenantId = proof.targetTenantId;
            this.tenantCode = proof.targetTenantCode;
            requireCurrent();
        }

        public AuditEventIdentity identity() { requireCurrent(); return identity; }
        public long tenantId() { requireCurrent(); return tenantId; }
        public String tenantCode() { requireCurrent(); return tenantCode; }

        public void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || !principal.isCrossTenant()
                || !tenantCode.equals(principal.tenantCode())
                || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("跨企凭证归档来源已失效");
            }
        }

        public boolean matchesCommand(Command command) {
            requireCurrent();
            command.requireComparison();
            var source = command.getSourceColumns();
            var expected = AuditSourceColumns.forTenant(identity, tenantId);
            return Objects.equals(source.tenantOwnerId(), tenantId) && tenantCode.equals(command.getRow().tenantCode())
                && java.util.Arrays.equals(expected.namespace(), source.namespace())
                && java.util.Arrays.equals(expected.eventKey(), source.eventKey())
                && Objects.equals(expected.subeventPresent(), source.subeventPresent())
                && java.util.Arrays.equals(expected.subeventKey(), source.subeventKey())
                && java.util.Arrays.equals(expected.identityHash(), source.identityHash());
        }
    }

    public static final class Proof {
        private final String targetTenantCode;
        private final TenantAuditEventQueryMapper.Criteria criteria;
        private final PrimaryTransactionContexts.CurrentTransaction binding;
        private final SqlSessionTemplate sessions;
        private final CrossTenantCurrentGrantReader.VersionedGrant moduleGrant;
        private final Action purpose;
        private final long targetTenantId;
        private final com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared voucherNoticePrepared;
        private final boolean planningArchives;
        private final List<VoucherArchiveSource> plannedArchiveSources = new java.util.ArrayList<>();
        private final Thread owner = Thread.currentThread();
        private boolean active = true, allocationClaimed, lockClaimed, locked, appendClaimed;
        private com.fms.crossauth.CrossTenantBusinessScope auditScope;
        private com.fms.tenant.TenantModuleAvailability voucherModule;
        private com.fms.auth.CurrentActionAvailabilityReader.Availability voucherPublication;
        private com.fms.auth.CurrentActionAvailabilityReader.Availability memberVoucherPublication;
        private com.fms.voucher.VoucherService.CrossVoucherReviewReadIntent voucherReadIntent;
        private final List<com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent> voucherWriteIntents = new java.util.ArrayList<>();
        private final List<Long> eventIds = new java.util.ArrayList<>();
        private int appended;

        private Proof(String targetTenantCode, TenantAuditEventQueryMapper.Criteria criteria,
            PrimaryTransactionContexts.CurrentTransaction binding, SqlSessionTemplate sessions,
            CrossTenantCurrentGrantReader.VersionedGrant moduleGrant, Action purpose, Long targetTenantId,
            com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared voucherNoticePrepared, boolean planningArchives) {
            TenantCodeValidator.requireValid(targetTenantCode);
            this.targetTenantCode = targetTenantCode;
            this.criteria = Objects.requireNonNull(criteria);
            this.binding = Objects.requireNonNull(binding);
            this.sessions = Objects.requireNonNull(sessions);
            this.moduleGrant = moduleGrant;
            this.purpose = Objects.requireNonNull(purpose);
            if (targetTenantId == null || targetTenantId <= 0) throw new IllegalArgumentException("跨企目标身份无效");
            this.targetTenantId = targetTenantId;
            this.voucherNoticePrepared = voucherNoticePrepared;
            this.planningArchives = planningArchives;
            requireBound();
        }

        public boolean isPlanningVoucherArchive() {
            requireBound();
            return planningArchives && purpose.voucherWrite();
        }

        public void captureVoucherArchiveSource(com.fms.voucher.VoucherService.CrossVoucherArchiveIntent intent) {
            if (!isPlanningVoucherArchive() || intent == null || lockClaimed || allocationClaimed) {
                throw new TenantLifecycleFenceException("跨企凭证归档准备阶段不可用");
            }
            AuditEventIdentity identity = intent.sourceFor(this);
            if (identity != null) plannedArchiveSources.add(new VoucherArchiveSource(this, identity));
        }

        /** 01只可复用本次已核双方、成员、关系和原事务，不能在审计锚后反读模块。 */
        public void requireModuleSource(CrossTenantCurrentGrantReader.VersionedGrant grant,
            PrimaryTransactionContexts.CurrentTransaction consumer, SqlSessionTemplate expected) {
            requireBound();
            if (moduleGrant == null || moduleGrant != grant || consumer != binding || expected != sessions
                || lockClaimed || locked || appendClaimed) {
                throw new IllegalStateException("跨企业模块证明不属于原读取阶段");
            }
        }

        public boolean permitsModuleAction(com.fms.auth.CrossTenantActionCode action) {
            requireBound();
            return switch (purpose) {
                case AUDIT_LOG_QUERY, AUDIT_LOG_DETAIL -> action == com.fms.auth.CrossTenantActionCode.AUDIT_VIEW;
                case VOUCHER_REVIEW_LIST, VOUCHER_REVIEW_DETAIL, VOUCHER_REVIEW_APPROVE, VOUCHER_REVIEW_BATCH_APPROVE, VOUCHER_REVIEW_RETURN -> action == com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW;
                default -> false;
            };
        }
        private void enableVoucherRead(com.fms.tenant.TenantModuleAvailability module,
            com.fms.auth.CurrentActionAvailabilityReader.Availability publication,
            com.fms.auth.CurrentActionAvailabilityReader.Availability memberPublication) {
            requireBound();
            if (permitsModuleAction(com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW)) {
                if (voucherModule != null || voucherPublication != null || memberVoucherPublication != null)
                    throw new IllegalStateException("跨企凭证读取证明已签发");
                voucherModule = Objects.requireNonNull(module);
                voucherPublication = Objects.requireNonNull(publication);
                memberVoucherPublication = Objects.requireNonNull(memberPublication);
            }
        }

        private void requireVoucherReviewCapability() {
            requireBound();
            if (!permitsModuleAction(com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW)
                || moduleGrant == null || voucherModule == null || voucherPublication == null || memberVoucherPublication == null
                || lockClaimed || locked || appendClaimed) {
                throw new IllegalStateException("跨企凭证复核读取证明不可用");
            }
            if (!moduleGrant.allowsPackageAction(com.fms.auth.CrossTenantActionCode.VOUCHER_REVIEW,
                    LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")))
                || !voucherModule.enabledFor(targetTenantId, targetTenantCode, com.fms.tenant.TenantQueryModels.ModuleCode.generalLedger,
                    binding, sessions.getConnection())) throw forbidden();
            voucherPublication.requireOpen();
            memberVoucherPublication.requireOpen();
        }

        public void requireVoucherReviewSource() {
            requireVoucherReviewCapability();
            if (purpose != Action.VOUCHER_REVIEW_LIST && purpose != Action.VOUCHER_REVIEW_DETAIL) {
                throw new IllegalStateException("跨企凭证复核读取用途不匹配");
            }
        }
        public void requireVoucherReviewWriteSource() {
            requireVoucherReviewCapability();
            if (!purpose.voucherWrite()) throw new IllegalStateException("跨企凭证复核写用途不匹配");
        }
        public boolean voucherWriteAllowsSameAuditor() {
            requireVoucherReviewWriteSource();
            return voucherModule.allowSameAuditorForCrossVoucher(this);
        }
        public boolean isVoucherReviewReturn() {
            requireVoucherReviewWriteSource();
            return purpose == Action.VOUCHER_REVIEW_RETURN;
        }
        public com.fms.wecom.WecomNoticeBindingService.CrossVoucherPrepared voucherReturnNoticePreparation() {
            requireVoucherReviewWriteSource();
            if (purpose != Action.VOUCHER_REVIEW_RETURN) throw new IllegalStateException("不是凭证退回用途");
            return voucherNoticePrepared;
        }
        public long voucherWriteTargetTenantId() { requireVoucherReviewWriteSource(); return targetTenantId; }
        public String voucherWriteTargetTenantCode() { requireVoucherReviewWriteSource(); return targetTenantCode; }
        public long voucherWriteActorUserId() {
            requireVoucherReviewWriteSource();
            return currentPrincipal().userId();
        }
        public String voucherWriteActorUsername() {
            requireVoucherReviewWriteSource();
            return currentMemberUsername(currentPrincipal());
        }
        public String voucherWriteHomeTenantCode() {
            requireVoucherReviewWriteSource();
            return currentPrincipal().homeTenantCode();
        }
        public void bindVoucherWrite(com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent intent) {
            requireVoucherReviewWriteSource();
            if (intent == null || !intent.matches(this, purpose == Action.VOUCHER_REVIEW_RETURN)
                || purpose != Action.VOUCHER_REVIEW_BATCH_APPROVE && !voucherWriteIntents.isEmpty()
                || voucherWriteIntents.stream().anyMatch(item -> item.targetVoucherId() == intent.targetVoucherId())) {
                throw new IllegalStateException("跨企凭证实际写入目标不一致");
            }
            voucherWriteIntents.add(intent);
        }
        private List<com.fms.voucher.VoucherService.CrossVoucherReviewWriteIntent> requireVoucherWriteIntents() {
            requireBound();
            if (voucherWriteIntents.isEmpty() || purpose != Action.VOUCHER_REVIEW_BATCH_APPROVE
                && voucherWriteIntents.size() != 1) throw new IllegalStateException("跨企凭证实际写入事实缺失");
            return List.copyOf(voucherWriteIntents);
        }
        /** 只能消费07私有构造、来源实际读取后形成的目标事实。 */
        public void bindVoucherRead(com.fms.voucher.VoucherService.CrossVoucherReviewReadIntent intent) {
            requireVoucherReviewSource();
            if (voucherReadIntent != null || intent == null
                || !intent.matches(this, purpose == Action.VOUCHER_REVIEW_DETAIL)) {
                throw new IllegalStateException("跨企凭证实际读取目标不一致");
            }
            voucherReadIntent = intent;
        }

        private com.fms.voucher.VoucherService.CrossVoucherReviewReadIntent requireVoucherReadIntent() {
            requireBound();
            if (voucherReadIntent == null) throw new IllegalStateException("跨企凭证实际读取事实缺失");
            return voucherReadIntent;
        }
        public long getVoucherTargetTenantId() { requireVoucherReviewSource(); return targetTenantId; }
        public String getVoucherTargetTenantCode() { requireVoucherReviewSource(); return targetTenantCode; }
        public String getAuditAppendTable() { return auditEventTable(); }

        public String getAuditIdentityGuardTable() {
            requireBound();
            return targetTenantCode.toLowerCase(java.util.Locale.ROOT) + "_audit_identity_guard";
        }

        Proof claimAllocation() {
            requireBound();
            if (allocationClaimed || lockClaimed || locked) throw new IllegalStateException("跨企业审计编号分配顺序无效");
            allocationClaimed = true;
            return this;
        }

        void bindEventId(long value) {
            requireBound();
            if (!allocationClaimed || value <= 0 || eventIds.contains(value)) throw new IllegalStateException("跨企业审计编号无效");
            eventIds.add(value);
            allocationClaimed = false;
        }

        Proof claimLock() {
            requireBound();
            if (eventIds.isEmpty() || allocationClaimed || lockClaimed) throw new IllegalStateException("跨企业审计锁顺序无效");
            lockClaimed = true;
            return this;
        }

        void confirmLock() {
            requireBound();
            if (!lockClaimed || locked) throw new IllegalStateException("跨企业读取审计锁状态无效");
            locked = true;
        }

        Proof claimAppend(TenantAuditEventRow row) {
            requirePendingRow(row);
            appended++;
            appendClaimed = true;
            return this;
        }

        private void requirePendingRow(TenantAuditEventRow row) {
            requireBound();
            if (!locked || row == null || appended >= eventIds.size() || !Objects.equals(eventIds.get(appended), row.eventId())
                || !targetTenantCode.equals(row.tenantCode())) throw new IllegalStateException("跨企业读取审计追加状态无效");
        }

        private void requireAuditComplete() {
            requireBound();
            if (!locked || eventIds.isEmpty() || appended != eventIds.size()) {
                throw new IllegalStateException("跨企业审计事件未全部追加");
            }
        }

        private void requireBound() {
            if (!active || owner != Thread.currentThread()) throw new IllegalStateException("跨企业读取审计证明已失效");
            binding.assertBound(sessions.getConnection());
        }

        private void close() { active = false; }

        public long getAuditHistoryTenantId() {
            requireAuditRead();
            return targetTenantId;
        }

        public String getAuditTenantCode() {
            requireBound();
            TenantCodeValidator.requireValid(targetTenantCode);
            return targetTenantCode;
        }

        public String getAuditQueryTable() {
            requireAuditRead();
            return auditEventTable();
        }

        private void requireAuditRead() {
            requireBound();
            if (auditScope == null) throw new IllegalStateException("跨企业审计查询缺少当前动作范围");
            auditScope.requireAuditRead(this);
        }

        private String auditEventTable() {
            requireBound();
            TenantCodeValidator.requireValid(targetTenantCode);
            return targetTenantCode.toLowerCase(java.util.Locale.ROOT) + "_audit_event";
        }

        public TenantAuditEventQueryMapper.Criteria getCriteria() { requireBound(); return criteria; }
    }

    public static final class Command {
        private final Proof proof;
        private final TenantAuditEventRow row;
        private final AuditSourceColumns sourceColumns;
        private final TenantVoucherArchive archive;

        private Command(Proof proof, TenantAuditEventRow row, AuditSourceColumns sourceColumns, TenantVoucherArchive archive) {
            this.proof = Objects.requireNonNull(proof);
            this.row = Objects.requireNonNull(row);
            this.sourceColumns = Objects.requireNonNull(sourceColumns);
            this.archive = archive;
        }

        public TenantAuditEventRow getRow() { return row; }
        public AuditSourceColumns getSourceColumns() { return sourceColumns; }
        public Proof requireAuditAccess() { return proof; }
        public void requireArchiveComparison() { requireComparison(); }

        Command requireComparison() {
            proof.requirePendingRow(row);
            if (!proof.purpose.voucherWrite() || sourceColumns.eventKey() == null) {
                throw new IllegalStateException("跨企业凭证审计来源不允许判重");
            }
            return this;
        }

        public String getComparisonEventTable() {
            requireComparison();
            return proof.auditEventTable();
        }

        void completeReuse(long originalEventId) {
            requireComparison();
            if (originalEventId <= 0) throw new IllegalStateException("跨企业凭证审计原编号无效");
            proof.claimAppend(row);
        }
    }
}
