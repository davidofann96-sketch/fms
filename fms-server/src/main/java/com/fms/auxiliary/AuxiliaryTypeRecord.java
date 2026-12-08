package com.fms.auxiliary;

import java.time.Instant;
import java.util.List;

public record AuxiliaryTypeRecord(
    String tenantCode,
    String dimCode,
    String dimName,
    String displayName,
    String category,
    boolean preset,
    boolean enabled,
    boolean groupEnabled,
    boolean groupSupported,
    int sortOrder,
    Instant updatedAt
) {
    public AuxiliaryTypeResponse toResponse(long valueCount, boolean used) {
        return toResponse(valueCount, used, null);
    }

    AuxiliaryTypeResponse toResponse(long valueCount, boolean used, String expectedState) {
        return new AuxiliaryTypeResponse(
            tenantCode,
            dimCode,
            dimName,
            displayName == null || displayName.isBlank() ? dimName : displayName,
            category,
            preset,
            enabled,
            groupEnabled,
            groupSupported,
            valueCount,
            used,
            updatedAt,
            expectedState
        );
    }

    public AuxiliaryTypeRecord withSettings(String nextDisplayName, Boolean nextEnabled, Boolean nextGroupEnabled) {
        return new AuxiliaryTypeRecord(
            tenantCode,
            dimCode,
            dimName,
            nextDisplayName == null || nextDisplayName.isBlank() ? displayName : nextDisplayName,
            category,
            preset,
            nextEnabled == null ? enabled : nextEnabled,
            nextGroupEnabled == null ? groupEnabled : nextGroupEnabled,
            groupSupported,
            sortOrder,
            Instant.now()
        );
    }

    static List<AuxiliaryTypeRecord> defaults(String tenantCode) {
        Instant now = Instant.now();
        return List.of(
            preset(tenantCode, "BRAND", "品牌", "业务", false, 1, now),
            preset(tenantCode, "DEPARTMENT", "部门", "组织", false, 2, now),
            preset(tenantCode, "EMPLOYEE", "员工", "组织", true, 3, now),
            preset(tenantCode, "SUPPLIER", "供应商", "往来", true, 4, now),
            preset(tenantCode, "CUSTOMER", "客户", "往来", true, 5, now),
            preset(tenantCode, "REGION", "区域", "业务", false, 6, now),
            preset(tenantCode, "PROJECT", "项目", "业务", true, 7, now),
            preset(tenantCode, "CUSTOM1", "自定义维度一", "自定义", true, 8, now),
            preset(tenantCode, "CUSTOM2", "自定义维度二", "自定义", true, 9, now),
            preset(tenantCode, "CUSTOM3", "自定义维度三", "自定义", true, 10, now)
        );
    }

    private static AuxiliaryTypeRecord preset(
        String tenantCode,
        String dimCode,
        String dimName,
        String category,
        boolean groupSupported,
        int sortOrder,
        Instant now
    ) {
        return new AuxiliaryTypeRecord(
            tenantCode,
            dimCode,
            dimName,
            dimName,
            category,
            true,
            true,
            false,
            groupSupported,
            sortOrder,
            now
        );
    }
}
