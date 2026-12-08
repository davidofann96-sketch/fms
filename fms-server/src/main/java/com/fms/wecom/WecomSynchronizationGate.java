package com.fms.wecom;

import com.fms.auth.PrimaryTransactionContexts;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantTableGroupProvisioner;
import com.fms.tenant.TenantTableRouteService;
import com.fms.tenant.TenantWecomConfigurationSource;
import com.fms.tenant.TenantWecomModuleGeneration;
import com.fms.wecom.WecomCurrentApplicationMapper.Value;
import java.sql.Types;
import java.util.List;
import java.util.Objects;
import org.apache.ibatis.session.ExecutorType;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 原主短事务中的启用检查；返回时锁已释放，不签发同步授权或创建任务。 */
@Service
public class WecomSynchronizationGate {
    private final PrimaryTransactionContexts transactions;
    private final TransactionTemplate template;
    private final TenantTableRouteService routes;
    private final SqlSessionTemplate sessions;
    private final TenantTableGroupProvisioner tables;
    private final javax.sql.DataSource source;
    private final DataSourceTransactionManager manager;
    private final org.apache.ibatis.session.Configuration configuration;
    private final org.apache.ibatis.mapping.Environment environment;

    public WecomSynchronizationGate(PrimaryTransactionContexts transactions, PlatformTransactionManager manager,
            TenantTableRouteService routes, SqlSessionTemplate sessions, TenantTableGroupProvisioner tables) {
        this.transactions = Objects.requireNonNull(transactions); this.routes = Objects.requireNonNull(routes);
        this.sessions = Objects.requireNonNull(sessions); this.tables = Objects.requireNonNull(tables);
        if (!(manager instanceof DataSourceTransactionManager jdbc)) throw unavailable();
        this.manager = jdbc;
        source = Objects.requireNonNull(jdbc.getDataSource());
        configuration = sessions.getSqlSessionFactory().getConfiguration();
        environment = configuration.getEnvironment();
        if (environment == null || !(environment.getTransactionFactory() instanceof SpringManagedTransactionFactory)
                || sessions.getExecutorType() != ExecutorType.SIMPLE
                || configuration.getInterceptors().stream().noneMatch(i -> i.getClass() == WecomCurrentApplicationWarnings.class)
                || !(environment.getDataSource() == jdbc.getDataSource()
                    || environment.getDataSource() instanceof TransactionAwareDataSourceProxy proxy
                        && proxy.getTargetDataSource() == jdbc.getDataSource())) throw unavailable();
        template = new TransactionTemplate(manager);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public void requireEnabled(String tenantCode) {
        var security = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var authentication = security.getAuthentication();
        Object principal = authentication == null ? null : authentication.getPrincipal();
        try {
            if (manager.getDataSource() != source || sessions.getSqlSessionFactory().getConfiguration() != configuration
                    || configuration.getEnvironment() != environment || sessions.getExecutorType() != ExecutorType.SIMPLE
                    || TransactionSynchronizationManager.isActualTransactionActive()
                    || TransactionSynchronizationManager.isSynchronizationActive()
                    || TransactionSynchronizationManager.hasResource(source)) throw unavailable();
            transactions.execute(template, status -> {
                try (var transaction = transactions.requireCurrent()) {
                    Object resource = TransactionSynchronizationManager.getResource(source);
                    if (!(resource instanceof ConnectionHolder holder)) throw unavailable();
                    transaction.assertBound(holder.getConnection());
                    transaction.assertBound(sessions.getConnection());
                    try (var scope = routes.currentWecomStatusRead(tenantCode, transaction)) {
                        var mapper = sessions.getMapper(WecomCurrentApplicationMapper.class);
                        scope.beforeSql();
                        var row = one(mapper.lockSynchronizationModules(scope));
                        scope.afterSql();
                        singleton(row.id(), row.schema());
                        if (!"JSON".equalsIgnoreCase(row.json().typeName())) throw unavailable();
                        Object raw = typed(row.json(), Types.LONGVARCHAR, Types.VARCHAR, Types.OTHER);
                        if (!(raw instanceof String json)) throw unavailable();
                        boolean enabled;
                        try { enabled = TenantWecomModuleGeneration.readModuleFacts(json).enabled(); }
                        catch (BusinessException unknownFacts) { throw unavailable(); }
                        if (!enabled) throw closed();
                        String catalog = tables.currentCatalogSha256();
                        try { TenantWecomConfigurationSource.requireDeclared(tables, scope.getTenantCode(), catalog); }
                        catch (com.fms.tenant.TenantLifecycleFenceException missingDeclaration) { throw unavailable(); }
                        scope.beforeSql();
                        var application = one(mapper.lockSynchronizationApplication(scope));
                        scope.afterSql();
                        if (!catalog.equals(tables.currentCatalogSha256())) throw unavailable();
                        singleton(application.id(), application.schema());
                        if (!flag(application.enabled())) throw closed();
                        return null;
                    }
                }
            });
            if (org.springframework.security.core.context.SecurityContextHolder.getContext() != security
                    || security.getAuthentication() != authentication || authentication == null
                    || authentication.getPrincipal() != principal) throw unavailable();
        } catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException failure) {
            boolean resourceFailure = false;
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof BusinessException business) throw business;
                if (cause instanceof com.fms.tenant.TenantLifecycleFenceException lifecycle) throw lifecycle;
                resourceFailure |= cause instanceof java.sql.SQLException
                    || cause instanceof org.springframework.dao.DataAccessResourceFailureException
                    || cause instanceof org.springframework.dao.TransientDataAccessResourceException
                    || cause instanceof org.springframework.dao.QueryTimeoutException
                    || cause instanceof org.springframework.transaction.CannotCreateTransactionException
                    || cause instanceof org.springframework.transaction.TransactionTimedOutException;
            }
            if (resourceFailure) throw unavailable();
            throw failure;
        }
    }

    static BusinessException unavailable() {
        return new BusinessException(1097, "企微同步所需资源暂不可用", HttpStatus.SERVICE_UNAVAILABLE);
    }
    private static BusinessException closed() { return new BusinessException(1096, "企微同步尚未启用", HttpStatus.FORBIDDEN); }
    private static <T> T one(List<T> rows) { if (rows == null || rows.size() != 1 || rows.getFirst() == null) throw unavailable(); return rows.getFirst(); }
    private static Object typed(Value value, int... types) {
        if (value != null) for (int type : types) if (value.sqlType() == type) return value.value();
        throw unavailable();
    }
    private static void singleton(Value id, Value schema) {
        if (!Long.valueOf(1).equals(typed(id, Types.BIGINT)) || !"1".equals(typed(schema, Types.CHAR, Types.VARCHAR, Types.LONGVARCHAR))) throw unavailable();
    }
    private static boolean flag(Value value) {
        Object raw = typed(value, Types.TINYINT, Types.BIT, Types.BOOLEAN);
        if (raw instanceof Boolean flag) return flag;
        if (raw instanceof Byte || raw instanceof Short || raw instanceof Integer || raw instanceof Long) {
            long number = ((Number) raw).longValue();
            if (number == 0 || number == 1) return number == 1;
        }
        throw unavailable();
    }
}
