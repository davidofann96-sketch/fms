package com.fms.security;

import java.util.List;

public record JwtUserPrincipal(
    long userId,
    String username,
    String tenantCode,
    List<String> permissions,
    String homeTenantCode,
    Long crossAuthorizationId,
    String authenticationSource,
    boolean forceChangePassword,
    WecomSessionIdentity wecomSession,
    PasswordSessionIdentity passwordSession
) {
    public JwtUserPrincipal(long userId,String username,String tenantCode,List<String> permissions,String homeTenantCode,
            Long crossAuthorizationId,String authenticationSource,boolean forceChangePassword,WecomSessionIdentity wecomSession) {
        this(userId,username,tenantCode,permissions,homeTenantCode,crossAuthorizationId,authenticationSource,forceChangePassword,wecomSession,null);
    }
    public JwtUserPrincipal(long userId,String username,String tenantCode,List<String> permissions,String homeTenantCode,
            Long crossAuthorizationId,String authenticationSource,boolean forceChangePassword) {
        this(userId,username,tenantCode,permissions,homeTenantCode,crossAuthorizationId,authenticationSource,forceChangePassword,null);
    }
    /** 持久会话核验所得的企业别名只供原资料一致性检查，不替代全局登录名。 */
    public record WecomSessionIdentity(java.util.UUID sessionId,String memberUsername,
        java.time.Instant serverTime,java.time.Instant idleExpiresAt) {
        public WecomSessionIdentity(java.util.UUID sessionId,String memberUsername) { this(sessionId,memberUsername,null,null); }
        public WecomSessionIdentity {
            if(sessionId==null || sessionId.equals(new java.util.UUID(0,0)) || memberUsername==null || memberUsername.isBlank())
                throw new IllegalArgumentException("企微会话主体事实缺失");
        }
        @Override public String toString(){return "WecomSessionIdentity[会话事实已隐藏]";}
    }
    public record PasswordSessionIdentity(java.util.UUID sessionId, java.time.Instant serverTime,
        java.time.Instant idleExpiresAt, java.time.Instant accessExpiresAt) {
        public PasswordSessionIdentity(java.util.UUID sessionId) { this(sessionId, null, null, null); }
        public PasswordSessionIdentity {
            if (sessionId == null || sessionId.equals(new java.util.UUID(0, 0))) {
                throw new IllegalArgumentException("密码会话主体事实缺失");
            }
        }
        @Override public String toString(){return "PasswordSessionIdentity[会话事实已隐藏]";}
    }
    public JwtUserPrincipal(long userId, String username, String tenantCode, List<String> permissions) {
        this(userId, username, tenantCode, permissions, tenantCode, null, "password", false);
    }

    public JwtUserPrincipal(
        long userId, String username, String tenantCode, List<String> permissions, String homeTenantCode, Long crossAuthorizationId
    ) {
        this(userId, username, tenantCode, permissions, homeTenantCode, crossAuthorizationId, "password", false);
    }

    public boolean isCrossTenant() {
        return crossAuthorizationId != null;
    }

    public boolean isPasswordAuthenticated() {
        return "password".equals(authenticationSource) || "password-session".equals(authenticationSource);
    }

    @Override public String toString(){return "JwtUserPrincipal[身份事实已隐藏]";}
}
