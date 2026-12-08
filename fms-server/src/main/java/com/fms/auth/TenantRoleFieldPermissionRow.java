package com.fms.auth;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 字段规则的原始查询行；只有经过读取范围和四级规则校验后才能参与计算。 */
record TenantRoleFieldPermissionRow(Long roleId, String resourceCode, String fieldCode,
                                   String accessLevel, Long revision) {
    TenantRoleFieldPermissionRow(Long roleId, byte[] resourceCode, byte[] fieldCode,
                                String accessLevel, Long revision) {
        this(roleId, decode(resourceCode), decode(fieldCode), accessLevel, revision);
    }

    private static String decode(byte[] code) {
        if (code == null) throw new IllegalStateException("字段规则稳定代码缺失");
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(code)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalStateException("字段规则稳定代码不是合法UTF-8");
        }
    }

    @Override public String toString() { return "TenantRoleFieldPermissionRow[原事实已隐藏]"; }
}
