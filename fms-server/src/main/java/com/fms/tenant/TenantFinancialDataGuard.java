package com.fms.tenant;

import com.fms.common.exception.BusinessException;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Coordinates the financial-data probes used before destructive tenant operations.
 *
 * <p>Each probe is evaluated with fail-closed handling so an unavailable or malformed
 * financial-data source cannot accidentally permit a destructive operation.
 */
@Component
public class TenantFinancialDataGuard {
    private static final int FINANCIAL_DATA_ERROR_CODE = 1014;
    private static final String UNKNOWN_CATEGORY = "未知财务数据类别";
    private static final Set<String> REQUIRED_CATEGORIES = Set.of(
        "业务凭证", "会计期间", "固定资产", "资金流水", "正式报表", "外部接入凭证"
    );
    private static final List<String> REQUIRED_FIXED_TABLES = List.of(
        "initial_balance", "initial_balance_detail", "voucher", "voucher_entry"
    );

    private final List<TenantFinancialFactProbe> probes;
    private final TenantArchiveFixedTableMapper fixedTables;
    private final DataSource primaryDataSource;

    public TenantFinancialDataGuard(List<TenantFinancialFactProbe> probes) {
        this(probes, null, null);
    }

    @Autowired
    public TenantFinancialDataGuard(List<TenantFinancialFactProbe> probes, TenantArchiveFixedTableMapper fixedTables,
        DataSource primaryDataSource) {
        this.probes = probes == null ? List.of() : List.copyOf(probes);
        this.fixedTables = fixedTables;
        this.primaryDataSource = primaryDataSource;
    }

    NoFinancialFactsProof requireNoFinancialData(TenantTableRouteService.TenantArchiveTableReadScope scope) {
        if (scope == null || fixedTables == null) throw conflict("未配置可信财务事实读取，为保护数据已阻止删除");
        scope.checkCurrentAction();
        Long tenantId = scope.getTenantId();
        String tenantCode = scope.getTenantCode();
        String catalogSha256 = scope.getCatalogSha256();
        if (tenantId == null || tenantId <= 0 || tenantCode == null || tenantCode.isBlank()
            || catalogSha256 == null || !catalogSha256.matches("[A-Fa-f0-9]{64}")) {
            throw conflict("财务事实读取范围身份无效，为保护数据已阻止删除");
        }
        var byCategory = new LinkedHashMap<String, TenantFinancialFactProbe>();
        for (TenantFinancialFactProbe probe : probes) {
            if (probe == null) throw conflict("财务事实探针不完整，为保护数据已阻止删除");
            String category = probe.category();
            if (category == null || !REQUIRED_CATEGORIES.contains(category)
                || byCategory.putIfAbsent(category, probe) != null) {
                throw conflict("财务事实探针类别缺失或重复，为保护数据已阻止删除");
            }
        }
        if (!byCategory.keySet().equals(REQUIRED_CATEGORIES)) {
            throw conflict("财务事实探针未覆盖全部类别，为保护数据已阻止删除");
        }
        var checkedCategories = new LinkedHashSet<String>();
        for (String category : List.of("业务凭证", "会计期间", "固定资产", "资金流水", "正式报表", "外部接入凭证")) {
            try {
                if (byCategory.get(category).hasFinancialFacts(scope)) {
                    throw conflict("检测到" + category + "财务数据，不能执行删除");
                }
                scope.checkCurrentAction();
                checkedCategories.add(category);
            } catch (BusinessException exception) {
                throw exception;
            } catch (RuntimeException ignored) {
                throw conflict("财务数据安全校验失败（" + category + "），为保护数据已阻止删除");
            }
        }
        var checkedTables = new LinkedHashSet<String>();
        for (String logicalName : REQUIRED_FIXED_TABLES) {
            try {
                if (TenantArchiveFixedTableMapper.hasRows(fixedTables, scope, logicalName)) {
                    throw conflict("检测到凭证或期初余额财务数据，不能执行删除");
                }
                scope.checkCurrentAction();
                checkedTables.add(logicalName);
            } catch (BusinessException exception) {
                throw exception;
            } catch (RuntimeException ignored) {
                throw conflict("凭证或期初余额数据校验失败，为保护数据已阻止删除");
            }
        }
        return new NoFinancialFactsProof(scope, checkedCategories, checkedTables, primaryDataSource);
    }

    /** 仅供现有非Spring单元夹具兼容；生产删除必须使用绑定Route scope的证明重载。 */
    void requireNoFinancialData(String tenantCode) {
        if (tenantCode == null || tenantCode.isBlank()) {
            throw conflict("租户编码不能为空，无法执行财务数据校验");
        }
        if (probes.isEmpty()) {
            throw conflict("未配置财务数据安全校验，为保护数据已阻止操作");
        }

        for (TenantFinancialFactProbe probe : probes) {
            String category = UNKNOWN_CATEGORY;
            boolean hasFinancialFacts;
            try {
                if (probe == null) {
                    throw new IllegalStateException("null probe");
                }
                category = friendlyCategory(probe.category());
                hasFinancialFacts = probe.hasFinancialFacts(tenantCode);
            } catch (RuntimeException ignored) {
                throw conflict("财务数据安全校验失败（" + category + "），为保护数据已阻止操作");
            }

            if (hasFinancialFacts) {
                throw conflict("检测到" + category + "财务数据，不能执行删除或重置");
            }
        }
    }

