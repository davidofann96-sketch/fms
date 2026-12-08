package com.fms.notice;

import java.time.LocalDateTime;

record NoticePreference(
    String tenantCode,
    long userId,
    NoticeType type,
    boolean inAppEnabled,
    boolean wecomEnabled,
    LocalDateTime updatedAt
) {
    static NoticePreference defaults(String tenantCode, long userId, NoticeType type, LocalDateTime now) {
        return new NoticePreference(tenantCode, userId, type, true, defaultWecomEnabled(type), now);
    }

    static boolean defaultWecomEnabled(NoticeType type) {
        return type != NoticeType.VOUCHER_POSTED && type != NoticeType.DEPRECIATION_PENDING
            && type != NoticeType.V11_AUTO_DEPRECIATION_SUCCESS;
    }

    NoticePreference withInAppEnabled(boolean enabled, LocalDateTime now) {
        return new NoticePreference(tenantCode, userId, type, enabled, wecomEnabled, now);
    }

    NoticePreference withChannels(boolean newInAppEnabled, boolean newWecomEnabled, LocalDateTime now) {
        return new NoticePreference(tenantCode, userId, type, newInAppEnabled, newWecomEnabled, now);
    }
}
