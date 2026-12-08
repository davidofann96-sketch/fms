package com.fms.tenant;

import java.util.List;
import java.util.Map;

public record TenantInitializationResult(
    boolean initialized,
    List<String> roles,
    int tenantTableCount,
    String message,
    Map<String, String> items
) {
    public static TenantInitializationResult autoInitialized(Map<String, String> items) {
        return autoInitialized(items, 0);
    }

    public static TenantInitializationResult autoInitialized(Map<String, String> items, int tenantTableCount) {
        return new TenantInitializationResult(
            true,
            List.of("company_admin", "finance_manager", "finance_staff", "viewer", "employee"),
            tenantTableCount,
            "企业初始化完成",
            items
        );
    }

    public static TenantInitializationResult skipped() {
        return skipped(0);
    }

    public static TenantInitializationResult skipped(int tenantTableCount) {
        return new TenantInitializationResult(false,
            List.of("company_admin", "finance_manager", "finance_staff", "viewer", "employee"),
            tenantTableCount, "已跳过初始化", Map.of(
            "adminUser", "已创建",
            "presetRoles", "已生成",
            "settlementMethods", "已预置",
            "voucherTypes", "已预置",
            "accountingSubjects", "未生成",
            "auxiliaryDimensions", "未预置",
            "accountingPeriods", "未生成",
            "carryForwardRules", "未生成",
            "reportTemplates", "未生成"
        ));
    }
}
