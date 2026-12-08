package com.fms.tenant;

public record TenantAdminPasswordResetResponse(
    String tenantCode,
    String username,
    String temporaryPassword
) {
    @Override
    public String toString() {
        return "TenantAdminPasswordResetResponse[tenantCode=" + tenantCode
            + ", username=" + username + ", temporaryPassword=[REDACTED]]";
    }
}
