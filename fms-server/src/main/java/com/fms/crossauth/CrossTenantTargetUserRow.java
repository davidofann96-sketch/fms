package com.fms.crossauth;

/** 跨企业授权目标侧的一次固定身份事实投影；不承载认证凭据或权限快照。 */
public final class CrossTenantTargetUserRow {
    private final Long tenantId;
    private final Long userId;
    private final Long memberUserId;
    private final Long identityUserId;
    private final Long profileUserId;
    private final Integer memberEnabled;
    private final Integer memberDeleted;
    private final Integer userEnabled;
    private final Integer userDeleted;
    private final String roleCodesJson;

    public CrossTenantTargetUserRow(Long tenantId, Long userId, Long memberUserId, Long identityUserId, Long profileUserId,
        Integer memberEnabled, Integer memberDeleted, Integer userEnabled, Integer userDeleted, String roleCodesJson) {
        this.tenantId = tenantId;
        this.userId = userId;
        this.memberUserId = memberUserId;
        this.identityUserId = identityUserId;
        this.profileUserId = profileUserId;
        this.memberEnabled = memberEnabled;
        this.memberDeleted = memberDeleted;
        this.userEnabled = userEnabled;
        this.userDeleted = userDeleted;
        this.roleCodesJson = roleCodesJson;
    }

    public Long getTenantId() { return tenantId; }
    public Long getUserId() { return userId; }
    public Long getMemberUserId() { return memberUserId; }
    public Long getIdentityUserId() { return identityUserId; }
    public Long getProfileUserId() { return profileUserId; }
    public Integer getMemberEnabled() { return memberEnabled; }
    public Integer getMemberDeleted() { return memberDeleted; }
    public Integer getUserEnabled() { return userEnabled; }
    public Integer getUserDeleted() { return userDeleted; }
    public String getRoleCodesJson() { return roleCodesJson; }
}
