package com.fms.user;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 用户管理列表的固定展示投影；不含凭据、权限快照或创建者。 */
final class TenantUserManagementRow {
    private static final JsonFactory JSON = new JsonFactory();
    private final Long userId;
    private final String username;
    private final String realName;
    private final String phone;
    private final String email;
    private final List<String> roleCodes;
    private final String dataScopeSnapshot;
    private final Integer enabled;
    private final Integer deleted;
    private final Long memberRevision;

    TenantUserManagementRow(Long userId, byte[] username, String realName, String phone, String email,
        String roleCodesJson, String dataScopeSnapshot, Integer enabled, Integer deleted) {
        this(userId, username, realName, phone, email, roleCodesJson, dataScopeSnapshot, enabled, deleted, null);
    }

    TenantUserManagementRow(Long userId, byte[] username, String realName, String phone, String email,
        String roleCodesJson, String dataScopeSnapshot, Integer enabled, Integer deleted, Long memberRevision) {
        if (userId == null || userId <= 0 || enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw invalidFacts();
        }
        this.username = decodeUsername(username);
        if (this.username.isBlank() || !validUnicode(realName) || !validUnicode(phone) || !validUnicode(email)
            || !validUnicode(dataScopeSnapshot)) throw invalidFacts();
        this.userId = userId;
        this.realName = realName;
        this.phone = phone;
        this.email = email;
        this.roleCodes = parseRoleCodes(roleCodesJson);
        this.dataScopeSnapshot = dataScopeSnapshot;
        this.enabled = enabled;
        this.deleted = deleted;
        this.memberRevision = memberRevision;
    }

    Long userId() { return userId; }
    String username() { return username; }
    String realName() { return realName; }
    String phone() { return phone; }
    String email() { return email; }
    List<String> roleCodes() { return roleCodes; }
    String dataScopeSnapshot() { return dataScopeSnapshot; }
    Integer enabled() { return enabled; }
    Integer deleted() { return deleted; }
    Long memberRevision() { return memberRevision; }

    static String decodeUsername(byte[] username) {
        if (username == null || username.length == 0 || username.length > 256) throw invalidFacts();
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(username.clone())).toString();
            if (decoded.isBlank()) throw invalidFacts();
            return decoded;
        } catch (CharacterCodingException invalid) {
            throw invalidFacts();
        }
    }

    private static List<String> parseRoleCodes(String json) {
        if (json == null) return null;
        if (!validUnicode(json)) throw invalidFacts();
        List<String> values = new ArrayList<>();
        try (JsonParser parser = JSON.createParser(json)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw invalidFacts();
            while (parser.nextToken() != JsonToken.END_ARRAY) {
                if (parser.currentToken() != JsonToken.VALUE_STRING) throw invalidFacts();
                String value = parser.getText();
                if (!validUnicode(value)) throw invalidFacts();
                values.add(value);
            }
            if (parser.nextToken() != null) throw invalidFacts();
            return List.copyOf(values);
        } catch (IOException malformed) {
            throw invalidFacts();
        }
    }

    private static boolean validUnicode(String value) {
        return value == null || StandardCharsets.UTF_8.newEncoder().canEncode(value);
    }

    private static IllegalArgumentException invalidFacts() {
        return new IllegalArgumentException("企业用户列表原事实无效");
    }

    @Override public String toString() { return "TenantUserManagementRow[用户事实不回显]"; }
}
