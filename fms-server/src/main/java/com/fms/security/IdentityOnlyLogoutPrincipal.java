package com.fms.security;

import java.util.UUID;

/** 仅供本次identity-only登出请求比对，不携带企业、平台或业务权限。 */
public record IdentityOnlyLogoutPrincipal(long userId, UUID challengeId) {
    public IdentityOnlyLogoutPrincipal {
        if(userId<=0 || challengeId==null || challengeId.equals(new UUID(0,0)))throw new IllegalArgumentException("身份票据无效");
    }
    @Override public String toString(){return "IdentityOnlyLogoutPrincipal[身份事实已隐藏]";}
}
