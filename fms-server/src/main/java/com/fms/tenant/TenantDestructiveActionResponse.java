package com.fms.tenant;

public record TenantDestructiveActionResponse(String action, String tenantCode, int removedRecordCount) {}
