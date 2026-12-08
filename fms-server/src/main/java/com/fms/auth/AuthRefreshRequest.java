package com.fms.auth;

import jakarta.validation.constraints.NotBlank;

public record AuthRefreshRequest(@NotBlank String refreshToken) {
    @Override public String toString() { return "AuthRefreshRequest[令牌已隐藏]"; }
}
