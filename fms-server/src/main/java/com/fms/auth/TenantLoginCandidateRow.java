package com.fms.auth;

/** 企业登录候选只含稳定身份、原别名字节及成员准入事实。 */
public final class TenantLoginCandidateRow {
    private final Long tenantId;
    private final Long userId;
    private final byte[] loginUsername;
    private final Integer enabled;
    private final Integer deleted;

    public TenantLoginCandidateRow(Long tenantId, Long userId, byte[] loginUsername, Integer enabled, Integer deleted) {
        if (tenantId == null || tenantId <= 0 || userId == null || userId <= 0
            || loginUsername == null || loginUsername.length == 0 || loginUsername.length > 256
            || enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new IllegalArgumentException("企业登录候选事实无效");
        }
        this.tenantId = tenantId;
        this.userId = userId;
        this.loginUsername = loginUsername.clone();
        this.enabled = enabled;
        this.deleted = deleted;
    }

    public Long getTenantId() { return tenantId; }
    public Long getUserId() { return userId; }
    public byte[] getLoginUsername() { return loginUsername.clone(); }
    public Integer getEnabled() { return enabled; }
    public Integer getDeleted() { return deleted; }

    @Override public String toString() { return "TenantLoginCandidateRow[身份别名已隐藏]"; }
}
