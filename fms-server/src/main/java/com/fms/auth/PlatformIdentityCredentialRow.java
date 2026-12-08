package com.fms.auth;

/** 凭据散列只供认证比较，禁止自动输出。 */
public final class PlatformIdentityCredentialRow {
    private final Long userId;
    private final String passwordHash;

    public PlatformIdentityCredentialRow(Long userId, String passwordHash) {
        this.userId = userId;
        this.passwordHash = passwordHash;
    }

    public Long getUserId() { return userId; }
    public String getPasswordHash() { return passwordHash; }

    @Override public String toString() { return "PlatformIdentityCredentialRow[凭据已隐藏]"; }
}
