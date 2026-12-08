package com.fms.auth;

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

/** 本人企业用户的十一项不可变原事实，不承载完整认证或授权。 */
public final class TenantUserFactsRow {
    private static final JsonFactory JSON = new JsonFactory();
    private final Long userId;
    private final String username;
    private final String realName;
    private final String phone;
    private final String email;
    private final String roleCodesJson;
    private final String permissionsSnapshotJson;
    private final String dataScopeSnapshot;
    private final Integer enabled;
    private final Integer deleted;
    private final Long createdBy;

    public TenantUserFactsRow(Long userId, byte[] username, String realName, String phone, String email,
        String roleCodesJson, String permissionsSnapshotJson, String dataScopeSnapshot,
        Integer enabled, Integer deleted, Long createdBy) {
        if (userId == null || userId <= 0 || createdBy == null) {
            throw new InvalidFactsException();
        }
        if (enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new InvalidFactsException();
        }
        if (username == null || username.length == 0 || username.length > 256) {
            throw new InvalidFactsException();
        }
        try {
            this.username = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(username.clone())).toString();
        } catch (CharacterCodingException invalid) {
            throw new InvalidFactsException();
        }
        if (this.username.isBlank()) throw new InvalidFactsException();
        parseStringArrayStrict(roleCodesJson);
        parseStringArrayStrict(permissionsSnapshotJson);
        this.userId = userId;
        this.realName = realName;
        this.phone = phone;
        this.email = email;
        this.roleCodesJson = roleCodesJson;
        this.permissionsSnapshotJson = permissionsSnapshotJson;
        this.dataScopeSnapshot = dataScopeSnapshot;
        this.enabled = enabled;
        this.deleted = deleted;
        this.createdBy = createdBy;
    }

    public Long getUserId() { return userId; }
    public String getUsername() { return username; }
    public String getRealName() { return realName; }
    public String getPhone() { return phone; }
    public String getEmail() { return email; }
    public String getRoleCodesJson() { return roleCodesJson; }
    public String getPermissionsSnapshotJson() { return permissionsSnapshotJson; }
    public String getDataScopeSnapshot() { return dataScopeSnapshot; }
    public Integer getEnabled() { return enabled; }
    public Integer getDeleted() { return deleted; }
    public Long getCreatedBy() { return createdBy; }

    public static List<String> parseStringArrayStrict(String original) {
        if (original == null) return null;
        List<String> values = new ArrayList<>();
        try (JsonParser parser = JSON.createParser(original)) {
            if (parser.nextToken() != JsonToken.START_ARRAY) {
                throw new InvalidFactsException();
            }
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
                if (token != JsonToken.VALUE_STRING) {
                    throw new InvalidFactsException();
                }
                values.add(parser.getText());
            }
            if (parser.nextToken() != null) throw new InvalidFactsException();
        } catch (IOException invalid) {
            throw new InvalidFactsException();
        }
        return List.copyOf(values);
    }

    static final class InvalidFactsException extends IllegalArgumentException {
        private InvalidFactsException() { super("企业用户原事实校验失败"); }
    }
}
