package com.fms.security;

import java.util.UUID;

/** 只用于本人恢复接口的公共身份票据定位，不携带企业或业务权限。 */
public record IdentityOnlyRecoveryPrincipal(long userId, UUID challengeId) {
    public IdentityOnlyRecoveryPrincipal {
        if (userId <= 0 || challengeId == null || challengeId.equals(new UUID(0, 0))) {
            throw new IllegalArgumentException("身份票据无效");
        }
    }
    @Override public String toString() { return "IdentityOnlyRecoveryPrincipal[身份事实已隐藏]"; }
}
