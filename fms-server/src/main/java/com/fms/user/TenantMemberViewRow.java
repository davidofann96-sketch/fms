package com.fms.user;

import java.time.LocalDateTime;
import java.util.List;

/** 成员列表和详情的固定安全投影。 */
record TenantMemberViewRow(Long userId, String username, String realName, String phone,
    List<String> roleCodes, boolean enabled, LocalDateTime createdAt, Long memberRevision) {

    TenantMemberViewRow(Long userId, byte[] username, String realName, String maskedPhone,
        String roleCodesJson, Integer enabled, LocalDateTime createdAt, Long memberRevision) {
        this(new UserExportRow(userId, username, realName, maskedPhone, roleCodesJson, enabled, createdAt), memberRevision);
    }

    private TenantMemberViewRow(UserExportRow row, Long memberRevision) {
        this(row.userId(), row.username(), row.realName(), row.phone(), row.roleCodes(), row.enabled(), row.createdAt(), memberRevision);
    }

    @Override public String toString() { return "TenantMemberViewRow[用户事实不回显]"; }
}
