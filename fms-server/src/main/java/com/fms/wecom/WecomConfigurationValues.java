package com.fms.wecom;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/** 本次待验证的不可变非秘密配置；不代表授权、外部测试或配置已保存。 */
record WecomConfigurationValues(String corpId, String agentId, String redirectUri, boolean enabled,
        boolean autoSync, WecomFirstScanMode firstScanMode, WecomVerifyMode verifyMode,
        int jwtExpiresHours, int refreshExpiresDays, int idleTimeoutHours) {
    private static final Set<Integer> JWT_HOURS=Set.of(1,8,24,48,168);
    // 0仅是新配置的内部表示：refresh永久、idle不限；不用于推断旧未知数据。
    private static final Set<Integer> REFRESH_DAYS=Set.of(0,7,30,90,180);
    private static final Set<Integer> IDLE_HOURS=Set.of(0,1,2,4,8,12);

    WecomConfigurationValues {
        requireText(corpId); requireText(agentId);
        if(redirectUri!=null)requireText(redirectUri);
        require(firstScanMode!=null && verifyMode!=null);
        requireSessionOptions(jwtExpiresHours,refreshExpiresDays,idleTimeoutHours);
    }

    static WecomConfigurationValues from(WecomConfigRequest input) {
        require(input!=null && input.enabled()!=null && input.autoSync()!=null
            && input.jwtExpiresHours()!=null && input.refreshExpiresDays()!=null && input.idleTimeoutHours()!=null);
        return new WecomConfigurationValues(input.corpId(),input.agentId(),input.redirectUri(),input.enabled(),
            input.autoSync(),input.firstScanMode(),input.verifyMode(),input.jwtExpiresHours(),input.refreshExpiresDays(),input.idleTimeoutHours());
    }

    static void requireSessionOptions(Integer jwt, Integer refresh, Integer idle) {
        require(jwt!=null && refresh!=null && idle!=null
            && JWT_HOURS.contains(jwt) && REFRESH_DAYS.contains(refresh) && IDLE_HOURS.contains(idle));
    }

    private static void requireText(String value) {
        require(value!=null && !value.isBlank() && StandardCharsets.UTF_8.newEncoder().canEncode(value));
    }
    private static void require(boolean valid) { if(!valid)throw new IllegalArgumentException("企微配置输入无效"); }
    @Override public String toString() { return "WecomConfigurationValues[非秘密配置输入]"; }
}
