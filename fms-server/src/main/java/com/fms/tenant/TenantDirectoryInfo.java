package com.fms.tenant;

/** 企业目录字段投影，不承载企业业务配置。 */
public record TenantDirectoryInfo(String tenantCode, String tenantName, TenantStatus status) {
    public TenantDirectoryInfo {
        if (tenantName == null || tenantName.isBlank() || status == null) {
            throw new TenantLifecycleFenceException("企业目录字段缺失");
        }
        TenantCodeValidator.requireValid(tenantCode);
    }
}
