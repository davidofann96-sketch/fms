package com.fms.tenant;

public record TenantInitializationCompletedEvent(String tenantCode, TenantTableRouteService.NoticePublishIntent sourceIntent) {
    public TenantInitializationCompletedEvent(String tenantCode) {
        this(tenantCode, null);
    }
}
