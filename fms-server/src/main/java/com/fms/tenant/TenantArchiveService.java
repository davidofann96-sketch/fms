package com.fms.tenant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fms.common.exception.BusinessException;
import com.fms.audit.AuditService;
import com.fms.audit.TenantBusinessAuditPort.AuditEventIdentity;
import com.fms.crossauth.CrossTenantArchiveSnapshot;
import com.fms.crossauth.CrossTenantAuthorizationArchiveService;
import com.fms.crossauth.CrossTenantAuthorizationArchiveService.LifecycleAuditSource;
import com.fms.external.ExternalArchiveService;
import com.fms.external.ExternalArchiveService.AttachmentManifest;
import com.fms.external.ExternalArchiveService.ArchiveCategory;
import com.fms.external.ExternalArchiveService.ExternalArchiveSnapshot;
import com.fms.external.ExternalArchiveService.DeletionAuthorizationContext;
import com.fms.initialbalance.InitialBalanceRepository;
import com.fms.persistence.JdbcJsonStateStore;
import com.fms.security.JwtUserPrincipal;
import com.fms.tenant.PlatformCreationArchivePrefetcher.ArchiveSnapshotChanged;
import com.fms.tenant.PlatformCreationArchivePrefetcher.TenantBusinessArchive;
import com.fms.voucher.VoucherRepository;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.CompressionMethod;
import net.lingala.zip4j.model.enums.EncryptionMethod;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** P6 企业归档：只在响应中返回加密包，不持久化包体或一次性口令。 */
@Service
public class TenantArchiveService {
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(TenantArchiveService.class);
    private static final String ARCHIVE_CONFIRMATION_NAMESPACE = "tenant-archive-confirmation";
    private static final Set<String> RESET_PRESERVED_ENTERPRISE_TABLES =
        Set.of("user", "role", "tenant_config", "schema_version", "business_number_reservation");
    private static final Set<String> ALWAYS_PRESERVED_ENTERPRISE_TABLES = Set.of(
        "audit_event", "audit_identity_guard", "audit_archive_batch", "audit_archive_object",
        "audit_archive_index", "audit_archive_pin"
    );

    private final ObjectProvider<JdbcJsonStateStore> stateStoreProvider;
    private final ObjectProvider<ExternalArchiveService> externalArchiveProvider;
    private final ObjectMapper objectMapper;
    private final TenantRepository tenantRepository;
    private final VoucherRepository voucherRepository;
    private final InitialBalanceRepository initialBalanceRepository;
    private final AuditService auditService;
    private final TenantLifecycleFenceRepository lifecycleFence;
    private final CrossTenantAuthorizationArchiveService crossTenantArchiveService;
    private final TenantFinancialDataGuard financialDataGuard;
    private final TenantTableRouteService tableRoutes;
    private final TenantArchiveFixedTableMapper fixedTableMapper;
    private final TenantArchivePublicProjectionMapper publicProjectionMapper;
    private final TenantTableGroupProvisioner tableGroupProvisioner;
    private final DataSource primaryDataSource;
    private final TenantDirectoryMapper tenantDirectories;
    private final TenantConfigMapper tenantConfigs;
    private final TenantResetIdentityMapper resetIdentityMapper;
    private PlatformTenantBusinessAuditWriter platformTenantBusinessAuditWriter;
    private PlatformCreationArchivePrefetcher archivePrefetcher;
    private com.fms.auth.PrimaryTransactionContexts qualificationContexts;
    private com.fms.auth.IdentityQualificationState qualifications;
    private org.mybatis.spring.SqlSessionTemplate qualificationSessions;
    private org.springframework.transaction.support.TransactionTemplate qualificationTransaction;
    private TenantTransactionWriteLock qualificationWriteLock;
    private final ConcurrentHashMap<String, PendingArchive> pendingArchives = new ConcurrentHashMap<>();

    @Autowired
    void bindPlatformTenantBusinessAuditWriter(PlatformTenantBusinessAuditWriter writer) {
        this.platformTenantBusinessAuditWriter = java.util.Objects.requireNonNull(writer);
    }

    @Autowired
    void bindArchivePrefetcher(PlatformCreationArchivePrefetcher archivePrefetcher) {
        this.archivePrefetcher = java.util.Objects.requireNonNull(archivePrefetcher);
    }

