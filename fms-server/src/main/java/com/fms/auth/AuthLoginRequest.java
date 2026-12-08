package com.fms.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

public record AuthLoginRequest(
    @NotNull Method method,
    @NotNull String account,
    @NotBlank String password,
    String tenantCode
) {
    public enum Method { USERNAME, PHONE, EMAIL }

    public AuthLoginRequest(String account, String password, String tenantCode) {
        this(null, account, password, tenantCode);
    }

    @Override public String toString() { return "AuthLoginRequest[认证信息已隐藏]"; }
}
