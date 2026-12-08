package com.fms.tenant;

/** 正常创建时的一次身份登记；数据库生成稳定ID，未提交前不作为可见企业身份。 */
final class TenantIdentityRegistrationRow {
    private Long tenantId;
    private final String tenantCode;

    TenantIdentityRegistrationRow(String tenantCode) { this.tenantCode = tenantCode; }
    public Long getTenantId() { return tenantId; }
    public void setTenantId(Long tenantId) { this.tenantId = tenantId; }
    public String getTenantCode() { return tenantCode; }
}
