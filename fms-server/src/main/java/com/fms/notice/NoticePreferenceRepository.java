package com.fms.notice;

import java.util.Optional;

interface NoticePreferenceRepository {
    Optional<NoticePreference> find(String tenantCode, long userId, NoticeType type);

    NoticePreference save(NoticePreference preference);
}
