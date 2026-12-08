package com.fms.user;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record UserResponse(
    long userId,
    String username,
    String realName,
    String phone,
    String email,
    String tenantCode,
    List<String> roleCodes,
    String dataScope,
    boolean enabled,
    @JsonInclude(JsonInclude.Include.NON_NULL) String memberRevision,
    @JsonInclude(JsonInclude.Include.NON_NULL) List<UserService.CreationRole> assignableRoles
) {
    public UserResponse(long userId, String username, String realName, String phone, String email, String tenantCode,
            List<String> roleCodes, String dataScope, boolean enabled) {
        this(userId, username, realName, phone, email, tenantCode, roleCodes, dataScope, enabled, null, null);
    }

    @JsonProperty("exportUserId")
    public String exportUserId() {
        return Long.toString(userId);
    }
}
