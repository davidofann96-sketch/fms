package com.fms.auth;

import com.fms.tenant.TenantCreateRequest;
import com.fms.tenant.TenantService;

public interface TenantUserProvisioner {
    TenantAdminCredential provisionTenantAdmin(TenantCreateRequest request);

    /**
     * Provisioning uses only the private final-transaction capability. Implementations that only
     * support the former JSON-backed create path fail closed instead of silently falling back.
     */
    default TenantAdminCredential provisionTenantAdmin(
        TenantCreateRequest request,
        TenantService.ProvisioningContext context
    ) {
        if (context == null) throw new IllegalArgumentException("企业创建能力不能为空");
        context.requireTenantCode(request.tenantCode());
        throw new IllegalStateException("未接入企业独立用户表创建能力");
    }

    default TenantAdminCredential resetTenantAdminPassword(String tenantCode) {
        throw new UnsupportedOperationException("Tenant administrator password reset is not supported.");
    }
}
