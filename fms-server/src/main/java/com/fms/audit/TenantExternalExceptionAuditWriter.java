package com.fms.audit;

import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantUserFactsReader;
import com.fms.crossauth.CrossTenantAuthorizationService;
import com.fms.external.ExternalExceptionService.AuditAction;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import com.fms.external.ExternalExceptionService.AuditIntent;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantDirectoryMapper;
import com.fms.tenant.TenantLifecycleFenceException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 外部异常重处理和恢复外部管理的封闭成功审计。 */
@Service
public final class TenantExternalExceptionAuditWriter {
    private static final String ACTION = "external:exception:handle";
    private final DataSource source;
    private final SqlSessionTemplate sessions;
    private final CurrentTenantUserFactsReader users;
    private final CurrentTenantEffectivePermissionsReader permissions;
    private final CrossTenantAuthorizationService crossAccess;

    public TenantExternalExceptionAuditWriter(DataSource source, SqlSessionTemplate sessions,
        CurrentTenantUserFactsReader users, CurrentTenantEffectivePermissionsReader permissions,
        CrossTenantAuthorizationService crossAccess) {
        this.source = Objects.requireNonNull(source);
        this.sessions = Objects.requireNonNull(sessions);
        this.users = Objects.requireNonNull(users);
        this.permissions = Objects.requireNonNull(permissions);
        this.crossAccess = Objects.requireNonNull(crossAccess);
    }

