package com.fms.wecom;

public record WecomConfigResponse(
    String tenantCode,
    String corpId,
    String agentId,
    String redirectUri,
    boolean enabled,
    boolean autoSync,
    WecomFirstScanMode firstScanMode,
    WecomVerifyMode verifyMode,
    int jwtExpiresHours,
    int refreshExpiresDays,
    int idleTimeoutHours,
    boolean configured,
    String configRevision,
    boolean secretConfigured,
    boolean verificationSecretConfigured,
    Readiness readiness
) {
    /** 就绪说明只用于安全显示，不是持久化业务状态、权限或外部协议验证证明。 */
    public enum Readiness {
        UNCONFIGURED, // 已核实的未配置初始行
        READY, // 当前所需秘密引用已核就绪，仍不代表模块开启或可登录
        SECRET_UNAVAILABLE, // 已保存配置的所需秘密引用当前未就绪
        UNKNOWN // 当前就绪事实无法核实
    }

    public WecomConfigResponse {
        if(readiness==null || configured!=(readiness==Readiness.READY)
                || (configRevision==null && (readiness!=Readiness.UNKNOWN || secretConfigured || verificationSecretConfigured))) {
            throw new IllegalArgumentException("企微配置安全响应事实不一致");
        }
        if(configRevision!=null) {
            try {
                if(!configRevision.matches("[1-9][0-9]{0,18}") || Long.parseLong(configRevision)<=0)throw new IllegalArgumentException();
            }catch(IllegalArgumentException invalid){throw new IllegalArgumentException("企微配置响应修订无效");}
        }
        if(configured && (!secretConfigured || verifyMode==null
                || (verifyMode==WecomVerifyMode.enterprise_code && !verificationSecretConfigured))) {
            throw new IllegalArgumentException("企微配置所需秘密尚未核实就绪");
        }
    }

    /** 旧调用没有配置修订或秘密提供器事实，不能据其布尔值证明配置就绪。 */
    public WecomConfigResponse(String tenantCode,String corpId,String agentId,String redirectUri,boolean enabled,
            boolean autoSync,WecomFirstScanMode firstScanMode,WecomVerifyMode verifyMode,int jwtExpiresHours,
            int refreshExpiresDays,int idleTimeoutHours,boolean ignoredConfigured) {
        this(tenantCode,corpId,agentId,redirectUri,enabled,autoSync,firstScanMode,verifyMode,jwtExpiresHours,
            refreshExpiresDays,idleTimeoutHours,false,null,false,false,Readiness.UNKNOWN);
    }
}
