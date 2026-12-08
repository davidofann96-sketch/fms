package com.fms.employee;

import java.time.LocalDateTime;

/**
 * 企业员工主档。
 *
 * <p>员工档案独立于登录账号；{@code userId} 为空表示该员工尚未绑定系统登录账号。
 * 辅助核算值使用 {@link #auxiliaryValueCode()} 作为稳定引用，不能用企业微信 UserID
 * 充当辅助维度身份。</p>
 */
public record EmployeeRecord(
    long employeeId,
    String tenantCode,
    String wxUserId,
    String realName,
    String phone,
    String email,
    long departmentId,
    String departmentName,
    String positionName,
    Long userId,
    boolean enabled,
    LocalDateTime lastSyncAt
) {
    public EmployeeRecord {
        if (tenantCode == null || tenantCode.isBlank()) {
            throw new IllegalArgumentException("tenantCode 不能为空");
        }
        wxUserId = blankToNull(wxUserId);
        realName = realName == null ? "" : realName;
        phone = phone == null ? "" : phone;
        email = email == null ? "" : email;
        departmentName = departmentName == null ? "" : departmentName;
        positionName = positionName == null ? "" : positionName;
        lastSyncAt = lastSyncAt == null ? LocalDateTime.now() : lastSyncAt;
    }

    public String auxiliaryValueCode() {
        return "EMP-%06d".formatted(employeeId);
    }

    public EmployeeRecord withWecomProfile(
        String nextWxUserId,
        String nextRealName,
        String nextPhone,
        String nextEmail,
        long nextDepartmentId,
        String nextDepartmentName,
        String nextPositionName
    ) {
        return new EmployeeRecord(
            employeeId,
            tenantCode,
            nextWxUserId,
            nextRealName,
            nextPhone,
            nextEmail,
            nextDepartmentId,
            nextDepartmentName,
            nextPositionName,
            userId,
            enabled,
            LocalDateTime.now()
        );
    }

    public EmployeeRecord withUserId(Long nextUserId) {
        return new EmployeeRecord(
            employeeId,
            tenantCode,
            wxUserId,
            realName,
            phone,
            email,
            departmentId,
            departmentName,
            positionName,
            nextUserId,
            enabled,
            lastSyncAt
        );
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
