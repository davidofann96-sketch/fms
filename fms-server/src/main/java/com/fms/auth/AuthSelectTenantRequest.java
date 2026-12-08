package com.fms.auth;

import jakarta.validation.constraints.NotBlank;

/** 本次identity-only票据与本人选择的企业；票据不出现在日志或toString。 */
public record AuthSelectTenantRequest(@NotBlank String identityToken, @NotBlank String tenantCode) {
    @Override public String toString() { return "AuthSelectTenantRequest[身份票据已隐藏]"; }
}
