package com.fms.audit;

import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.tenant.TenantDirectoryRow;
import com.fms.tenant.TenantService;
import java.math.BigInteger;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 企业创建成功事件只写入本次目标企业的固定审计表。 */
@Service
public final class TenantCreationAuditWriter {
    private final TenantCreationAuditMapper mapper;
    private final SqlSessionTemplate sessions;

    public TenantCreationAuditWriter(TenantCreationAuditMapper mapper) {
        this(mapper, null);
    }

    @Autowired
    public TenantCreationAuditWriter(TenantCreationAuditMapper mapper, SqlSessionTemplate sessions) {
        this.mapper = Objects.requireNonNull(mapper);
        this.sessions = sessions;
    }

    public void initializeIdentityGuard(TenantService.ProvisioningContext context) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("企业审计锁锚初始化必须参与原可写事务");
        }
        AtomicBoolean initialized = new AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !initialized.get()) throw new IllegalStateException("企业审计锁锚初始化未确认");
            }
        });
        var currentMapper = boundMapper(context);
        context.getAuditIdentityGuardTable();
        if (currentMapper.initializeIdentityGuard(context) != 1
            || !List.of(1).equals(currentMapper.readInitializedIdentityGuard(context))) {
            throw new IllegalStateException("企业审计锁锚初始化结果不符");
        }
        context.assertBound(sessions.getConnection());
        initialized.set(true);
    }

    public void appendSuccess(TenantService.ProvisioningContext context, TenantDirectoryRow directory,
        PlatformIdentityAuthorizationReader.TenantCreationActor actor, boolean initialized, long initialAdminUserId) {
        var prepared = prepareSuccess(context, directory, actor, initialized, initialAdminUserId);
        prepared.lockIdentity();
        prepared.append();
    }

    public PreparedSuccess prepareSuccess(TenantService.ProvisioningContext context, TenantDirectoryRow directory,
        PlatformIdentityAuthorizationReader.TenantCreationActor actor, boolean initialized, long initialAdminUserId) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive()
            || TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new IllegalStateException("企业创建成功审计必须参与可写事务");
        }
        AtomicBoolean appended = new AtomicBoolean();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void beforeCommit(boolean readOnly) {
                if (readOnly || !appended.get()) throw new IllegalStateException("企业创建成功审计未确认");
            }
        });
        if (context == null || initialAdminUserId <= 0) {
            throw new IllegalArgumentException("企业创建审计缺少管理员稳定身份");
        }
        TenantCreationAuditMapper currentMapper = boundMapper(context);
        TenantService.PlatformTenantAuditAppendScope scope = context.currentPlatformTenantAuditAppend(directory, actor, initialAdminUserId);
        try {
            BigInteger id = currentMapper.allocateId(scope);
            if (id == null || id.signum() <= 0 || id.bitLength() > 63) {
                throw new IllegalStateException("企业创建审计事件键无效");
            }
            TenantAuditEventRow row = new TenantAuditEventRow(
                id.longValue(), scope.getTenantCode(), scope.getTenantName(), "PLATFORM_USER",
                scope.getOperatorUserId(), scope.getOperatorUsername(), scope.getOperatorRealName(),
                scope.getClientIp(), "tenant", "TENANT_CREATE", "TENANT", scope.getTenantCode(),
                initialized ? "创建企业并完成初始化" : "创建企业并跳过业务初始化",
                "{}", scope.getCreationAfterSnapshot(), 0, null,
                scope.getOccurredAtIso()
            );
            return new PreparedSuccess(context, scope, currentMapper, row, appended);
        } catch (RuntimeException failure) {
            scope.close();
            throw new IllegalStateException("企业创建成功审计未确认");
        }
    }

    public final class PreparedSuccess {
        private final TenantService.ProvisioningContext context;
        private final TenantService.PlatformTenantAuditAppendScope scope;
        private final TenantCreationAuditMapper mapper;
        private final TenantAuditEventRow row;
        private final AtomicBoolean appended;
        private final Thread owner = Thread.currentThread();
        private boolean locked;

        private PreparedSuccess(TenantService.ProvisioningContext context,
            TenantService.PlatformTenantAuditAppendScope scope, TenantCreationAuditMapper mapper,
            TenantAuditEventRow row, AtomicBoolean appended) {
            this.context = context;
            this.scope = scope;
            this.mapper = mapper;
            this.row = row;
            this.appended = appended;
        }

        public String occurredAtFor(TenantService.ProvisioningContext supplied) {
            if (Thread.currentThread() != owner || supplied != context || locked || appended.get()) {
                throw new IllegalStateException("企业创建审计事实绑定无效");
            }
            context.assertBound(sessions.getConnection());
            if (!scope.getTenantCode().equals(context.tenantCode())) throw new IllegalStateException("企业创建审计身份不一致");
            return row.occurredAtIso();
        }

        public void lockIdentity() {
            if (Thread.currentThread() != owner || locked || appended.get()) throw new IllegalStateException("企业创建审计锁阶段无效");
            try {
                context.assertBound(sessions.getConnection());
                if (!List.of(1).equals(mapper.lockIdentity(scope))) throw new IllegalStateException("企业创建审计身份锁不可用");
                scope.confirmIdentityLock();
                locked = true;
            } catch (RuntimeException | Error failure) {
                scope.close();
                throw failure;
            }
        }

        public long append() {
            if (Thread.currentThread() != owner || !locked || appended.get()) throw new IllegalStateException("企业创建审计追加阶段无效");
            try {
                context.assertBound(sessions.getConnection());
                // 创建服务在登记新企业身份前已核整个新表组为空；若归档控制集合后来出现内容，
                // 不能在持锁期间补读载荷，回滚并沿真实来源重新规划。
                Integer archiveState = mapper.existingArchiveState(scope);
                if (!Integer.valueOf(0).equals(archiveState)) {
                    throw new IllegalStateException("新企业归档集合已变化");
                }
                Long reused = TenantAuditSourceComparison.findReusableEvent(row, scope.getSourceColumns(), cursor -> List.of(),
                    cursor -> mapper.candidates(scope, cursor));
                if (reused != null) {
                    scope.confirmReusedIdentity();
                    appended.set(true);
                    return reused;
                }
                if (mapper.append(scope, row) != 1) throw new IllegalStateException("企业创建审计追加行数不符");
                context.assertBound(sessions.getConnection());
                appended.set(true);
                return row.eventId();
            } finally {
                scope.close();
            }
        }

    }

    private TenantCreationAuditMapper boundMapper(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext.requireForMapper(context);
        if (sessions == null || sessions.getExecutorType() != ExecutorType.SIMPLE) {
            throw new IllegalStateException("企业创建审计会话不可用");
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)) {
            throw new IllegalStateException("企业创建审计会话不可用");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        return sessions.getMapper(TenantCreationAuditMapper.class);
    }
}
