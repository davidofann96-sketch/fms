package com.fms.user;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 用户列表导出固定投影，联系方式取已脱敏的查询结果。 */
record UserExportRow(Long userId, String username, String realName, String phone,
    List<String> roleCodes, boolean enabled, LocalDateTime createdAt) {

    private static final ObjectMapper JSON = new ObjectMapper();

    UserExportRow {
        if (userId == null || userId <= 0 || createdAt == null
            || (realName != null && !StandardCharsets.UTF_8.newEncoder().canEncode(realName))) {
            throw invalidFacts();
        }
        roleCodes = List.copyOf(roleCodes);
    }

    UserExportRow(Long userId, byte[] username, String realName, String phone,
        String roleCodesJson, Integer enabled, LocalDateTime createdAt) {
        this(userId, TenantUserManagementRow.decodeUsername(username), realName, phone,
            parseRoleCodes(roleCodesJson), checkedEnabled(enabled), createdAt);
    }

    private static List<String> parseRoleCodes(String json) {
        if (json == null) return List.of();
        try {
            var roles = JSON.readTree(json);
            if (roles == null || !roles.isArray()) throw invalidFacts();
            List<String> codes = new ArrayList<>(roles.size());
            for (var role : roles) {
                if (!role.isTextual() || !StandardCharsets.UTF_8.newEncoder().canEncode(role.textValue())) {
                    throw invalidFacts();
                }
                codes.add(role.textValue());
            }
            return codes;
        } catch (JsonProcessingException failure) {
            throw invalidFacts();
        }
    }

    private static boolean checkedEnabled(Integer value) {
        if (value == null || (value != 0 && value != 1)) throw invalidFacts();
        return value == 1;
    }

    private static IllegalArgumentException invalidFacts() {
        return new IllegalArgumentException("企业用户导出原事实无效");
    }

    @Override public String toString() { return "UserExportRow[用户事实不回显]"; }
}
