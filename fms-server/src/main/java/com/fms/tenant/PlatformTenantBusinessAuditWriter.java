package com.fms.tenant;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.audit.TenantAuditEventRow;
import com.fms.audit.TenantAuditSourceComparison;
import com.fms.tenant.TenantTableRouteService.AuditSourceColumns;
import com.fms.audit.TenantBusinessAuditPort;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.List;
import java.util.Objects;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** 企业创建、重置及删除的独立平台业务审计，仅接受来源私有签发的事实。 */
@Service
public final class PlatformTenantBusinessAuditWriter {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final DataSource source;
    private final SqlSessionTemplate sessions;
    private final PlatformIdentityAuthorizationReader authorization;
    private final PlatformCreationArchivePrefetcher archivePrefetcher;

    public PlatformTenantBusinessAuditWriter(DataSource source, SqlSessionTemplate sessions,
        PlatformIdentityAuthorizationReader authorization) {
        this(source, sessions, authorization, null);
    }

    @Autowired
    public PlatformTenantBusinessAuditWriter(DataSource source, SqlSessionTemplate sessions,
        PlatformIdentityAuthorizationReader authorization, PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.source = Objects.requireNonNull(source);
        this.sessions = Objects.requireNonNull(sessions);
        this.authorization = Objects.requireNonNull(authorization);
        this.archivePrefetcher = archivePrefetcher;
    }

    PlatformCreationArchivePrefetcher.Prepared prefetchCreation(TenantService.CreationAuditPrefetchSource source) {
        if (archivePrefetcher == null) throw invalid();
        return archivePrefetcher.prefetch(source);
    }

    Prepared prepareCreation(TenantService.PlatformCreationAuditIntent intent,
        PlatformCreationArchivePrefetcher.Prepared prefetched) {
        AtomicBoolean appended = registerRequiredAudit();
        Objects.requireNonNull(intent).requireCurrent();
        Objects.requireNonNull(prefetched);
        var existing = intent.actor();
        var current = authorization.requireCurrentTenantCreationActor(intent.automaticInitialization());
        if (!Objects.equals(existing.userId(), current.userId()) || !Objects.equals(existing.username(), current.username())
            || !Objects.equals(existing.realName(), current.realName()) || !Objects.equals(existing.clientIp(), current.clientIp())) {
            throw invalid();
        }
        intent.context().requireMapperSource(source);
        requireSessionConfiguration();
        intent.context().assertBound(sessions.getConnection());
        ObjectNode after = JSON.createObjectNode();
        after.put("tenantId", Long.toString(intent.tenantId()));
        after.put("tenantCode", intent.tenantCode());
        after.put("tenantName", intent.tenantName());
        after.put("initialized", intent.initialized());
        after.put("initialAdminUserId", Long.toString(intent.initialAdminUserId()));
        var identity = new TenantBusinessAuditPort.AuditEventIdentity("tenant.creation.reservation.v1",
            Long.toString(intent.context().getReservationId()), null);
        return prepare(intent::requireCurrent, new Actor(current.userId(), current.username(), current.realName(), current.clientIp()),
            intent.tenantId(), "TENANT_CREATE", "创建企业", "{}", after.toString(), intent.occurredAtIso(), appended,
            identity, prefetched, intent);
    }

    Prepared prepareLifecycle(TenantArchiveService.PlatformLifecycleAuditIntent intent) {
        AtomicBoolean appended = registerRequiredAudit();
        Objects.requireNonNull(intent).requireCurrent();
        var current = authorization.requireCurrentTenantDestructiveActor();
        requireSessionConfiguration();
        if (!Objects.equals(current.clientIp(), intent.clientIp()) || !intent.uses(sessions.getConnection())) throw invalid();
        long tenantId = intent.tenantId();
        String operation = intent.operation();
        int removed = intent.removed();
        String before = lifecycleBefore(intent);
        String after = lifecycleAfter(intent, removed);
        String action = switch (operation) {
            case "RESET" -> "TENANT_DATA_RESET";
            case "DELETE" -> "TENANT_DELETE";
            default -> throw invalid();
        };
        return prepare(intent::requireCurrent, new Actor(current.userId(), current.username(), current.realName(), current.clientIp()),
            tenantId, action, "RESET".equals(operation) ? "重置企业数据" : "删除企业",
            before, after, intent.occurredAtIso(), appended, intent.sourceIdentity(), null, null);
    }

