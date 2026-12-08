package com.fms.user;

import java.util.List;

/** 仅用于用户创建响应；初始密码不得进入通用用户响应。 */
public record UserCreateResponse(
    long userId,
    String username,
    String realName,
    String phone,
    String email,
    String tenantCode,
    List<String> roleCodes,
    String dataScope,
    boolean enabled,
    String initialPassword
) {
    static UserCreateResponse of(UserResponse user, String password) {
        return new UserCreateResponse(
            user.userId(), user.username(), user.realName(), user.phone(), user.email(), user.tenantCode(),
            user.roleCodes(), user.dataScope(), user.enabled(), password
        );
    }

    @Override
    public String toString() {
        return "UserCreateResponse[userId=" + userId + ", username=" + username
            + ", initialPassword=[REDACTED]]";
    }
}
