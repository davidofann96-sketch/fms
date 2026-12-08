package com.fms.role;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

record TenantRoleManagementRow(
    Long roleId,
    byte[] roleCodeBytes,
    String roleName,
    String dataScope,
    String permissionsJson,
    Integer preset,
    Integer enabled,
    Long revision,
    String remark
) {
    private static final ObjectMapper JSON = new ObjectMapper();

    TenantRoleManagementRow(Long roleId, byte[] roleCodeBytes, String roleName, String dataScope,
            String permissionsJson, Integer preset, Integer enabled, Long revision) {
        this(roleId, roleCodeBytes, roleName, dataScope, permissionsJson, preset, enabled, revision, null);
    }

    RoleRecord toRecord(String tenantCode) {
        if (roleId == null || roleId <= 0 || roleCodeBytes == null || roleCodeBytes.length == 0
            || roleName == null || preset == null || enabled == null
            || (preset != 0 && preset != 1) || (enabled != 0 && enabled != 1)
            || revision != null && revision <= 0) {
            throw invalid();
        }
        try {
            String roleCode = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(roleCodeBytes)).toString();
            List<String> permissions = permissionsJson == null ? null : parsePermissions(permissionsJson);
            return new RoleRecord(roleId, tenantCode, roleCode, roleName, DataScope.valueOf(dataScope),
                permissions == null ? null : List.copyOf(permissions), preset == 1, enabled == 1, revision, remark);
        } catch (Exception failure) {
            throw new IllegalStateException("企业角色原始记录无效", failure);
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("企业角色原始记录无效");
    }

    private static List<String> parsePermissions(String json) throws IOException {
        List<String> values = new ArrayList<>();
        try (JsonParser parser = JSON.getFactory().createParser(json)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw invalid();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                if (token != JsonToken.VALUE_STRING) throw invalid();
                values.add(parser.getText());
            }
            if (parser.nextToken() != null) throw invalid();
        }
        return List.copyOf(values);
    }
}
