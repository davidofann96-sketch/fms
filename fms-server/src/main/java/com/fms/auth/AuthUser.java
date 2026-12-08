package com.fms.auth;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

public record AuthUser(
    long userId,
    String username,
    String passwordHash,
    String realName,
    String phone,
    String email,
    Set<String> tenantCodes,
    String defaultTenantCode,
    List<String> roleCodes,
    List<String> permissions,
    String dataScope,
    boolean forceChangePassword,
    LocalDateTime passwordChangedAt,
    int loginFailCount,
    LocalDateTime lockedUntil,
    boolean enabled,
    boolean deleted,
    long createdBy
) {
    public AuthUser {
        passwordChangedAt = passwordChangedAt == null ? LocalDateTime.now() : passwordChangedAt;
    }

    /** 兼容已有账号持久化和调用方；旧数据首次读取时以当前时间作为密码基线。 */
    public AuthUser(
        long userId, String username, String passwordHash, String realName, String phone, String email,
        Set<String> tenantCodes, String defaultTenantCode, List<String> roleCodes, List<String> permissions,
        String dataScope, boolean forceChangePassword, int loginFailCount, LocalDateTime lockedUntil,
        boolean enabled, boolean deleted, long createdBy
    ) {
        this(userId, username, passwordHash, realName, phone, email, tenantCodes, defaultTenantCode, roleCodes,
            permissions, dataScope, forceChangePassword, null, loginFailCount, lockedUntil, enabled, deleted, createdBy);
    }

    AuthUser withPasswordFailure(LocalDateTime lockedUntil) {
        return new AuthUser(
            userId,
            username,
            passwordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            forceChangePassword,
            passwordChangedAt,
            loginFailCount + 1,
            lockedUntil,
            enabled,
            deleted,
            createdBy
        );
    }

    AuthUser withLoginSuccess() {
        return new AuthUser(
            userId,
            username,
            passwordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            forceChangePassword,
            passwordChangedAt,
            0,
            null,
            enabled,
            deleted,
            createdBy
        );
    }

    public AuthUser withStatus(boolean enabled) {
        return new AuthUser(
            userId,
            username,
            passwordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            forceChangePassword,
            passwordChangedAt,
            loginFailCount,
            lockedUntil,
            enabled,
            deleted,
            createdBy
        );
    }

    public AuthUser withDeleted() {
        return new AuthUser(
            userId,
            username,
            passwordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            forceChangePassword,
            passwordChangedAt,
            loginFailCount,
            lockedUntil,
            enabled,
            true,
            createdBy
        );
    }

    public AuthUser withPasswordChanged(String newPasswordHash) {
        return new AuthUser(
            userId,
            username,
            newPasswordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            false,
            LocalDateTime.now(),
            0,
            null,
            enabled,
            deleted,
            createdBy
        );
    }

    public AuthUser withPermissions(List<String> updatedPermissions) {
        return new AuthUser(
            userId, username, passwordHash, realName, phone, email, tenantCodes, defaultTenantCode, roleCodes,
            List.copyOf(updatedPermissions), dataScope, forceChangePassword, passwordChangedAt, loginFailCount,
            lockedUntil, enabled, deleted, createdBy
        );
    }

    @Override public String toString() { return "AuthUser[身份和凭据事实已隐藏]"; }

    public AuthUser withPasswordReset(String newPasswordHash) {
        return new AuthUser(
            userId,
            username,
            newPasswordHash,
            realName,
            phone,
            email,
            tenantCodes,
            defaultTenantCode,
            roleCodes,
            permissions,
            dataScope,
            true,
            LocalDateTime.now(),
            0,
            null,
            enabled,
            deleted,
            createdBy
        );
    }
}