    public static final class NoFinancialFactsProof {
        private final TenantTableRouteService.TenantArchiveTableReadScope scope;
        private final long tenantId;
        private final String tenantCode;
        private final String catalogSha256;
        private final Set<String> categories;
        private final Set<String> fixedTables;
        private final DataSource primaryDataSource;
        private final ConnectionHolder connectionHolder;
        private final Connection connection;
        private final Authentication authentication;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        private boolean consumed;
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override public void suspend() { active = false; }
            @Override public void afterCompletion(int status) { active = false; }
        };

        private NoFinancialFactsProof(TenantTableRouteService.TenantArchiveTableReadScope scope,
            Set<String> categories, Set<String> fixedTables, DataSource primaryDataSource) {
            this.scope = scope;
            this.tenantId = scope.getTenantId();
            this.tenantCode = scope.getTenantCode();
            this.catalogSha256 = scope.getCatalogSha256();
            this.categories = Set.copyOf(categories);
            this.fixedTables = Set.copyOf(fixedTables);
            this.primaryDataSource = primaryDataSource;
            this.authentication = SecurityContextHolder.getContext().getAuthentication();
            Object resource = primaryDataSource == null ? null : TransactionSynchronizationManager.getResource(primaryDataSource);
            if (primaryDataSource == null || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !java.util.Objects.equals(TransactionSynchronizationManager.getCurrentTransactionIsolationLevel(),
                    Connection.TRANSACTION_READ_COMMITTED)
                || !(resource instanceof ConnectionHolder holder) || authentication == null
                || !authentication.isAuthenticated()) {
                throw conflict("无财务事实证明未绑定当前READ_COMMITTED主事务");
            }
            this.connectionHolder = holder;
            try {
                this.connection = holder.getConnection();
                if (connection.isClosed() || connection.getAutoCommit()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    throw conflict("无财务事实证明主事务连接无效");
                }
            } catch (SQLException | IllegalStateException invalid) {
                throw conflict("无财务事实证明主事务连接无效");
            }
            TransactionSynchronizationManager.registerSynchronization(marker);
            if (!this.categories.equals(REQUIRED_CATEGORIES) || !this.fixedTables.equals(Set.copyOf(REQUIRED_FIXED_TABLES))) {
                throw conflict("财务事实证明覆盖范围不完整");
            }
        }

        static void requireForDelete(NoFinancialFactsProof proof,
            TenantTableRouteService.TenantArchiveTableReadScope scope) {
            if (proof == null || scope == null) throw conflict("删除缺少无财务事实证明");
            proof.consume(scope);
        }

        private synchronized void consume(TenantTableRouteService.TenantArchiveTableReadScope currentScope) {
            currentScope.checkCurrentAction();
            if (consumed || Thread.currentThread() != owner || currentScope != scope
                || !Long.valueOf(tenantId).equals(currentScope.getTenantId())
                || !tenantCode.equals(currentScope.getTenantCode())
                || !catalogSha256.equals(currentScope.getCatalogSha256())
                || !categories.equals(REQUIRED_CATEGORIES)
                || !fixedTables.equals(Set.copyOf(REQUIRED_FIXED_TABLES))) {
                throw conflict("无财务事实证明已失效或重复使用");
            }
            requireTransactionContext();
            consumed = true;
        }

        void requireForLifecycleDelete(TenantTableRouteService.TenantLifecycleTableDeleteScope deleteScope) {
            if (deleteScope == null) throw conflict("删除scope缺失无财务事实证明");
            deleteScope.checkCurrentAction();
            requireTransactionContext();
            if (!Long.valueOf(tenantId).equals(deleteScope.getTenantId())
                || !tenantCode.equals(deleteScope.getTenantCode())
                || !catalogSha256.equals(deleteScope.getCatalogSha256()) || !consumed) {
                throw conflict("无财务事实证明与删除scope不一致");
            }
        }

        private void requireTransactionContext() {
            if (!active || Thread.currentThread() != owner || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(primaryDataSource) != connectionHolder
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(item -> item == marker)
                || SecurityContextHolder.getContext().getAuthentication() != authentication) {
                active = false;
                throw conflict("无财务事实证明事务或操作者上下文已变化");
            }
            try {
                if (connectionHolder.getConnection() != connection || connection.isClosed() || connection.getAutoCommit()
                    || connection.getTransactionIsolation() != Connection.TRANSACTION_READ_COMMITTED) {
                    active = false;
                    throw conflict("无财务事实证明主事务连接已变化");
                }
            } catch (SQLException | IllegalStateException invalid) {
                active = false;
                throw conflict("无财务事实证明主事务连接已变化");
            }
        }

        @Override
        public String toString() { return "NoFinancialFactsProof[范围身份已隐藏]"; }
    }

    private static String friendlyCategory(String category) {
        if (category == null || category.isBlank()) {
            return UNKNOWN_CATEGORY;
        }
        return category.trim();
    }

    private static BusinessException conflict(String message) {
        return new BusinessException(FINANCIAL_DATA_ERROR_CODE, message, HttpStatus.CONFLICT);
    }
}
