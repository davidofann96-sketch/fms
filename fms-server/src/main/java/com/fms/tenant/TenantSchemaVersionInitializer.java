package com.fms.tenant;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 新建版本登记随原业务初始化提交，不为既有企业补造历史完成记录。 */
@Component
public final class TenantSchemaVersionInitializer {
    private final SqlSessionTemplate sessions;

    public TenantSchemaVersionInitializer(SqlSessionTemplate sessions) {
        this.sessions = Objects.requireNonNull(sessions);
    }

    public void requireSource(TenantTableGroupProvisioner owner, DataSource expectedSource, String tenantCode, String catalogSha256) {
        if (expectedSource == null || environment().getDataSource() != expectedSource) {
            throw new TenantLifecycleFenceException("企业版本登记会话数据源不一致");
        }
        TenantSchemaVersionSource.requireDeclared(owner, tenantCode, catalogSha256);
    }

    public void initialize(TenantService.ProvisioningContext context) {
        requireBinding(context);
        Map<String, String> expected = context.getTemplateVersions();
        TenantSchemaVersionMapper mapper = sessions.getMapper(TenantSchemaVersionMapper.class);
        if (!mapper.selectVersions(context).isEmpty()) throw new TenantLifecycleFenceException("新建企业版本表必须为空");
        requireBinding(context);
        for (var entry : expected.entrySet()) {
            requireBinding(context);
            if (mapper.insertVersion(context, entry.getKey(), entry.getValue()) != 1) {
                throw new TenantLifecycleFenceException("企业模板版本登记行数不符");
            }
            requireBinding(context);
        }
        Map<String, String> stored = new HashMap<>();
        for (TenantSchemaVersionRow row : mapper.selectVersions(context)) {
            row.requireValid();
            if (stored.putIfAbsent(row.templateCode(), row.templateSha256()) != null) {
                throw new TenantLifecycleFenceException("企业模板版本记录重复");
            }
        }
        requireBinding(context);
        if (!expected.equals(stored)) {
            throw new TenantLifecycleFenceException("企业模板版本登记读回不符");
        }
        try {
            // 两个初始版与企业建账共同提交，重复恢复不会留下仅建主档的状态。
            TenantAssetLabelBootstrap.install(sessions.getConnection(), context.getAssetLabelInitializationTable());
        } catch (java.sql.SQLException failure) {
            throw new TenantLifecycleFenceException("企业资产标签初始版未完整建立", failure);
        }
        requireBinding(context);
        // 从原文件重核来源后才允许完成创建，目录或定义漂移使整个数据事务回滚。
        context.requireSchemaVersionSourceCurrent();
    }

    private void requireBinding(TenantService.ProvisioningContext context) {
        TenantService.ProvisioningContext.requireForMapper(context);
        var environment = environment();
        if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) {
            throw new TenantLifecycleFenceException("企业版本登记需要原主可写会话");
        }
        context.requireMapperSource(environment.getDataSource());
        context.assertBound(sessions.getConnection());
        context.getSchemaVersionTable();
    }

    private Environment environment() {
        var environment = sessions.getSqlSessionFactory().getConfiguration().getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
            || sessions.getExecutorType() != ExecutorType.SIMPLE) {
            throw new TenantLifecycleFenceException("企业版本登记需要原主简单会话");
        }
        return environment;
    }
}
