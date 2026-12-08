package com.fms.auth;

import jakarta.validation.constraints.NotBlank;

public record AuthChangePasswordRequest(@NotBlank String oldPassword, @NotBlank String newPassword) {
    @Override public String toString() { return "AuthChangePasswordRequest[密码已隐藏]"; }
}
