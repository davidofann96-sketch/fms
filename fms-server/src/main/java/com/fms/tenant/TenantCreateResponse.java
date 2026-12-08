package com.fms.tenant;

import java.time.LocalDateTime;
import java.util.Map;

/** 仅用于企业创建响应；初始管理员凭据不得进入通用企业响应。 */
public record TenantCreateResponse(
    String tenantCode,
    String tenantName,
    String shortName,
    AccountingStandard accountingStandard,
    CarryForwardMethod carryForwardMethod,
    TenantStatus status,
    Map<String, Object> config,
    TenantInitializationResult initialization,
    LocalDateTime createTime,
    LocalDateTime updateTime,
    String initialAdminUsername,
    String initialAdminPassword
) {
    static TenantCreateResponse of(TenantResponse tenant, String username, String password) {
        return new TenantCreateResponse(
            tenant.tenantCode(), tenant.tenantName(), tenant.shortName(), tenant.accountingStandard(),
            tenant.carryForwardMethod(), tenant.status(), tenant.config(), tenant.initialization(),
            tenant.createTime(), tenant.updateTime(), username, password
        );
    }

    @Override
    public String toString() {
        return "TenantCreateResponse[tenantCode=" + tenantCode
            + ", initialAdminUsername=" + initialAdminUsername
            + ", initialAdminPassword=[REDACTED]]";
    }
}
