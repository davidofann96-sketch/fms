package com.fms.auth;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 公共成员的五项不可变事实；不承载凭据、权限或可变原始字节。 */
public final class TenantMemberIdentityRow {
    private final Long tenantId;
    private final Long userId;
    private final String username;
    private final Integer enabled;
    private final Integer deleted;

    public TenantMemberIdentityRow(Long tenantId, Long userId, byte[] loginUsername, Integer enabled, Integer deleted) {
        if (tenantId == null || tenantId <= 0 || userId == null || userId <= 0) {
            throw new IllegalArgumentException("公共成员企业ID和用户ID必须为正数");
        }
        if (enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new IllegalArgumentException("公共成员启停及删除标志只能分别为0或1");
        }
        if (loginUsername == null || loginUsername.length == 0 || loginUsername.length > 256) {
            throw new IllegalArgumentException("公共成员原认证别名字节长度无效");
        }
        try {
            this.username = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(loginUsername.clone())).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("公共成员原认证别名不是合法UTF-8", invalid);
        }
        if (username.isBlank()) throw new IllegalArgumentException("公共成员原认证别名不能为空白");
        this.tenantId = tenantId;
        this.userId = userId;
        this.enabled = enabled;
        this.deleted = deleted;
    }

    public Long getTenantId() { return tenantId; }
    public Long getUserId() { return userId; }
    public Integer getEnabled() { return enabled; }
    public Integer getDeleted() { return deleted; }

    public String getUsername() { return username; }
}
