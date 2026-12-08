package com.fms.user;

public record UserResetPasswordResponse(
    long userId,
    String username,
    String temporaryPassword
) {
    @Override public String toString() { return "UserResetPasswordResponse[一次性凭据已隐藏]"; }
}
