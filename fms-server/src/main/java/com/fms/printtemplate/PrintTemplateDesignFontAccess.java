package com.fms.printtemplate;

import com.fms.auth.CurrentTenantEffectivePermissionsReader.CurrentHomePermissions;
import com.fms.auth.CurrentTenantMemberReader.MembershipRevokedException;
import com.fms.auth.PlatformIdentityAuthorizationReader;
import com.fms.common.exception.BusinessException;
import com.fms.security.PermissionService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class PrintTemplateDesignFontAccess {
    private final PlatformIdentityAuthorizationReader platformIdentities;
    private final PermissionService permissions;

    PrintTemplateDesignFontAccess(PlatformIdentityAuthorizationReader platformIdentities, PermissionService permissions) {
        this.platformIdentities = platformIdentities;
        this.permissions = permissions;
    }

    // 平台身份读取沿用 FOR SHARE，代理返回后才读取并发送字体。
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void requirePlatformManager() {
        platformIdentities.requireCurrentPrintTemplateActor(true);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, readOnly = true)
    public void requireEnterpriseManager(String tenantCode) {
        var principal = permissions.currentPrincipal();
        if (principal.isCrossTenant() || !tenantCode.equals(principal.homeTenantCode())
            || !tenantCode.equals(principal.tenantCode())) {
            throw new BusinessException(3001, "无操作权限", HttpStatus.FORBIDDEN);
        }
        CurrentHomePermissions facts;
        try {
            facts = permissions.currentHomeFacts(tenantCode);
        } catch (MembershipRevokedException revoked) {
            throw new BusinessException(401, "登录已失效，请重新登录", HttpStatus.UNAUTHORIZED);
        }
        if (facts.forAction("print_template:view").isEmpty()) {
            permissions.denyCurrentHomeAction(tenantCode, "print_template:view");
        }
        if (facts.forAction("print_template:manage").isEmpty()) {
            permissions.denyCurrentHomeAction(tenantCode, "print_template:manage");
        }
    }
}