    enum ChangeAction {
        STATUS("TENANT_STATUS_CHANGE"), EDIT("TENANT_UPDATE"), CONFIG("TENANT_CONFIG_UPDATE");

        private final String code;
        ChangeAction(String code) { this.code = code; }
    }

    private static String targetType(String action) {
        return ChangeAction.CONFIG.code.equals(action) ? "TENANT_CONFIG" : "TENANT";
    }

    Change beginChange(Connection connection, ChangeAction action) {
        requireSessionConfiguration();
        if (connection != sessions.getConnection()) throw invalid();
        return new Change(connection, action, currentChangeActor(action), registerRequiredAudit(), registerRequiredAudit());
    }

    private Actor currentChangeActor(ChangeAction action) {
        var current = switch (action) {
            case STATUS -> authorization.requireCurrentTenantStatusActor();
            case EDIT -> authorization.requireCurrentTenantEditActor();
            case CONFIG -> authorization.requireCurrentTenantConfigActor();
        };
        return new Actor(current.userId(), current.username(), current.realName(), current.clientIp());
    }

    final class Change {
        private final Connection connection;
        private final ChangeAction action;
        private final Actor actor;
        private final AtomicBoolean platformAppended, enterpriseAppended;
        private final Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        private final RequestAttributes request = RequestContextHolder.getRequestAttributes();

        private Change(Connection connection, ChangeAction action, Actor actor, AtomicBoolean platformAppended, AtomicBoolean enterpriseAppended) {
            this.connection = connection;
            this.action = action;
            this.actor = actor;
            this.platformAppended = platformAppended;
            this.enterpriseAppended = enterpriseAppended;
        }

        void append(TenantService.ChangeAuditIntent intent) {
            Objects.requireNonNull(intent).requireCurrent();
            if (intent.action() != action || intent.connection() != connection || sessions.getConnection() != connection
                || SecurityContextHolder.getContext().getAuthentication() != authentication
                || RequestContextHolder.getRequestAttributes() != request
                || platformAppended.get() || enterpriseAppended.get()) throw invalid();
            if (!actor.equals(currentChangeActor(action))) throw invalid();
            var enterprise = prepareEnterprise(intent::requireCurrent, actor, intent.tenantId(), intent.tenantCode(),
                intent.tenantName(), intent.auditEventTable(), intent.auditGuardTable(), action.code, intent.summary(), intent.before(), intent.after(),
                intent.occurredAtIso(), enterpriseAppended, intent.auditArchiveIndexTable(), intent.sourceIdentity());
            var platform = prepare(intent::requireCurrent, actor, intent.tenantId(), action.code, intent.summary(), intent.before(), intent.after(),
                intent.occurredAtIso(), platformAppended, intent.sourceIdentity(), null, null);
            enterprise.lockIdentity();
            platform.lockIdentity();
            enterprise.append();
            platform.append();
        }
    }

    PreparedEnterprise prepareEnterpriseLifecycle(TenantArchiveService.PlatformLifecycleAuditIntent intent) {
        AtomicBoolean appended = registerRequiredAudit();
        Objects.requireNonNull(intent).requireCurrent();
        intent.requireCatalogBeforeAudit();
        var current = authorization.requireCurrentTenantDestructiveActor();
        requireSessionConfiguration();
        if (!Objects.equals(current.clientIp(), intent.clientIp()) || !intent.uses(sessions.getConnection())) throw invalid();
        Actor actor = new Actor(current.userId(), current.username(), current.realName(), current.clientIp());
        String operation = intent.operation();
        String action = switch (operation) {
            case "RESET" -> "TENANT_DATA_RESET";
            case "DELETE" -> "TENANT_DELETE";
            default -> throw invalid();
        };
        String summary = "RESET".equals(operation) ? "重置企业数据" : "删除企业";
        return prepareEnterprise(intent::requireCurrent, actor, intent.tenantId(), intent.tenantCode(),
            intent.tenantName(), intent.auditEventTable(), intent.auditGuardTable(), action, summary,
            lifecycleBefore(intent), lifecycleAfter(intent, intent.removed()), intent.occurredAtIso(), appended,
            intent.auditArchiveIndexTable(), intent.sourceIdentity());
    }

