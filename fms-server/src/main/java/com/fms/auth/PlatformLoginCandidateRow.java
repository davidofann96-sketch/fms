package com.fms.auth;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** 登录前只用于精确识别平台别名，不携带平台授权。 */
public final class PlatformLoginCandidateRow {
    private final Long userId;
    private final byte[] username;
    private final Integer enabled;
    private final Integer deleted;

    public PlatformLoginCandidateRow(Long userId, byte[] username, Integer enabled, Integer deleted) {
        if (userId == null || userId <= 0 || username == null || username.length == 0 || username.length > 256
            || enabled == null || (enabled != 0 && enabled != 1)
            || deleted == null || (deleted != 0 && deleted != 1)) {
            throw new IllegalArgumentException("平台登录候选事实无效");
        }
        try {
            String decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(username.clone())).toString();
            if (decoded.isBlank()) throw new IllegalArgumentException("平台登录候选事实无效");
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("平台登录候选事实无效");
        }
        this.userId = userId;
        this.username = username.clone();
        this.enabled = enabled;
        this.deleted = deleted;
    }

    public Long getUserId() { return userId; }
    public byte[] getUsername() { return username.clone(); }
    public Integer getEnabled() { return enabled; }
    public Integer getDeleted() { return deleted; }

    @Override public String toString() { return "PlatformLoginCandidateRow[平台别名已隐藏]"; }
}