    public Pending begin(AuditAction action) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw rejected();
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE
            || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder holder)) throw rejected();
        var request = RequestContextHolder.getRequestAttributes();
        if (!(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null
            || servlet.getRequest().getRemoteAddr() == null || servlet.getRequest().getRemoteAddr().isBlank()) throw rejected();
        var pending = new Pending(action, holder, servlet);
        TransactionSynchronizationManager.registerSynchronization(pending);
        return pending;
    }

    private void appendSuccess(Pending pending, AuditIntent intent) {
        pending.requireCurrent();
        if (intent == null || pending.appendStarted || intent.action() != pending.action) throw rejected();
        pending.appendStarted = true;
        intent.claim();
        var principal = intent.operator();
        TenantCodeValidator.requireValid(intent.tenantCode());
        TenantCodeValidator.requireValid(principal.homeTenantCode());
        if ("system".equalsIgnoreCase(intent.tenantCode()) || "system".equalsIgnoreCase(principal.homeTenantCode())
            || principal.userId() <= 0 || !intent.tenantCode().equals(principal.tenantCode())) throw rejected();
        var actor = users.requireCurrentHomeUserFacts();
        var roles = permissions.readCurrentHomePermissions();
        String actionPermission = switch (intent.action()) {
            case REPROCESS, TAKEOVER -> ACTION;
            case RESTORE -> "external_document:restore_external_management";
        };
        if (!Objects.equals(actor.getUserId(), principal.userId()) || !Objects.equals(actor.getUsername(), principal.username())
            || !principal.homeTenantCode().equals(roles.homeTenantCode()) || !Objects.equals(roles.userId(), principal.userId())
            || roles.forAction(actionPermission).isEmpty()) throw rejected();
        if (principal.isCrossTenant()) {
            if (principal.homeTenantCode().equals(principal.tenantCode())
                || !crossAccess.hasEffectiveAssignment(principal.crossAuthorizationId(), principal.userId(),
                    principal.tenantCode(), principal.homeTenantCode())
                || !crossAccess.hasEffectiveApplicationPermission(principal.tenantCode(), principal.homeTenantCode(),
                    principal.userId(), actionPermission)) throw rejected();
        } else if (!principal.homeTenantCode().equals(principal.tenantCode())) throw rejected();
        var directory = sessions.getMapper(TenantDirectoryMapper.class).findDirectory(intent.tenantCode());
        if (directory == null) throw rejected();
        directory.requireConsistent();
        if (!Objects.equals(directory.getId(), intent.tenantId()) || !intent.tenantCode().equals(directory.getTenantCode())
            || !"enabled".equals(directory.getStatus())) throw rejected();
        try (Scope scope = new Scope(intent, pending)) {
            var mapper = sessions.getMapper(TenantExternalExceptionAuditMapper.class);
            var id = mapper.allocateId(scope);
            if (id == null || id.signum() <= 0 || id.bitLength() > 63) throw rejected();
            var action = intent.action();
            scope.row = new TenantAuditEventRow(id.longValueExact(), directory.getTenantCode(), directory.getTenantName(),
                "USER", actor.getUserId(), actor.getUsername(), actor.getRealName(), pending.clientIp,
                "17", action.actionType(), action.targetType(), Long.toString(intent.targetId()), action.actionType(),
                intent.before(), intent.after(), principal.isCrossTenant() ? 1 : 0,
                principal.isCrossTenant() ? principal.homeTenantCode() : null,
                Instant.now().truncatedTo(ChronoUnit.SECONDS).toString());
            if (!List.of(1).equals(mapper.lockIdentity(scope))) throw rejected();
            scope.confirmLock();
            if (scope.sourceColumns.eventKey() != null && TenantAuditSourceComparison.findReusableEvent(
                scope.row, scope.sourceColumns, cursor -> mapper.findArchivedSources(scope, cursor),
                cursor -> mapper.findSourceCandidates(scope, cursor)) != null) {
                throw new TenantLifecycleFenceException("新受理的重处理请求已存在同源审计");
            }
            if (mapper.append(scope, scope.row) != 1) throw rejected();
            scope.requireCurrent();
            pending.completed = intent;
        }
    }

    /** 从业务首写前持续绑定原事务，请求结束前仍须完成同连接审计。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public final class Pending implements TransactionSynchronization {
        private final AuditAction action;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Connection physical;
        private final ServletRequestAttributes request;
        private final String clientIp;
        private final Thread owner = Thread.currentThread();
        private final org.springframework.security.core.context.SecurityContext security = SecurityContextHolder.getContext();
        private final org.springframework.security.core.Authentication authentication = security.getAuthentication();
        private AuditIntent completed;
        private boolean suspended, appendStarted;

        private Pending(AuditAction action, ConnectionHolder holder, ServletRequestAttributes request) {
            this.action = Objects.requireNonNull(action);
            this.holder = holder;
            this.connection = holder.getConnection();
            this.physical = DataSourceUtils.getTargetConnection(connection);
            this.request = request;
            this.clientIp = request.getRequest().getRemoteAddr();
            requireCurrent();
        }

        public void appendSuccess(AuditIntent intent) { TenantExternalExceptionAuditWriter.this.appendSuccess(this, intent); }

        @Override public void suspend() { suspended = true; }
        @Override public void resume() { suspended = false; }

        @Override public void beforeCommit(boolean readOnly) {
            if (readOnly || completed == null) throw rejected();
            requireCurrent();
            completed.requireCurrent();
        }

        private void requireCurrent() {
            if (suspended || owner != Thread.currentThread()
                || SecurityContextHolder.getContext() != security || security.getAuthentication() != authentication
                || authentication == null || !authentication.isAuthenticated()
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || TransactionSynchronizationManager.getResource(source) != holder
                || !holder.isSynchronizedWithTransaction() || holder.getConnection() != connection
                || sessions.getConnection() != connection || DataSourceUtils.getTargetConnection(connection) != physical
                || RequestContextHolder.getRequestAttributes() != request
                || !clientIp.equals(request.getRequest().getRemoteAddr())) throw rejected();
            try {
                if (connection.isClosed() || physical.isClosed() || physical.getAutoCommit()
                    || physical.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) throw rejected();
            } catch (SQLException invalid) { throw rejected(); }
        }

        @Override public String toString() { return "Pending[外部异常审计能力不回显]"; }
    }

    public static Scope requireAllocation(Scope scope) {
        if (scope == null) throw rejected();
        scope.requireCurrent();
        if (scope.allocated) throw rejected();
        scope.allocated = true;
        return scope;
    }

    public static Scope requireIdentityLock(Scope scope) {
        if (scope == null) throw rejected();
        scope.requireCurrent();
        if (!scope.allocated || scope.row == null || scope.lockClaimed) throw rejected();
        scope.lockClaimed = true;
        return scope;
    }

    public static Scope requireAppend(Scope scope, TenantAuditEventRow row) {
        if (scope == null) throw rejected();
        scope.requireCurrent();
        if (!scope.locked || scope.appended || row == null || row != scope.row) throw rejected();
        scope.appended = true;
        return scope;
    }

    public static Scope requireSourceComparison(Scope scope) {
        if (scope == null) throw rejected();
        scope.requireCurrent();
        if (!scope.locked || scope.appended || scope.sourceColumns.eventKey() == null) throw rejected();
        return scope;
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public final class Scope implements AutoCloseable {
        private final AuditIntent intent;
        private final Pending pending;
        private final AuditSourceColumns sourceColumns;
        private boolean active = true, allocated, lockClaimed, locked, appended;
        private TenantAuditEventRow row;

        private Scope(AuditIntent intent, Pending pending) {
            this.intent = intent;
            this.pending = pending;
            this.sourceColumns = AuditSourceColumns.forTenant(intent.sourceIdentity(), intent.tenantId());
            requireCurrent();
        }

        public String getAuditEventTable() { requireCurrent(); return intent.tenantCode().toLowerCase(Locale.ROOT) + "_audit_event"; }
        public String getAuditIdentityGuardTable() { requireCurrent(); return intent.tenantCode().toLowerCase(Locale.ROOT) + "_audit_identity_guard"; }
        public String getAuditArchiveIndexTable() {
            requireSourceComparison(this);
            return intent.tenantCode().toLowerCase(Locale.ROOT) + "_audit_archive_index";
        }
        public AuditSourceColumns getSourceColumns() {
            requireCurrent();
            if (!locked) throw rejected();
            return sourceColumns;
        }
        private void confirmLock() { requireCurrent(); if (!lockClaimed || locked) throw rejected(); locked = true; }
        private void requireCurrent() {
            if (!active) throw rejected();
            pending.requireCurrent();
            intent.requireCurrent();
        }
        @Override public void close() { active = false; }
        @Override public String toString() { return "Scope[外部异常固定审计能力不回显]"; }
    }

    private static TenantLifecycleFenceException rejected() { return new TenantLifecycleFenceException("外部异常成功审计条件不满足"); }
}
