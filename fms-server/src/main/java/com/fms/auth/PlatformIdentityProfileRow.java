package com.fms.auth;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 锁定平台资料中的必要事实，不回显权限列表或原始资料。 */
final class PlatformIdentityProfileRow {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Long userId;
    private final byte[] usernameBytes;
    private final String username;
    private final String realName;
    private final List<String> permissions;
    private final Integer enabled;
    private final Integer deleted;

    PlatformIdentityProfileRow(Long userId, byte[] username, String realName, String permissionsJson,
        Integer enabled, Integer deleted) {
        if (userId == null || userId <= 0 || username == null || username.length == 0 || username.length > 256
            || enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new IllegalArgumentException("平台身份资料无效");
        }
        this.usernameBytes = username.clone();
        try {
            this.username = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(username.clone())).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("平台身份用户名不是合法UTF-8");
        }
        if (this.username.isBlank()) throw new IllegalArgumentException("平台身份用户名不能为空白");
        this.userId = userId;
        this.realName = realName;
        this.permissions = parseStringArray(permissionsJson);
        this.enabled = enabled;
        this.deleted = deleted;
    }

    Long userId() { return userId; }
    byte[] usernameBytes() { return usernameBytes.clone(); }
    String username() { return username; }
    String realName() { return realName; }
    List<String> permissions() { return permissions == null ? List.of() : permissions; }
    Integer enabled() { return enabled; }
    Integer deleted() { return deleted; }
    boolean permits(String permission) { return permissions != null && permissions.contains(permission); }

    private static List<String> parseStringArray(String json) {
        if (json == null) return null;
        List<String> values = new ArrayList<>();
        try (JsonParser parser = JSON.getFactory().createParser(json)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) throw new IllegalArgumentException("平台权限事实格式无效");
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                if (token != JsonToken.VALUE_STRING) throw new IllegalArgumentException("平台权限事实格式无效");
                String value = parser.getText();
                if (value == null || value.isBlank() || !StandardCharsets.UTF_8.newEncoder().canEncode(value)) {
                    throw new IllegalArgumentException("平台权限事实格式无效");
                }
                values.add(value);
            }
            if (parser.nextToken() != null) throw new IllegalArgumentException("平台权限事实格式无效");
            return List.copyOf(values);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("平台权限事实格式无效");
        }
    }

    @Override
    public String toString() { return "PlatformIdentityProfileRow[平台资料不回显]"; }
}
