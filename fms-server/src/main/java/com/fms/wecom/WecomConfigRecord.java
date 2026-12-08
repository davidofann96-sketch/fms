package com.fms.wecom;

record WecomConfigRecord(
    String tenantCode,
    String corpId,
    String agentId,
    String appSecret,
    String redirectUri,
    boolean enabled,
    boolean autoSync,
    WecomFirstScanMode firstScanMode,
    WecomVerifyMode verifyMode,
    String enterpriseVerifyCode,
    int jwtExpiresHours,
    int refreshExpiresDays,
    int idleTimeoutHours
) {
    @Override public String toString() { return "WecomConfigRecord[内部企微配置]"; }

    WecomConfigResponse toResponse() {
        return new WecomConfigResponse(
            tenantCode,
            corpId,
            agentId,
            redirectUri,
            enabled,
            autoSync,
            firstScanMode,
            verifyMode,
            jwtExpiresHours,
            refreshExpiresDays,
            idleTimeoutHours,
            true
        );
    }
}
