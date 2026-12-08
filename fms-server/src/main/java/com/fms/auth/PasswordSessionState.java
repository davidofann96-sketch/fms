package com.fms.auth;

import com.fms.tenant.TenantCodeValidator;
import com.fms.wecom.WecomSessionPolicy;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

/** 密码设备会话的不可变存储事实；此对象本身不证明身份、权限或数据库提交。 */
record PasswordSessionState(UUID sessionId, long userId, Kind kind, Long tenantId, String tenantCode,
        PasswordSessionPolicy policy, String credentialVersion, Instant issuedAt, Instant accessIssuedAt,
        Instant accessExpiresAt, Instant refreshExpiresAt, Instant lastActivityAt,
        long refreshGeneration, long revision, State state) {
    enum Kind { HOME, PLATFORM }
    enum State { ACTIVE, REVOKED }

    PasswordSessionState {
        require(sessionId != null && !sessionId.equals(new UUID(0, 0)) && userId > 0
            && kind != null && policy != null && policy.kind() == kind && state != null && refreshGeneration >= 0 && revision >= 0);
        if (kind == Kind.HOME) {
            require(tenantId != null && tenantId > 0);
            TenantCodeValidator.requireValid(tenantCode);
        } else {
            require(tenantId == null && tenantCode == null);
        }
        WecomSessionPolicy.requireStorageTime(issuedAt);
        WecomSessionPolicy.requireStorageTime(accessIssuedAt);
        WecomSessionPolicy.requireStorageTime(accessExpiresAt);
        WecomSessionPolicy.requireStorageTime(lastActivityAt);
        if (refreshExpiresAt != null) WecomSessionPolicy.requireStorageTime(refreshExpiresAt);
        require(!accessIssuedAt.isBefore(issuedAt) && !lastActivityAt.isBefore(issuedAt)
            && lastActivityAt.isBefore(accessExpiresAt)
            && accessExpiresAt.equals(policy.accessExpiresAt(accessIssuedAt))
            && Objects.equals(refreshExpiresAt, policy.refreshExpiresAt(issuedAt)));
        if (credentialVersion != null) {
            require(!credentialVersion.isBlank() && credentialVersion.length() <= 64);
            versionTime(credentialVersion);
        }
        if (revision == 0) {
            require(state == State.ACTIVE && refreshGeneration == 0 && issuedAt.equals(accessIssuedAt)
                && issuedAt.equals(lastActivityAt));
        }
    }

    boolean usableAccessAt(Instant now) {
        return forward(now) && now.isBefore(accessExpiresAt) && !policy.idleExpiredAt(lastActivityAt, now);
    }

    boolean usableRefreshAt(Instant now, long presentedGeneration, String currentCredentialVersion) {
        if (!forward(now) || presentedGeneration != refreshGeneration || credentialVersion == null
            || !credentialVersion.equals(currentCredentialVersion)
            || (refreshExpiresAt != null && !now.isBefore(refreshExpiresAt))
            || policy.idleExpiredAt(lastActivityAt, now)) return false;
        return CredentialVersionProof.provesIssuedAfter(credentialVersion, issuedAt);
    }

    PasswordSessionState refresh(Instant now, long presentedGeneration, String currentCredentialVersion) {
        WecomSessionPolicy.requireStorageTime(now);
        require(usableRefreshAt(now, presentedGeneration, currentCredentialVersion)
            && refreshGeneration < Long.MAX_VALUE && revision < Long.MAX_VALUE);
        assert CredentialVersionProof.provesIssuedAfter(credentialVersion,issuedAt) : "刷新会话必须晚于已核凭据版本精度";
        return new PasswordSessionState(sessionId, userId, kind, tenantId, tenantCode, policy, credentialVersion,
            issuedAt, now, policy.accessExpiresAt(now), refreshExpiresAt, lastActivityAt,
            refreshGeneration + 1, revision + 1, state);
    }

    PasswordSessionState activity(Instant now) {
        WecomSessionPolicy.requireStorageTime(now);
        require(usableAccessAt(now) && revision < Long.MAX_VALUE);
        if (now.equals(lastActivityAt)) return this;
        return new PasswordSessionState(sessionId, userId, kind, tenantId, tenantCode, policy, credentialVersion,
            issuedAt, accessIssuedAt, accessExpiresAt, refreshExpiresAt, now, refreshGeneration, revision + 1, state);
    }

    PasswordSessionState revoke() {
        if (state == State.REVOKED) return this;
        require(revision < Long.MAX_VALUE);
        return new PasswordSessionState(sessionId, userId, kind, tenantId, tenantCode, policy, credentialVersion,
            issuedAt, accessIssuedAt, accessExpiresAt, refreshExpiresAt, lastActivityAt,
            refreshGeneration, revision + 1, State.REVOKED);
    }

    private boolean forward(Instant now) {
        return state == State.ACTIVE && now != null && !now.isBefore(issuedAt)
            && !now.isBefore(accessIssuedAt) && !now.isBefore(lastActivityAt);
    }

    private static Instant versionTime(String value) {
        try { return OffsetDateTime.parse(value).toInstant(); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("会话凭据版本时间不可核"); }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("密码会话事实不可核");
    }

    @Override public String toString() { return "PasswordSessionState[会话事实已隐藏]"; }
}
