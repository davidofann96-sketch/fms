package com.fms.auth;

/** 新管理员公共凭据的单用途插入参数；不得记录或序列化散列。 */
final class ProvisioningIdentityInsertRow {
    private Long userId;
    private final String passwordHash;
    private final com.fms.tenant.TenantService.ProvisioningContext context;

    ProvisioningIdentityInsertRow(String passwordHash) {
        this(null, passwordHash);
    }

    ProvisioningIdentityInsertRow(com.fms.tenant.TenantService.ProvisioningContext context, String passwordHash) {
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("管理员凭据散列不能为空");
        }
        this.passwordHash = passwordHash;
        this.context = context;
    }

    public Long getUserId() { return userId; }

    public void setUserId(Long userId) { this.userId = userId; }

    public String getPasswordHash() { return passwordHash; }

    public byte[] getLoginUsername() {
        if (context == null) throw new IllegalStateException("管理员全局身份缺少创建能力");
        return LoginIdentityKeys.username(context.tenantCode() + "_admin");
    }

    public String getLoginNormalizationVersion() { return LoginIdentityKeys.CURRENT_VERSION; }

    void requireContext(com.fms.tenant.TenantService.ProvisioningContext expected) {
        if (context == null || context != expected) throw new IllegalStateException("管理员全局身份创建能力不一致");
        context.tenantCode();
    }

    @Override
    public String toString() { return "ProvisioningIdentityInsertRow[credential=REDACTED]"; }
}
