package com.fms.auth;

import java.util.List;

public record AuthMeResponse(AuthUserResponse user, List<AuthTenantResponse> tenants, List<String> permissions,
    AuthService.PasswordActivityResponse passwordSession, AuthService.PasswordActivityResponse wecomSession) {
    public AuthMeResponse(AuthUserResponse user, List<AuthTenantResponse> tenants, List<String> permissions) {
        this(user, tenants, permissions, null, null);
    }
    public AuthMeResponse(AuthUserResponse user, List<AuthTenantResponse> tenants, List<String> permissions,
        AuthService.PasswordActivityResponse passwordSession) {
        this(user, tenants, permissions, passwordSession, null);
    }
}
