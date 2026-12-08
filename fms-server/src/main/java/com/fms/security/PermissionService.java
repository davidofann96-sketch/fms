package com.fms.security;

import com.fms.audit.AuditService;
import com.fms.auth.CurrentTenantEffectivePermissionsReader;
import com.fms.auth.CurrentTenantMemberReader;
import com.fms.common.exception.BusinessException;
import com.fms.tenant.TenantCodeValidator;
import com.fms.tenant.TenantLifecycleFenceException;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class PermissionService {
    private final AuditService auditService;
    private final CurrentTenantEffectivePermissionsReader currentReader;
    private final DataSource source;
    public PermissionService(AuditService auditService, CurrentTenantEffectivePermissionsReader currentReader, DataSource source) {
        this.auditService = auditService;
        this.currentReader = currentReader;
        this.source = source;
    }
    /** 只交回当前本企业事实；原业务证明及撤销分类由调用方完成。 */
    public CurrentTenantEffectivePermissionsReader.CurrentHomePermissions currentHomeFacts(String requestedTenantCode) {
        requireOrdinaryHomePrincipal(requestedTenantCode);
        return currentReader.readCurrentHomePermissions();
    }

    /** 调用方须已完成原proof后检；拒审后不重读或补发任何证明。 */
    public void denyCurrentHomeAction(String requestedTenantCode, String permission) {
        JwtUserPrincipal principal = requireOrdinaryHomePrincipal(requestedTenantCode);
        auditService.recordPermissionDenied(principal.homeTenantCode(), "权限点", permission,
            "用户=" + principal.username(), "拒绝");
        throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
    }

    private JwtUserPrincipal requireOrdinaryHomePrincipal(String requestedTenantCode) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        if (principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()) {
            throw new TenantLifecycleFenceException("当前企业动作读取的可信主体无效");
        }
        try {
            TenantCodeValidator.requireValid(principal.homeTenantCode());
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("当前企业动作读取的可信企业编码无效");
        }
        if (principal.isCrossTenant() || "system".equalsIgnoreCase(principal.homeTenantCode())
            || !principal.homeTenantCode().equals(principal.tenantCode())
            || !principal.homeTenantCode().equals(requestedTenantCode)) {
            throw new TenantLifecycleFenceException("当前企业动作请求目标与可信本企业不一致");
        }
        return principal;
    }

    public JwtUserPrincipal currentPrincipal() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        return principal;
    }

    public void require(String permission) {
        JwtUserPrincipal principal = currentPrincipal();
        if (!principal.permissions().contains(permission)) {
            auditService.recordPermissionDenied(principal.tenantCode(), "权限点", permission,
                "用户=" + principal.username(), "拒绝");
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
    }

    // 普通本企业读取当前角色并复核原事务证明；合法平台及跨企业沿旧授权。
    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public void requireCurrentHomeAction(String permission, String requestedTenantCode) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
            || !(authentication.getPrincipal() instanceof JwtUserPrincipal principal)) {
            throw new BusinessException(2007, "未登录", HttpStatus.UNAUTHORIZED);
        }
        if (principal.userId() <= 0 || principal.username() == null || principal.username().isBlank()) {
            throw new TenantLifecycleFenceException("当前企业动作读取的可信主体无效");
        }
        try {
            TenantCodeValidator.requireValid(principal.homeTenantCode());
            TenantCodeValidator.requireValid(principal.tenantCode());
        } catch (IllegalArgumentException invalid) {
            throw new TenantLifecycleFenceException("当前企业动作读取的可信企业编码无效");
        }
        if (principal.isCrossTenant() || ("system".equals(principal.homeTenantCode())
            && "system".equals(principal.tenantCode()))) {
            require(permission);
            return;
        }
        if (!principal.homeTenantCode().equals(principal.tenantCode())) {
            throw new TenantLifecycleFenceException("当前企业动作请求目标与可信本企业不一致");
        }
        if (!principal.homeTenantCode().equals(requestedTenantCode)) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        var guard = new CurrentActionReadGuard(source, authentication, principal);
        try {
            CurrentTenantEffectivePermissionsReader.CurrentHomePermissions facts;
            try {
                facts = currentReader.readCurrentHomePermissions();
            } catch (CurrentTenantMemberReader.MembershipRevokedException revoked) {
                guard.requireOriginal();
                throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
            }
            guard.requireOriginal();
            if (facts == null || !principal.homeTenantCode().equals(facts.homeTenantCode())
                || !Long.valueOf(principal.userId()).equals(facts.userId())) {
                throw new TenantLifecycleFenceException("当前企业动作事实与原可信身份不一致");
            }
            if (facts.forAction(permission).isPresent()) return;
            // 原证明后检止于拒审之前；独立审计挂起事务后，finally仅关闭本次守卫。
            auditService.recordPermissionDenied(principal.tenantCode(), "权限点", permission,
                "用户=" + principal.username(), "拒绝");
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        } finally {
            guard.close();
        }
    }

    private static final class CurrentActionReadGuard {
        private final DataSource source;
        private final ConnectionHolder holder;
        private final Connection connection;
        private final Authentication authentication;
        private final JwtUserPrincipal principal;
        private final Thread owner = Thread.currentThread();
        private volatile boolean active = true;
        // 事务恢复也不恢复本次证明；resume沿框架默认空实现。
        private final TransactionSynchronization marker = new TransactionSynchronization() {
            @Override
            public void suspend() { active = false; }
            @Override
            public void beforeCompletion() { active = false; }
            @Override
            public void afterCompletion(int status) { active = false; }
        };

        private CurrentActionReadGuard(DataSource source, Authentication authentication, JwtUserPrincipal principal) {
            this.source = source;
            this.authentication = authentication;
            this.principal = principal;
            if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || !(TransactionSynchronizationManager.getResource(source) instanceof ConnectionHolder bound)) {
                throw new TenantLifecycleFenceException("本人公共成员读取必须绑定当前主事务");
            }
            this.holder = bound;
            try {
                this.connection = holder.getConnection();
            } catch (IllegalStateException brokenConnection) {
                throw new TenantLifecycleFenceException("本人公共成员读取无法核实主连接状态");
            }
            TransactionSynchronizationManager.registerSynchronization(marker);
            requireOriginal();
        }

        private void requireOriginal() {
            if (!active || Thread.currentThread() != owner
                || !TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()
                || TransactionSynchronizationManager.getResource(source) != holder
                || !holder.isSynchronizedWithTransaction()) {
                throw invalidProof();
            }
            if (SecurityContextHolder.getContext().getAuthentication() != authentication || !authentication.isAuthenticated()
                || authentication.getPrincipal() != principal
                || TransactionSynchronizationManager.getSynchronizations().stream().noneMatch(sync -> sync == marker)) {
                throw invalidProof();
            }
            Connection currentConnection;
            try {
                currentConnection = holder.getConnection();
            } catch (IllegalStateException brokenConnection) {
                throw invalidProof();
            }
            if (connection == null || currentConnection != connection) throw invalidProof();
            boolean autoCommit;
            int isolation;
            try {
                autoCommit = connection.getAutoCommit();
                isolation = connection.getTransactionIsolation();
            } catch (SQLException | IllegalStateException brokenConnection) {
                active = false;
                throw new TenantLifecycleFenceException("本人公共成员读取无法核实主连接状态");
            }
            if (autoCommit || isolation != Connection.TRANSACTION_READ_COMMITTED) {
                active = false;
                throw new TenantLifecycleFenceException("本人公共成员读取要求非自动提交的主连接READ_COMMITTED事务");
            }
        }

        private TenantLifecycleFenceException invalidProof() {
            active = false;
            return new TenantLifecycleFenceException("当前企业动作读取原证明已失效");
        }

        private void close() { active = false; }
    }
}
