package com.fms.tenant;

import com.fms.audit.AuditService;
import com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.security.JwtUserPrincipal;
import com.fms.security.PermissionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantAccessPolicy {
    private static final String SYSTEM_TENANT = "system";

    private final PermissionService permissions;
    private final PlatformIdentityAuthorizationReader platformAuthorization;
    private final AuditService auditService;

    /** 旧手工构造只供兼容测试；缺少平台当前授权读取器时平台动作拒绝。 */
    public TenantAccessPolicy(PermissionService permissions, com.fms.auth.AuthUserRepository ignoredUsers,
        AuditService auditService) {
        this(permissions, (PlatformIdentityAuthorizationReader) null, auditService);
    }

    @Autowired
    public TenantAccessPolicy(PermissionService permissions, PlatformIdentityAuthorizationReader platformAuthorization,
        AuditService auditService) {
        this.permissions = permissions;
        this.platformAuthorization = platformAuthorization;
        this.auditService = auditService;
    }

    public com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions currentHomeFacts(String requestedTenantCode) {
        return permissions.currentHomeFacts(requestedTenantCode);
    }

    public void denyCurrentHomeAction(String requestedTenantCode, String permission) {
        permissions.denyCurrentHomeAction(requestedTenantCode, permission);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireCurrentPlatformIdentity() {
        if (platformAuthorization == null) {
            throw new TenantLifecycleFenceException("缺少当前平台身份读取器");
        }
        platformAuthorization.requireCurrentPlatformIdentity();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireSystem(String permission) {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (!isSystemContext(principal) || platformAuthorization == null
            || !platformAuthorization.currentPlatformAllows(permission)) {
            deny(principal, permission, "非系统管理上下文");
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requireDetail(String tenantCode) {
        JwtUserPrincipal principal = permissions.currentPrincipal();
        if (isSystemContext(principal)) {
            requireSystem("tenant:view");
            return;
        }
        if (principal.isCrossTenant() || tenantCode == null
            || !tenantCode.equals(principal.tenantCode()) || !tenantCode.equals(principal.homeTenantCode())) {
            deny(principal, "tenant:view", "无目标企业查看权限");
        }
        CurrentHomePermissions facts = permissions.currentHomeFacts(tenantCode);
        if (facts != null && Long.valueOf(principal.userId()).equals(facts.userId())
            && tenantCode.equals(facts.homeTenantCode()) && facts.forAction("tenant:view").isPresent()
            && facts.roles().stream().anyMatch(role -> role.enabled() && "company_admin".equals(role.roleCode()))) {
            return;
        }
        deny(principal, "tenant:view", "无目标企业查看权限");
    }

    private boolean isSystemContext(JwtUserPrincipal principal) {
        return !principal.isCrossTenant()
            && SYSTEM_TENANT.equals(principal.tenantCode())
            && SYSTEM_TENANT.equals(principal.homeTenantCode());
    }

    private void deny(JwtUserPrincipal principal, String permission, String reason) {
        auditService.recordPermissionDenied(principal.tenantCode(), "企业管理", permission,
            "用户=" + principal.username(), reason);
        throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
    }
}
