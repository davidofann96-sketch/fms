package com.fms.wecom;

import com.fms.tenant.TenantLifecycleFenceException;
import com.fms.tenant.TenantService;
import java.util.Objects;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 仅在正式新建事务内插入未配置行，不采用或修复旧缺行。 */
@Component
public final class WecomConfigurationInitializer {
    private final SqlSessionTemplate sessions;
    public WecomConfigurationInitializer(SqlSessionTemplate sessions) { this.sessions=Objects.requireNonNull(sessions); }

    public void initialize(TenantService.ProvisioningContext context) {
        try {
            requireBinding(context);
            int affected=sessions.getMapper(WecomConfigurationMapper.class).insertUnconfigured(context);
            requireBinding(context);
            if(affected!=1)throw new TenantLifecycleFenceException("企微初始配置写入未完成");
        } catch(RuntimeException failure) {
            throw new TenantLifecycleFenceException("企微初始配置写入未完成");
        }
    }
    private void requireBinding(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext.requireForMapper(context);
        var configuration=sessions.getSqlSessionFactory().getConfiguration();
        var environment=configuration.getEnvironment();
        if(environment==null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
                || sessions.getExecutorType()!=ExecutorType.SIMPLE
                || TransactionSynchronizationManager.isCurrentTransactionReadOnly()
                || configuration.getInterceptors().stream().noneMatch(i -> i.getClass()==WecomCurrentApplicationWarnings.class)) {
            throw new TenantLifecycleFenceException("企微初始配置需要原主可写会话");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        context.getWecomConfigTable();
    }
}
