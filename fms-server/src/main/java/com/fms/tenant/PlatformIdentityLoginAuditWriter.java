package com.fms.tenant;

import com.fms.auth.AuthService;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionTemplate;

/** 未知账号登录没有认证行，只能追加一条独立公共失败事件。 */
@Service
public class PlatformIdentityLoginAuditWriter {
    private final PlatformIdentityAuditMapper mapper;
    private final DataSource primaryDataSource;
    private final TransactionTemplate auditTransaction;
    private final TenantTableRouteService routes;
    private org.mybatis.spring.SqlSessionTemplate loginSessions;
    private PlatformCreationArchivePrefetcher archivePrefetcher;

    @Autowired
    void setLoginSessions(org.mybatis.spring.SqlSessionTemplate sessions) {
        this.loginSessions = java.util.Objects.requireNonNull(sessions);
    }

    @Autowired
    void setArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = java.util.Objects.requireNonNull(archivePrefetcher);
    }

    public PlatformIdentityLoginAuditWriter(PlatformIdentityAuditMapper mapper,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource) {
        this(mapper, transactionManager, primaryDataSource, null);
    }

    @Autowired
    public PlatformIdentityLoginAuditWriter(PlatformIdentityAuditMapper mapper,
        PlatformTransactionManager transactionManager, DataSource primaryDataSource,
        TenantTableRouteService routes) {
        this.mapper = mapper;
        this.primaryDataSource = primaryDataSource;
        this.routes = routes;
        this.auditTransaction = new TransactionTemplate(transactionManager);
        this.auditTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.auditTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.auditTransaction.setReadOnly(false);
    }

    public void appendUnknownLogin(AuthService.IdentityLoginAuditIntent intent) {
        if (intent == null) throw new TenantLifecycleFenceException("未知账号登录审计意图缺失");
        try {
            Long eventId = auditTransaction.execute(status -> {
                AuthService.IdentityLoginAuditAppendScope scope = intent.openAppendScope(primaryDataSource);
                try {
                    PlatformIdentityAuditMapper checkedMapper = loginMapper();
                    BigInteger generated = checkedMapper.allocateUnknownLoginId(scope);
                    long checkedId = scope.acceptAllocatedEventId(generated);
                    scope.confirmIdentityLock(checkedMapper.lockLoginIdentity(scope));
                    if (checkedMapper.appendUnknownLogin(scope, checkedId) != 1) throw new IllegalStateException();
                    return checkedId;
                } finally {
                    scope.close();
                }
            });
            if (eventId == null || eventId <= 0) throw new IllegalStateException();
        } catch (RuntimeException ignored) {
            throw new TenantLifecycleFenceException("未知账号登录审计未确认");
        }
    }

    public void appendKnownLogin(AuthService.IdentityLoginAuditIntent intent) {
        appendKnownLogin(intent, null);
    }

    public RecoveryArchive prefetchRecovery(AuthService.RecoveryAuditArchiveSource source) {
        if (source == null || archivePrefetcher == null) throw new TenantLifecycleFenceException("恢复归档读取未接线");
        return new RecoveryArchive(source, archivePrefetcher.prefetch(source));
    }

    public void appendRecovery(AuthService.IdentityLoginAuditIntent intent, RecoveryArchive archive) {
        if (archive == null) throw new TenantLifecycleFenceException("恢复审计归档核对缺失");
        appendKnownLogin(intent, archive);
    }

    public static final class RecoveryArchive {
        private final AuthService.RecoveryAuditArchiveSource source;
        private final PlatformCreationArchivePrefetcher.Prepared prepared;

        private RecoveryArchive(AuthService.RecoveryAuditArchiveSource source, PlatformCreationArchivePrefetcher.Prepared prepared) {
            this.source = source;
            this.prepared = prepared;
        }
    }

    private void appendKnownLogin(AuthService.IdentityLoginAuditIntent intent, RecoveryArchive archive) {
        if (intent == null) throw new TenantLifecycleFenceException("已知账号登录审计意图缺失");
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("已知账号登录审计需要原可写事务");
        }
        var appended = new java.util.concurrent.atomic.AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !appended.get()) throw new TenantLifecycleFenceException("已知账号登录审计未完成，禁止提交");
            }
        });
        AuthService.IdentityLoginAuditAppendScope scope = intent.openAppendScope(primaryDataSource);
        try {
            PlatformIdentityAuditMapper checkedMapper = loginMapper();
            BigInteger generated = checkedMapper.allocateKnownLoginId(scope);
            long checkedId = scope.acceptAllocatedEventId(generated);
            scope.confirmIdentityLock(checkedMapper.lockLoginIdentity(scope));
            if (scope.hasRecoverySource() != (archive != null)) throw new TenantLifecycleFenceException("恢复审计来源不一致");
            Long originalEventId = archive == null ? null : archive.prepared.reusableRecovery(scope,
                recoveryEvent(scope, checkedId), archive.source, cursor -> checkedMapper.findRecoveryCandidates(scope, cursor));
            if (originalEventId != null) {
                scope.completeRecoveryReuse(originalEventId);
            } else if (checkedMapper.appendKnownLogin(scope, checkedId) != 1) {
                throw new TenantLifecycleFenceException("已知账号登录审计追加行数不符");
            }
            appended.set(true);
        } finally {
            scope.close();
        }
    }

    private static PlatformAuditIdentityComparison.Event recoveryEvent(AuthService.IdentityLoginAuditAppendScope scope, long checkedId) {
        var source = scope.getSourceColumns();
        var identity = new PlatformAuditIdentityComparison.Identity(source.namespace(), source.eventKey(),
            source.subeventPresent(), source.subeventKey(), source.identityHash());
        var identityFacts = new PlatformAuditIdentityComparison.IdentityFacts(scope.getSubjectUserId(), scope.getSubjectUsername(), null);
        return new PlatformAuditIdentityComparison.Event(checkedId, null, scope.getActorKind(), scope.getOperatorUserId(),
            scope.getOperatorUsername(), scope.getOperatorRealName(), scope.getClientIp(), "auth", scope.getActionType(),
            scope.getTargetType(), scope.getTargetCode(), null, scope.getChangeSummary(),
            PlatformAuditIdentityComparison.currentJsonObject(scope.getBeforeState()),
            PlatformAuditIdentityComparison.currentJsonObject(scope.getAfterState()), null, scope.getOccurredAtIso(), null, identity, identityFacts);
    }

    static PlatformAuditIdentityComparison.Event event(PlatformIdentityAuditMapper.RecoveryCandidate row) {
        if (row == null || row.eventId() == null || row.createTime() == null) {
            throw new TenantLifecycleFenceException("公共身份审计原行不可核");
        }
        var identity = new PlatformAuditIdentityComparison.Identity(row.sourceNamespace(), row.sourceEventKey(),
            row.sourceSubeventPresent(), row.sourceSubeventKey(), row.sourceIdentityHash());
        var identityFacts = new PlatformAuditIdentityComparison.IdentityFacts(row.subjectUserId(), row.subjectUsername(), row.attemptedUsername());
        return new PlatformAuditIdentityComparison.Event(row.eventId(), null, row.actorKind(), row.operatorUserId(),
            row.operatorUsername(), row.operatorRealName(), row.clientIp(), row.moduleCode(), row.actionType(), row.targetType(),
            row.targetCode(), null, row.changeSummary(), PlatformAuditIdentityComparison.rawJson(row.beforeState()),
            PlatformAuditIdentityComparison.rawJson(row.afterState()), null, row.occurredAtIso(), row.createTime(), identity, identityFacts);
    }

    private PlatformIdentityAuditMapper loginMapper() {
        var sessions = loginSessions;
        if (sessions == null || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(TransactionSynchronizationManager.getResource(primaryDataSource)
                instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("登录审计缺少原主会话");
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != primaryDataSource
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("登录审计不属于原主事务");
        }
        return sessions.getMapper(PlatformIdentityAuditMapper.class);
    }

    /** 调用方已在唯一REQUIRES_NEW事务内；此路径不再嵌套事务，也不使用登录事件scope。 */
    public long appendPermissionDeniedInCurrentTransaction(
        PlatformIdentityAuthorizationReader.PlatformManagementActor actor, String moduleCode, String targetType,
        String targetCode, String changeSummary, String beforeState, String afterState) {
        if (routes == null || actor == null || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
            || !(TransactionSynchronizationManager.getResource(primaryDataSource)
                instanceof org.springframework.jdbc.datasource.ConnectionHolder)) {
            throw new TenantLifecycleFenceException("平台权限拒绝审计缺少RC可写事务或当前profile");
        }
        TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope =
            routes.currentPlatformPermissionDeniedAuditAppend(actor, moduleCode, targetType, targetCode,
                changeSummary, beforeState, afterState);
        try {
            BigInteger generated = withSql(scope, () -> mapper.allocatePermissionDeniedId(scope));
            long eventId = requirePositiveLong(generated);
            var row = new PlatformPermissionDeniedAuditRow(eventId, scope.getOperatorUserId(),
                scope.getOperatorUsername(), scope.getOperatorRealName(), scope.getClientIp(),
                scope.getModuleCode(), scope.getActionType(), scope.getTargetType(), scope.getTargetCode(),
                scope.getChangeSummary(), scope.getBeforeState(), scope.getAfterState(),
                Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            requireIdentityGuard(withSql(scope, () -> mapper.lockPermissionDeniedIdentity(scope)));
            if (withSql(scope, () -> mapper.appendPermissionDenied(scope, row)) != 1) {
                throw new TenantLifecycleFenceException("平台权限拒绝审计追加行数不符");
            }
            return eventId;
        } finally {
            scope.close();
        }
    }

    private static long requirePositiveLong(BigInteger value) {
        if (value == null || value.signum() <= 0 || value.bitLength() > 63) {
            throw new TenantLifecycleFenceException("平台权限拒绝审计事件编号无效");
        }
        return value.longValueExact();
    }

    private static void requireIdentityGuard(java.util.List<Integer> rows) {
        if (!java.util.List.of(1).equals(rows)) throw new TenantLifecycleFenceException("平台审计身份锁锚缺失或事实不一致");
    }

    private static <T> T withSql(TenantTableRouteService.PlatformPermissionDeniedAuditAppendScope scope,
        java.util.function.Supplier<T> operation) {
        scope.beforeSql();
        Throwable primaryFailure = null;
        try { return operation.get(); }
        catch (RuntimeException | Error failure) { primaryFailure = failure; throw failure; }
        finally {
            try { scope.afterSql(); }
            catch (RuntimeException | Error afterFailure) {
                if (primaryFailure == null) throw afterFailure;
                if (primaryFailure != afterFailure) primaryFailure.addSuppressed(afterFailure);
            }
        }
    }

    public record PlatformPermissionDeniedAuditRow(long eventId, long operatorUserId, String operatorUsername,
        String operatorRealName, String clientIp, String moduleCode, String actionType, String targetType,
        String targetCode, String changeSummary, String beforeState, String afterState, String occurredAtIso) {
        public PlatformPermissionDeniedAuditRow {
            if (eventId <= 0 || operatorUserId <= 0 || !text(operatorUsername, 1024)
                || !text(operatorRealName, 1024) || !text(clientIp, 128) || !text(moduleCode, 64)
                || !"权限拒绝".equals(actionType) || !text(targetType, 64) || !text(targetCode, 160)
                || !text(changeSummary, 1024) || !objectJson(beforeState) || !objectJson(afterState)
                || occurredAtIso == null || occurredAtIso.length() != 20) {
                throw new IllegalArgumentException("平台权限拒绝审计行无效");
            }
        }
        private static boolean text(String value, int max) {
            return value != null && !value.isBlank() && value.codePointCount(0, value.length()) <= max
                && StandardCharsets.UTF_8.newEncoder().canEncode(value);
        }
        private static boolean objectJson(String value) {
            if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) return false;
            try {
                com.fasterxml.jackson.databind.JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(value);
                return node != null && node.isObject();
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) { return false; }
        }
        @Override public String toString() { return "PlatformPermissionDeniedAuditRow[审计事实不回显]"; }
    }
}
