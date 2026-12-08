package com.fms.tenant;

import com.fms.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * 需要在企业状态下写入或发放会话前的最小共享锁守卫。
 *
 * <p>调用方必须已经处于主数据库事务中；本类不自行开启事务，确保
 * {@link TenantLifecycleFenceRepository} 取得的行锁一直持有到业务提交。</p>
 */
@Service
public class TenantLifecycleWriteGuard {
    private static final String SYSTEM_TENANT_CODE = "system";

    private final TenantLifecycleFenceRepository lifecycleFence;
    private final TenantRepository tenantRepository;
    private final TenantDirectoryMapper tenantDirectoryMapper;
    private final TenantTransactionWriteLock transactionWriteLock;

    /** 兼容不依赖 Spring 上下文的既有构造器；生产路径使用下方注入构造器。 */
    public TenantLifecycleWriteGuard(
        TenantLifecycleFenceRepository lifecycleFence,
        TenantRepository tenantRepository
    ) {
        this(lifecycleFence, tenantRepository, new TenantTransactionWriteLock());
    }

    @Autowired
    public TenantLifecycleWriteGuard(
        TenantLifecycleFenceRepository lifecycleFence,
        TenantDirectoryMapper tenantDirectoryMapper,
        TenantTransactionWriteLock transactionWriteLock
    ) {
        this.lifecycleFence = lifecycleFence;
        this.tenantRepository = null;
        this.tenantDirectoryMapper = tenantDirectoryMapper;
        this.transactionWriteLock = transactionWriteLock;
    }

    public TenantLifecycleWriteGuard(
        TenantLifecycleFenceRepository lifecycleFence,
        TenantRepository tenantRepository,
        TenantTransactionWriteLock transactionWriteLock
    ) {
        this.lifecycleFence = lifecycleFence;
        this.tenantRepository = tenantRepository;
        this.tenantDirectoryMapper = null;
        this.transactionWriteLock = transactionWriteLock;
    }

    /**
     * 锁定目标企业的生命周期锚点，并以同一事务中的数据库事实确认企业仍启用。
     * system 是明确的系统级路径豁免；任何普通企业编码都不能走该豁免。
     */
    public TenantLifecycleFenceState lockForEnabledTenant(String tenantCode) {
        TenantCodeValidator.requireValid(tenantCode);
        if (SYSTEM_TENANT_CODE.equals(tenantCode)) {
            transactionWriteLock.lock(SYSTEM_TENANT_CODE);
            return new TenantLifecycleFenceState(SYSTEM_TENANT_CODE, TenantStatus.enabled);
        }

        TenantLifecycleFenceState state = lifecycleFence.lockForShare(tenantCode);
        requireCurrentDirectory(tenantCode, state, false);
        transactionWriteLock.lock(tenantCode);
        return state;
    }

