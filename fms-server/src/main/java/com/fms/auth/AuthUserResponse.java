package com.fms.auth;

public record AuthUserResponse(long userId, String username, String realName, String tenantCode) {
}
