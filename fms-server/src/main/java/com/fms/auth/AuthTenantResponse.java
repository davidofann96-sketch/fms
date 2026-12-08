package com.fms.auth;

import com.fms.tenant.TenantStatus;

public record AuthTenantResponse(String tenantCode, String tenantName, TenantStatus status, boolean defaultTenant) {
}
