package com.fms.wecom;

public record WecomEmployeeResponse(
    String wxUserId,
    String realName,
    String phone,
    String email,
    Long userId,
    boolean enabled,
    String departmentName
) {
}
