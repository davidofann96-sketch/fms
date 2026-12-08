package com.fms.auth;

import com.fms.wecom.WecomSessionPolicy;
import java.time.Duration;
import java.time.Instant;

/** 本次实际取得的密码会话策略；平台毫秒与企业时长来源独立。 */
record PasswordSessionPolicy(PasswordSessionState.Kind kind, Integer accessHours, Integer refreshDays,
        Integer idleHours, Long platformAccessMillis, Long platformRefreshMillis) {
    PasswordSessionPolicy {
        if (kind == PasswordSessionState.Kind.HOME) {
            if (accessHours == null || refreshDays == null || idleHours == null
                || platformAccessMillis != null || platformRefreshMillis != null) throw invalid();
            new WecomSessionPolicy(accessHours, refreshDays, idleHours);
        } else if (kind == PasswordSessionState.Kind.PLATFORM) {
            if (accessHours != null || refreshDays != null || idleHours != null || platformAccessMillis == null
                || platformRefreshMillis == null || platformAccessMillis <= 0 || platformRefreshMillis <= 0) throw invalid();
        } else throw invalid();
    }

    static PasswordSessionPolicy home(WecomSessionPolicy policy) {
        if (policy == null) throw invalid();
        return new PasswordSessionPolicy(PasswordSessionState.Kind.HOME, policy.accessHours(), policy.refreshDays(),
            policy.idleHours(), null, null);
    }
    static PasswordSessionPolicy platform(long accessMillis, long refreshMillis) {
        return new PasswordSessionPolicy(PasswordSessionState.Kind.PLATFORM, null, null, null, accessMillis, refreshMillis);
    }
    Instant accessExpiresAt(Instant issued) {
        requireTime(issued);
        return kind == PasswordSessionState.Kind.HOME ? issued.plus(Duration.ofHours(accessHours))
            : issued.plusMillis(platformAccessMillis);
    }
    Instant refreshExpiresAt(Instant issued) {
        requireTime(issued);
        if (kind == PasswordSessionState.Kind.HOME && refreshDays == 0) return null;
        return kind == PasswordSessionState.Kind.HOME ? issued.plus(Duration.ofDays(refreshDays))
            : issued.plusMillis(platformRefreshMillis);
    }
    boolean idleExpiredAt(Instant lastActivity, Instant now) {
        if (lastActivity == null || now == null) throw invalid();
        return kind == PasswordSessionState.Kind.HOME && idleHours != 0
            && !now.isBefore(lastActivity.plus(Duration.ofHours(idleHours)));
    }
    Instant idleExpiresAt(Instant lastActivity) {
        requireTime(lastActivity);
        return kind == PasswordSessionState.Kind.PLATFORM || idleHours == 0 ? null
            : lastActivity.plus(Duration.ofHours(idleHours));
    }
    private static void requireTime(Instant value) { WecomSessionPolicy.requireStorageTime(value); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("密码会话策略不可核"); }
}
