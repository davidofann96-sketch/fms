package com.fms.user;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fms.tenant.TenantLifecycleFenceException;
import java.time.LocalDateTime;
import java.util.List;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record UserMemberView(String userId, String username, String realName, String phone,
                             List<String> roleCodes, boolean enabled, LocalDateTime createTime, String memberRevision) {
    static UserMemberView from(TenantMemberViewRow row) {
        if (row.memberRevision() == null || row.memberRevision() <= 0) {
            throw new TenantLifecycleFenceException("成员资料修订不可核");
        }
        return new UserMemberView(Long.toString(row.userId()), row.username(), row.realName(), row.phone(),
            row.roleCodes(), row.enabled(), row.createdAt(), Long.toString(row.memberRevision()));
    }

    @Override
    public String toString() { return "UserMemberView"; }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Page(List<UserMemberView> records, long total, int page, int pageSize, Long memberOccupancy) { }
}
