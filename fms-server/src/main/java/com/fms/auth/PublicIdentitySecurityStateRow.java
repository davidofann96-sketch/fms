package com.fms.auth;

import java.time.LocalDateTime;

/** 公共认证安全状态原始行；不派生认证、路由或权限结论。 */
public final class PublicIdentitySecurityStateRow {
    private final Long userId;
    private final String defaultTenantCode;
    private final Integer forceChangePassword;
    private final String passwordChangedAtIso;
    private final Integer loginFailCount;
    private final String lockedUntilIso;
    private final Long loginLockRevision;
    private final LocalDateTime createTime;
    private final LocalDateTime updateTime;

    public PublicIdentitySecurityStateRow(
        Long userId,
        String defaultTenantCode,
        Integer forceChangePassword,
        String passwordChangedAtIso,
        Integer loginFailCount,
        String lockedUntilIso,
        Long loginLockRevision,
        LocalDateTime createTime,
        LocalDateTime updateTime
    ) {
        this.userId = userId;
        this.defaultTenantCode = defaultTenantCode;
        this.forceChangePassword = forceChangePassword;
        this.passwordChangedAtIso = passwordChangedAtIso;
        this.loginFailCount = loginFailCount;
        this.lockedUntilIso = lockedUntilIso;
        this.loginLockRevision = loginLockRevision;
        this.createTime = createTime;
        this.updateTime = updateTime;
    }

    public Long getUserId() { return userId; }
    public String getDefaultTenantCode() { return defaultTenantCode; }
    public Integer getForceChangePassword() { return forceChangePassword; }

    /** Red占位：Green后须原样返回数据库文本。 */
    public String getPasswordChangedAtIso() { return passwordChangedAtIso; }

    public Integer getLoginFailCount() { return loginFailCount; }
    public String getLockedUntilIso() { return lockedUntilIso; }
    public Long getLoginLockRevision() { return loginLockRevision; }
    public LocalDateTime getCreateTime() { return createTime; }
    public LocalDateTime getUpdateTime() { return updateTime; }

    @Override
    public String toString() {
        return "PublicIdentitySecurityStateRow[认证事实已隐藏]";
    }
}