    /** 密码选企仅使用同一主连接读取生命周期和目录，再取得原企业JVM锁。 */
    public TenantLifecycleFenceState lockForEnabledPasswordLogin(String tenantCode, javax.sql.DataSource source,
        org.mybatis.spring.SqlSessionTemplate sessions) {
        TenantCodeValidator.requireValid(tenantCode);
        if (SYSTEM_TENANT_CODE.equalsIgnoreCase(tenantCode) || source == null || sessions == null
            || lifecycleFence.lockDataSource() != source
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source)
                instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("密码登录缺少原企业主事务");
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("密码登录生命周期与目录不属于原主连接");
        }
        TenantLifecycleFenceState state = lifecycleFence.lockForShare(tenantCode);
        TenantDirectoryRow directory = sessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
        if (state == null || state.tenantId() <= 0 || directory == null || !Long.valueOf(state.tenantId()).equals(directory.getId())
            || !tenantCode.equals(state.tenantCode()) || !tenantCode.equals(directory.getTenantCode())
            || state.status() == null || !state.status().name().equals(directory.getStatus())) {
            throw new TenantLifecycleFenceException("密码登录企业身份或生命周期不一致");
        }
        if (state.status() != TenantStatus.enabled) throw new BusinessException(2006, "企业已禁用", HttpStatus.FORBIDDEN);
        transactionWriteLock.lock(tenantCode);
        return state;
    }

    /** 仅用于已核实首次锁顺序的企业投递事务，不授予表名或身份能力。 */
    public TenantLifecycleFenceState lockForExclusiveEnabledTenant(String tenantCode) {
        return lockForExclusiveTenant(tenantCode, false);
    }

    /** 停用后的原许可仍须记录实际结果，仅接受许可派生的结果来源。 */
    public void lockForNoticeDeliveryObservation(com.fms.notice.NoticeDeliveryScheduler.TenantInvocation invocation) {
        if (invocation == null || !invocation.isResultObservation()) {
            throw new TenantLifecycleFenceException("缺少原通知许可的结果来源");
        }
        var state = lockForExclusiveTenant(invocation.tenantCode(), true);
        if (state.tenantId() != invocation.tenantId()) {
            throw new TenantLifecycleFenceException("通知结果所属企业已变化");
        }
    }

    private TenantLifecycleFenceState lockForExclusiveTenant(String tenantCode, boolean allowDisabled) {
        TenantCodeValidator.requireValid(tenantCode);
        if (SYSTEM_TENANT_CODE.equals(tenantCode)) {
            throw new TenantLifecycleFenceException("平台身份不能使用企业排他生命周期入口");
        }
        transactionWriteLock.requireExclusiveLifecycleAvailable(tenantCode);
        TenantLifecycleFenceState state = lifecycleFence.lockForUpdate(tenantCode);
        requireCurrentDirectory(tenantCode, state, allowDisabled);
        transactionWriteLock.lockExclusiveLifecycle(tenantCode);
        return state;
    }

    /** 成员绑定写者在首次生命周期SQL前确定排他模式，并绑定原主会话。 */
    public TenantLifecycleFenceState lockForExclusiveEnabledTenant(String tenantCode, javax.sql.DataSource source,
            org.mybatis.spring.SqlSessionTemplate sessions) {
        TenantCodeValidator.requireValid(tenantCode);
        if (SYSTEM_TENANT_CODE.equalsIgnoreCase(tenantCode) || source == null || sessions == null
            || lifecycleFence.lockDataSource() != source
            || sessions.getExecutorType() != org.apache.ibatis.session.ExecutorType.SIMPLE
            || !(org.springframework.transaction.support.TransactionSynchronizationManager.getResource(source)
                instanceof org.springframework.jdbc.datasource.ConnectionHolder holder)) {
            throw new TenantLifecycleFenceException("成员绑定缺少原企业主事务");
        }
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || environment.getDataSource() != source
            || !(environment.getTransactionFactory() instanceof org.mybatis.spring.transaction.SpringManagedTransactionFactory)
            || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("成员绑定生命周期与目录不属于原主连接");
        }
        transactionWriteLock.requireExclusiveLifecycleAvailable(tenantCode);
        TenantLifecycleFenceState state = lifecycleFence.lockForUpdate(tenantCode);
        TenantDirectoryRow directory = sessions.getMapper(TenantDirectoryMapper.class).findDirectory(tenantCode);
        if (state == null || state.tenantId() <= 0 || directory == null
            || !Long.valueOf(state.tenantId()).equals(directory.getId()) || !tenantCode.equals(state.tenantCode())
            || !tenantCode.equals(directory.getTenantCode()) || state.status() == null
            || !state.status().name().equals(directory.getStatus()) || sessions.getConnection() != holder.getConnection()) {
            throw new TenantLifecycleFenceException("成员绑定企业身份或生命周期不一致");
        }
        if (state.status() != TenantStatus.enabled) throw new BusinessException(2006, "企业已禁用", HttpStatus.FORBIDDEN);
        transactionWriteLock.lockExclusiveLifecycle(tenantCode);
        return state;
    }

    private void requireCurrentDirectory(String tenantCode, TenantLifecycleFenceState state, boolean allowDisabled) {
        if (state == null
            || !tenantCode.equals(state.tenantCode())
            || state.status() == null) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }

        TenantDirectoryInfo tenant;
        if (tenantDirectoryMapper != null) {
            TenantDirectoryRow directory = tenantDirectoryMapper.findDirectory(tenantCode);
            if (directory == null) throw new TenantLifecycleFenceException("租户生命周期锁锚点对应企业缺失");
            tenant = new TenantDirectoryInfo(directory.getTenantCode(), directory.getTenantName(),
                TenantStatus.valueOf(directory.getStatus()));
        } else {
            tenant = tenantRepository.findDirectoryByCode(tenantCode)
                .orElseThrow(() -> new TenantLifecycleFenceException("租户生命周期锁锚点对应企业缺失"));
        }
        if (!tenantCode.equals(tenant.tenantCode()) || tenant.status() != state.status()) {
            throw new TenantLifecycleFenceException("租户状态与生命周期锁锚点不一致");
        }
        if (!allowDisabled && state.status() == TenantStatus.disabled) {
            throw new BusinessException(2006, "企业已禁用", HttpStatus.FORBIDDEN);
        }
    }
}
