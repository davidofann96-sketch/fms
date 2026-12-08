package com.fms.auth;

public record TenantAdminCredential(String username, String initialPassword, Long userId) {
    public TenantAdminCredential(String username, String initialPassword) {
        this(username, initialPassword, null);
    }

    @Override
    public String toString() {
        return "TenantAdminCredential[username=" + username + ", initialPassword=[REDACTED]]";
    }
}
