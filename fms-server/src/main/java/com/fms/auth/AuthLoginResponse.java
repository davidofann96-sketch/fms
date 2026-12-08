package com.fms.auth;

import java.util.List;

public record AuthLoginResponse(
    String accessToken,
    String refreshToken,
    long expiresInSeconds,
    boolean forceChangePassword,
    AuthUserResponse user,
    List<AuthTenantResponse> tenants,
    List<String> permissions,
    String loginState,
    String identityToken
) {
    public AuthLoginResponse(String accessToken, String refreshToken, long expiresInSeconds,
        boolean forceChangePassword, AuthUserResponse user, List<AuthTenantResponse> tenants,
        List<String> permissions) {
        this(accessToken, refreshToken, expiresInSeconds, forceChangePassword, user, tenants, permissions, "AUTHENTICATED", null);
    }
    @Override public String toString() { return "AuthLoginResponse[认证结果已隐藏]"; }
}
