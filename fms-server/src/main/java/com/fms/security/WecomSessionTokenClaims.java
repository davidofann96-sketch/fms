package com.fms.security;

import com.fasterxml.jackson.annotation.JsonValue;
import com.fms.tenant.TenantCodeValidator;
import com.fms.wecom.WecomSessionPolicy;
import java.time.Instant;
import java.util.UUID;

/** 02会话的签名字段快照；由专用解析器返回，不是认证主体或权限证明。 */
public record WecomSessionTokenClaims(long userId,String globalUsername,String tenantCode,UUID sessionId,
        Instant sessionIssuedAt,Instant tokenIssuedAt,Instant expiresAt,Kind kind) {
    public enum Kind {
        ACCESS("wecom_access"),REFRESH("wecom_refresh");
        private final String type;
        Kind(String type){this.type=type;}
        String tokenType(){return type;}
    }
    public WecomSessionTokenClaims {
        require(userId>0 && globalUsername!=null && globalUsername.matches("^[A-Za-z0-9_]{1,64}$"));
        TenantCodeValidator.requireValid(tenantCode);require(!"system".equalsIgnoreCase(tenantCode));
        require(sessionId!=null && !sessionId.equals(new UUID(0,0)) && kind!=null);
        WecomSessionPolicy.requireStorageTime(sessionIssuedAt);WecomSessionPolicy.requireStorageTime(tokenIssuedAt);
        require(!tokenIssuedAt.isBefore(sessionIssuedAt));
        if(expiresAt==null)require(kind==Kind.REFRESH);
        else {WecomSessionPolicy.requireStorageTime(expiresAt);require(expiresAt.isAfter(tokenIssuedAt));}
    }
    public boolean permanent(){return kind==Kind.REFRESH && expiresAt==null;}
    private static void require(boolean condition){if(!condition)throw new IllegalArgumentException("企微会话令牌事实无效");}
    @JsonValue @Override public String toString(){return "企微会话签名事实[非权限证明]";}
}
