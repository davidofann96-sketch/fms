package com.fms.auth;

import com.fms.tenant.TenantService;
import java.nio.charset.StandardCharsets;

/** 一次创建中供公共成员行和企业用户行复用的同一组已校验身份事实。 */
final class TenantAdminIdentityInsertFacts {
    private final Long userId;
    private final byte[] usernameBytes;
    private final String realName;
    private final String roleCode;
    private final byte[] roleCodeBytes;

    TenantAdminIdentityInsertFacts(TenantService.ProvisioningContext context, Long userId,
        String realName, String roleCode) {
        if (context == null) throw new IllegalArgumentException("企业创建能力不能为空");
        context.getTenantId();
        if (userId == null || userId <= 0 || realName == null || roleCode == null || roleCode.isBlank()) {
            throw new IllegalArgumentException("管理员企业资料缺失");
        }
        this.userId = userId;
        this.usernameBytes = utf8(context.tenantCode() + "_admin", 256, "管理员用户名");
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(realName)) {
            throw new IllegalArgumentException("管理员姓名不是合法UTF-8");
        }
        this.realName = realName;
        this.roleCode = roleCode;
        this.roleCodeBytes = utf8(roleCode, 256, "管理员角色编码");
    }

    public Long getUserId() { return userId; }
    public byte[] getUsernameBytes() { return usernameBytes.clone(); }
    public String getRealName() { return realName; }
    public String getRoleCode() { return roleCode; }
    public byte[] getRoleCodeBytes() { return roleCodeBytes.clone(); }

    private static byte[] utf8(String value, int maxBytes, String field) {
        if (value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
            throw new IllegalArgumentException(field + "无效");
        }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxBytes) throw new IllegalArgumentException(field + "超出字段范围");
        return bytes;
    }

    @Override
    public String toString() { return "TenantAdminIdentityInsertFacts[identity=REDACTED]"; }
}