    private PreparedEnterprise prepareEnterprise(Runnable sourceProof, Actor actor, long tenantId, String tenantCode,
        String tenantName, String auditEventTable, String auditGuardTable, String action, String summary,
        String before, String after, String occurredAtIso, AtomicBoolean appended, String auditArchiveIndexTable,
        TenantBusinessAuditPort.AuditEventIdentity identity) {
        var scope = new Scope(source, sessions, sourceProof, actor, appended, auditEventTable, auditGuardTable,
            auditArchiveIndexTable, AuditSourceColumns.forTenant(identity, tenantId));
        var mapper = sessions.getMapper(TenantLifecycleBusinessAuditMapper.class);
        BigInteger allocated = mapper.allocate(scope);
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) throw invalid();
        var row = new TenantAuditEventRow(allocated.longValueExact(), tenantCode, tenantName,
            "PLATFORM_USER", actor.userId(), actor.username(), actor.realName(), actor.clientIp(), "01", action,
            targetType(action), tenantCode, summary, before, after, 0, null, occurredAtIso);
        scope.bindRow(row);
        return new PreparedEnterprise(scope, mapper, row, tenantId);
    }

    private static String lifecycleBefore(TenantArchiveService.PlatformLifecycleAuditIntent intent) {
        ObjectNode before = JSON.createObjectNode();
        before.put("tenantId", Long.toString(intent.tenantId()));
        before.put("tenantCode", intent.tenantCode());
        before.put("status", "disabled");
        return before.toString();
    }

    private static String lifecycleAfter(TenantArchiveService.PlatformLifecycleAuditIntent intent, int removed) {
        ObjectNode after = JSON.createObjectNode();
        after.put("tenantId", Long.toString(intent.tenantId()));
        after.put("tenantCode", intent.tenantCode());
        after.put("operation", intent.operation());
        after.put("removedRecords", removed);
        after.put("archiveConfirmed", true);
        if (intent.ownerRetired()) after.put("ownerRetired", true);
        return after.toString();
    }

    private Prepared prepare(Runnable sourceProof, Actor actor, long tenantId, String action, String summary,
        String before, String after, String occurredAtIso, AtomicBoolean appended,
        TenantBusinessAuditPort.AuditEventIdentity identity, PlatformCreationArchivePrefetcher.Prepared prefetched,
        TenantService.PlatformCreationAuditIntent creationIntent) {
        if (tenantId <= 0) throw invalid();
        var scope = new Scope(source, sessions, sourceProof, actor, appended, null, null, null, null);
        var mapper = sessions.getMapper(PlatformTenantBusinessAuditMapper.class);
        BigInteger allocated = mapper.allocate(scope);
        if (allocated == null || allocated.signum() <= 0 || allocated.bitLength() > 63) throw invalid();
        var row = new PlatformTenantBusinessAuditMapper.Row(allocated.longValueExact(), actor.userId(),
            utf8(actor.username(), 256), actor.realName(), actor.clientIp(), action, targetType(action),
            utf8(Long.toString(tenantId), 512), summary, before, after, occurredAtIso,
            identity == null ? null : identity.sourceNamespace().getBytes(StandardCharsets.US_ASCII),
            identity == null ? null : identity.eventKey().getBytes(StandardCharsets.UTF_8),
            identity == null ? null : 0, null, identity == null ? null : identity.candidateHash("PLATFORM", "1"));
        scope.bindRow(row);
        return new Prepared(scope, mapper, row, prefetched, creationIntent);
    }

    private static AtomicBoolean registerRequiredAudit() {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) throw invalid();
        var appended = new AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !appended.get()) throw invalid();
            }
        });
        return appended;
    }

    private void requireSessionConfiguration() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null
            || environment.getDataSource() != source || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw invalid();
        }
    }

    private static byte[] utf8(String value, int maxBytes) {
        if (value == null || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw invalid();
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length == 0 || bytes.length > maxBytes) throw invalid();
        return bytes;
    }

    private record Actor(Long userId, String username, String realName, String clientIp) {
        private Actor {
            if (userId == null || userId <= 0 || username == null || username.isBlank()
                || clientIp == null || clientIp.isBlank() || clientIp.length() > 128
                || !StandardCharsets.UTF_8.newEncoder().canEncode(username)
                || !StandardCharsets.UTF_8.newEncoder().canEncode(clientIp)
                || (realName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(realName))) throw invalid();
        }
    }

    final class Prepared {
        private final Scope scope;
        private final PlatformTenantBusinessAuditMapper mapper;
        private final PlatformTenantBusinessAuditMapper.Row row;
        private final PlatformCreationArchivePrefetcher.Prepared prefetched;
        private final TenantService.PlatformCreationAuditIntent creationIntent;
        private Prepared(Scope scope, PlatformTenantBusinessAuditMapper mapper, PlatformTenantBusinessAuditMapper.Row row,
            PlatformCreationArchivePrefetcher.Prepared prefetched, TenantService.PlatformCreationAuditIntent creationIntent) {
            this.scope = scope;
            this.mapper = mapper;
            this.row = row;
            this.prefetched = prefetched;
            this.creationIntent = creationIntent;
        }
        void lockIdentity() {
            if (!List.of(1).equals(mapper.lockIdentity(scope))) throw invalid();
            scope.confirmIdentityLock();
        }
        long append() {
            if (prefetched != null) {
                var proposed = proposed(row);
                byte[] hash = proposed.identity().hash();
                Long reused = prefetched.reusableCreation(scope, creationIntent, proposed,
                    cursor -> mapper.candidates(scope, hash, cursor));
                if (reused != null) {
                    scope.confirmReused();
                    return reused;
                }
            } else if (creationIntent != null) {
                throw invalid();
            } else if (row.sourceEventKey() != null) {
                var identity = proposed(row).identity();
                TenantAuditSourceComparison.requireUnusedPlatformBusinessArchiveIdentity(scope.getSourceColumns(),
                    cursor -> mapper.archivedCandidates(scope, cursor));
                if (PlatformAuditIdentityComparison.matchingOnlineEvent(identity,
                    cursor -> mapper.candidates(scope, identity.hash(), cursor), PlatformTenantBusinessAuditWriter::event) != null) {
                    throw invalid();
                }
            }
            if (mapper.append(scope, row) != 1) throw invalid();
            scope.confirmAppend();
            return row.eventId();
        }

    }

    private static PlatformAuditIdentityComparison.Event proposed(PlatformTenantBusinessAuditMapper.Row row) {
        return new PlatformAuditIdentityComparison.Event(row.eventId(), 1, "PLATFORM_USER", row.operatorUserId(),
            row.operatorUsername(), row.operatorRealName(), row.clientIp(), "01", row.actionType(), row.targetType(),
            row.targetCode(), "SUCCESS", row.changeSummary(), PlatformAuditIdentityComparison.currentJsonObject(row.beforeState()),
            PlatformAuditIdentityComparison.currentJsonObject(row.afterState()), null, row.occurredAtIso(), null,
            new PlatformAuditIdentityComparison.Identity(row.sourceNamespace(), row.sourceEventKey(),
                row.sourceSubeventPresent(), row.sourceSubeventKey(), row.sourceIdentityHash()));
    }

    static PlatformAuditIdentityComparison.Event event(PlatformTenantBusinessAuditMapper.StoredRow row) {
        if (row == null || row.eventId() == null || row.schemaVersion() == null || row.createTime() == null) throw invalid();
        return new PlatformAuditIdentityComparison.Event(row.eventId(), row.schemaVersion(), row.actorKind(),
            row.operatorUserId(), row.operatorUsername(), row.operatorRealName(), row.clientIp(), row.moduleCode(),
            row.actionType(), row.targetType(), row.targetCode(), row.resultCode(), row.changeSummary(),
            PlatformAuditIdentityComparison.rawJson(row.beforeState()), PlatformAuditIdentityComparison.rawJson(row.afterState()),
            row.traceId(), row.occurredAtIso(), row.createTime(), new PlatformAuditIdentityComparison.Identity(
                row.sourceNamespace(), row.sourceEventKey(), row.sourceSubeventPresent(), row.sourceSubeventKey(), row.sourceIdentityHash()));
    }

    final class PreparedEnterprise {
        private final Scope scope;
        private final TenantLifecycleBusinessAuditMapper mapper;
        private final TenantAuditEventRow row;
        private final long tenantId;
        private PreparedEnterprise(Scope scope, TenantLifecycleBusinessAuditMapper mapper, TenantAuditEventRow row,
            long tenantId) {
            this.scope = scope;
            this.mapper = mapper;
            this.row = row;
            this.tenantId = tenantId;
        }
        long tenantId() { scope.requireBound(); return tenantId; }
        void lockIdentity() {
            if (!List.of(1).equals(mapper.lockIdentity(scope))) throw invalid();
            scope.confirmIdentityLock();
        }
        void append() {
            var columns = scope.getSourceColumns();
            if (columns.eventKey() != null && TenantAuditSourceComparison.findReusableEvent(row, columns,
                cursor -> mapper.archivedCandidates(scope, cursor), cursor -> mapper.candidates(scope, cursor)) != null) {
                throw invalid();
            }
            if (mapper.append(scope, row) != 1) throw invalid();
            scope.confirmAppend();
        }
    }

    public static final class Scope {
        private final DataSource source;
        private final SqlSessionTemplate sessions;
        private final Runnable sourceProof;
        private final Actor actor;
        private final AtomicBoolean appended;
        private final String enterpriseAuditEventTable, enterpriseAuditGuardTable, enterpriseAuditArchiveIndexTable;
        private final AuditSourceColumns enterpriseSourceColumns;
        private final Thread owner = Thread.currentThread();
        private final SecurityContext security = SecurityContextHolder.getContext();
        private final Authentication authentication = security.getAuthentication();
        private final RequestAttributes request = RequestContextHolder.getRequestAttributes();
        private final ConnectionHolder holder;
        private final Connection connection;
        private volatile boolean active = true;
        private int stage;
        private Object row;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private Scope(DataSource source, SqlSessionTemplate sessions, Runnable sourceProof, Actor actor,
            AtomicBoolean appended, String enterpriseAuditEventTable, String enterpriseAuditGuardTable,
            String enterpriseAuditArchiveIndexTable, AuditSourceColumns enterpriseSourceColumns) {
            this.source = source;
            this.sessions = sessions;
            this.sourceProof = sourceProof;
            this.actor = actor;
            this.appended = appended;
            this.enterpriseAuditEventTable = enterpriseAuditEventTable;
            this.enterpriseAuditGuardTable = enterpriseAuditGuardTable;
            this.enterpriseAuditArchiveIndexTable = enterpriseAuditArchiveIndexTable;
            this.enterpriseSourceColumns = enterpriseSourceColumns;
            if ((enterpriseAuditEventTable == null) != (enterpriseAuditGuardTable == null)) throw invalid();
            Object resource = TransactionSynchronizationManager.getResource(source);
            if (!(resource instanceof ConnectionHolder current) || !current.isSynchronizedWithTransaction()) throw invalid();
            holder = current;
            connection = current.getConnection();
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireBound();
        }

        private void requireBound() {
            sourceProof.run();
            var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
            if (!active || Thread.currentThread() != owner || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || TransactionSynchronizationManager.getResource(source) != holder || holder.getConnection() != connection
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(value -> value == marker)
                || sessions.getExecutorType() != ExecutorType.SIMPLE || environment == null
                || environment.getDataSource() != source || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
                || sessions.getConnection() != connection || SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null
                || !actor.clientIp().equals(servlet.getRequest().getRemoteAddr())) throw invalid();
        }

        private void bindRow(Object row) {
            requireBound();
            if (stage != 1 || this.row != null || row == null) throw invalid();
            this.row = row;
        }
        private void confirmIdentityLock() {
            requireBound();
            if (stage != 2) throw invalid();
            stage = 3;
        }
        private void confirmAppend() {
            requireBound();
            if (stage != 4 || !appended.compareAndSet(false, true)) throw invalid();
            stage = 5;
        }
        private void confirmReused() {
            requireBound();
            if (stage != 3 || !appended.compareAndSet(false, true)) throw invalid();
            stage = 5;
        }
        public static Scope requireForAllocation(Scope scope) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 0) throw invalid();
            scope.stage = 1;
            return scope;
        }
        public static Scope requireForIdentityLock(Scope scope) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 1 || scope.row == null) throw invalid();
            scope.stage = 2;
            return scope;
        }
        public static Scope requireForInsert(Scope scope, PlatformTenantBusinessAuditMapper.Row row) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 3 || scope.row != row || scope.enterpriseAuditEventTable != null) throw invalid();
            scope.stage = 4;
            return scope;
        }
        public static Scope requireForComparison(Scope scope) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 3 || scope.row == null || scope.enterpriseAuditEventTable != null) throw invalid();
            return scope;
        }
        public static Scope requireForCandidateQuery(Scope scope, byte[] hash) {
            requireForComparison(scope);
            if (!(scope.row instanceof PlatformTenantBusinessAuditMapper.Row row) || hash == null
                || !Arrays.equals(hash, row.sourceIdentityHash())) throw invalid();
            return scope;
        }
        public static Scope requireForArchiveComparison(Scope scope) {
            requireForComparison(scope);
            if (scope.getSourceColumns().eventKey() == null) throw invalid();
            return scope;
        }
        public static Scope requireForEnterpriseComparison(Scope scope) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 3 || scope.enterpriseAuditEventTable == null
                || scope.enterpriseAuditArchiveIndexTable == null || scope.enterpriseSourceColumns.eventKey() == null) throw invalid();
            return scope;
        }
        public String getComparisonEventTable() {
            requireForEnterpriseComparison(this);
            return enterpriseAuditEventTable;
        }
        public String getAuditArchiveIndexTable() {
            if (enterpriseAuditEventTable == null) {
                requireForArchiveComparison(this);
                return "platform_audit_archive_index";
            }
            requireForEnterpriseComparison(this);
            return enterpriseAuditArchiveIndexTable;
        }
        public AuditSourceColumns getSourceColumns() {
            requireBound();
            if (enterpriseAuditEventTable != null && (stage == 3 || stage == 4)) return enterpriseSourceColumns;
            if (stage == 3 && row instanceof PlatformTenantBusinessAuditMapper.Row platform) {
                return new AuditSourceColumns(platform.sourceNamespace(), platform.sourceEventKey(), platform.sourceSubeventPresent(),
                    platform.sourceSubeventKey(), platform.sourceIdentityHash());
            }
            throw invalid();
        }
        public static Scope requireForEnterpriseInsert(Scope scope, TenantAuditEventRow row) {
            if (scope == null) throw invalid();
            scope.requireBound();
            if (scope.stage != 3 || scope.row != row || scope.enterpriseAuditEventTable == null) throw invalid();
            scope.stage = 4;
            return scope;
        }
        public String getEnterpriseAuditGuardTable() {
            requireBound();
            if (stage != 2 || enterpriseAuditGuardTable == null) throw invalid();
            return enterpriseAuditGuardTable;
        }
        public String getEnterpriseAuditEventTable() {
            requireBound();
            if (stage != 4 || enterpriseAuditEventTable == null) throw invalid();
            return enterpriseAuditEventTable;
        }
    }

    private static TenantLifecycleFenceException invalid() {
        return new TenantLifecycleFenceException("平台企业业务审计来源或事务无效");
    }
}