    @Autowired
    void bindQualificationLifecycle(com.fms.auth.PrimaryTransactionContexts contexts,
            org.mybatis.spring.SqlSessionTemplate sessions,
            org.springframework.transaction.PlatformTransactionManager manager, TenantTransactionWriteLock writeLock) {
        this.qualificationContexts = java.util.Objects.requireNonNull(contexts);
        this.qualifications = new com.fms.auth.IdentityQualificationState(contexts);
        this.qualificationSessions = java.util.Objects.requireNonNull(sessions);
        this.qualificationWriteLock = java.util.Objects.requireNonNull(writeLock);
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != primaryDataSource
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)) {
            throw new TenantLifecycleFenceException("生命周期资格写入必须使用原主会话工厂");
        }
        this.qualificationTransaction = new org.springframework.transaction.support.TransactionTemplate(
            java.util.Objects.requireNonNull(manager));
        this.qualificationTransaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    static final class VoucherArchiveReadIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final Thread owner = Thread.currentThread();
        private boolean claimed;

        private VoucherArchiveReadIntent(TenantLifecycleFenceState lifecycleState) {
            this.lifecycleState = lifecycleState;
        }

        synchronized TenantLifecycleFenceState claim() {
            if (Thread.currentThread() != owner || claimed) {
                throw new TenantLifecycleFenceException("归档凭证读取意图已失效或重复使用");
            }
            claimed = true;
            return lifecycleState;
        }
    }

    static VoucherArchiveReadIntent voucherArchiveReadIntent(TenantLifecycleFenceState lifecycleState) {
        if (lifecycleState == null || lifecycleState.tenantId() <= 0 || lifecycleState.status() == null
            || lifecycleState.tenantCode() == null || "system".equalsIgnoreCase(lifecycleState.tenantCode())
            || !TenantLifecycleFenceRepository.keyFor(lifecycleState.tenantCode()).equals(lifecycleState.fenceKey())) {
            throw new TenantLifecycleFenceException("归档凭证读取缺少可信生命周期锁身份");
        }
        return new VoucherArchiveReadIntent(lifecycleState);
    }

    private static final class FixedTableIntentContext {
        private final DataSource dataSource;
        private final SecurityContext securityContext;
        private final Authentication authentication;
        private final ConnectionHolder connectionHolder;
        private final Connection connection;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private FixedTableIntentContext(DataSource dataSource) {
            if (dataSource == null || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
                throw new TenantLifecycleFenceException("企业表组操作缺少主库事务上下文");
            }
            this.securityContext = SecurityContextHolder.getContext();
            this.authentication = securityContext.getAuthentication();
            if (authentication == null || !authentication.isAuthenticated()) {
                throw new TenantLifecycleFenceException("企业表组操作缺少认证主体");
            }
            this.dataSource = dataSource;
            Object resource = TransactionSynchronizationManager.getResource(dataSource);
            if (!(resource instanceof ConnectionHolder holder)) {
                throw new TenantLifecycleFenceException("企业表组操作缺少主库连接绑定");
            }
            this.connectionHolder = holder;
            this.connection = holder.getConnection();
            requireConnection();
            TransactionSynchronizationManager.registerSynchronization(marker);
        }

        void requireCurrent() {
            if (!active || Thread.currentThread() != owner
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(dataSource) != connectionHolder
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)
                || SecurityContextHolder.getContext() != securityContext
                || securityContext.getAuthentication() != authentication || !authentication.isAuthenticated()) {
                throw new TenantLifecycleFenceException("企业表组操作上下文已变化");
            }
            requireConnection();
        }

        boolean uses(Connection currentConnection) {
            requireCurrent();
            return connection == currentConnection;
        }

        private boolean sameCaller() {
            return Thread.currentThread() == owner && SecurityContextHolder.getContext() == securityContext
                && securityContext.getAuthentication() == authentication && authentication.isAuthenticated();
        }

        private void requireConnection() {
            try {
                if (connectionHolder.getConnection() != connection || connection.isClosed() || connection.getAutoCommit()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    throw new TenantLifecycleFenceException("企业表组操作主库事务无效");
                }
            } catch (SQLException | IllegalStateException invalid) {
                throw new TenantLifecycleFenceException("企业表组操作主库事务无效");
            }
        }
    }

    static final class FixedTableArchiveIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final TenantTableGroupProvisioner tableGroupProvisioner;
        private final FixedTableIntentContext context;
        private final String catalogSha256;
        private final List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables;
        private boolean claimed;

        private FixedTableArchiveIntent(TenantLifecycleFenceState lifecycleState,
            TenantTableGroupProvisioner tableGroupProvisioner, DataSource primaryDataSource) {
            this.lifecycleState = requireArchiveLifecycleState(lifecycleState);
            this.tableGroupProvisioner = requireTableGroupProvisioner(tableGroupProvisioner);
            this.context = new FixedTableIntentContext(primaryDataSource);
            this.catalogSha256 = this.tableGroupProvisioner.currentCatalogSha256();
            this.tables = checkedFixedTables(this.tableGroupProvisioner, lifecycleState, catalogSha256);
        }

        synchronized TenantLifecycleFenceState claim() {
            if (claimed) {
                throw new TenantLifecycleFenceException("企业表组归档意图已失效或重复使用");
            }
            requireCurrent();
            claimed = true;
            return lifecycleState;
        }

        String catalogSha256() { requireCurrent(); return catalogSha256; }
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables() {
            requireCurrent();
            return tables;
        }

        void requireCurrent() {
            context.requireCurrent();
            if (!catalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业表组目录在归档期间已变化");
            }
        }

        boolean uses(Connection connection) { return context.uses(connection); }
    }

    static final class PublicProjectionArchiveIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final FixedTableIntentContext context;
        private boolean claimed;

        private PublicProjectionArchiveIntent(TenantLifecycleFenceState lifecycleState, DataSource primaryDataSource) {
            this.lifecycleState = requireArchiveLifecycleState(lifecycleState);
            this.context = new FixedTableIntentContext(primaryDataSource);
        }

        synchronized TenantLifecycleFenceState claim() {
            if (claimed) throw new TenantLifecycleFenceException("企业公共身份归档意图已失效或重复使用");
            requireCurrent();
            claimed = true;
            return lifecycleState;
        }

        void requireCurrent() { context.requireCurrent(); }
        boolean uses(Connection connection) { return context.uses(connection); }
    }

    static final class ResetAdministratorProofIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final TenantTableGroupProvisioner tableGroupProvisioner;
        private final FixedTableIntentContext context;
        private final String catalogSha256;
        private final List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables;
        private final long initialAdministratorUserId;
        private boolean claimed;

        private ResetAdministratorProofIntent(TenantLifecycleFenceState lifecycleState,
            TenantTableGroupProvisioner tableGroupProvisioner, DataSource primaryDataSource,
            long initialAdministratorUserId) {
            this.lifecycleState = requireResetLifecycleState(lifecycleState);
            if (initialAdministratorUserId <= 0) {
                throw new TenantLifecycleFenceException("RESET初始管理员稳定身份无效");
            }
            this.context = new FixedTableIntentContext(primaryDataSource);
            this.tableGroupProvisioner = requireTableGroupProvisioner(tableGroupProvisioner);
            this.catalogSha256 = this.tableGroupProvisioner.currentCatalogSha256();
            this.tables = checkedFixedTables(this.tableGroupProvisioner, lifecycleState, catalogSha256);
            this.initialAdministratorUserId = initialAdministratorUserId;
        }

        synchronized TenantLifecycleFenceState claim() {
            if (claimed) throw new TenantLifecycleFenceException("RESET管理员证明意图已失效或重复使用");
            requireCurrent();
            claimed = true;
            return lifecycleState;
        }

        String tenantCode() { requireCurrent(); return lifecycleState.tenantCode(); }
        long tenantId() { requireCurrent(); return lifecycleState.tenantId(); }
        long initialAdministratorUserId() { requireCurrent(); return initialAdministratorUserId; }
        String catalogSha256() { requireCurrent(); return catalogSha256; }
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables() {
            requireCurrent();
            return tables;
        }

        void requireCurrent() {
            context.requireCurrent();
            if (!catalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("RESET管理员证明期间表组目录已变化");
            }
        }

        boolean uses(Connection connection) { return context.uses(connection); }

        private void requireClaimed() {
            requireCurrent();
            if (!claimed) throw new TenantLifecycleFenceException("RESET管理员证明尚未完成");
        }
    }

    private static final class VerifiedResetAdministratorProof {
        private final ResetAdministratorProofIntent intent;
        private final long initialAdministratorUserId;

        private VerifiedResetAdministratorProof(ResetAdministratorProofIntent intent) {
            intent.requireClaimed();
            this.intent = intent;
            this.initialAdministratorUserId = intent.initialAdministratorUserId();
        }

        long initialAdministratorUserId() {
            requireCurrent();
            return initialAdministratorUserId;
        }

        TenantLifecycleFenceState lifecycleState() {
            requireCurrent();
            return intent.lifecycleState;
        }

        String catalogSha256() {
            requireCurrent();
            return intent.catalogSha256();
        }

        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables() {
            requireCurrent();
            return intent.tables();
        }

        void requireCurrent() {
            intent.requireClaimed();
            if (initialAdministratorUserId != intent.initialAdministratorUserId()) {
                throw new TenantLifecycleFenceException("RESET管理员证明身份发生变化");
            }
        }

        boolean uses(Connection connection) { return intent.uses(connection); }
    }

    static final class ResetIdentityCleanupIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final TenantTableGroupProvisioner tableGroupProvisioner;
        private final FixedTableIntentContext context;
        private final VerifiedResetAdministratorProof proof;
        private final ExternalArchiveService.DeletionAuthorizationContext authorization;
        private final String catalogSha256;
        private final List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables;
        private boolean claimed;

        private ResetIdentityCleanupIntent(VerifiedResetAdministratorProof proof,
            TenantTableGroupProvisioner tableGroupProvisioner, DataSource primaryDataSource,
            ExternalArchiveService.DeletionAuthorizationContext authorization) {
            if (proof == null) throw new TenantLifecycleFenceException("RESET身份清理缺少初始管理员证明");
            proof.requireCurrent();
            this.proof = proof;
            this.lifecycleState = requireResetLifecycleState(proof.lifecycleState());
            if (authorization == null || !"RESET".equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())) {
                throw new TenantLifecycleFenceException("RESET身份清理缺少当前归档授权");
            }
            this.context = new FixedTableIntentContext(primaryDataSource);
            if (!proof.uses(context.connection)) {
                throw new TenantLifecycleFenceException("RESET身份清理与管理员证明不在同一主事务");
            }
            this.authorization = authorization;
            this.tableGroupProvisioner = requireTableGroupProvisioner(tableGroupProvisioner);
            this.catalogSha256 = this.tableGroupProvisioner.currentCatalogSha256();
            if (!catalogSha256.equals(proof.catalogSha256())) {
                throw new TenantLifecycleFenceException("RESET身份清理期间表组目录已变化");
            }
            this.tables = checkedFixedTables(this.tableGroupProvisioner, lifecycleState, catalogSha256);
        }

        synchronized TenantLifecycleFenceState claim() {
            if (claimed) throw new TenantLifecycleFenceException("RESET身份清理意图已失效或重复使用");
            requireCurrent();
            claimed = true;
            return lifecycleState;
        }

        String tenantCode() { requireCurrent(); return lifecycleState.tenantCode(); }
        long tenantId() { requireCurrent(); return lifecycleState.tenantId(); }
        long initialAdministratorUserId() { requireCurrent(); return proof.initialAdministratorUserId(); }
        String catalogSha256() { requireCurrent(); return catalogSha256; }
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables() {
            requireCurrent();
            return tables;
        }
        ExternalArchiveService.DeletionAuthorizationContext authorization() {
            requireCurrent();
            return authorization;
        }

        void requireCurrent() {
            context.requireCurrent();
            proof.requireCurrent();
            if (!"RESET".equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())
                || !catalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("RESET身份清理授权或目录已变化");
            }
        }

        boolean uses(Connection connection) { return context.uses(connection); }
    }

    /** 将既有RESET/DELETE父动作的禁用企业与归档确认绑定给关系关闭子步骤。 */
    public static final class CrossAuthorizationCloseIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final ExternalArchiveService.DeletionAuthorizationContext authorization;
        private final FixedTableIntentContext context;
        private final String operation;
        private boolean claimed;
        private List<CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> auditIntents;
        private boolean auditIntentsTaken;
        private boolean auditPrepared;
        private int completion = -1;
        private boolean failureTaken;
        private CrossAuthorizationFailureStage failureStage = CrossAuthorizationFailureStage.RELATION_VALIDATION;
        private final List<CrossTenantAuthorizationArchiveService.LifecycleFailureRelation> failureRelations = new ArrayList<>();
        private com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor failureActor;

        private CrossAuthorizationCloseIntent(TenantLifecycleFenceState lifecycleState, DataSource primaryDataSource,
            String operation, ExternalArchiveService.DeletionAuthorizationContext authorization) {
            this.lifecycleState = requireArchiveLifecycleState(lifecycleState);
            if (!"RESET".equals(operation) && !"DELETE".equals(operation)) {
                throw new TenantLifecycleFenceException("模块13关系关闭父动作无效");
            }
            if (authorization == null || !operation.equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())) {
                throw new TenantLifecycleFenceException("模块13关系关闭缺少已确认归档授权");
            }
            this.context = new FixedTableIntentContext(primaryDataSource);
            this.authorization = authorization;
            this.operation = operation;
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    if (readOnly || !auditPrepared) throw new TenantLifecycleFenceException("模块13关系关闭审计尚未准备");
                }
                @Override public void afterCompletion(int status) { completion = status; }
            });
        }

        public synchronized void claim() {
            if (claimed) throw new TenantLifecycleFenceException("模块13关系关闭意图已消费");
            requireCurrent();
            claimed = true;
        }

        public String tenantCode() { requireCurrent(); return lifecycleState.tenantCode(); }
        public long tenantId() { requireCurrent(); return lifecycleState.tenantId(); }
        public String operation() { requireCurrent(); return operation; }
        public String fenceKey() { requireCurrent(); return lifecycleState.fenceKey(); }
        public void captureAuditIntents(List<CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> intents) {
            requireCurrent();
            if (!claimed || auditIntents != null || intents == null) {
                throw new TenantLifecycleFenceException("模块13关系关闭审计事实状态无效");
            }
            var captured = List.copyOf(intents);
            if (captured.stream().anyMatch(value -> value == null || !value.belongsTo(this))) {
                throw new TenantLifecycleFenceException("模块13关系关闭审计事实不属于当前生命周期动作");
            }
            auditIntents = captured;
        }
        private List<CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> takeAuditIntents() {
            requireCurrent();
            if (auditIntents == null || auditIntentsTaken) {
                throw new TenantLifecycleFenceException("模块13关系关闭审计事实未完成或已领取");
            }
            auditIntentsTaken = true;
            return auditIntents;
        }
        private void markAuditPrepared() {
            requireCurrent();
            if (!auditIntentsTaken || auditPrepared) throw new TenantLifecycleFenceException("模块13审计准备状态无效");
            auditPrepared = true;
        }

        public void rememberFailureRelation(CrossTenantAuthorizationArchiveService.LifecycleFailureRelation relation) {
            requireCurrent();
            if (!claimed || failureActor == null || relation == null) {
                throw new TenantLifecycleFenceException("模块13生命周期失败快照未绑定");
            }
            failureRelations.add(relation);
        }

        public void failureStage(CrossAuthorizationFailureStage stage) {
            requireCurrent();
            failureStage = java.util.Objects.requireNonNull(stage);
        }

        private List<CrossAuthorizationFailureEvent> takeFailureEvents(Throwable failure,
                TenantTransactionWriteLock writeLock, DataSource source) {
            if (failureTaken || completion != TransactionSynchronization.STATUS_ROLLED_BACK
                || failureRelations.isEmpty() || failureActor == null || !context.sameCaller()
                || failure instanceof BusinessException denied
                    && (denied.status() == HttpStatus.UNAUTHORIZED || denied.status() == HttpStatus.FORBIDDEN)
                || TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.hasResource(source)) return List.of();
            writeLock.requireLifecycleReleased(lifecycleState.tenantCode());
            failureTaken = true;
            String reason = failure instanceof BusinessException ? "BUSINESS_CONDITION"
                : failure instanceof org.springframework.dao.DataAccessException ? "STORAGE_FAILURE" : "STATE_FAILURE";
            List<CrossAuthorizationFailureEvent> events = new ArrayList<>();
            for (var relation : failureRelations) {
                for (boolean sourceSide : List.of(true, false)) {
                    events.add(new CrossAuthorizationFailureEvent(this, relation, sourceSide, reason));
                }
            }
            events.sort(Comparator.comparing(CrossAuthorizationFailureEvent::ownerCode)
                .thenComparingLong(CrossAuthorizationFailureEvent::authorizationId));
            return List.copyOf(events);
        }
        public void requireCurrent() {
            context.requireCurrent();
            if (!operation.equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())) {
                throw new TenantLifecycleFenceException("模块13关系关闭父证明已失效");
            }
        }
        public boolean uses(Connection connection) { return context.uses(connection); }
        @Override public String toString() { return "CrossAuthorizationCloseIntent[归档父证明不回显]"; }
    }

    public enum CrossAuthorizationFailureStage { RELATION_VALIDATION, RELATION_CLOSE, ASSIGNMENT_REMOVE, PARENT_CLEANUP, SUCCESS_AUDIT }

    /** 仅在已确认原事务回滚且释放资源后由原父动作建立。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    public static final class CrossAuthorizationFailureEvent {
        private static final ObjectMapper JSON = new ObjectMapper();
        private final CrossAuthorizationCloseIntent parent;
        private final CrossTenantAuthorizationArchiveService.LifecycleFailureRelation relation;
        private final boolean sourceSide;
        private final String reason;
        private boolean consumed;

        private CrossAuthorizationFailureEvent(CrossAuthorizationCloseIntent parent,
                CrossTenantAuthorizationArchiveService.LifecycleFailureRelation relation, boolean sourceSide, String reason) {
            this.parent = parent;
            this.relation = relation;
            this.sourceSide = sourceSide;
            this.reason = reason;
        }

        public long ownerId() { return sourceSide ? relation.sourceId() : relation.targetId(); }
        public String ownerCode() { return sourceSide ? relation.sourceCode() : relation.targetCode(); }
        public long authorizationId() { return relation.authorizationId(); }
        public String beforeSnapshot() { return sourceSide ? relation.relationBefore() : relation.assignmentBefore(); }
        public com.fms.auth.PlatformIdentityAuthorizationReader.PlatformManagementActor actor() { return parent.failureActor; }
        public String resultSnapshot() {
            return JSON.createObjectNode().put("outcome", "ROLLED_BACK")
                .put("closedTenantCode", parent.lifecycleState.tenantCode()).put("operation", parent.operation)
                .put("stage", parent.failureStage.name()).put("reason", reason).toString();
        }
        public void claim() {
            if (consumed || !parent.failureTaken || !parent.context.sameCaller()
                || parent.completion != TransactionSynchronization.STATUS_ROLLED_BACK) {
                throw new TenantLifecycleFenceException("模块13生命周期失败事实不可消费");
            }
            consumed = true;
        }
        @Override public String toString() { return "模块13生命周期失败事实"; }
    }

    /** 仅既有归档授权及原生命周期事务签发重置/删除的平台成功事实。 */
    static final class PlatformLifecycleAuditIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final ExternalArchiveService.DeletionAuthorizationContext authorization;
        private final FixedTableIntentContext context;
        private final String operation;
        private final String tenantName, auditEventTable, auditGuardTable, auditArchiveIndexTable;
        private final TenantTableGroupProvisioner provisioner;
        private final String catalogSha256;
        private final org.springframework.web.context.request.RequestAttributes request =
            org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        private final String clientIp;
        private int removed = -1;
        private AuditEventIdentity sourceIdentity;
        private String occurredAtIso;
        private boolean auditAppended;

        private PlatformLifecycleAuditIntent(TenantLifecycleFenceState lifecycleState, TenantRecord tenant,
            DataSource source, TenantTableGroupProvisioner provisioner,
            ExternalArchiveService.DeletionAuthorizationContext authorization) {
            this.lifecycleState = requireResetLifecycleState(lifecycleState);
            this.authorization = java.util.Objects.requireNonNull(authorization);
            this.operation = authorization.operationType();
            if ((!"RESET".equals(operation) && !"DELETE".equals(operation))
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId() || tenant == null
                || !lifecycleState.tenantCode().equals(tenant.tenantCode()) || tenant.status() != TenantStatus.disabled
                || tenant.tenantName() == null || tenant.tenantName().isBlank()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || servlet.getRequest().getRemoteAddr() == null
                || servlet.getRequest().getRemoteAddr().isBlank()) {
                throw new TenantLifecycleFenceException("平台企业生命周期审计来源无效");
            }
            this.clientIp = ((org.springframework.web.context.request.ServletRequestAttributes) request)
                .getRequest().getRemoteAddr();
            this.context = new FixedTableIntentContext(source);
            this.tenantName = tenant.tenantName();
            this.provisioner = requireTableGroupProvisioner(provisioner);
            this.catalogSha256 = this.provisioner.currentCatalogSha256();
            var tables = checkedFixedTables(this.provisioner, lifecycleState, catalogSha256);
            var events = tables.stream().filter(value -> "audit_event".equals(value.logicalName())).toList();
            var guards = tables.stream().filter(value -> "audit_identity_guard".equals(value.logicalName())).toList();
            var indices = tables.stream().filter(value -> "audit_archive_index".equals(value.logicalName())).toList();
            if (events.size() != 1 || guards.size() != 1 || indices.size() != 1
                || !(lifecycleState.tenantCode().toLowerCase(Locale.ROOT) + "_audit_event").equals(events.getFirst().physicalName())
                || !(lifecycleState.tenantCode().toLowerCase(Locale.ROOT) + "_audit_identity_guard").equals(guards.getFirst().physicalName())
                || !(lifecycleState.tenantCode().toLowerCase(Locale.ROOT) + "_audit_archive_index").equals(indices.getFirst().physicalName())) {
                throw new TenantLifecycleFenceException("企业生命周期审计固定表声明无效");
            }
            this.auditEventTable = events.getFirst().physicalName();
            this.auditGuardTable = guards.getFirst().physicalName();
            this.auditArchiveIndexTable = indices.getFirst().physicalName();
            requireCurrent();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void beforeCommit(boolean readOnly) {
                    requireCurrent();
                    if (readOnly || !auditAppended) throw new TenantLifecycleFenceException("企业生命周期成功审计未完成");
                }
            });
        }

        private void completeDeletion(int removed, ExternalArchiveService.TenantDataDeletion deletion,
            org.mybatis.spring.SqlSessionTemplate sessions) {
            if (!"DELETE".equals(operation) || !uses(sessions.getConnection())) {
                throw new TenantLifecycleFenceException("企业删除审计读回失去原主连接");
            }
            var directories = sessions.getMapper(TenantDirectoryMapper.class);
            // 删除的审计仍以原稳定企业身份定位，必须先读回已保留的退休登记。
            if (directories.selectDirectoryCandidate(lifecycleState.tenantCode()) != null
                || directories.selectDirectoryCandidateById(lifecycleState.tenantId()) != null
                || !directories.isRetiredDirectoryIdentity(lifecycleState.tenantId(), lifecycleState.tenantCode())) {
                throw new TenantLifecycleFenceException("企业删除后无法核实原目录已删除及退休身份已保留");
            }
            if (!uses(sessions.getConnection())) throw new TenantLifecycleFenceException("企业删除审计读回失去原主连接");
            complete(removed, deletion);
        }

        private void complete(int removed, ExternalArchiveService.TenantDataDeletion deletion) {
            requireCurrent();
            if (this.removed >= 0 || removed < 0) throw new TenantLifecycleFenceException("生命周期审计结果状态无效");
            this.sourceIdentity = new AuditEventIdentity("tenant.lifecycle.deletion-authorization.v1",
                Long.toString(deletion.authorizationId(authorization)), null);
            this.removed = removed;
            this.occurredAtIso = java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        }

        void requireCurrent() {
            context.requireCurrent();
            if (!operation.equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())
                || !(context.authentication.getPrincipal() instanceof com.fms.security.JwtUserPrincipal principal)
                || principal.isCrossTenant() || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode())
                || org.springframework.web.context.request.RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
                || servlet.getRequest() == null || !clientIp.equals(servlet.getRequest().getRemoteAddr())) {
                throw new TenantLifecycleFenceException("平台企业生命周期审计绑定已失效");
            }
        }
        boolean uses(Connection connection) { requireCurrent(); return context.uses(connection); }
        long tenantId() { requireCurrent(); return lifecycleState.tenantId(); }
        String tenantCode() { requireCurrent(); return lifecycleState.tenantCode(); }
        String tenantName() { requireCurrent(); return tenantName; }
        String auditEventTable() { requireCurrent(); return auditEventTable; }
        String auditGuardTable() { requireCurrent(); return auditGuardTable; }
        String auditArchiveIndexTable() { requireCurrent(); return auditArchiveIndexTable; }
        AuditEventIdentity sourceIdentity() { removed(); return sourceIdentity; }
        void requireCatalogBeforeAudit() {
            requireCurrent();
            if (!catalogSha256.equals(provisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("生命周期审计固定表目录已变化");
            }
        }
        String operation() { requireCurrent(); return operation; }
        boolean ownerRetired() { removed(); return "DELETE".equals(operation); }
        void markAuditAppended() {
            removed();
            if (auditAppended) throw new TenantLifecycleFenceException("企业生命周期成功审计已完成");
            auditAppended = true;
        }
        String clientIp() { requireCurrent(); return clientIp; }
        int removed() {
            requireCurrent();
            if (removed < 0) throw new TenantLifecycleFenceException("生命周期审计结果尚未完成");
            return removed;
        }
        String occurredAtIso() {
            requireCurrent();
            if (occurredAtIso == null) throw new TenantLifecycleFenceException("生命周期审计时刻尚未完成");
            return occurredAtIso;
        }
    }

    static final class FixedTableDeleteIntent {
        private final TenantLifecycleFenceState lifecycleState;
        private final TenantTableGroupProvisioner tableGroupProvisioner;
        private final FixedTableIntentContext context;
        private final ExternalArchiveService.DeletionAuthorizationContext authorization;
        private final String catalogSha256;
        private final String operation;
        private final List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables;
        private boolean tableDeleteClaimed;
        private boolean memberDeleteClaimed;

        private FixedTableDeleteIntent(TenantLifecycleFenceState lifecycleState,
            TenantTableGroupProvisioner tableGroupProvisioner, DataSource primaryDataSource,
            String operation, ExternalArchiveService.DeletionAuthorizationContext authorization) {
            this.lifecycleState = requireArchiveLifecycleState(lifecycleState);
            if (!"RESET".equals(operation) && !"DELETE".equals(operation)) {
                throw new TenantLifecycleFenceException("企业表组清理操作无效");
            }
            if (authorization == null || !operation.equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())) {
                throw new TenantLifecycleFenceException("企业表组清理缺少当前归档授权");
            }
            this.context = new FixedTableIntentContext(primaryDataSource);
            this.authorization = authorization;
            this.operation = operation;
            this.tableGroupProvisioner = requireTableGroupProvisioner(tableGroupProvisioner);
            this.catalogSha256 = this.tableGroupProvisioner.currentCatalogSha256();
            this.tables = checkedFixedTables(this.tableGroupProvisioner, lifecycleState, catalogSha256);
        }

        synchronized TenantLifecycleFenceState claim() {
            if (tableDeleteClaimed) {
                throw new TenantLifecycleFenceException("企业表组清理意图已失效或重复使用");
            }
            requireCurrent();
            tableDeleteClaimed = true;
            return lifecycleState;
        }

        synchronized TenantLifecycleFenceState claimMemberDelete() {
            if (memberDeleteClaimed || !"DELETE".equals(operation) || !tableDeleteClaimed) {
                throw new TenantLifecycleFenceException("企业成员清理意图无效、过期或顺序不符");
            }
            requireCurrent();
            memberDeleteClaimed = true;
            return lifecycleState;
        }

        String catalogSha256() { requireCurrent(); return catalogSha256; }
        String operation() { requireCurrent(); return operation; }
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables() {
            requireCurrent();
            return tables;
        }

        void requireCurrent() {
            context.requireCurrent();
            if (!operation.equals(authorization.operationType())
                || !lifecycleState.tenantCode().equals(authorization.tenantCode())
                || lifecycleState.tenantId() != authorization.tenantId()
                || !lifecycleState.fenceKey().equals(authorization.fenceKey())
                || !catalogSha256.equals(tableGroupProvisioner.currentCatalogSha256())) {
                throw new TenantLifecycleFenceException("企业表组目录在清理期间已变化");
            }
        }

        boolean uses(Connection connection) { return context.uses(connection); }
    }

    private static TenantLifecycleFenceState requireArchiveLifecycleState(TenantLifecycleFenceState state) {
        if (state == null || state.tenantId() <= 0 || state.status() == null || state.tenantCode() == null
            || "system".equalsIgnoreCase(state.tenantCode())
            || !TenantLifecycleFenceRepository.keyFor(state.tenantCode()).equals(state.fenceKey())) {
            throw new TenantLifecycleFenceException("企业表组归档缺少可信生命周期锁身份");
        }
        return state;
    }

    private static TenantLifecycleFenceState requireResetLifecycleState(TenantLifecycleFenceState state) {
        state = requireArchiveLifecycleState(state);
        if (state.status() != TenantStatus.disabled) {
            throw new TenantLifecycleFenceException("企业禁用后才可证明或重置初始管理员身份");
        }
        return state;
    }

    private static TenantTableGroupProvisioner requireTableGroupProvisioner(
        TenantTableGroupProvisioner tableGroupProvisioner) {
        if (tableGroupProvisioner == null) {
            throw new TenantLifecycleFenceException("企业表组目录未配置");
        }
        return tableGroupProvisioner;
    }

    private static List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> checkedFixedTables(
        TenantTableGroupProvisioner tableGroupProvisioner, TenantLifecycleFenceState lifecycleState,
        String catalogSha256
    ) {
        List<TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor> tables =
            tableGroupProvisioner.fixedEnterpriseTables(lifecycleState.tenantCode(), catalogSha256);
        if (catalogSha256 == null || !catalogSha256.matches("[A-Fa-f0-9]{64}")
            || tables == null || tables.isEmpty()
            || tables.stream().anyMatch(table -> table == null || !catalogSha256.equals(table.catalogSha256()))) {
            throw new TenantLifecycleFenceException("企业表组归档目录为空");
        }
        return List.copyOf(tables);
    }

    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService
    ) {
        this(
            stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository,
            voucherRepository, initialBalanceRepository, auditService,
            new NoOpTenantLifecycleFenceRepository(), null, compatibilityFinancialDataGuard(), null, null, null, null, null
        );
    }

    /** 兼容已有不依赖跨企业归档协作器的测试构造器。 */
    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence
    ) {
        this(
            stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository,
            voucherRepository, initialBalanceRepository, auditService, lifecycleFence, null,
            compatibilityFinancialDataGuard(), null, null, null, null, null
        );
    }

    /** 兼容已有直接构造测试的 9 参数构造器；Spring 主路径使用下面最长构造器。 */
    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence,
        CrossTenantAuthorizationArchiveService crossTenantArchiveService
    ) {
        this(
            stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository,
            voucherRepository, initialBalanceRepository, auditService, lifecycleFence,
            crossTenantArchiveService, compatibilityFinancialDataGuard(), null, null, null, null, null
        );
    }

    /** 兼容直接构造测试并提供归档凭证只读路由。 */
    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence,
        TenantTableRouteService tableRoutes
    ) {
        this(
            stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository,
            voucherRepository, initialBalanceRepository, auditService, lifecycleFence, null,
            compatibilityFinancialDataGuard(), tableRoutes, null, null, null, null
        );
    }

    /** 保留旧集成测试构造签名；完整归档使用下一构造器注入公共投影Mapper。 */
    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence,
        CrossTenantAuthorizationArchiveService crossTenantArchiveService,
        TenantFinancialDataGuard financialDataGuard,
        TenantTableRouteService tableRoutes,
        TenantArchiveFixedTableMapper fixedTableMapper,
        TenantTableGroupProvisioner tableGroupProvisioner,
        DataSource primaryDataSource
    ) {
        this(stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository, voucherRepository,
            initialBalanceRepository, auditService, lifecycleFence, crossTenantArchiveService, financialDataGuard,
            tableRoutes, fixedTableMapper, null, tableGroupProvisioner, primaryDataSource);
    }

    /** 保留现有直接构造测试签名；RESET身份链由Spring主路径注入专用固定Mapper。 */
    TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence,
        CrossTenantAuthorizationArchiveService crossTenantArchiveService,
        TenantFinancialDataGuard financialDataGuard,
        TenantTableRouteService tableRoutes,
        TenantArchiveFixedTableMapper fixedTableMapper,
        TenantArchivePublicProjectionMapper publicProjectionMapper,
        TenantTableGroupProvisioner tableGroupProvisioner,
        DataSource primaryDataSource
    ) {
        this(stateStoreProvider, externalArchiveProvider, objectMapper, tenantRepository, voucherRepository,
            initialBalanceRepository, auditService, lifecycleFence, crossTenantArchiveService,
            financialDataGuard, tableRoutes, fixedTableMapper, publicProjectionMapper, tableGroupProvisioner,
            primaryDataSource, null, null, null);
    }

    @Autowired
    public TenantArchiveService(
        ObjectProvider<JdbcJsonStateStore> stateStoreProvider,
        ObjectProvider<ExternalArchiveService> externalArchiveProvider,
        ObjectMapper objectMapper,
        TenantRepository tenantRepository, VoucherRepository voucherRepository,
        InitialBalanceRepository initialBalanceRepository, AuditService auditService,
        TenantLifecycleFenceRepository lifecycleFence,
        CrossTenantAuthorizationArchiveService crossTenantArchiveService,
        TenantFinancialDataGuard financialDataGuard,
        TenantTableRouteService tableRoutes,
        TenantArchiveFixedTableMapper fixedTableMapper,
        TenantArchivePublicProjectionMapper publicProjectionMapper,
        TenantTableGroupProvisioner tableGroupProvisioner,
        DataSource primaryDataSource,
        TenantDirectoryMapper tenantDirectories,
        TenantConfigMapper tenantConfigs,
        TenantResetIdentityMapper resetIdentityMapper
    ) {
        this.stateStoreProvider = stateStoreProvider;
        this.externalArchiveProvider = externalArchiveProvider;
        this.objectMapper = objectMapper;
        this.tenantRepository = tenantRepository;
        this.voucherRepository = voucherRepository;
        this.initialBalanceRepository = initialBalanceRepository;
        this.auditService = auditService;
        this.lifecycleFence = lifecycleFence;
        this.crossTenantArchiveService = crossTenantArchiveService;
        this.financialDataGuard = financialDataGuard;
        this.tableRoutes = tableRoutes;
        this.fixedTableMapper = fixedTableMapper;
        this.publicProjectionMapper = publicProjectionMapper;
        this.tableGroupProvisioner = tableGroupProvisioner;
        this.primaryDataSource = primaryDataSource;
        this.tenantDirectories = tenantDirectories;
        this.tenantConfigs = tenantConfigs;
        this.resetIdentityMapper = resetIdentityMapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TenantArchiveResponse create(String tenantCode, String password) {
        if (password == null || password.length() < 12) {
            throw new BusinessException(1010, "归档口令至少 12 位", HttpStatus.BAD_REQUEST);
        }
        TenantLifecycleFenceState lifecycleState = lockTenantGraph(tenantCode, false);
        JdbcJsonStateStore store = stateStoreProvider.getIfAvailable();
        if (store == null) {
            throw new BusinessException(1011, "当前环境未启用可归档的状态存储", HttpStatus.CONFLICT);
        }
        ExternalArchiveService externalArchive = requireExternalArchive();
        requireFreshTenant(tenantCode, lifecycleState);
        requireDisabled(lifecycleState, "企业禁用后才可生成归档");
        try {
            List<JdbcJsonStateStore.StateEntry> entries = store.loadByTenant(tenantCode);
            List<ArchiveStateEntry> safeEntries = new ArrayList<>();
            for (JdbcJsonStateStore.StateEntry entry : entries) {
                if (excludedStateNamespace(entry.namespace())) continue;
                safeEntries.add(new ArchiveStateEntry(entry.namespace(), entry.key(), sanitize(entry.payloadJson())));
            }
            ExternalArchiveSnapshot external = snapshotExternal(tenantCode, externalArchive, lifecycleState);
            CrossTenantArchiveSnapshot crossTenant = crossTenantSnapshot(tenantCode);
            EnterpriseTableArchiveSnapshot enterpriseTables = snapshotFixedTables(lifecycleState);
            PublicIdentityArchiveSnapshot publicIdentity = snapshotPublicIdentity(lifecycleState);
            String archiveStateDigest = archiveStateDigest(
                safeEntries, external, crossTenant, enterpriseTables, publicIdentity
            );
            int totalRecords = safeEntries.size() + external.recordCount() + crossTenant.recordCount()
                + enterpriseTables.recordCount() + publicIdentity.recordCount();
            String manifest = objectMapper.writeValueAsString(new ArchiveManifest(
                tenantCode, LocalDateTime.now().toString(), totalRecords, safeEntries.size(),
                enterpriseTables.catalogSha256(), enterpriseTables.tables().size(), enterpriseTables.recordCount(),
                enterpriseTableManifest(enterpriseTables),
                publicIdentityManifest(publicIdentity),
                external.categories().stream().map(ArchiveCategoryManifest::from).toList(),
                crossTenantCategoryManifest(crossTenant),
                AttachmentArchiveManifest.from(external.attachmentManifest()),
                "不含密码、Token、Token 哈希、平台身份资料或其他凭据；未知账号原始输入attempted_username不进入企业归档；签名密钥、密钥指纹和认证头整类排除；附件保留可验证清单与 SHA-256。"
            ));
            String records = objectMapper.writeValueAsString(safeEntries);
            String enterpriseTableRecords = objectMapper.writeValueAsString(enterpriseTables);
            String publicIdentityRecords = objectMapper.writeValueAsString(publicIdentity);
            String externalRecords = objectMapper.writeValueAsString(external);
            String crossTenantRecords = objectMapper.writeValueAsString(crossTenant);
            byte[] zip = encryptZip(
                password.toCharArray(), manifest, records, enterpriseTableRecords, publicIdentityRecords,
                externalRecords, crossTenantRecords
            );
            String checksum = sha256(zip);
            LocalDateTime expiresAt = LocalDateTime.now().plusMinutes(10);
            ArchiveConfirmation confirmation = new ArchiveConfirmation(
                tenantCode, lifecycleState.tenantId(), lifecycleState.fenceKey(), checksum,
                external.attachmentManifest().sha256(), archiveStateDigest, expiresAt
            );
            store.save(ARCHIVE_CONFIRMATION_NAMESPACE, tenantCode, confirmation);
            rememberPendingArchive(tenantCode, new PendingArchive(
                confirmation.tenantId(), confirmation.fenceKey(),
                confirmation.archiveSha256(), confirmation.attachmentManifestSha256(),
                confirmation.archiveStateDigest(), confirmation.expiresAt()
            ));
            return new TenantArchiveResponse(
                tenantCode + "-archive-" + FILE_TIME.format(LocalDateTime.now()) + ".zip",
                "application/zip", Base64.getEncoder().encodeToString(zip), checksum, totalRecords
            );
        } catch (BusinessException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BusinessException(1012, "企业归档生成失败", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    public TenantDestructiveActionResponse reset(String tenantCode, String archiveSha256) {
        requirePlatformTenantAuditWriter();
        return withLifecycleQualification(tenantCode, archiveSha256, "RESET", "企业禁用后才可数据重置",
            (lifecycleState, window, rememberClose, archives) ->
                resetLocked(tenantCode, archiveSha256, lifecycleState, window, rememberClose, archives));
    }

    private TenantDestructiveActionResponse resetLocked(String tenantCode, String archiveSha256,
            TenantLifecycleFenceState lifecycleState, com.fms.auth.IdentityQualificationState.Window window,
            java.util.function.Consumer<CrossAuthorizationCloseIntent> rememberClose, LifecycleArchives archives) {
        TenantRecord tenant = requireFreshTenant(tenantCode, lifecycleState);
        requireDisabled(lifecycleState, "企业禁用后才可数据重置");
        TenantDirectoryRow directory = requireResetDirectory(tenantCode, lifecycleState, tenant.status());
        long initialAdministratorUserId = requireInitialAdministratorUserId(directory);
        VerifiedResetAdministratorProof proof = proveResetAdministrator(lifecycleState, initialAdministratorUserId);
        ExternalArchiveService externalArchive = requireExternalArchive();
        externalArchive.verifyAvailable();
        DeletionAuthorizationContext authorization = requireConfirmedArchive(
            tenantCode, archiveSha256, externalArchive, lifecycleState, archives.readPins()
        ).withOperationType("RESET");
        var lifecycleAudit = new PlatformLifecycleAuditIntent(lifecycleState, tenant, primaryDataSource,
            tableGroupProvisioner, authorization);
        QualificationRemovalSnapshot qualificationBefore = lockQualificationRemoval(lifecycleState,
            initialAdministratorUserId);
        JdbcJsonStateStore store = requireStateStore();
        var crossTenant = closeCrossTenantRelations(tenantCode, lifecycleState, authorization, rememberClose);
        var crossAudit = prepareCrossLifecycleAudits(crossTenant, archives.candidates());
        crossTenant.failureStage(CrossAuthorizationFailureStage.PARENT_CLEANUP);
        ExternalArchiveService.TenantDataDeletion externalDeletion;
        try (var scope = voucherArchiveReadScope(lifecycleState)) {
            externalDeletion = externalArchive.deleteTenantDataWithAuthorization(tenantCode, authorization, scope);
        }
        FixedTableDeleteIntent deleteIntent = fixedTableDeleteIntent(lifecycleState, "RESET", authorization);
        FixedTableRemoval enterpriseRemoval = deleteFixedEnterpriseTables(
            deleteIntent, null
        );
        ResetIdentityRemoval identityRemoval = deleteResetIdentityRows(proof, authorization);
        requireQualificationRemoval(lifecycleState, qualificationBefore, enterpriseRemoval.employees(),
            identityRemoval.members(), initialAdministratorUserId);
        if (!qualificationBefore.targets().isEmpty()) window.recordChanges(qualificationBefore.targets());
        TenantDirectoryRow currentDirectory = requireResetDirectory(tenantCode, lifecycleState, TenantStatus.disabled);
        long currentInitialAdministratorUserId = requireInitialAdministratorUserId(currentDirectory);
        if (currentInitialAdministratorUserId != initialAdministratorUserId) {
            throw new TenantLifecycleFenceException("RESET初始管理员证明在清理期间已变化");
        }
        proveResetAdministrator(lifecycleState, currentInitialAdministratorUserId);
        int removed = crossTenant.removed() + enterpriseRemoval.total() + externalDeletion.removed()
            + identityRemoval.total() + store.deleteByTenant(tenantCode, List.of("tenant"));
        lifecycleAudit.complete(removed, externalDeletion);
        clearPendingArchiveAfterCommit(tenantCode);
        crossTenant.failureStage(CrossAuthorizationFailureStage.SUCCESS_AUDIT);
        appendLifecycleAudits(lifecycleAudit, crossAudit);
        return new TenantDestructiveActionResponse("reset", tenantCode, removed);
    }

    public TenantDestructiveActionResponse delete(String tenantCode, String archiveSha256) {
        requirePlatformTenantAuditWriter();
        return withLifecycleQualification(tenantCode, archiveSha256, "DELETE", "企业禁用后才可删除",
            (lifecycleState, window, rememberClose, archives) ->
                deleteLocked(tenantCode, archiveSha256, lifecycleState, window, rememberClose, archives));
    }

    private TenantDestructiveActionResponse deleteLocked(String tenantCode, String archiveSha256,
            TenantLifecycleFenceState lifecycleState, com.fms.auth.IdentityQualificationState.Window window,
            java.util.function.Consumer<CrossAuthorizationCloseIntent> rememberClose, LifecycleArchives archives) {
        TenantRecord tenant = requireFreshTenant(tenantCode, lifecycleState);
        requireDisabled(lifecycleState, "企业禁用后才可删除");
        ExternalArchiveService externalArchive = requireExternalArchive();
        externalArchive.verifyAvailable();
        DeletionAuthorizationContext authorization = requireConfirmedArchive(
            tenantCode, archiveSha256, externalArchive, lifecycleState, archives.readPins()
        ).withOperationType("DELETE");
        if (!voucherRepository.findByTenant(tenantCode).isEmpty() || initialBalanceRepository.hasData(tenantCode)) {
            throw new BusinessException(1014, "该企业已有财务数据，不能删除，请选择禁用", HttpStatus.CONFLICT);
        }
        TenantFinancialDataGuard.NoFinancialFactsProof financialProof;
        try (var scope = fixedTableArchiveReadScope(lifecycleState)) {
            financialProof = financialDataGuard.requireNoFinancialData(scope);
            TenantFinancialDataGuard.NoFinancialFactsProof.requireForDelete(financialProof, scope);
        }
        var lifecycleAudit = new PlatformLifecycleAuditIntent(lifecycleState, tenant, primaryDataSource,
            tableGroupProvisioner, authorization);
        QualificationRemovalSnapshot qualificationBefore = lockQualificationRemoval(lifecycleState, null);
        var crossTenant = closeCrossTenantRelations(tenantCode, lifecycleState, authorization, rememberClose);
        var crossAudit = prepareCrossLifecycleAudits(crossTenant, archives.candidates());
        crossTenant.failureStage(CrossAuthorizationFailureStage.PARENT_CLEANUP);
        FixedTableDeleteIntent deleteIntent = fixedTableDeleteIntent(lifecycleState, "DELETE", authorization);
        FixedTableRemoval enterpriseRemoval = deleteFixedEnterpriseTables(deleteIntent, financialProof);
        int identityRowsRemoved = deleteTenantIdentityMembers(deleteIntent);
        requireQualificationRemoval(lifecycleState, qualificationBefore, enterpriseRemoval.employees(),
            identityRowsRemoved, null);
        JdbcJsonStateStore store = requireStateStore();
        ExternalArchiveService.TenantDataDeletion externalDeletion;
        try (var scope = voucherArchiveReadScope(lifecycleState)) {
            externalDeletion = externalArchive.deleteTenantDataWithAuthorization(tenantCode, authorization, scope);
        }
        int removed = crossTenant.removed() + enterpriseRemoval.total() + identityRowsRemoved + externalDeletion.removed()
            + store.deleteByTenant(tenantCode, List.of());
        deleteDirectoryRow(lifecycleState, deleteIntent);
        lifecycleFence.delete(tenantCode);
        var changed = new java.util.LinkedHashSet<>(qualificationBefore.targets());
        changed.add(com.fms.auth.IdentityQualificationState.Target.tenantCommon(
            com.fms.auth.IdentityQualificationState.Domain.tenant(lifecycleState.tenantId())));
        window.recordChanges(changed);
        lifecycleAudit.completeDeletion(removed, externalDeletion, qualificationSessions);
        clearPendingArchiveAfterCommit(tenantCode);
        crossTenant.failureStage(CrossAuthorizationFailureStage.SUCCESS_AUDIT);
        appendLifecycleAudits(lifecycleAudit, crossAudit);
        return new TenantDestructiveActionResponse("delete", tenantCode, removed);
    }

    @FunctionalInterface
    private interface LifecycleAction<T> {
        T apply(TenantLifecycleFenceState state, com.fms.auth.IdentityQualificationState.Window window,
            java.util.function.Consumer<CrossAuthorizationCloseIntent> rememberClose, LifecycleArchives archives);
    }

    private <T> T withLifecycleQualification(String tenantCode, String archiveSha256, String operation,
        String disabledMessage, LifecycleAction<T> action) {
        if (qualificationContexts == null || qualifications == null || qualificationSessions == null
            || qualificationTransaction == null || qualificationWriteLock == null
            || lifecycleFence.lockDataSource() != primaryDataSource) {
            throw new TenantLifecycleFenceException("企业生命周期资格事务未配置");
        }
        var readPins = new java.util.HashSet<LifecycleReadPin>();
        for (int attempt = 1; ; attempt++) {
            var candidates = prepareLifecycleArchives(tenantCode, archiveSha256, operation, disabledMessage, readPins);
            var archives = new LifecycleArchives(candidates, Set.copyOf(readPins));
            var close = new java.util.concurrent.atomic.AtomicReference<CrossAuthorizationCloseIntent>();
            var completion = new AtomicInteger(TransactionSynchronization.STATUS_UNKNOWN);
            try {
                return qualificationContexts.execute(qualificationTransaction, ignored -> {
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override public void afterCompletion(int status) { completion.set(status); }
                    });
                    var lifecycleState = lockDisabledLifecycle(tenantCode, disabledMessage);
                    try (var original = qualificationContexts.requireCurrent()) {
                        Connection connection = qualificationSessions.getConnection();
                        original.assertBound(connection);
                        var domain = com.fms.auth.IdentityQualificationState.Domain.tenant(lifecycleState.tenantId());
                        try (var window = qualifications.lock(connection, original, List.of(
                                new com.fms.auth.IdentityQualificationState.LockRequest(
                                    domain, com.fms.auth.IdentityQualificationState.Mode.WRITE)))) {
                            return action.apply(lifecycleState, window, close::set, archives);
                        }
                    }
                });
            } catch (RuntimeException | Error failure) {
                if (attempt < 3 && completion.get() == TransactionSynchronization.STATUS_ROLLED_BACK
                    && (failure instanceof ArchiveSnapshotChanged || failure instanceof LifecycleArchivePlanChanged)) {
                    qualificationWriteLock.requireLifecycleReleased(tenantCode);
                    continue;
                }
                appendCrossLifecycleFailures(close.get(), failure);
                throw failure;
            }
        }
    }

    private TenantLifecycleFenceState lockDisabledLifecycle(String tenantCode, String disabledMessage) {
        qualificationWriteLock.requireExclusiveLifecycleAvailable(tenantCode);
        var state = requireArchiveLifecycleState(lockTenantGraph(tenantCode, true));
        qualificationWriteLock.lockExclusiveLifecycle(tenantCode);
        requireDisabled(state, disabledMessage);
        return state;
    }

    private List<PreparedLifecycleArchive> prepareLifecycleArchives(String tenantCode, String archiveSha256,
        String operation, String disabledMessage, Set<LifecycleReadPin> readPins) {
        if (crossTenantArchiveService == null) return List.of();
        var sources = qualificationContexts.execute(qualificationTransaction, ignored -> {
            var state = lockDisabledLifecycle(tenantCode, disabledMessage);
            var actor = tableRoutes.captureCrossAuthorizationLifecycleActor();
            var pending = requirePendingArchive(tenantCode, archiveSha256, state);
            return crossTenantArchiveService.planLifecycleAuditSources(tenantCode, state.tenantId()).stream()
                .map(source -> new LifecycleRelationArchiveSource(state, operation, pending.archiveStateDigest(), actor.userId(), source))
                .toList();
        });
        if (sources.isEmpty()) return List.of();
        if (archivePrefetcher == null) throw new TenantLifecycleFenceException("企业生命周期归档读取未装配");
        var archives = new ArrayList<PreparedLifecycleArchive>(sources.size());
        for (var source : sources) {
            var archive = archivePrefetcher.prefetchCrossAuthorizationLifecycle(source);
            var pin = archive.lifecycleReadPin(source);
            if (pin != null) readPins.add(pin);
            archives.add(new PreparedLifecycleArchive(source, archive));
        }
        return List.copyOf(archives);
    }

    private void appendCrossLifecycleFailures(CrossAuthorizationCloseIntent intent, Throwable failure) {
        if (intent == null) return;
        try {
            var events = intent.takeFailureEvents(failure, qualificationWriteLock, primaryDataSource);
            if (!events.isEmpty()) auditService.appendCrossAuthorizationLifecycleFailures(events);
        } catch (RuntimeException auditFailure) {
            LOG.warn("跨企业生命周期回滚审计未确认");
        }
    }

    /**
     * Explicitly preserves the behavior of package-private compatibility constructors.
     * Spring uses the longest constructor and the real probe list instead.
     */
    private static TenantFinancialDataGuard compatibilityFinancialDataGuard() {
        return new TenantFinancialDataGuard(List.of(new TenantFinancialFactProbe() {
            @Override
            public String category() {
                return "兼容构造";
            }

            @Override
            public boolean hasFinancialFacts(String tenantCode) {
                return false;
            }
        }));
    }

    private PendingArchive requirePendingArchive(String tenantCode, String archiveSha256, TenantLifecycleFenceState lifecycleState) {
        PendingArchive pending = pendingArchives.get(tenantCode);
        ArchiveConfirmation persisted = null;
        if (pending == null) {
            try {
                JdbcJsonStateStore store = requireStateStore();
                persisted = store.loadAll(ARCHIVE_CONFIRMATION_NAMESPACE, ArchiveConfirmation.class).stream()
                    .filter(item -> tenantCode.equals(item.tenantCode()))
                    .findFirst().orElse(null);
                if (persisted != null) {
                    pending = new PendingArchive(
                        persisted.tenantId(), persisted.fenceKey(),
                        persisted.archiveSha256(), persisted.attachmentManifestSha256(),
                        persisted.archiveStateDigest(), persisted.expiresAt()
                    );
                }
            } catch (BusinessException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                throw archiveStateChanged();
            }
        }
        if (pending == null || pending.expiresAt() == null || pending.sha256() == null
            || archiveSha256 == null || !constantTimeDigestEquals(pending.sha256(), archiveSha256)
            || pending.expiresAt().isBefore(LocalDateTime.now())) {
            throw new BusinessException(1015, "请先下载并确认当前归档包", HttpStatus.CONFLICT);
        }
        if (pending.tenantId() <= 0 || pending.fenceKey() == null || pending.fenceKey().isBlank()
            || lifecycleState == null || lifecycleState.tenantId() <= 0 || lifecycleState.fenceKey() == null
            || !tenantCode.equals(lifecycleState.tenantCode())
            || pending.tenantId() != lifecycleState.tenantId()
            || !pending.fenceKey().equals(lifecycleState.fenceKey())) {
            throw archiveStateChanged();
        }
        if (!validDigest(pending.archiveStateDigest()) || !validDigest(pending.attachmentManifestSha256())) {
            throw archiveStateChanged();
        }
        return pending;
    }

    private DeletionAuthorizationContext requireConfirmedArchive(
        String tenantCode, String archiveSha256, ExternalArchiveService externalArchive,
        TenantLifecycleFenceState lifecycleState, Set<LifecycleReadPin> readPins
    ) {
        var pending = requirePendingArchive(tenantCode, archiveSha256, lifecycleState);
        ExternalArchiveSnapshot current = snapshotExternal(tenantCode, externalArchive, lifecycleState);
        if (current == null || current.attachmentManifest() == null
            || !constantTimeDigestEquals(pending.attachmentManifestSha256(), current.attachmentManifest().sha256())) {
            throw new BusinessException(1018, "归档后附件清单已变化，禁止删除或重置", HttpStatus.CONFLICT);
        }
        CrossTenantArchiveSnapshot currentCrossTenant = crossTenantSnapshot(tenantCode);
        EnterpriseTableArchiveSnapshot currentEnterpriseTables;
        PublicIdentityArchiveSnapshot currentPublicIdentity;
        try {
            currentEnterpriseTables = snapshotFixedTables(lifecycleState, readPins);
            currentPublicIdentity = snapshotPublicIdentity(lifecycleState);
        } catch (RuntimeException exception) {
            throw archiveStateChanged();
        }
        JdbcJsonStateStore store = requireStateStore();
        List<ArchiveStateEntry> currentEntries = new ArrayList<>();
        try {
            for (JdbcJsonStateStore.StateEntry entry : store.loadByTenant(tenantCode)) {
                if (excludedStateNamespace(entry.namespace())) continue;
                currentEntries.add(new ArchiveStateEntry(entry.namespace(), entry.key(), sanitize(entry.payloadJson())));
            }
        } catch (Exception exception) {
            throw archiveStateChanged();
        }
        String currentDigest;
        try {
            currentDigest = archiveStateDigest(
                currentEntries, current, currentCrossTenant, currentEnterpriseTables, currentPublicIdentity
            );
        } catch (Exception exception) {
            throw archiveStateChanged();
        }
        if (!constantTimeDigestEquals(pending.archiveStateDigest(), currentDigest)) {
            throw archiveStateChanged();
        }
        return new DeletionAuthorizationContext(
            "RESET", lifecycleState.tenantCode(), lifecycleState.tenantId(), lifecycleState.fenceKey(), archiveSha256,
            pending.archiveStateDigest(), current.attachmentManifest()
        );
    }

    private ExternalArchiveSnapshot snapshotExternal(String tenantCode, ExternalArchiveService externalArchive,
        TenantLifecycleFenceState lifecycleState) {
        try (var scope = voucherArchiveReadScope(lifecycleState)) {
            return externalArchive.snapshot(tenantCode, scope);
        }
    }

    private EnterpriseTableArchiveSnapshot snapshotFixedTables(TenantLifecycleFenceState lifecycleState) {
        return snapshotFixedTables(lifecycleState, Set.of());
    }

    private EnterpriseTableArchiveSnapshot snapshotFixedTables(TenantLifecycleFenceState lifecycleState, Set<LifecycleReadPin> readPins) {
        requireFixedTableInfrastructure();
        FixedTableArchiveIntent intent = fixedTableArchiveIntent(lifecycleState);
        var archivedTables = new ArrayList<EnterpriseTableArchive>();
        try (var scope = tableRoutes.currentTenantArchiveTableRead(intent)) {
            for (TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor table : intent.tables()) {
                List<Map<String, Object>> rows = TenantArchiveFixedTableMapper.readRows(
                    fixedTableMapper, scope, table.logicalName()
                );
                if (rows == null) throw new TenantLifecycleFenceException("企业表组归档读取结果缺失");
                List<JsonNode> safeRows = new ArrayList<>(rows.size());
                for (Map<String, Object> row : rows) {
                    if (row == null) throw new TenantLifecycleFenceException("企业表组归档行无效");
                    // 只消除本次操作为读归档而新增的记录，原确认范围内的其他行照常比对。
                    if ("audit_archive_pin".equals(table.logicalName()) && !readPins.isEmpty()
                        && row.get("object_id") instanceof Number objectId && row.get("pin_id") instanceof byte[] pinId
                        && readPins.contains(new LifecycleReadPin(lifecycleState.tenantId(), objectId.longValue(),
                            HexFormat.of().formatHex(pinId)))) continue;
                    JsonNode safeRow = canonicalNode(objectMapper.valueToTree(row));
                    redact(safeRow);
                    safeRows.add(safeRow);
                }
                safeRows.sort(Comparator.comparing(JsonNode::toString));
                archivedTables.add(new EnterpriseTableArchive(table.logicalName(), List.copyOf(safeRows)));
            }
            intent.requireCurrent();
            scope.checkCurrentAction();
        }
        return new EnterpriseTableArchiveSnapshot(intent.catalogSha256(), List.copyOf(archivedTables));
    }

    private PublicIdentityArchiveSnapshot snapshotPublicIdentity(TenantLifecycleFenceState lifecycleState) {
        if (tableRoutes == null || publicProjectionMapper == null || primaryDataSource == null) {
            throw new TenantLifecycleFenceException("公共身份归档投影路由未配置");
        }
        PublicProjectionArchiveIntent intent = new PublicProjectionArchiveIntent(lifecycleState, primaryDataSource);
        try (var scope = tableRoutes.currentTenantArchivePublicProjectionRead(intent)) {
            scope.checkCurrentAction();
            List<Map<String, Object>> memberRows = publicProjectionMapper.selectTenantMembershipEdges(scope);
            scope.checkCurrentAction();
            List<Map<String, Object>> loginAuditRows = publicProjectionMapper.selectTenantLoginAuditEvents(scope);
            scope.checkCurrentAction();
            return new PublicIdentityArchiveSnapshot(archiveRows(memberRows), archiveRows(loginAuditRows));
        }
    }

    private List<JsonNode> archiveRows(List<Map<String, Object>> rows) {
        if (rows == null) throw new TenantLifecycleFenceException("公共身份归档读取结果缺失");
        List<JsonNode> safeRows = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            if (row == null || row.keySet().stream().anyMatch(key -> key != null
                && ("attempted_username".equalsIgnoreCase(key) || "attemptedUsername".equalsIgnoreCase(key)))) {
                throw new TenantLifecycleFenceException("公共身份归档行无效");
            }
            JsonNode safeRow = canonicalNode(objectMapper.valueToTree(row));
            redact(safeRow);
            safeRows.add(safeRow);
        }
        safeRows.sort(Comparator.comparing(JsonNode::toString));
        return List.copyOf(safeRows);
    }

    private List<PublicIdentityArchiveCategoryManifest> publicIdentityManifest(
        PublicIdentityArchiveSnapshot snapshot
    ) {
        return List.of(
            new PublicIdentityArchiveCategoryManifest("tenant_membership", snapshot.memberEdges().size()),
            new PublicIdentityArchiveCategoryManifest("tenant_login_audit", snapshot.loginAuditEvents().size())
        );
    }

    private FixedTableArchiveIntent fixedTableArchiveIntent(TenantLifecycleFenceState lifecycleState) {
        requireFixedTableInfrastructure();
        return new FixedTableArchiveIntent(lifecycleState, tableGroupProvisioner, primaryDataSource);
    }

    private FixedTableDeleteIntent fixedTableDeleteIntent(
        TenantLifecycleFenceState lifecycleState, String operation, DeletionAuthorizationContext authorization
    ) {
        requireFixedTableInfrastructure();
        return new FixedTableDeleteIntent(
            lifecycleState, tableGroupProvisioner, primaryDataSource, operation, authorization
        );
    }

    private ResetAdministratorProofIntent resetAdministratorProofIntent(
        TenantLifecycleFenceState lifecycleState, long initialAdministratorUserId
    ) {
        requireResetIdentityInfrastructure();
        return new ResetAdministratorProofIntent(
            lifecycleState, tableGroupProvisioner, primaryDataSource, initialAdministratorUserId
        );
    }

    private ResetIdentityCleanupIntent resetIdentityCleanupIntent(
        VerifiedResetAdministratorProof proof, DeletionAuthorizationContext authorization
    ) {
        requireResetIdentityInfrastructure();
        return new ResetIdentityCleanupIntent(proof, tableGroupProvisioner, primaryDataSource, authorization);
    }

    private void requireResetIdentityInfrastructure() {
        if (tableRoutes == null || resetIdentityMapper == null || tenantDirectories == null || tenantConfigs == null
            || tableGroupProvisioner == null || primaryDataSource == null) {
            throw new TenantLifecycleFenceException("RESET可信管理员身份路由未配置");
        }
    }

    static boolean isPreservedEnterpriseTable(String operation, String logicalName) {
        return ALWAYS_PRESERVED_ENTERPRISE_TABLES.contains(logicalName)
            || ("RESET".equals(operation) && RESET_PRESERVED_ENTERPRISE_TABLES.contains(logicalName));
    }

    private record FixedTableRemoval(int total, int employees) { }

    private record QualificationRemovalSnapshot(int employeeCount, Set<Long> removedMembers,
            Set<com.fms.auth.IdentityQualificationState.Target> targets) { }

    private QualificationRemovalSnapshot lockQualificationRemoval(TenantLifecycleFenceState lifecycle,
            Long retainedAdministrator) {
        Connection connection = qualificationSessions.getConnection();
        var domain = com.fms.auth.IdentityQualificationState.Domain.tenant(lifecycle.tenantId());
        var targets = new java.util.LinkedHashSet<com.fms.auth.IdentityQualificationState.Target>();
        var employeeRows = lockQualificationEmployees(lifecycle, connection);
        var employeeIds = new java.util.HashSet<Long>();
        for (var row : employeeRows) {
            if (row == null || row.employeeId() == null || row.employeeId() <= 0
                || !employeeIds.add(row.employeeId()) || row.userId() != null && row.userId() <= 0) {
                throw new TenantLifecycleFenceException("员工资格来源不可核");
            }
            targets.add(com.fms.auth.IdentityQualificationState.Target.employee(domain, row.employeeId()));
            if (row.userId() != null) {
                targets.add(com.fms.auth.IdentityQualificationState.Target.member(domain, row.userId()));
            }
            byte[] wx = row.wxUserId();
            if (wx != null && wx.length > 0) {
                try {
                    String value = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(wx)).toString();
                    targets.add(com.fms.auth.IdentityQualificationState.Target.employeeWx(domain, value));
                } catch (java.nio.charset.CharacterCodingException | IllegalArgumentException invalid) {
                    throw new TenantLifecycleFenceException("员工资格来源不可核");
                }
            }
        }
        Set<Long> allMembers = lockQualificationMembers(lifecycle, connection);
        if (retainedAdministrator != null && !allMembers.contains(retainedAdministrator)) {
            throw new TenantLifecycleFenceException("RESET保留成员资格来源不可核");
        }
        var removed = new java.util.LinkedHashSet<>(allMembers);
        if (retainedAdministrator != null) removed.remove(retainedAdministrator);
        removed.forEach(id -> targets.add(com.fms.auth.IdentityQualificationState.Target.member(domain, id)));
        return new QualificationRemovalSnapshot(employeeRows.size(), Set.copyOf(removed), Set.copyOf(targets));
    }

    private List<TenantArchiveFixedTableMapper.EmployeeQualificationRow> lockQualificationEmployees(
            TenantLifecycleFenceState lifecycle, Connection connection) {
        FixedTableArchiveIntent intent = fixedTableArchiveIntent(lifecycle);
        try (var scope = tableRoutes.currentTenantArchiveTableRead(intent)) {
            if (!intent.uses(connection) || qualificationSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("员工资格来源不属于原主事务");
            }
            var rows = TenantArchiveFixedTableMapper.lockEmployeeQualifications(
                qualificationSessions.getMapper(TenantArchiveFixedTableMapper.class), scope);
            if (rows == null || !intent.uses(connection) || qualificationSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("员工资格来源不可核");
            }
            return List.copyOf(rows);
        }
    }

    private Set<Long> lockQualificationMembers(TenantLifecycleFenceState lifecycle, Connection connection) {
        var intent = new PublicProjectionArchiveIntent(lifecycle, primaryDataSource);
        try (var scope = tableRoutes.currentTenantArchivePublicProjectionRead(intent)) {
            if (!intent.uses(connection) || qualificationSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("成员资格来源不属于原主事务");
            }
            scope.checkCurrentAction();
            var rows = qualificationSessions.getMapper(TenantArchivePublicProjectionMapper.class)
                .lockQualificationMembers(scope);
            scope.checkCurrentAction();
            if (rows == null || !intent.uses(connection) || qualificationSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("成员资格来源不可核");
            }
            var ids = new java.util.LinkedHashSet<Long>();
            for (var row : rows) {
                if (row == null || !Long.valueOf(lifecycle.tenantId()).equals(row.tenantId())
                    || row.userId() == null || row.userId() <= 0 || !ids.add(row.userId())) {
                    throw new TenantLifecycleFenceException("成员资格来源不可核");
                }
            }
            return Set.copyOf(ids);
        }
    }

    private void requireQualificationRemoval(TenantLifecycleFenceState lifecycle, QualificationRemovalSnapshot before,
            int removedEmployees, int removedMembers, Long retainedAdministrator) {
        Connection connection = qualificationSessions.getConnection();
        if (removedEmployees != before.employeeCount() || removedMembers != before.removedMembers().size()
            || !lockQualificationEmployees(lifecycle, connection).isEmpty()) {
            throw new TenantLifecycleFenceException("实际身份资格清理与原来源不一致");
        }
        Set<Long> remaining = lockQualificationMembers(lifecycle, connection);
        if (!remaining.equals(retainedAdministrator == null ? Set.of() : Set.of(retainedAdministrator))) {
            throw new TenantLifecycleFenceException("实际成员清理与原来源不一致");
        }
    }

    private FixedTableRemoval deleteFixedEnterpriseTables(
        FixedTableDeleteIntent intent, TenantFinancialDataGuard.NoFinancialFactsProof financialProof
    ) {
        requireFixedTableInfrastructure();
        int removed = 0;
        int employeeRows = -1;
        try (var scope = tableRoutes.currentTenantLifecycleTableDelete(intent)) {
            if (financialProof != null) financialProof.requireForLifecycleDelete(scope);
            for (TenantTableGroupProvisioner.FixedEnterpriseTableDescriptor table : intent.tables()) {
                if (isPreservedEnterpriseTable(intent.operation(), table.logicalName())) {
                    continue;
                }
                int affected = TenantArchiveFixedTableMapper.deleteRows(
                    qualificationSessions.getMapper(TenantArchiveFixedTableMapper.class), scope, table.logicalName());
                if (affected < 0) throw new TenantLifecycleFenceException("企业表组删除行数无效");
                if ("employee".equals(table.logicalName())) {
                    if (employeeRows >= 0) throw new TenantLifecycleFenceException("员工清理目录重复");
                    employeeRows = affected;
                }
                removed = Math.addExact(removed, affected);
            }
            intent.requireCurrent();
            scope.checkCurrentAction();
        }
        if (employeeRows < 0) throw new TenantLifecycleFenceException("员工清理目录缺失");
        return new FixedTableRemoval(removed, employeeRows);
    }

    private void requireFixedTableInfrastructure() {
        if (tableRoutes == null || fixedTableMapper == null || tableGroupProvisioner == null
            || primaryDataSource == null) {
            throw new TenantLifecycleFenceException("固定企业表组归档路由未配置");
        }
    }

    private TenantTableRouteService.VoucherArchiveReadScope voucherArchiveReadScope(
        TenantLifecycleFenceState lifecycleState) {
        if (tableRoutes == null) throw new TenantLifecycleFenceException("归档凭证读取路由未配置");
        return tableRoutes.currentTenantArchiveVoucherRead(voucherArchiveReadIntent(lifecycleState));
    }

    private TenantTableRouteService.TenantArchiveTableReadScope fixedTableArchiveReadScope(
        TenantLifecycleFenceState lifecycleState) {
        return fixedTableArchiveReadScope(fixedTableArchiveIntent(lifecycleState));
    }

    private TenantTableRouteService.TenantArchiveTableReadScope fixedTableArchiveReadScope(
        FixedTableArchiveIntent intent) {
        requireFixedTableInfrastructure();
        return tableRoutes.currentTenantArchiveTableRead(intent);
    }

    private TenantRecord requireFreshTenant(String tenantCode, TenantLifecycleFenceState lifecycleState) {
        if (lifecycleState == null || lifecycleState.tenantId() <= 0
            || lifecycleState.fenceKey() == null
            || !TenantLifecycleFenceRepository.keyFor(tenantCode).equals(lifecycleState.fenceKey())
            || !tenantCode.equals(lifecycleState.tenantCode())) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }
        if (qualificationSessions == null) throw new TenantLifecycleFenceException("企业目录原主会话未配置");
        TenantDirectoryRow directory = qualificationSessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
        if (directory == null || !Long.valueOf(lifecycleState.tenantId()).equals(directory.getId())) {
            throw new TenantLifecycleFenceException("租户生命周期锁锚点对应企业缺失");
        }
        TenantRecord tenant = qualificationSessions.getMapper(TenantConfigMapper.class)
            .findConfiguration(directory).toTenantRecord(directory);
        if (tenant.status() != lifecycleState.status()) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }
        return tenant;
    }

    /** 只由原DELETE动作在成员清理与读回完成后删除已锁定的公共目录行。 */
    private void deleteDirectoryRow(TenantLifecycleFenceState lifecycle, FixedTableDeleteIntent deleteIntent) {
        Connection connection = qualificationSessions.getConnection();
        var projection = new PublicProjectionArchiveIntent(lifecycle, primaryDataSource);
        try (var scope = tableRoutes.currentTenantArchivePublicProjectionRead(projection)) {
            scope.checkCurrentAction();
            deleteIntent.requireCurrent();
            if (!"DELETE".equals(deleteIntent.operation()) || !deleteIntent.uses(connection)
                || !projection.uses(connection) || qualificationSessions.getConnection() != connection
                || !Long.valueOf(lifecycle.tenantId()).equals(scope.getTenantId())) {
                throw new TenantLifecycleFenceException("企业目录清理来源不可核");
            }
            try (var statement = connection.prepareStatement("DELETE FROM tenant "
                    + "WHERE id=? AND BINARY tenant_code=BINARY ? AND BINARY status=BINARY 'disabled'")) {
                statement.setLong(1, lifecycle.tenantId());
                statement.setString(2, lifecycle.tenantCode());
                if (statement.executeUpdate() != 1 || statement.getWarnings() != null) {
                    throw new TenantLifecycleFenceException("企业目录清理目标不一致");
                }
            } catch (SQLException failure) {
                throw new TenantLifecycleFenceException("企业目录清理不可核");
            }
            scope.checkCurrentAction();
            deleteIntent.requireCurrent();
            if (!projection.uses(connection) || qualificationSessions.getConnection() != connection) {
                throw new TenantLifecycleFenceException("企业目录清理原事务已变化");
            }
        }
    }

    private TenantLifecycleFenceState lockTenantGraph(String tenantCode, boolean exclusive) {
        if (crossTenantArchiveService != null) {
            return crossTenantArchiveService.lockTenantGraphForArchive(tenantCode, exclusive);
        }
        return exclusive ? lifecycleFence.lockForUpdate(tenantCode) : lifecycleFence.lockForShare(tenantCode);
    }

    private CrossTenantArchiveSnapshot crossTenantSnapshot(String tenantCode) {
        if (crossTenantArchiveService == null) {
            return new CrossTenantArchiveSnapshot(List.of(), List.of());
        }
        CrossTenantArchiveSnapshot snapshot = crossTenantArchiveService.snapshot(tenantCode);
        if (snapshot == null) {
            throw archiveStateChanged();
        }
        return snapshot;
    }

    private record CrossCloseResult(int removed,
        List<CrossTenantAuthorizationArchiveService.LifecycleAuditIntent> auditIntents,
        CrossAuthorizationCloseIntent intent) {
        private void markAuditPrepared() { if (intent != null) intent.markAuditPrepared(); }
        private void failureStage(CrossAuthorizationFailureStage stage) { if (intent != null) intent.failureStage(stage); }
    }

    private CrossCloseResult closeCrossTenantRelations(String tenantCode, TenantLifecycleFenceState lifecycleState,
        DeletionAuthorizationContext authorization, java.util.function.Consumer<CrossAuthorizationCloseIntent> rememberClose) {
        if (crossTenantArchiveService == null) {
            return new CrossCloseResult(0, List.of(), null);
        }
        if (!tenantCode.equals(lifecycleState.tenantCode())) throw archiveStateChanged();
        var intent = new CrossAuthorizationCloseIntent(lifecycleState, primaryDataSource,
            authorization.operationType(), authorization);
        intent.failureActor = tableRoutes.captureCrossAuthorizationLifecycleActor(intent);
        rememberClose.accept(intent);
        int removed = crossTenantArchiveService.closeForTenant(intent);
        return new CrossCloseResult(removed, intent.takeAuditIntents(), intent);
    }

    private void requirePlatformTenantAuditWriter() {
        if (platformTenantBusinessAuditWriter == null || auditService == null) {
            throw new TenantLifecycleFenceException("企业生命周期审计写入器未配置");
        }
    }

    private com.fms.audit.TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch prepareCrossLifecycleAudits(
        CrossCloseResult close, List<PreparedLifecycleArchive> archives) {
        close.failureStage(CrossAuthorizationFailureStage.SUCCESS_AUDIT);
        var intents = close.auditIntents();
        if (archives.isEmpty()) {
            if (intents.stream().anyMatch(intent -> intent.sourceIdentity() != null)) throw new LifecycleArchivePlanChanged();
        } else {
            if (close.intent() == null || archives.size() != intents.size()) throw new LifecycleArchivePlanChanged();
            var parent = close.intent();
            for (int i = 0; i < intents.size(); i++) {
                var archive = archives.get(i);
                archive.source().requireParent(parent);
                if (!archive.source().matches(intents.get(i))) throw new LifecycleArchivePlanChanged();
                if ("DELETE".equals(parent.operation()) && archive.source().tenantId() == parent.tenantId()) {
                    archive.archive().bindLifecycleDeleteInstallation(parent);
                }
            }
        }
        var prepared = auditService.prepareCrossAuthorizationLifecycleBatch(intents,
            archives.stream().map(PreparedLifecycleArchive::archive).toList());
        if (close.intent() != null) {
            crossTenantArchiveService.persistLifecycleAssignmentRevisions(close.intent(), intents, prepared);
        }
        close.markAuditPrepared();
        return prepared;
    }

    private record PreparedLifecycleArchive(LifecycleRelationArchiveSource source, TenantBusinessArchive archive) { }

    private record LifecycleArchives(List<PreparedLifecycleArchive> candidates, Set<LifecycleReadPin> readPins) { }

    record LifecycleReadPin(long tenantId, long objectId, String pinIdHex) { }

    private static final class LifecycleArchivePlanChanged extends TenantLifecycleFenceException {
        private LifecycleArchivePlanChanged() { super("企业生命周期关闭的审计来源已变化"); }
    }

    /** 原归档已确认且平台操作者已核验后，签发具体跨企审计来源。 */
    @com.fasterxml.jackson.annotation.JsonIgnoreType
    static final class LifecycleRelationArchiveSource {
        private final Thread owner = Thread.currentThread();
        private final SecurityContext security = SecurityContextHolder.getContext();
        private final Authentication authentication = security.getAuthentication();
        private final RequestAttributes request = RequestContextHolder.getRequestAttributes();
        private final TenantLifecycleFenceState lifecycleState;
        private final String operation;
        private final String archiveStateDigest;
        private final long actorUserId;
        private final LifecycleAuditSource source;

        private LifecycleRelationArchiveSource(TenantLifecycleFenceState lifecycleState, String operation, String archiveStateDigest,
            long actorUserId, LifecycleAuditSource source) {
            this.lifecycleState = lifecycleState;
            this.operation = operation;
            this.archiveStateDigest = archiveStateDigest;
            this.actorUserId = actorUserId;
            this.source = source;
            requireCurrent();
        }

        void requireCurrent() {
            if (Thread.currentThread() != owner || SecurityContextHolder.getContext() != security
                || authentication == null || security.getAuthentication() != authentication || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal) || principal.isCrossTenant()
                || principal.userId() != actorUserId || !"system".equalsIgnoreCase(principal.tenantCode())
                || !"system".equalsIgnoreCase(principal.homeTenantCode()) || RequestContextHolder.getRequestAttributes() != request
                || !(request instanceof ServletRequestAttributes servlet) || servlet.getRequest() == null) {
                throw new TenantLifecycleFenceException("企业生命周期的归档来源已失效");
            }
        }

        void requireParent(CrossAuthorizationCloseIntent parent) {
            requireCurrent();
            parent.requireCurrent();
            if (!operation.equals(parent.operation()) || !lifecycleState.equals(parent.lifecycleState)
                || !archiveStateDigest.equals(parent.authorization.archiveStateDigest())
                || parent.failureActor == null || actorUserId != parent.failureActor.userId()) throw new LifecycleArchivePlanChanged();
        }

        private boolean matches(CrossTenantAuthorizationArchiveService.LifecycleAuditIntent intent) {
            return Long.valueOf(tenantId()).equals(intent.ownerTenantId()) && tenantCode().equals(intent.ownerTenantCode())
                && identity().equals(intent.sourceIdentity());
        }

        long tenantId() { requireCurrent(); return source.ownerTenantId(); }
        String tenantCode() { requireCurrent(); return source.ownerTenantCode(); }
        AuditEventIdentity identity() { requireCurrent(); return source.identity(); }
    }

    private void appendLifecycleAudits(PlatformLifecycleAuditIntent intent,
        com.fms.audit.TenantBusinessAuditWriter.PreparedCrossAuthorizationBatch crossAudit) {
        var enterpriseAudit = platformTenantBusinessAuditWriter.prepareEnterpriseLifecycle(intent);
        var platformAudit = platformTenantBusinessAuditWriter.prepareLifecycle(intent);
        long targetTenantId = enterpriseAudit.tenantId();
        Long next;
        while ((next = crossAudit.nextTenantId()) != null && next <= targetTenantId) {
            if (next == targetTenantId && !intent.tenantCode().equals(crossAudit.nextTenantCode())) {
                throw new TenantLifecycleFenceException("生命周期审计域稳定身份与企业编码不一致");
            }
            crossAudit.lockNextIdentity();
        }
        enterpriseAudit.lockIdentity();
        while (crossAudit.nextTenantId() != null) crossAudit.lockNextIdentity();
        crossAudit.finishIdentityLocks();
        platformAudit.lockIdentity();
        crossAudit.appendAll();
        enterpriseAudit.append();
        platformAudit.append();
        intent.markAuditAppended();
    }

    private void clearPendingArchiveAfterCommit(String tenantCode) {
        PendingArchive pending = pendingArchives.get(tenantCode);
        if (pending == null) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { pendingArchives.remove(tenantCode, pending); }
        });
    }

    private void requireDisabled(TenantLifecycleFenceState lifecycleState, String message) {
        if (lifecycleState.status() != TenantStatus.disabled) {
            throw new BusinessException(1013, message, HttpStatus.CONFLICT);
        }
    }

    private TenantDirectoryRow requireResetDirectory(
        String tenantCode, TenantLifecycleFenceState lifecycleState, TenantStatus expectedStatus
    ) {
        requireResetIdentityInfrastructure();
        TenantDirectoryRow directory = tenantDirectories.findDirectory(tenantCode);
        if (directory == null) throw new TenantLifecycleFenceException("RESET目标企业公共目录缺失");
        directory.requireConsistent();
        if (!tenantCode.equals(directory.getTenantCode()) || lifecycleState.tenantId() != directory.getId()
            || !lifecycleState.fenceKey().equals(directory.getFenceKey())
            || !expectedStatus.name().equals(directory.getStatus())) {
            throw new TenantLifecycleFenceException("RESET目标企业公共目录与生命周期锁不一致");
        }
        return directory;
    }

    private long requireInitialAdministratorUserId(TenantDirectoryRow directory) {
        TenantConfigRow configuration = tenantConfigs.findConfiguration(directory);
        Long userId = configuration.trustedInitialAdministratorUserId();
        if (userId == null || userId <= 0) {
            throw new TenantLifecycleFenceException("无法唯一证明企业初始管理员稳定身份，已拒绝数据重置");
        }
        return userId;
    }

    private VerifiedResetAdministratorProof proveResetAdministrator(
        TenantLifecycleFenceState lifecycleState, long initialAdministratorUserId
    ) {
        ResetAdministratorProofIntent intent = resetAdministratorProofIntent(
            lifecycleState, initialAdministratorUserId
        );
        try (var scope = tableRoutes.currentTenantResetAdministratorProof(intent)) {
            List<TenantResetIdentityMapper.PlatformIdentityIdRow> platformIdentity =
                TenantResetIdentityMapper.readPlatformIdentity(resetIdentityMapper, scope);
            List<TenantResetIdentityMapper.TenantMemberProofRow> member =
                TenantResetIdentityMapper.readTenantMember(resetIdentityMapper, scope);
            List<TenantResetIdentityMapper.EnterpriseUserProofRow> user =
                TenantResetIdentityMapper.readEnterpriseUser(resetIdentityMapper, scope);
            List<TenantResetIdentityMapper.CompanyAdminRoleProofRow> role =
                TenantResetIdentityMapper.readCompanyAdminRole(resetIdentityMapper, scope,
                    "company_admin".getBytes(StandardCharsets.UTF_8));
            requireResetAdministratorFacts(intent, platformIdentity, member, user, role);
            intent.requireCurrent();
            scope.checkCurrentAction();
        }
        return new VerifiedResetAdministratorProof(intent);
    }

    private void requireResetAdministratorFacts(
        ResetAdministratorProofIntent intent,
        List<TenantResetIdentityMapper.PlatformIdentityIdRow> platformIdentity,
        List<TenantResetIdentityMapper.TenantMemberProofRow> members,
        List<TenantResetIdentityMapper.EnterpriseUserProofRow> users,
        List<TenantResetIdentityMapper.CompanyAdminRoleProofRow> roles
    ) {
        long userId = intent.initialAdministratorUserId();
        byte[] username = (intent.tenantCode() + "_admin").getBytes(StandardCharsets.UTF_8);
        if (platformIdentity == null || platformIdentity.size() != 1
            || !Long.valueOf(userId).equals(platformIdentity.getFirst().userId())
            || members == null || members.size() != 1 || users == null || users.size() != 1
            || roles == null || roles.size() != 1) {
            throw new TenantLifecycleFenceException("RESET初始管理员完整身份链缺失或重复");
        }
        TenantResetIdentityMapper.TenantMemberProofRow member = members.getFirst();
        TenantResetIdentityMapper.EnterpriseUserProofRow user = users.getFirst();
        TenantResetIdentityMapper.CompanyAdminRoleProofRow role = roles.getFirst();
        if (!Long.valueOf(intent.tenantId()).equals(member.tenantId())
            || !Long.valueOf(userId).equals(member.userId()) || !java.util.Arrays.equals(username, member.loginUsername())
            || !Long.valueOf(userId).equals(user.userId()) || !java.util.Arrays.equals(username, user.username())
            || !validEnabled(member.enabled()) || !validEnabled(user.enabled())
            || !member.enabled().equals(user.enabled()) || !Integer.valueOf(0).equals(member.deleted())
            || !Integer.valueOf(0).equals(user.deleted())
            || !hasCompanyAdminBinding(user.roleCodesJson())
            || !java.util.Arrays.equals("company_admin".getBytes(StandardCharsets.UTF_8), role.roleCode())
            || !Integer.valueOf(1).equals(role.enabled())) {
            throw new TenantLifecycleFenceException("RESET初始管理员身份、状态或有效角色不一致");
        }
    }

    private boolean validEnabled(Integer enabled) {
        return Integer.valueOf(0).equals(enabled) || Integer.valueOf(1).equals(enabled);
    }

    private boolean hasCompanyAdminBinding(String roleCodesJson) {
        try {
            JsonNode roles = objectMapper.readTree(roleCodesJson);
            if (roles == null || !roles.isArray()) return false;
            boolean found = false;
            for (JsonNode role : roles) {
                if (!role.isTextual()) return false;
                if ("company_admin".equals(role.textValue())) found = true;
            }
            return found;
        } catch (Exception invalid) {
            return false;
        }
    }

    private record ResetIdentityRemoval(int users, int members) {
        int total() { return Math.addExact(users, members); }
    }

    private ResetIdentityRemoval deleteResetIdentityRows(
        VerifiedResetAdministratorProof proof, DeletionAuthorizationContext authorization
    ) {
        ResetIdentityCleanupIntent intent = resetIdentityCleanupIntent(proof, authorization);
        try (var scope = tableRoutes.currentTenantResetIdentityCleanup(intent)) {
            var mapper = qualificationSessions.getMapper(TenantResetIdentityMapper.class);
            int users = TenantResetIdentityMapper.deleteOtherEnterpriseUsers(mapper, scope);
            int members = TenantResetIdentityMapper.deleteOtherTenantMembers(mapper, scope);
            if (users < 0 || members < 0) throw new TenantLifecycleFenceException("RESET身份清理行数无效");
            intent.requireCurrent();
            scope.checkCurrentAction();
            return new ResetIdentityRemoval(users, members);
        }
    }

    private int deleteTenantIdentityMembers(FixedTableDeleteIntent intent) {
        if (tableRoutes == null || resetIdentityMapper == null) {
            throw new TenantLifecycleFenceException("企业成员删除路由未配置");
        }
        try (var scope = tableRoutes.currentTenantIdentityMemberDelete(intent)) {
            int removed = TenantResetIdentityMapper.deleteAllTenantMembers(
                qualificationSessions.getMapper(TenantResetIdentityMapper.class), scope);
            if (removed < 0) throw new TenantLifecycleFenceException("企业成员清理行数无效");
            intent.requireCurrent();
            scope.checkCurrentAction();
            return removed;
        }
    }

    private void rememberPendingArchive(String tenantCode, PendingArchive pending) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            pendingArchives.put(tenantCode, pending);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                pendingArchives.put(tenantCode, pending);
            }
        });
    }

    private BusinessException archiveStateChanged() {
        return new BusinessException(1018, "归档后企业状态摘要已变化或缺失，禁止删除或重置", HttpStatus.CONFLICT);
    }

    private boolean validDigest(String digest) {
        return digest != null && digest.length() == 64 && digest.matches("[0-9a-fA-F]{64}");
    }

    private boolean constantTimeDigestEquals(String expected, String actual) {
        if (!validDigest(expected) || !validDigest(actual)) return false;
        byte[] expectedBytes = expected.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        byte[] actualBytes = actual.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }

    private String archiveStateDigest(
        List<ArchiveStateEntry> safeEntries,
        ExternalArchiveSnapshot external,
        CrossTenantArchiveSnapshot crossTenant,
        EnterpriseTableArchiveSnapshot enterpriseTables,
        PublicIdentityArchiveSnapshot publicIdentity
    ) throws Exception {
        ObjectNode material = objectMapper.createObjectNode();
        material.set("repositoryState", canonicalStateEntries(safeEntries));
        material.set("enterpriseTables", canonicalEnterpriseTables(enterpriseTables));
        material.set("externalCategories", canonicalCategories(external));
        material.set("attachmentManifest", canonicalAttachmentManifest(external.attachmentManifest()));
        material.put("recordCount", external.recordCount());
        material.set("crossTenant", canonicalCrossTenant(crossTenant));
        material.put("crossTenantRecordCount", crossTenant.recordCount());
        material.set("publicIdentity", canonicalPublicIdentity(publicIdentity));
        return sha256(material.toString().getBytes(StandardCharsets.UTF_8));
    }

    private JsonNode canonicalPublicIdentity(PublicIdentityArchiveSnapshot snapshot) {
        ObjectNode value = objectMapper.createObjectNode();
        value.set("memberEdges", canonicalRows(snapshot.memberEdges()));
        value.set("loginAuditEvents", canonicalRows(snapshot.loginAuditEvents()));
        return value;
    }

    private JsonNode canonicalRows(List<JsonNode> source) {
        var rows = objectMapper.createArrayNode();
        source.stream().map(this::canonicalNode).sorted(Comparator.comparing(JsonNode::toString)).forEach(rows::add);
        return rows;
    }

    private JsonNode canonicalEnterpriseTables(EnterpriseTableArchiveSnapshot snapshot) {
        ObjectNode value = objectMapper.createObjectNode();
        value.put("catalogSha256", snapshot.catalogSha256());
        var tables = objectMapper.createArrayNode();
        snapshot.tables().stream()
            .sorted(Comparator.comparing(EnterpriseTableArchive::logicalName))
            .forEach(table -> {
                ObjectNode item = objectMapper.createObjectNode();
                item.put("logicalName", table.logicalName());
                var rows = objectMapper.createArrayNode();
                table.rows().stream().map(this::canonicalNode).sorted(Comparator.comparing(JsonNode::toString))
                    .forEach(rows::add);
                item.set("rows", rows);
                tables.add(item);
            });
        value.set("tables", tables);
        return value;
    }

    private List<EnterpriseTableArchiveManifest> enterpriseTableManifest(EnterpriseTableArchiveSnapshot snapshot) {
        return snapshot.tables().stream()
            .sorted(Comparator.comparing(EnterpriseTableArchive::logicalName))
            .map(table -> new EnterpriseTableArchiveManifest(table.logicalName(), table.rows().size()))
            .toList();
    }

    private JsonNode canonicalCrossTenant(CrossTenantArchiveSnapshot snapshot) {
        ObjectNode value = objectMapper.createObjectNode();
        var authorizations = objectMapper.createArrayNode();
        snapshot.authorizations().stream()
            .map(this::canonicalNodeForValue)
            .sorted(Comparator.comparing(JsonNode::toString))
            .forEach(authorizations::add);
        var assignments = objectMapper.createArrayNode();
        snapshot.assignments().stream()
            .map(this::canonicalNodeForValue)
            .sorted(Comparator.comparing(JsonNode::toString))
            .forEach(assignments::add);
        value.set("authorizations", authorizations);
        value.set("assignments", assignments);
        if (!snapshot.memberships().isEmpty()) value.set("memberships", canonicalArray(snapshot.memberships()));
        if (!snapshot.assignmentRevisions().isEmpty()) value.set("assignmentRevisions", canonicalArray(snapshot.assignmentRevisions()));
        return value;
    }

    private List<CrossTenantArchiveCategoryManifest> crossTenantCategoryManifest(
        CrossTenantArchiveSnapshot snapshot
    ) throws Exception {
        List<CrossTenantArchiveCategoryManifest> categories = new ArrayList<>(List.of(
            new CrossTenantArchiveCategoryManifest(
                "cross_tenant_authorizations", snapshot.authorizations().size(),
                sha256(canonicalArray(snapshot.authorizations()).toString().getBytes(StandardCharsets.UTF_8))
            ),
            new CrossTenantArchiveCategoryManifest(
                "cross_tenant_assignments", snapshot.assignments().size(),
                sha256(canonicalArray(snapshot.assignments()).toString().getBytes(StandardCharsets.UTF_8))
            )
        ));
        if (!snapshot.memberships().isEmpty()) categories.add(new CrossTenantArchiveCategoryManifest(
            "cross_tenant_memberships", snapshot.memberships().size(),
            sha256(canonicalArray(snapshot.memberships()).toString().getBytes(StandardCharsets.UTF_8))));
        if (!snapshot.assignmentRevisions().isEmpty()) categories.add(new CrossTenantArchiveCategoryManifest(
            "cross_tenant_assignment_revisions", snapshot.assignmentRevisions().size(),
            sha256(canonicalArray(snapshot.assignmentRevisions()).toString().getBytes(StandardCharsets.UTF_8))));
        return List.copyOf(categories);
    }

    private JsonNode canonicalArray(List<?> values) {
        var array = objectMapper.createArrayNode();
        values.stream()
            .map(this::canonicalNodeForValue)
            .sorted(Comparator.comparing(JsonNode::toString))
            .forEach(array::add);
        return array;
    }

    private JsonNode canonicalStateEntries(List<ArchiveStateEntry> entries) throws Exception {
        var result = objectMapper.createArrayNode();
        entries.stream()
            .sorted(Comparator.comparing(ArchiveStateEntry::namespace, Comparator.nullsFirst(String::compareTo))
                .thenComparing(ArchiveStateEntry::key, Comparator.nullsFirst(String::compareTo)))
            .forEach(entry -> {
                ObjectNode value = objectMapper.createObjectNode();
                value.put("namespace", entry.namespace());
                value.put("key", entry.key());
                try {
                    JsonNode payload = canonicalNode(objectMapper.readTree(entry.payloadJson()));
                    if ("tenant".equals(entry.namespace()) && payload instanceof ObjectNode tenantPayload) {
                        // 启用/禁用是销毁前置控制状态；更新时间随该控制动作变化，不属于业务归档漂移。
                        tenantPayload.remove(List.of("status", "updateTime"));
                    }
                    value.set("payload", payload);
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
                result.add(value);
            });
        return result;
    }

    private JsonNode canonicalCategories(ExternalArchiveSnapshot external) throws Exception {
        var result = objectMapper.createArrayNode();
        external.categories().stream()
            .sorted(Comparator.comparing(ArchiveCategory::name, Comparator.nullsFirst(String::compareTo)))
            .forEach(category -> {
                ObjectNode value = objectMapper.createObjectNode();
                value.put("name", category.name());
                value.put("recordCount", category.recordCount());
                var records = objectMapper.createArrayNode();
                try {
                    category.records().stream()
                        .map(this::canonicalNodeForValue)
                        .sorted(Comparator.comparing(JsonNode::toString))
                        .forEach(records::add);
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
                value.set("records", records);
                result.add(value);
            });
        return result;
    }

    private JsonNode canonicalAttachmentManifest(AttachmentManifest manifest) throws Exception {
        ObjectNode value = objectMapper.createObjectNode();
        value.put("count", manifest.count());
        value.put("totalSize", manifest.totalSize());
        value.put("sha256", manifest.sha256());
        var entries = objectMapper.createArrayNode();
        manifest.entries().stream()
            .map(this::canonicalNodeForValue)
            .sorted(Comparator.comparing(JsonNode::toString))
            .forEach(entries::add);
        value.set("entries", entries);
        return value;
    }

    private JsonNode canonicalNodeForValue(Object value) {
        try {
            return canonicalNode(objectMapper.readTree(objectMapper.writeValueAsString(value)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private JsonNode canonicalNode(JsonNode node) {
        if (node == null || node.isValueNode()) return node;
        if (node.isArray()) {
            var result = objectMapper.createArrayNode();
            node.forEach(item -> result.add(canonicalNode(item)));
            return result;
        }
        ObjectNode result = objectMapper.createObjectNode();
        node.fieldNames().forEachRemaining(field -> result.set(field, canonicalNode(node.get(field))));
        Map<String, JsonNode> sorted = new java.util.TreeMap<>();
        result.fields().forEachRemaining(entry -> sorted.put(entry.getKey(), entry.getValue()));
        ObjectNode ordered = objectMapper.createObjectNode();
        sorted.forEach(ordered::set);
        return ordered;
    }

    private JdbcJsonStateStore requireStateStore() {
        JdbcJsonStateStore store = stateStoreProvider.getIfAvailable();
        if (store == null) throw new BusinessException(1011, "当前环境未启用可归档的状态存储", HttpStatus.CONFLICT);
        return store;
    }

    private ExternalArchiveService requireExternalArchive() {
        ExternalArchiveService service = externalArchiveProvider.getIfAvailable();
        if (service == null) {
            throw new BusinessException(1016, "外部接入归档仓储不可用，禁止归档、删除或重置", HttpStatus.CONFLICT);
        }
        return service;
    }

    private boolean credentialNamespace(String namespace) {
        String value = namespace == null ? "" : namespace.toLowerCase();
        return value.contains("credential") || value.contains("signing-key")
            || value.contains("client-key") || value.contains("auth-secret");
    }

    private boolean excludedStateNamespace(String namespace) {
        return credentialNamespace(namespace) || ARCHIVE_CONFIRMATION_NAMESPACE.equals(namespace)
            || "auth-user".equals(namespace) || "role".equals(namespace);
    }

    private String sanitize(String payload) throws Exception {
        JsonNode node = objectMapper.readTree(payload);
        redact(node);
        return objectMapper.writeValueAsString(node);
    }

    private void redact(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.fields().forEachRemaining(entry -> {
                String key = entry.getKey().toLowerCase();
                if (key.contains("password") || key.contains("token") || key.contains("secret") || key.contains("credential")) {
                    object.put(entry.getKey(), "[REDACTED]");
                } else {
                    redact(entry.getValue());
                }
            });
        } else if (node.isArray()) {
            node.forEach(this::redact);
        }
    }

    private byte[] encryptZip(
        char[] password,
        String manifest,
        String records,
        String enterpriseTableRecords,
        String publicIdentityRecords,
        String externalRecords,
        String crossTenantRecords
    ) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, password)) {
            writeEntry(zip, "manifest.json", manifest);
            writeEntry(zip, "repository-state.json", records);
            writeEntry(zip, "enterprise-tables.json", enterpriseTableRecords);
            writeEntry(zip, "public-identity.json", publicIdentityRecords);
            writeEntry(zip, "external-integration.json", externalRecords);
            writeEntry(zip, "cross-tenant-authorization.json", crossTenantRecords);
        }
        return bytes.toByteArray();
    }

    private void writeEntry(ZipOutputStream zip, String fileName, String content) throws Exception {
        ZipParameters parameters = new ZipParameters();
        parameters.setFileNameInZip(fileName);
        parameters.setCompressionMethod(CompressionMethod.DEFLATE);
        parameters.setEncryptFiles(true);
        parameters.setEncryptionMethod(EncryptionMethod.AES);
        parameters.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        zip.putNextEntry(parameters);
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private record ArchiveStateEntry(String namespace, String key, String payloadJson) {}
    private record EnterpriseTableArchive(String logicalName, List<JsonNode> rows) {}
    private record EnterpriseTableArchiveSnapshot(
        String catalogSha256, List<EnterpriseTableArchive> tables
    ) {
        private int recordCount() {
            return tables.stream().mapToInt(table -> table.rows().size()).reduce(0, Math::addExact);
        }
    }
    private record PublicIdentityArchiveSnapshot(List<JsonNode> memberEdges, List<JsonNode> loginAuditEvents) {
        private int recordCount() {
            return Math.addExact(memberEdges.size(), loginAuditEvents.size());
        }
    }
    private record ArchiveManifest(
        String tenantCode,
        String generatedAt,
        int recordCount,
        int repositoryStateRecordCount,
        String enterpriseTableCatalogSha256,
        int enterpriseTableCount,
        int enterpriseTableRecordCount,
        List<EnterpriseTableArchiveManifest> enterpriseTables,
        List<PublicIdentityArchiveCategoryManifest> publicIdentityCategories,
        List<ArchiveCategoryManifest> externalCategories,
        List<CrossTenantArchiveCategoryManifest> crossTenantCategories,
        AttachmentArchiveManifest attachmentManifest,
        String dataBoundary
    ) {}
    private record EnterpriseTableArchiveManifest(String logicalName, int recordCount) {}
    private record PublicIdentityArchiveCategoryManifest(String name, int recordCount) {}
    private record ArchiveCategoryManifest(String name, int recordCount, String sha256) {
        private static ArchiveCategoryManifest from(ArchiveCategory category) {
            return new ArchiveCategoryManifest(category.name(), category.recordCount(), category.sha256());
        }
    }
    private record CrossTenantArchiveCategoryManifest(String name, int recordCount, String sha256) {}
    private record AttachmentArchiveManifest(int count, long totalSize, String sha256) {
        private static AttachmentArchiveManifest from(AttachmentManifest manifest) {
            return new AttachmentArchiveManifest(manifest.count(), manifest.totalSize(), manifest.sha256());
        }
    }
    private record ArchiveConfirmation(
        String tenantCode, long tenantId, String fenceKey, String archiveSha256, String attachmentManifestSha256,
        String archiveStateDigest, LocalDateTime expiresAt
    ) {}
    private record PendingArchive(
        long tenantId, String fenceKey, String sha256, String attachmentManifestSha256,
        String archiveStateDigest, LocalDateTime expiresAt
    ) {}

    /** 仅供不依赖 Spring 数据库上下文的既有内存单元测试构造器使用。 */
    private static final class NoOpTenantLifecycleFenceRepository implements TenantLifecycleFenceRepository {
        @Override
        public void lockCodeForCreate(String tenantCode) {
        }

        @Override
        public void lockExistingCodeForShare(String tenantCode) {
        }

        @Override
        public void lockExistingCodeForUpdate(String tenantCode) {
        }

        @Override
        public TenantLifecycleFenceState lockForShare(String tenantCode) {
            return new TenantLifecycleFenceState(tenantCode, TenantStatus.enabled);
        }

        @Override
        public TenantLifecycleFenceState lockForUpdate(String tenantCode) {
            return new TenantLifecycleFenceState(tenantCode, TenantStatus.enabled);
        }

        @Override
        public void create(String tenantCode, TenantStatus status) {
        }

        @Override
        public void updateStatusWhileLocked(String tenantCode, TenantStatus status) {
        }

        @Override
        public void delete(String tenantCode) {
        }
    }
}
