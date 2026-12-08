package com.fms.tenant;

public interface TenantInitializer {
    TenantInitializationResult initialize(TenantCreateRequest request);

    default TenantInitializationResult initialize(
        TenantCreateRequest request,
        TenantService.ProvisioningContext provisioningContext
    ) {
        throw new TenantLifecycleFenceException("企业初始化必须接入当前创建事务能力");
    }
}
